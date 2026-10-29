package eu.taxido.customer

import eu.taxido.customer.core.auth.*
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
 "status":"$status","paymentMethod":"CASH","createdAt":"2026-10-29T12:00:00Z","contact":{"name":"Žofia Šťastná","phoneNumber":"+421900000001"},
 "price":{"tariffVersionId":"53e4567e-e89b-12d3-a456-426614174000","vehicleCategory":"ECONOMY","currency":"EUR","netTotal":2.00,"vatTotal":0.46,"grossTotal":2.46},
 "stops":[{"position":0,"kind":"PICKUP","latitude":48.1,"longitude":17.1},{"position":1,"kind":"DROPOFF","latitude":48.2,"longitude":17.2}]}"""
internal fun bookingPage(hasBooking: Boolean = true) = """{"items":[${if (hasBooking) """{"bookingId":"$bookingId","quoteId":"$bookingQuote","status":"SEARCHING","createdAt":"2026-10-29T12:00:00Z","paymentMethod":"CASH","vehicleCategory":"ECONOMY","currency":"EUR","grossTotal":2.46}""" else ""}],"nextCursor":null}"""

internal class BookingMemoryStore : PendingBookingStore {
    val values = mutableMapOf<UUID, PendingBooking>()
    var failSave = false
    override fun load(account: UUID) = values[account]
    override fun save(value: PendingBooking) { if (failSave) throw AuthException(Failure.STORAGE); values[value.accountId] = value }
    override fun clear(account: UUID) { values.remove(account) }
}
internal class BookingApi(private val base: CustomerApi = CustomerApi()) : AuthApi by base {
    val calls = mutableListOf<BookingRequest>()
    var reply: suspend (BookingRequest) -> String = { request -> if (request is BookingRequest.List) bookingPage(false) else bookingBody() }
    var identity get() = base.identity; set(value) { base.identity = value }
    override suspend fun booking(request: BookingRequest, access: String, epoch: Long): String { calls += request; return reply(request) }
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
        val api = BookingApi(); val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
        val store = BookingMemoryStore(); val commands = BookingCommands(auth, store)
        val draft = routeDraft(); val quote = QuoteJson.parse(quoteBody(draft, now = Instant.now()), draft, customer.accountId)
        block(api, auth, store, commands, quote, draft.copy(quoteReference = quote.quoteId))
    }
    private suspend fun failure(reason: Failure, block: suspend () -> Unit) {
        try { block(); fail("Expected safe failure") } catch (error: AuthException) { assertEquals(reason, error.failure) }
    }
    @Test fun validCreateWritesBeforeExactlyOnePostAndConfirmsThroughFreshDetail() = runTest { fixture { api, auth, store, commands, quote, draft ->
        api.reply = { request -> if (request is BookingRequest.Create) { assertEquals(request.key, store.load(customer.accountId)!!.key) }; bookingBody() }
        val result = commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch)
        assertNotNull(result.booking); assertNull(result.pending); assertNull(store.load(customer.accountId))
        assertEquals(listOf(BookingRequest.Create::class, BookingRequest.Detail::class), api.calls.map { it::class })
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
        assertTrue(api.calls.isEmpty())
    } }
    @Test fun doubleTapCannotQueueTwoBusinessPosts() = runTest { fixture { api, auth, store, commands, quote, draft ->
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.reply = { request -> if (request is BookingRequest.Create) { entered.complete(Unit); release.await() }; bookingBody() }
        val first = async { commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch) }; entered.await()
        failure(Failure.CONFLICT) { commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch) }
        release.complete(Unit); first.await(); assertEquals(1, api.calls.count { it is BookingRequest.Create }); assertTrue(store.values.isEmpty())
    } }
    @Test fun committedResponseLossResolvesOnlyViaGetAndNeverPostsAgain() = runTest { fixture { api, auth, store, commands, quote, draft ->
        api.reply = { request -> when (request) { is BookingRequest.Create -> throw AuthException(Failure.NETWORK); is BookingRequest.List -> bookingPage(); else -> bookingBody() } }
        val result = commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch)
        assertNotNull(result.booking); assertNull(store.load(customer.accountId)); assertEquals(1, api.calls.count { it is BookingRequest.Create })
    } }
    @Test fun emptyListsAfterProcessDeathRemainUnknownAndExplicitReplayKeepsOriginalKey() = runTest { fixture { api, auth, store, commands, quote, draft ->
        api.reply = { request -> if (request is BookingRequest.List) bookingPage(false) else throw AuthException(Failure.NETWORK) }
        val lost = commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch)
        val intent = lost.pending!!; val fresh = BookingCommands(auth, store)
        assertNotNull(fresh.restore(auth.state.value.epoch).pending)
        assertEquals(1, api.calls.count { it is BookingRequest.Create })
        api.reply = { request -> if (request is BookingRequest.List) bookingPage(false) else bookingBody() }
        assertNotNull(fresh.replay(auth.state.value.epoch).booking)
        val posts = api.calls.filterIsInstance<BookingRequest.Create>(); assertEquals(2, posts.size); assertTrue(posts.all { it.key == intent.key && it.quoteId == intent.quoteId })
    } }
    @Test fun explicitReplayDoesNotPostWhenDiscoveryFindsTheOriginalBooking() = runTest { fixture { api, auth, store, _, _, _ ->
        store.save(PendingBooking(customer.accountId, bookingQuote, UUID.randomUUID().toString(), Instant.now()))
        api.reply = { if (it is BookingRequest.List) bookingPage() else bookingBody() }
        assertNotNull(BookingCommands(auth, store).replay(auth.state.value.epoch).booking)
        assertTrue(api.calls.none { it is BookingRequest.Create })
    } }
    @Test fun laterRejectionCannotErasePriorUncertainCommit() = runTest { fixture { api, auth, store, commands, quote, draft ->
        api.reply = { if (it is BookingRequest.List) bookingPage(false) else throw AuthException(Failure.NETWORK) }
        val key = commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch).pending!!.key
        api.reply = { if (it is BookingRequest.List) bookingPage(false) else throw AuthException(Failure.CONFLICT, "QUOTE_EXPIRED") }
        assertEquals(key, commands.replay(auth.state.value.epoch).pending!!.key); assertEquals(key, store.load(customer.accountId)!!.key)
    } }
    @Test fun accountSwitchDoesNotShowOrReplayAnotherAccountsIntent() = runTest { fixture { api, auth, store, commands, quote, draft ->
        api.reply = { if (it is BookingRequest.List) bookingPage(false) else throw AuthException(Failure.NETWORK) }
        commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch)
        api.identity = customer.copy(accountId = UUID.randomUUID(), email = "other@example.test"); auth.login(api.identity.email, "synthetic-password")
        val before = api.calls.size; assertNull(commands.restore(auth.state.value.epoch).pending)
        failure(Failure.STALE) { commands.replay(auth.state.value.epoch) }; assertEquals(before, api.calls.size)
        assertNotNull(store.load(customer.accountId))
    } }
    @Test fun wrongQuoteInDetailCannotResolveThePendingCommand() = runTest { fixture { api, auth, store, commands, quote, draft ->
        api.reply = { if (it is BookingRequest.List) bookingPage() else if (it is BookingRequest.Create) throw AuthException(Failure.NETWORK)
            else bookingBody().replace(bookingQuote.toString(), UUID.randomUUID().toString()) }
        assertNotNull(commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch).pending)
        assertNotNull(store.load(customer.accountId))
    } }
    @Test fun firstAuthoritativeExpiryRejectionIsNotAnUnknownCommit() = runTest { fixture { api, auth, store, commands, quote, draft ->
        api.reply = { throw AuthException(Failure.CONFLICT, "QUOTE_EXPIRED") }
        val result = commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch)
        assertNull(result.pending); assertEquals("QUOTE_EXPIRED", result.code); assertTrue(store.values.isEmpty()); assertEquals(1, api.calls.size)
    } }
    @Test fun bookingPost401CanRefreshButNeverAutomaticallyReplay() = runTest { fixture { api, auth, _, commands, quote, draft ->
        api.reply = { if (it is BookingRequest.List) bookingPage(false) else throw AuthException(Failure.UNAUTHORIZED) }
        assertNotNull(commands.create(quote, draft, ProfileJson.parse(profileBody), auth.state.value.epoch).pending)
        assertEquals(1, api.calls.count { it is BookingRequest.Create }); assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
    } }
    @Test fun lateCreateResponseCannotPopulateOrDeleteAnotherAccountsState() = runTest { fixture { api, auth, store, commands, quote, draft ->
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); val epoch = auth.state.value.epoch
        api.reply = { entered.complete(Unit); release.await(); bookingBody() }
        val pending = async { failure(Failure.STALE) { commands.create(quote, draft, ProfileJson.parse(profileBody), epoch) } }
        entered.await(); api.identity = customer.copy(accountId = UUID.randomUUID(), email = "other@example.test"); auth.login(api.identity.email, "synthetic-password")
        release.complete(Unit); pending.await(); assertNotNull(store.load(customer.accountId)); assertNull(store.load(api.identity.accountId))
    } }
    @Test fun malformedPayloadNeverBecomesSuccessfulReceipt() {
        val body = bookingBody(); assertEquals("2.46", BookingJson.view(body).price.gross.toPlainString())
        for (bad in listOf(body.replace("2.46", "2.47"), body.replace("\"CASH\"", "\"CARD\""), body.replace("\"EUR\"", "\"USD\""),
            body.replace("\"position\":1", "\"position\":3"), body.replace("48.1", "91"), body.replace("48.1", "1e9999999"),
            body.replace("DROPOFF", "VIA"), body.replace("SEARCHING", "COMPLETED"), body.replace("\"status\":\"SEARCHING\"", "\"completedAt\":\"2026-10-29T12:01:00Z\",\"status\":\"SEARCHING\""), "{}")) {
            try { BookingJson.view(bad); fail("Malformed booking accepted") } catch (error: AuthException) { assertEquals(Failure.PROTOCOL, error.failure) }
        }
        assertEquals(BookingStatus.UNKNOWN, BookingJson.view(body.replace("SEARCHING", "FUTURE_STATUS")).status)
    }
    @Test fun transportHasOneHeaderStrict201EncodedOpaqueCursorAndNoUnsafeRetry() = runTest {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true); val key = UUID.randomUUID().toString()
            server.enqueue(MockResponse.Builder().code(201).addHeader("Content-Type", "application/json").body(bookingBody()).build())
            api.booking(BookingRequest.Create(bookingQuote, key), "a".repeat(43), 1)
            val posted = server.takeRequest(); assertEquals(listOf(key), posted.headers.values("Idempotency-Key")); assertEquals("/api/v1/bookings", posted.url.encodedPath)
            assertEquals("{\"quoteId\":\"$bookingQuote\",\"paymentMethod\":\"CASH\"}", posted.body!!.utf8())
            server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(bookingPage(false)).build())
            api.booking(BookingRequest.List(BookingScope.HISTORY, "opaque/+%?cursor"), "a".repeat(43), 1)
            val read = server.takeRequest(); assertNull(read.headers["Idempotency-Key"]); assertEquals("opaque/+%?cursor", read.url.queryParameter("cursor"))
            assertEquals(setOf("scope", "limit", "cursor"), read.url.queryParameterNames); assertEquals("no-store", read.headers["Cache-Control"])
            server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
            failure(Failure.UNAVAILABLE) { api.booking(BookingRequest.Create(bookingQuote, key), "a".repeat(43), 1) }
            assertEquals(3, server.requestCount)
        }
    }
    @Test fun encryptedIntentRoundTripFreshIvPerAccountAadAndCorruptionAreFailClosed() {
        class Blob : AtomicBlob { var bytes: ByteArray? = null; override fun read() = bytes; override fun replace(bytes: ByteArray) { this.bytes = bytes }; override fun delete() { bytes = null } }
        val blobs = mutableMapOf<UUID, Blob>(); val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val keys = object : SecretKeyProvider { override fun get() = key; override fun delete() {} }
        val store = EncryptedBookingStore({ blobs.getOrPut(it) { Blob() } }, keys)
        val intent = PendingBooking(customer.accountId, bookingQuote, UUID.randomUUID().toString(), Instant.now())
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
}
