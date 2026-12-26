package eu.taxido.customer

import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.model.Tokens
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.security.*
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.profile.*
import eu.taxido.customer.feature.quote.*
import eu.taxido.customer.feature.route.*
import java.time.Instant
import java.util.UUID
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import mockwebserver3.*
import org.junit.Assert.*
import org.junit.Test

internal val bookingId = UUID.fromString("63e4567e-e89b-12d3-a456-426614174000")
internal val bookingQuote = UUID.fromString("43e4567e-e89b-12d3-a456-426614174000")
internal fun bookingBody(status: String = "SEARCHING") = """{"bookingId":"$bookingId","customerId":"33e4567e-e89b-12d3-a456-426614174000","quoteId":"$bookingQuote",
 "status":"$status","createdAt":"2026-10-29T12:00:00Z","contact":{"name":"Žofia Šťastná","phoneNumber":"+421900000001"},
 "price":{"tariffVersionId":"53e4567e-e89b-12d3-a456-426614174000","vehicleCategory":"ECONOMY","currency":"EUR","netTotal":2.00,"vatTotal":0.46,"grossTotal":2.46},
 "stops":[{"position":0,"kind":"PICKUP","latitude":48.1,"longitude":17.1},{"position":1,"kind":"DROPOFF","latitude":48.2,"longitude":17.2}]}"""
internal fun bookingPage(hasBooking: Boolean = true) = """{"items":[${if (hasBooking) """{"bookingId":"$bookingId","quoteId":"$bookingQuote","status":"SEARCHING","createdAt":"2026-10-29T12:00:00Z","vehicleCategory":"ECONOMY","currency":"EUR","grossTotal":2.46}""" else ""}],"nextCursor":null}"""

internal class BookingMemoryStore : PendingBookingStore {
    val values = mutableMapOf<UUID, PendingBooking>()
    var failSave = false
    override fun load(account: UUID) = values[account]
    override fun save(value: PendingBooking) { if (failSave) throw AuthException(Failure.STORAGE); values[value.accountId] = value }
    override fun clear(account: UUID) { values.remove(account) }
}
internal class BookingApi(private val base: CustomerApi = CustomerApi()) : AuthApi by base {
    data class Call(val request: BookingRequest, val account: UUID, val epoch: Long)

    val calls = mutableListOf<BookingRequest>()
    val admissions = mutableListOf<Call>()
    private val syntheticOwners = mutableMapOf<String, UUID>()
    private fun tag(tokens: Tokens, access: String): Tokens {
        syntheticOwners[access] = base.identity.accountId
        return Tokens(access, tokens.expiresAt, tokens.refresh, tokens.refreshExpiresAt)
    }

    override suspend fun login(email: String, password: String, epoch: Long): Tokens =
        tag(base.login(email, password, epoch), "initial-$epoch")

    override suspend fun refresh(token: String, attempt: String, epoch: Long): Tokens =
        tag(base.refresh(token, attempt, epoch), "rotated-$epoch")

    var reply: suspend (BookingRequest) -> String = { request -> if (request is BookingRequest.List) bookingPage(false) else bookingBody() }
    val paymentCalls = mutableListOf<PaymentIntentRequest>()
    var cardAvailable = true
    var paymentReply: suspend (PaymentIntentRequest) -> String = { request ->
        val id = when(request) { is PaymentIntentRequest.Create -> request.intentId; is PaymentIntentRequest.Read -> request.id; is PaymentIntentRequest.Reconcile -> request.id; else -> error("Methods handled separately") }
        cardIntentBody(id)
    }
    override suspend fun payment(request: PaymentIntentRequest, access: String, epoch: Long): String {
        if(request == PaymentIntentRequest.Methods) return """{"card":$cardAvailable,"provider":"GOPAY"}"""
        paymentCalls += request; return paymentReply(request)
    }
    var identity get() = base.identity; set(value) { base.identity = value }
    override suspend fun booking(request: BookingRequest, access: String, epoch: Long): String {
        admissions += Call(request, syntheticOwners.getValue(access), epoch)
        calls += request
        return reply(request)
    }
}

