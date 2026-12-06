package eu.taxido.customer

import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.security.AtomicBlob
import eu.taxido.customer.core.security.SecretKeyProvider
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.profile.ProfileJson
import eu.taxido.customer.feature.quote.QuoteJson
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.Assert.*
import org.junit.Test

class BookingPaymentRecoveryHttpTest {
    @Test fun transportPreservesOnlyExplicitPaymentCodesAndHttpFailureKinds() = runBlocking<Unit> {
        withServer(timeoutMillis = 1_000) { server, api ->
            val id = UUID.randomUUID()
            val cases = listOf(
                Triple(error(404, "INTENT_NOT_FOUND"), Failure.NOT_FOUND, "INTENT_NOT_FOUND"),
                Triple(json(404, """{"message":"INTENT_NOT_FOUND"}"""), Failure.NOT_FOUND, null),
                Triple(error(404, "FUTURE_PAYMENT_CODE"), Failure.NOT_FOUND, null),
                Triple(error(409, "GOPAY_ADMISSION_DENIED"), Failure.CONFLICT, "GOPAY_ADMISSION_DENIED"),
                Triple(error(409, "PAYMENT_RECOVERY_REQUIRED"), Failure.CONFLICT, "PAYMENT_RECOVERY_REQUIRED"),
                Triple(error(409, "QUOTE_EXPIRED"), Failure.CONFLICT, "QUOTE_EXPIRED"),
                Triple(json(409, """{"code":"""), Failure.CONFLICT, null),
                Triple(json(404, ""), Failure.NOT_FOUND, null),
                Triple(json(404, """{"code":404}"""), Failure.NOT_FOUND, null),
                Triple(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build(), Failure.NETWORK, null),
            )
            for ((response, failure, code) in cases) {
                server.enqueue(response)
                val actual = rejected(failure) { api.payment(PaymentIntentRequest.Read(id), "a".repeat(43), 1) }
                assertEquals(code, actual.code)
                val request = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                assertEquals("GET", request.method)
                assertEquals("/api/v1/payment-intents/$id", request.url.encodedPath)
            }
            assertEquals(cases.size, server.requestCount)
        }
    }

    @Test fun expiredQuoteAfterInterruptionBeforeSendAllowsNewCheckout() = runBlocking<Unit> {
        withServer { server, api ->
            val fixture = Checkout(server, api)
            val beforeRestart = fixture.login()
            val interruptedStore = object : PendingBookingStore by fixture.store() {
                override fun save(value: PendingBooking) {
                    fixture.store().save(value)
                    throw CancellationException("Simulated interruption after durable write, before send")
                }
            }
            server.enqueue(cardMethods())
            try {
                fixture.create(BookingCommands(beforeRestart, interruptedStore) { fixture.now }, beforeRestart)
                fail("Expected interruption")
            } catch (_: CancellationException) {
                // Only the availability GET ran before interruption.
            }
            fixture.expectMethods()
            assertEquals(1, server.requestCount)
            val original = requireNotNull(fixture.store().load(customer.accountId))
            fixture.now = fixture.quote().expiresAt
            val reopenedStore = fixture.store()
            val afterRestart = fixture.login()
            val commands = BookingCommands(afterRestart, reopenedStore) { fixture.now }
            val epoch = afterRestart.state.value.epoch
            server.enqueue(error(404, "INTENT_NOT_FOUND"))
            assertEquals(original, commands.restore(epoch).pending)
            fixture.expectRead(original)
            assertEquals(original, reopenedStore.load(customer.accountId))

            server.enqueue(error(404, "INTENT_NOT_FOUND"))
            server.enqueue(error(409, "QUOTE_EXPIRED"))
            val result = commands.replay(epoch)
            fixture.expectRead(original)
            fixture.expectCreate(original)
            assertEquals(Failure.CONFLICT, result.failure)
            assertEquals("QUOTE_EXPIRED", result.code)
            assertNull(result.pending)
            assertNull(fixture.store().load(customer.accountId))

            // Same entry point as the next checkout: a fresh methods read and a fresh quote.
            server.enqueue(cardMethods())
            assertTrue(commands.restore(epoch).cardAvailable)
            fixture.expectMethods()
            val freshQuote = UUID.randomUUID()
            server.enqueue(cardMethods())
            server.enqueue(json(503, "{}"))
            server.enqueue(error(404, "INTENT_NOT_FOUND"))
            val next = requireNotNull(fixture.create(commands, afterRestart, freshQuote).pending)
            fixture.expectMethods()
            fixture.expectCreate(next)
            fixture.expectRead(next)
            assertEquals(freshQuote, next.quoteId)
            assertNotEquals(original.intentId, next.intentId)
            assertNotEquals(original.key, next.key)
            assertEquals(next, fixture.store().load(customer.accountId))
            assertEquals(8, server.requestCount)
        }
    }