internal fun cardIntentBody(id: UUID, status: String = "BOOKING_CREATED"): String {
    val now = Instant.now()
    return """{"intentId":"$id","quoteId":"$bookingQuote","mode":"GOPAY","environment":"SANDBOX","gwUrl":null,"amount":2.46,"currency":"EUR","status":"$status","createdAt":"$now","expiresAt":"${now.plusSeconds(90)}","authorizedAt":${if(status in setOf("AUTHORIZED","BOOKING_CREATED")) "\"$now\"" else "null"},"bookingId":${if(status=="BOOKING_CREATED") "\"$bookingId\"" else "null"},"checkoutResolved":${status in setOf("REJECTED","EXPIRED")},"revision":2}"""
}

class BookingCreateTest {
    @Test fun extremeZeroExponentCannotEscapeTheBoundedMoneyRepresentation() {
        for (zero in listOf("0e-2147483646", "0e2147483646")) {
            val body = bookingBody().replace("\"netTotal\":2.00", "\"netTotal\":$zero")
                .replace("\"vatTotal\":0.46", "\"vatTotal\":$zero").replace("\"grossTotal\":2.46", "\"grossTotal\":$zero")
            val price = BookingJson.view(body).price
            assertEquals(2, price.gross.scale()); assertEquals("0.00", price.gross.toPlainString())
            assertEquals(2, price.net.scale()); assertEquals(2, price.vat.scale())
        }
    }
    private suspend fun fixture(block: suspend (BookingApi, AuthRepository, BookingMemoryStore, BookingCommands, QuoteView, RouteDraft) -> Unit) {
        val api = BookingApi(); api.reply = { bookingBody() }; val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
        val store = BookingMemoryStore(); val commands = BookingCommands(auth, store)
        val draft = routeDraft(); val quote = QuoteJson.parse(quoteBody(draft, now = Instant.now()), draft, customer.accountId)
        block(api, auth, store, commands, quote, draft.copy(quoteReference = quote.quoteId))
    }
    private suspend fun failure(reason: Failure, block: suspend () -> Unit) {
        try { block(); fail("Expected safe failure") } catch (error: AuthException) { assertEquals(reason, error.failure) }
    }
    @Test fun validCreateWritesBeforeExactlyOnePostAndConfirmsThroughFreshDetail() = runTest { fixture { api, auth, store, commands, quote, draft ->
        api.paymentReply = { request -> val create=request as PaymentIntentRequest.Create; assertEquals(create.key, store.load(customer.accountId)!!.key); assertEquals(create.intentId,store.load(customer.accountId)!!.intentId); cardIntentBody(create.intentId) }
        val result = commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch)
        assertNotNull(result.booking); assertNull(result.pending); assertNull(store.load(customer.accountId))
        assertEquals(listOf(PaymentIntentRequest.Create::class),api.paymentCalls.map { it::class }); assertEquals(listOf(BookingRequest.Detail::class), api.calls.map { it::class })
        assertNotEquals(result.booking!!.customerId, customer.accountId)
    } }
    @Test fun expiryOwnerProfileAndRevisionReferenceMustPassBeforeDurableWrite() = runTest { fixture { api, auth, store, commands, quote, draft ->
        failure(Failure.BAD_REQUEST) { BookingCommands(auth, store) { quote.expiresAt }.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch) }
        failure(Failure.BAD_REQUEST) { commands.create(quote, draft.copy(quoteReference = null), ProfileJson.parse(profileBody), auth.state.value.epoch) }
        failure(Failure.BAD_REQUEST) { commands.create(quote, draft, ProfileJson.parse(profileBody).copy(accountId = UUID.randomUUID()), auth.state.value.epoch) }
        assertTrue(api.calls.isEmpty()); assertTrue(store.values.isEmpty())
    } }
    @Test fun storageFailurePreventsEveryPost() = runTest { fixture { api, auth, store, commands, quote, draft ->
        store.failSave = true
        failure(Failure.STORAGE) { commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch) }
        assertTrue(api.calls.isEmpty()); assertTrue(api.paymentCalls.isEmpty())
    } }
    @Test fun doubleTapCannotQueueTwoBusinessPosts() = runTest { fixture { api, auth, store, commands, quote, draft ->
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.paymentReply = { request -> val create=request as PaymentIntentRequest.Create; entered.complete(Unit); release.await(); cardIntentBody(create.intentId) }
        val first = async { commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch) }; entered.await()
        failure(Failure.CONFLICT) { commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch) }
        release.complete(Unit); first.await(); assertEquals(1, api.paymentCalls.count { it is PaymentIntentRequest.Create }); assertTrue(store.values.isEmpty())
    } }
    @Test fun committedResponseLossResolvesOnlyViaGetAndNeverPostsAgain() = runTest { fixture { api, auth, store, commands, quote, draft ->
        api.paymentReply = { request -> if(request is PaymentIntentRequest.Create) throw AuthException(Failure.NETWORK) else cardIntentBody((request as PaymentIntentRequest.Read).id) }
        val result = commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch)
        assertNotNull(result.booking); assertNull(store.load(customer.accountId)); assertEquals(1, api.paymentCalls.count { it is PaymentIntentRequest.Create })
    } }
    @Test fun missingIntentAfterProcessDeathRemainsUnknownAndExplicitReplayKeepsOriginalKey() = runTest { fixture { api, auth, store, commands, quote, draft ->
        api.paymentReply = { throw AuthException(Failure.NETWORK) }
        val lost = commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch)
        val intent = lost.pending!!; val fresh = BookingCommands(auth, store)
        assertNotNull(fresh.restore(auth.state.value.epoch).pending)
        assertEquals(1, api.paymentCalls.count { it is PaymentIntentRequest.Create })
        api.paymentReply = { request -> if(request is PaymentIntentRequest.Read) throw AuthException(Failure.NETWORK) else cardIntentBody((request as PaymentIntentRequest.Create).intentId) }
        assertNotNull(fresh.replay(auth.state.value.epoch).booking)
        val posts = api.paymentCalls.filterIsInstance<PaymentIntentRequest.Create>(); assertEquals(2, posts.size); assertTrue(posts.all { it.key == intent.key && it.quoteId == intent.quoteId })
    } }
    @Test fun explicitReplayDoesNotPostWhenTheIntentAlreadyHasItsBooking() = runTest { fixture { api, auth, store, _, _, _ ->
        val intent = PendingBooking(customer.accountId, bookingQuote, UUID.randomUUID().toString(), Instant.now(),
            intentId = UUID.randomUUID(), customerId = ProfileJson.parse(profileBody).customerId, amount = "2.46".toBigDecimal())
        store.save(intent)
        assertNotNull(BookingCommands(auth, store).replay(auth.state.value.epoch).booking)
        assertEquals(listOf(PaymentIntentRequest.Read(intent.intentId)), api.paymentCalls)
    } }
    @Test fun laterRejectionCannotErasePriorUncertainCommit() = runTest { fixture { api, auth, store, commands, quote, draft ->
        api.paymentReply = { throw AuthException(Failure.NETWORK) }
        val key = commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch).pending!!.key
        api.paymentReply = { throw AuthException(Failure.CONFLICT, "QUOTE_EXPIRED") }
        assertEquals(key, commands.replay(auth.state.value.epoch).pending!!.key); assertEquals(key, store.load(customer.accountId)!!.key)
    } }
    @Test fun authoritativeMissingIntentAndExpiredOriginalReplayPermitFreshQuote() = runTest { fixture { api, auth, store, commands, quote, draft ->
        val epoch = auth.state.value.epoch
        api.paymentReply = { throw AuthException(Failure.NETWORK) }
        val pending = commands.create(quote, draft, ProfileJson.parse(profileBody), epoch).pending!!
        api.paymentCalls.clear()
        api.paymentReply = { request ->
            if (request is PaymentIntentRequest.Read) throw AuthException(Failure.NOT_FOUND, "INTENT_NOT_FOUND")
            throw AuthException(Failure.CONFLICT, "QUOTE_EXPIRED")
        }
        assertEquals("QUOTE_EXPIRED", commands.replay(epoch).code)
        assertNull(store.load(customer.accountId))
        assertEquals(listOf(PaymentIntentRequest.Read(pending.intentId),
            PaymentIntentRequest.Create(pending.intentId, pending.quoteId, pending.key)), api.paymentCalls)
    } }
    @Test fun orderTheServerNeverReceivedStopsBlockingOnlyAfterEveryRequestTimedOut() = runTest { fixture { api, auth, store, commands, quote, draft ->
        val epoch = auth.state.value.epoch
        api.paymentReply = { throw AuthException(Failure.NETWORK) }
        val pending = commands.create(quote, draft, ProfileJson.parse(profileBody), epoch).pending!!
        var clock = pending.createdAt.plusSeconds(119)
        val fresh = BookingCommands(auth, store) { clock }
        clock = pending.createdAt.plusSeconds(600) // an unanswered read is not evidence
        assertNotNull(fresh.restore(epoch).pending)
        api.paymentReply = { request ->
            if (request is PaymentIntentRequest.Methods) """{"card":true,"provider":"GOPAY"}""" else throw AuthException(Failure.NOT_FOUND, "INTENT_NOT_FOUND")
        }
        clock = pending.createdAt.plusSeconds(119)
        assertNotNull(fresh.restore(epoch).pending); assertNotNull(store.load(customer.accountId))
        clock = pending.createdAt.plusSeconds(120)
        val released = fresh.restore(epoch)
        assertNull(released.pending); assertEquals("INTENT_NOT_FOUND", released.code); assertTrue(released.cardAvailable)
        assertNull(store.load(customer.accountId))
        assertEquals(1, api.paymentCalls.count { it is PaymentIntentRequest.Create })
    } }
    @Test fun accountSwitchDoesNotShowOrReplayAnotherAccountsIntent() = runTest { fixture { api, auth, store, commands, quote, draft ->
        api.paymentReply = { throw AuthException(Failure.NETWORK) }
        commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch)
        api.identity = customer.copy(accountId = UUID.randomUUID(), email = "other@example.test"); auth.login(api.identity.email, "synthetic-password")
        val before = api.calls.size; assertNull(commands.restore(auth.state.value.epoch).pending)
        failure(Failure.STALE) { commands.replay(auth.state.value.epoch) }; assertEquals(before, api.calls.size)
        assertNotNull(store.load(customer.accountId))
    } }
    @Test fun wrongQuoteInDetailCannotResolveThePendingCommand() = runTest { fixture { api, auth, store, commands, quote, draft ->
        api.reply = { bookingBody().replace(bookingQuote.toString(), UUID.randomUUID().toString()) }
        assertNotNull(commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch).pending)
        assertNotNull(store.load(customer.accountId))
    } }
    @Test fun firstAuthoritativeExpiryRejectionIsNotAnUnknownCommit() = runTest { fixture { api, auth, store, commands, quote, draft ->
        api.paymentReply = { throw AuthException(Failure.CONFLICT, "QUOTE_EXPIRED") }
        val result = commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch)
        assertNull(result.pending); assertEquals("QUOTE_EXPIRED", result.code); assertTrue(store.values.isEmpty()); assertEquals(1, api.paymentCalls.size)
    } }
    @Test fun bookingPost401CanRefreshButNeverAutomaticallyReplay() = runTest { fixture { api, auth, _, commands, quote, draft ->
        api.paymentReply = { if (it is PaymentIntentRequest.Create) throw AuthException(Failure.UNAUTHORIZED) else throw AuthException(Failure.NETWORK) }
        assertNotNull(commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch).pending)
        assertEquals(1, api.paymentCalls.count { it is PaymentIntentRequest.Create }); assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
    } }
    @Test fun lateCreateResponseCannotPopulateOrDeleteAnotherAccountsState() = runTest { fixture { api, auth, store, commands, quote, draft ->
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); val epoch = auth.state.value.epoch
        api.paymentReply = { entered.complete(Unit); release.await(); cardIntentBody((it as PaymentIntentRequest.Create).intentId) }
        val pending = async { failure(Failure.STALE) { commands.create(quote, draft, ProfileJson.parse(profileBody), epoch) } }
        entered.await(); api.identity = customer.copy(accountId = UUID.randomUUID(), email = "other@example.test"); auth.login(api.identity.email, "synthetic-password")
        release.complete(Unit); pending.await(); assertNotNull(store.load(customer.accountId)); assertNull(store.load(api.identity.accountId))
    } }
    @Test fun malformedPayloadNeverBecomesSuccessfulReceipt() {
        val body = bookingBody(); assertEquals("2.46", BookingJson.view(body).price.gross.toPlainString())
        for (bad in listOf(body.replace("2.46", "2.47"), body.replace("\"EUR\"", "\"USD\""),
            body.replace("\"position\":1", "\"position\":3"), body.replace("48.1", "91"), body.replace("48.1", "1e9999999"),
            body.replace("DROPOFF", "VIA"), body.replace("SEARCHING", "COMPLETED"), body.replace("\"status\":\"SEARCHING\"", "\"completedAt\":\"2026-10-29T12:01:00Z\",\"status\":\"SEARCHING\""), "{}")) {
            try { BookingJson.view(bad); fail("Malformed booking accepted") } catch (error: AuthException) { assertEquals(Failure.PROTOCOL, error.failure) }
        }
        assertEquals(BookingStatus.UNKNOWN, BookingJson.view(body.replace("SEARCHING", "FUTURE_STATUS")).status)
    }
    @Test fun transportHasOneHeaderEncodedOpaqueCursorAndNoUnsafeRetry() = runTest {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true); val key = UUID.randomUUID().toString()
            val create = PaymentIntentRequest.Create(UUID.randomUUID(), bookingQuote, key)
            server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(cardIntentBody(create.intentId)).build())
            api.payment(create, "a".repeat(43), 1)
            val posted = server.takeRequest(); assertEquals(listOf(key), posted.headers.values("Idempotency-Key")); assertEquals("/api/v1/payment-intents", posted.url.encodedPath)
            assertEquals("{\"intentId\":\"${create.intentId}\",\"quoteId\":\"$bookingQuote\"}", posted.body!!.utf8())
            server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(bookingPage(false)).build())
            api.booking(BookingRequest.List(BookingScope.HISTORY, "opaque/+%?cursor"), "a".repeat(43), 1)
            val read = server.takeRequest(); assertNull(read.headers["Idempotency-Key"]); assertEquals("opaque/+%?cursor", read.url.queryParameter("cursor"))
            assertEquals(setOf("scope", "limit", "cursor"), read.url.queryParameterNames); assertEquals("no-store", read.headers["Cache-Control"])
            server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
            failure(Failure.UNAVAILABLE) { api.payment(create, "a".repeat(43), 1) }
            assertEquals(3, server.requestCount)
        }
    }
    @Test fun encryptedIntentRoundTripFreshIvPerAccountAadAndCorruptionAreFailClosed() {
        class Blob : AtomicBlob { var bytes: ByteArray? = null; override fun read() = bytes; override fun replace(bytes: ByteArray) { this.bytes = bytes }; override fun delete() { bytes = null } }
        val blobs = mutableMapOf<UUID, Blob>(); val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val keys = object : SecretKeyProvider { override fun get() = key; override fun delete() {} }
        val store = EncryptedBookingStore({ blobs.getOrPut(it) { Blob() } }, keys)
        val intent = PendingBooking(customer.accountId, bookingQuote, UUID.randomUUID().toString(), Instant.now(),
            intentId = UUID.randomUUID(), customerId = UUID.randomUUID(), amount = "2.46".toBigDecimal())
        store.save(intent); val first = blobs.getValue(customer.accountId).bytes!!.clone(); assertEquals(intent, store.load(customer.accountId))
        for (text in listOf(intent.key, customer.accountId.toString(), "contact", "latitude", "accessToken")) assertFalse(first.toString(Charsets.UTF_8).contains(text))
        store.save(intent); assertFalse(first.contentEquals(blobs.getValue(customer.accountId).bytes!!))
        val wrongKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val missing = object : SecretKeyProvider { override fun get() = wrongKey; override fun delete() {} }
        try { EncryptedBookingStore({ blobs.getOrPut(it) { Blob() } }, missing).load(customer.accountId); fail() }
        catch (error: AuthException) { assertEquals(Failure.STORAGE, error.failure) }
        assertNotNull(blobs.getValue(customer.accountId).bytes)
        val other = UUID.randomUUID(); blobs.getOrPut(other) { Blob() }.bytes = first
        try { store.load(other); fail() } catch (error: AuthException) { assertEquals(Failure.STORAGE, error.failure) }
        val damaged = blobs.getValue(customer.accountId).bytes!!
        damaged[20] = (damaged[20].toInt() xor 1).toByte()
        try { store.load(customer.accountId); fail() } catch (error: AuthException) { assertEquals(Failure.STORAGE, error.failure) }
        assertNotNull(blobs.getValue(customer.accountId).bytes)
    }
    @Test fun cardUnavailableCannotWriteARecoveryKeyOrSubmitABooking() = runTest { fixture { api,auth,store,commands,quote,draft ->
        api.cardAvailable=false
        failure(Failure.UNAVAILABLE) {commands.create(quote,draft,ProfileJson.parse(profileBody),auth.state.value.epoch)}
        assertTrue(store.values.isEmpty());assertTrue(api.calls.isEmpty());assertTrue(api.paymentCalls.isEmpty())
    } }
    @Test fun encryptedCardRecoveryKeepsIntentCustomerAndAmountAcrossProcessDeath() {
        class Blob : AtomicBlob { var data:ByteArray?=null;override fun read()=data;override fun replace(bytes:ByteArray){data=bytes};override fun delete(){data=null} }
        val blob=Blob();val key=KeyGenerator.getInstance("AES").apply{init(256)}.generateKey()
        val keys=object:SecretKeyProvider{override fun get()=key;override fun delete(){}}
        val value=PendingBooking(customer.accountId,bookingQuote,UUID.randomUUID().toString(),Instant.now(),intentId=UUID.randomUUID(),customerId=UUID.randomUUID(),amount="2.46".toBigDecimal())
        EncryptedBookingStore({blob},keys).save(value)
        assertEquals(value,EncryptedBookingStore({blob},keys).load(customer.accountId))
        assertFalse(blob.data!!.toString(Charsets.UTF_8).contains(value.intentId.toString()))
        assertThrows(AuthException::class.java){EncryptedBookingStore({blob},keys).load(UUID.randomUUID())}
    }

    @Test fun restoredCardIntentOnlyReadsWhilePendingUnknownOrAuthorized() = runTest { fixture { api, auth, store, commands, quote, _ ->
        val intent = PendingBooking(customer.accountId, quote.quoteId, UUID.randomUUID().toString(), Instant.now(),
            intentId = UUID.randomUUID(), customerId = ProfileJson.parse(profileBody).customerId, amount = quote.grossTotal)
        for (status in listOf("PENDING_AUTHORIZATION", "UNKNOWN", "AUTHORIZED")) {
            store.save(intent); api.paymentCalls.clear()
            api.paymentReply = { request -> assertTrue(request is PaymentIntentRequest.Read); cardIntentBody(intent.intentId, status) }
            val result = commands.restore(auth.state.value.epoch)
            assertEquals(intent, result.pending); assertNull(result.booking); assertEquals(status, result.payment!!.status.name)
            assertEquals(intent, store.load(customer.accountId)); assertEquals(listOf(PaymentIntentRequest.Read(intent.intentId)), api.paymentCalls)
            assertTrue(api.calls.isEmpty())
        }
    } }
    @Test fun unknownCardReplayReconcilesWithOriginalKeyWithoutAnotherCreate() = runTest { fixture { api, auth, store, commands, quote, _ ->
        val intent = PendingBooking(customer.accountId, quote.quoteId, UUID.randomUUID().toString(), Instant.now(),
            intentId = UUID.randomUUID(), customerId = ProfileJson.parse(profileBody).customerId, amount = quote.grossTotal)
        store.save(intent)
        api.paymentReply = { cardIntentBody(intent.intentId, "UNKNOWN") }
        assertEquals(intent, commands.replay(auth.state.value.epoch).pending)
        assertEquals(listOf(PaymentIntentRequest.Read(intent.intentId), PaymentIntentRequest.Reconcile(intent.intentId, intent.key)), api.paymentCalls)
        assertTrue(api.calls.isEmpty()); assertEquals(intent, store.load(customer.accountId))
    } }
    @Test fun authoritativeRejectedOrExpiredCardIntentClearsOnlyItsPendingState() = runTest { fixture { api, auth, store, commands, quote, _ ->
        val intent = PendingBooking(customer.accountId, quote.quoteId, UUID.randomUUID().toString(), Instant.now(),
            intentId = UUID.randomUUID(), customerId = ProfileJson.parse(profileBody).customerId, amount = quote.grossTotal)
        for (status in listOf("REJECTED", "EXPIRED")) {
            store.save(intent); api.paymentCalls.clear()
            api.paymentReply = { cardIntentBody(intent.intentId, status) }
            val result = commands.restore(auth.state.value.epoch)
            assertNull(result.pending); assertNull(result.booking); assertEquals(status, result.payment!!.status.name)
            assertNull(store.load(customer.accountId)); assertEquals(1, api.paymentCalls.size); assertTrue(api.calls.isEmpty())
        }
    } }
    @Test fun expiredIntentRemainsDurableUntilServerConfirmsVoidAndNeverCreatesAReplacement() = runTest { fixture { api, auth, store, commands, quote, draft ->
        val intent = PendingBooking(customer.accountId, quote.quoteId, UUID.randomUUID().toString(), Instant.now(),
            intentId = UUID.randomUUID(), customerId = ProfileJson.parse(profileBody).customerId, amount = quote.grossTotal)
        store.save(intent)
        api.paymentReply = { cardIntentBody(intent.intentId, "EXPIRED").replace("\"checkoutResolved\":true", "\"checkoutResolved\":false") }
        assertEquals(intent, commands.restore(auth.state.value.epoch).pending)
        failure(Failure.CONFLICT) { commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch) }
        assertEquals(intent, commands.replay(auth.state.value.epoch).pending)
        assertEquals(intent, store.load(customer.accountId))
        assertTrue(api.paymentCalls.none { it is PaymentIntentRequest.Create })
        api.paymentReply = { cardIntentBody(intent.intentId, "EXPIRED") }
        assertNull(commands.restore(auth.state.value.epoch).pending)
        assertNull(store.load(customer.accountId))
    } }
    @Test fun changedCardBookingBindingCannotReplaceOrClearKnownReceipt() = runTest { fixture { api, auth, store, commands, quote, _ ->
        val intent = PendingBooking(customer.accountId, quote.quoteId, UUID.randomUUID().toString(), Instant.now(),
            bookingId = bookingId, status = BookingCommandStatus.RECEIVED, intentId = UUID.randomUUID(),
            customerId = ProfileJson.parse(profileBody).customerId, amount = quote.grossTotal)
        val otherBooking = UUID.randomUUID()
        store.save(intent)
        api.paymentReply = { cardIntentBody(intent.intentId).replace(bookingId.toString(), otherBooking.toString()) }
        api.reply = { bookingBody().replace(bookingId.toString(), otherBooking.toString()) }
        val result = commands.restore(auth.state.value.epoch)
        assertEquals(Failure.PROTOCOL, result.failure); assertNull(result.booking)
        assertEquals(intent, result.pending); assertEquals(intent, store.load(customer.accountId)); assertTrue(api.calls.isEmpty())
    } }
    @Test fun logoutDuringCardCreateRetainsPendingIntentAndRejectsLateResponse() = runTest { fixture { api, auth, store, commands, quote, draft ->
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); val epoch = auth.state.value.epoch
        api.paymentReply = { request -> entered.complete(Unit); release.await(); cardIntentBody((request as PaymentIntentRequest.Create).intentId) }
        val pending = async { failure(Failure.STALE) { commands.create(quote, draft, ProfileJson.parse(profileBody), epoch) } }
        entered.await(); val intent = store.load(customer.accountId)!!
        auth.logout(); release.complete(Unit); pending.await()
        assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status); assertEquals(intent, store.load(customer.accountId))
        assertEquals(1, api.paymentCalls.count { it is PaymentIntentRequest.Create }); assertTrue(api.calls.isEmpty())
    } }

}