    @Test fun genericNotFoundOnFirstPaymentPostPreservesDurableIntent() = runBlocking<Unit> {
        withServer { server, api ->
            val fixture = Checkout(server, api)
            val auth = fixture.login()
            val store = fixture.store()
            server.enqueue(cardMethods())
            server.enqueue(json(404, "{}"))
            server.enqueue(json(404, "{}"))
            val result = fixture.create(BookingCommands(auth, store) { fixture.now }, auth)
            assertNotNull("An uncoded 404 must leave the original checkout pending", result.pending)
            val original = requireNotNull(result.pending)
            assertEquals(Failure.NOT_FOUND, result.failure)
            assertNull(result.code)
            fixture.expectMethods()
            fixture.expectCreate(original)
            fixture.expectRead(original)
            assertEquals(original, fixture.store().load(customer.accountId))
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun ambiguousReplayCannotDiscardPendingAcrossReopens() = runBlocking<Unit> {
        withServer(timeoutMillis = 1_000) { server, api ->
            val fixture = Checkout(server, api)
            val original = fixture.seed()
            val cases = listOf(
                error(404, "INTENT_NOT_FOUND") to MockResponse.Builder().onResponseStart(SocketEffect.Stall).build(),
                json(404, "{}") to error(409, "QUOTE_EXPIRED"),
                error(404, "FUTURE_PAYMENT_CODE") to error(409, "QUOTE_EXPIRED"),
                error(404, "INTENT_NOT_FOUND") to json(409, "{}"),
            )
            for ((read, replay) in cases) {
                val auth = fixture.login()
                val commands = BookingCommands(auth, fixture.store())
                server.enqueue(read)
                server.enqueue(replay)
                server.enqueue(read)
                val result = commands.replay(auth.state.value.epoch)
                assertEquals(original, result.pending)
                assertNull(result.booking)
                fixture.expectRead(original)
                fixture.expectCreate(original)
                fixture.expectRead(original)
                assertEquals(original, fixture.store().load(customer.accountId))
            }
            assertEquals(3 * cases.size, server.requestCount)
        }
    }

    @Test fun lostCreateResponseRecoversBookingWithReadsAndNeverPostsAgain() = runBlocking<Unit> {
        withServer { server, api ->
            val fixture = Checkout(server, api)
            val auth = fixture.login()
            val original = fixture.seed()
            server.enqueue(error(404, "INTENT_NOT_FOUND"))
            server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
            server.enqueue(json(200, cardIntentBody(original.intentId!!)))
            server.enqueue(json(200, bookingBody().replace("\"CASH\"", "\"CARD\"")))
            val commands = BookingCommands(auth, fixture.store())
            val epoch = auth.state.value.epoch
            assertEquals(bookingId, commands.replay(epoch).booking?.id)
            fixture.expectRead(original)
            fixture.expectCreate(original)
            fixture.expectRead(original)
            fixture.expectDetail()
            assertNull(fixture.store().load(customer.accountId))
            rejected(Failure.STALE) { commands.replay(epoch) }
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun knownBookingOrResolvedExpiryRequiresNoMutatingRequest() = runBlocking<Unit> {
        withServer { server, api ->
            val fixture = Checkout(server, api)
            val auth = fixture.login()
            val commands = BookingCommands(auth, fixture.store())
            val epoch = auth.state.value.epoch
            val original = fixture.seed()
            server.enqueue(json(200, cardIntentBody(original.intentId!!)))
            server.enqueue(json(200, bookingBody().replace("\"CASH\"", "\"CARD\"")))
            assertEquals(bookingId, commands.replay(epoch).booking?.id)
            fixture.expectRead(original)
            fixture.expectDetail()
            assertNull(fixture.store().load(customer.accountId))

            val expired = fixture.seed()
            server.enqueue(json(200, cardIntentBody(expired.intentId!!, "EXPIRED")))
            val result = commands.replay(epoch)
            assertEquals(true, result.payment?.checkoutResolved)
            assertNull(result.pending)
            fixture.expectRead(expired)
            assertNull(fixture.store().load(customer.accountId))
            rejected(Failure.STALE) { commands.replay(epoch) }
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun admissionRejectionsResolveOnlyAFirstCreateAndKeepAnAmbiguousReplay() = runBlocking<Unit> {
        withServer { server, api ->
            val fixture = Checkout(server, api)
            val auth = fixture.login()
            val commands = BookingCommands(auth, fixture.store()) { fixture.now }
            for (code in listOf("GOPAY_ADMISSION_DENIED", "PAYMENT_RECOVERY_REQUIRED")) {
                server.enqueue(cardMethods())
                server.enqueue(error(409, code))
                val denied = fixture.create(commands, auth)
                assertEquals(Failure.CONFLICT, denied.failure)
                assertEquals(code, denied.code)
                assertNull(denied.pending)
                assertNull(fixture.store().load(customer.accountId))
                fixture.expectMethods()
                val rejectedCreate = fixture.request("POST", "/api/v1/payment-intents")
                assertEquals(1, rejectedCreate.headers.values("Idempotency-Key").size)

                val original = fixture.seed()
                server.enqueue(error(404, "INTENT_NOT_FOUND"))
                server.enqueue(error(409, code))
                server.enqueue(error(404, "INTENT_NOT_FOUND"))
                val uncertain = commands.replay(auth.state.value.epoch)
                assertEquals(code, uncertain.code)
                assertEquals(original, uncertain.pending)
                assertEquals(original, fixture.store().load(customer.accountId))
                rejected(Failure.CONFLICT) { fixture.create(commands, auth) }
                fixture.expectRead(original)
                fixture.expectCreate(original)
                fixture.expectRead(original)
                fixture.store().clear(customer.accountId)
            }
            assertEquals(10, server.requestCount)
        }
    }

    @Test fun failedDurableClearCannotReportTerminalRecovery() = runBlocking<Unit> {
        withServer { server, api ->
            val fixture = Checkout(server, api)
            val auth = fixture.login()
            val original = fixture.seed()
            val store = object : PendingBookingStore by fixture.store() {
                override fun clear(account: UUID) = throw AuthException(Failure.STORAGE)
            }
            server.enqueue(error(404, "INTENT_NOT_FOUND"))
            server.enqueue(error(409, "QUOTE_EXPIRED"))
            rejected(Failure.STORAGE) { BookingCommands(auth, store).replay(auth.state.value.epoch) }
            fixture.expectRead(original)
            fixture.expectCreate(original)
            assertEquals(original, fixture.store().load(customer.accountId))
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun concurrentAndStaleReplayCannotMutateEitherAccountsState() = runBlocking<Unit> {
        withServer { server, api ->
            val fixture = Checkout(server, api)
            val auth = fixture.login()
            val original = fixture.seed()
            val commands = BookingCommands(auth, fixture.store())
            val oldEpoch = auth.state.value.epoch
            val enteredPost = CompletableDeferred<Unit>()
            val releaseResponse = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.method) {
                    "GET" -> error(404, "INTENT_NOT_FOUND")
                    "POST" -> {
                        enteredPost.complete(Unit)
                        check(releaseResponse.await(5, TimeUnit.SECONDS))
                        error(409, "QUOTE_EXPIRED")
                    }
                    else -> json(500, "{}")
                }
            }
            val old = async { rejected(Failure.STALE) { commands.replay(oldEpoch) } }
            try {
                withTimeout(5_000) { enteredPost.await() }
                rejected(Failure.CONFLICT) { commands.replay(oldEpoch) }
                auth.logout()
                assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status)
                val otherOwner = UUID.randomUUID()
                fixture.switchAccount(auth, otherOwner)
                val next = fixture.seed(otherOwner)
                assertNotEquals(oldEpoch, auth.state.value.epoch)
                releaseResponse.countDown()
                old.await()
                fixture.expectRead(original)
                fixture.expectCreate(original)
                assertEquals(original, fixture.store().load(customer.accountId))
                assertEquals(next, fixture.store().load(otherOwner))
                fixture.store().clear(otherOwner)
                rejected(Failure.STALE) { commands.replay(auth.state.value.epoch) }
                assertEquals(2, server.requestCount)
            } finally {
                releaseResponse.countDown()
            }
        }
    }

    private suspend fun rejected(expected: Failure, block: suspend () -> Unit): AuthException {
        try {
            block()
        } catch (error: AuthException) {
            assertEquals(expected, error.failure)
            return error
        }
        throw AssertionError("Expected $expected")
    }

    private suspend fun withServer(timeoutMillis: Long = 25_000, block: suspend (MockWebServer, MobileHttpApi) -> Unit) {
        MockWebServer().use { server ->
            server.start()
            block(server, MobileHttpApi(server.url("/").toString(), debug = true, requestTimeoutMillis = timeoutMillis))
        }
    }

    private class Checkout(private val server: MockWebServer, private val transport: MobileHttpApi) {
        private val base = CustomerApi()
        private val blobs = mutableMapOf<UUID, AtomicBlob>()
        private val keys = object : SecretKeyProvider {
            private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            override fun get() = key
            override fun delete() = Unit
        }
        var now: Instant = quoteNow
        private val draft = routeDraft()
        private val profile = ProfileJson.parse(profileBody)

        fun store() = EncryptedBookingStore({ account ->
            blobs.getOrPut(account) {
                object : AtomicBlob {
                    private var bytes: ByteArray? = null
                    override fun read() = bytes
                    override fun replace(bytes: ByteArray) { this.bytes = bytes }
                    override fun delete() { bytes = null }
                }
            }
        }, keys)

        suspend fun login(): AuthRepository {
            // Auth is synthetic so a response can outlive logout. The repository still checks its epoch.
            val api = object : AuthApi by base {
                override suspend fun payment(request: PaymentIntentRequest, access: String, epoch: Long) =
                    transport.payment(request, access, epoch)
                override suspend fun booking(request: BookingRequest, access: String, epoch: Long) =
                    transport.booking(request, access, epoch)
            }
            return AuthRepository(api, MemorySession()).also { it.login(customer.email, "synthetic-password") }
        }

        suspend fun switchAccount(auth: AuthRepository, owner: UUID) {
            base.identity = customer.copy(accountId = owner, email = "other@example.test")
            auth.login(base.identity.email, "synthetic-password")
        }

        fun seed(owner: UUID = customer.accountId) =
            PendingBooking(owner, bookingQuote, UUID.randomUUID().toString(), now,
                intentId = UUID.randomUUID(), customerId = profile.customerId, amount = quote().grossTotal).also { store().save(it) }

        fun quote(id: UUID = bookingQuote, createdAt: Instant = quoteNow) =
            QuoteJson.parse(quoteBody(draft, now = createdAt).replace(bookingQuote.toString(), id.toString()), draft, customer.accountId, now)

        suspend fun create(commands: BookingCommands, auth: AuthRepository, quoteId: UUID = bookingQuote): BookingResult =
            commands.create(quote(quoteId, now), draft.copy(quoteReference = quoteId), profile, auth.state.value.epoch)

        fun expectMethods() = request("GET", "/api/v1/payments/methods")

        fun expectRead(original: PendingBooking) = request("GET", "/api/v1/payment-intents/${original.intentId}")

        fun expectDetail() = request("GET", "/api/v1/bookings/$bookingId")

        fun expectCreate(original: PendingBooking) {
            val posted = request("POST", "/api/v1/payment-intents", original.key)
            assertEquals("""{"intentId":"${original.intentId}","quoteId":"${original.quoteId}"}""", posted.body!!.utf8())
        }

        fun request(method: String, path: String, key: String? = null) =
            requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).also {
                assertEquals(method, it.method)
                assertEquals(path, it.url.encodedPath)
                if (method == "GET" || key != null) assertEquals(listOfNotNull(key), it.headers.values("Idempotency-Key"))
            }
    }

    private companion object {
        fun cardMethods() = json(200, """{"cash":false,"card":true,"provider":"GOPAY"}""")
        fun error(status: Int, code: String) = json(status, """{"status":$status,"code":"$code"}""")
        fun json(status: Int, body: String) =
            MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body).build()
    }
}
