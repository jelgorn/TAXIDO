package eu.taxido.customer

import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.model.Tokens
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.security.*
import eu.taxido.customer.core.ui.supportMailUri
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.route.*
import java.time.Instant
import java.util.UUID
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SelfRecoveryTest {
    private class Api : AuthApi by BookingApi() {
        var offline = false
        var refreshes = 0
        var lost: AuthException? = null
        val sent = mutableListOf<Pair<String, String>>()
        override suspend fun refresh(token: String, attempt: String, epoch: Long): Tokens {
            if (!offline) sent += token to attempt
            lost?.let { throw it }
            if (offline) throw AuthException(Failure.NETWORK, unsent = true)
            refreshes++
            return Tokens("b".repeat(43), Instant.now().plusSeconds(900), "s".repeat(43), Instant.now().plusSeconds(86400))
        }
        override suspend fun me(access: String, epoch: Long) = customer
    }

    @Test fun offlineColdStartKeepsTheSessionAndRecoversByItself() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val api = Api().apply { offline = true }
        val store = MemorySession().apply { save(StoredRefresh("r".repeat(43), Instant.now().plusSeconds(86400), Recovery.READY)) }
        val auth = AuthRepository(api, store, dispatcher)
        auth.bootstrap()
        assertEquals(SessionStatus.UNAVAILABLE, auth.state.value.status)
        assertEquals(Recovery.READY, store.load()!!.recovery)
        val job = launch { auth.recoverWhenUnavailable() }
        advanceTimeBy(20_000); runCurrent()
        assertEquals(SessionStatus.UNAVAILABLE, auth.state.value.status)
        api.offline = false
        advanceTimeBy(31_000); runCurrent()
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        assertEquals("the one-use token is sent once", 1, api.refreshes)
        job.cancel()
    }

    @Test fun aLostRefreshReplyKeepsTheSessionAndRepeatsWithTheSameSecretAfterProcessDeath() = runTest {
        for (failure in listOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.RATE_LIMITED)) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val api = Api().apply { lost = AuthException(failure) }
            val store = MemorySession().apply { save(StoredRefresh("r".repeat(43), Instant.now().plusSeconds(86400), Recovery.READY)) }
            val first = AuthRepository(api, store, dispatcher); first.bootstrap()
            assertEquals(SessionStatus.UNAVAILABLE, first.state.value.status)
            assertEquals(Recovery.ROTATING, store.load()!!.recovery)
            // The process dies here; a new one repeats the same rotation.
            val auth = AuthRepository(api, store, dispatcher); auth.bootstrap()
            assertEquals(SessionStatus.UNAVAILABLE, auth.state.value.status)
            api.lost = null
            val job = launch { auth.recoverWhenUnavailable() }
            advanceTimeBy(31_000); runCurrent()
            assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
            assertEquals(3, api.sent.size); assertEquals("one token and one secret", 1, api.sent.toSet().size)
            assertTrue(Regex("[A-Za-z0-9_-]{43}").matches(api.sent.first().second))
            assertEquals(Recovery.READY, store.load()!!.recovery); assertNull(store.load()!!.attempt)
            job.cancel()
        }
    }

    @Test fun aRefusedTokenIsNotSentAgain() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val api = Api().apply { lost = AuthException(Failure.UNAUTHORIZED) }
        val store = MemorySession().apply { save(StoredRefresh("r".repeat(43), Instant.now().plusSeconds(86400), Recovery.READY)) }
        AuthRepository(api, store, dispatcher).bootstrap()
        val restarted = AuthRepository(api, store, dispatcher); restarted.bootstrap()
        assertEquals(1, api.sent.size); assertNull(restarted.state.value.identity); assertNull(store.load())
    }

    @Test fun signInErrorsNameTheWait() {
        assertEquals("Príliš veľa pokusov. Skúste to znova o 1 minútu.", eu.taxido.customer.core.ui.rateLimitedText(20_000))
        assertEquals("Príliš veľa pokusov. Skúste to znova o 2 minúty.", eu.taxido.customer.core.ui.rateLimitedText(61_000))
        assertEquals("Príliš veľa pokusov. Skúste to znova o 15 minút.", eu.taxido.customer.core.ui.rateLimitedText(900_000))
        assertEquals(eu.taxido.customer.core.ui.rateLimitedText(0), "Príliš veľa pokusov. Počkajte a skúste to neskôr.")
    }

    @Test fun onlyARequestThatNeverLeftIsMarkedUnsent() = runBlocking {
        val server = MockWebServer(); server.start()
        val url = server.url("/").toString()
        server.enqueue(MockResponse.Builder().onRequestStart(mockwebserver3.SocketEffect.CloseSocket()).build())
        val api = MobileHttpApi(url, true)
        val lost = runCatching { api.refresh("r".repeat(43), "s".repeat(43), 1) }.exceptionOrNull() as AuthException
        assertFalse(lost.unsent)
        server.close()
        val refused = runCatching { MobileHttpApi(url, true).refresh("r".repeat(43), "s".repeat(43), 1) }.exceptionOrNull() as AuthException
        assertTrue(refused.unsent); assertEquals(Failure.NETWORK, refused.failure)
    }

    @Test fun backoffGrowsIsBoundedAndHonoursRetryAfter() {
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), (0..5).map { retryDelay(it, jitter = 0) })
        assertEquals(90_000L, retryDelay(0, 90_000, jitter = 0))
        assertEquals(3_600_000L, retryDelay(0, Long.MAX_VALUE, jitter = 0))
    }

    @Test fun failedHomeReadRepeatsAndAFinishedRideLeavesHome() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler); Dispatchers.setMain(dispatcher)
        val api = BookingApi(); api.reply = { throw AuthException(Failure.UNAVAILABLE, retryAfterMillis = 25_000) }
        val auth = AuthRepository(api, MemorySession(), dispatcher); auth.login(customer.email, "synthetic-password")
        val model = RideViewModel(auth, BookingCommands(auth, BookingMemoryStore()), dispatcher)
        try {
            model.show(BookingScope.ACTIVE, null, true); runCurrent()
            assertEquals(Failure.UNAVAILABLE, model.state.value.failure); assertFalse(model.state.value.loaded)
            advanceTimeBy(24_000); runCurrent(); assertEquals("Retry-After is respected", 1, api.calls.size)
            api.reply = { bookingPage() }
            advanceTimeBy(3_000); runCurrent()
            assertEquals(2, api.calls.size); assertNull(model.state.value.failure); assertEquals(1, model.state.value.items.size)
            // The driver finishes the ride while Home stays open.
            api.reply = { bookingPage(false) }
            advanceTimeBy(7_000); runCurrent()
            assertTrue(model.state.value.loaded); assertTrue(model.state.value.items.isEmpty())
            val calls = api.calls.size
            advanceTimeBy(300_000); runCurrent(); assertEquals("a confirmed empty Home stops reading", calls, api.calls.size)
        } finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }

    @Test fun rejectedReadIsNotRepeated() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler); Dispatchers.setMain(dispatcher)
        val api = BookingApi(); api.reply = { throw AuthException(Failure.FORBIDDEN) }
        val auth = AuthRepository(api, MemorySession(), dispatcher); auth.login(customer.email, "synthetic-password")
        val model = RideViewModel(auth, BookingCommands(auth, BookingMemoryStore()), dispatcher)
        try {
            model.show(BookingScope.ACTIVE, null, true); advanceTimeBy(300_000); runCurrent()
            assertEquals(1, api.calls.size)
        } finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }

    @Test fun orderCheckRepeatsAfterAnOutageAndGivesUpAfterABound() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler); Dispatchers.setMain(dispatcher)
        val api = BookingApi(); api.paymentReply = { throw AuthException(Failure.NETWORK) }
        val auth = AuthRepository(api, MemorySession(), dispatcher); auth.login(customer.email, "synthetic-password")
        val store = BookingMemoryStore()
        store.save(PendingBooking(customer.accountId, bookingQuote, UUID.randomUUID().toString(), Instant.now(),
            intentId = UUID.randomUUID(), customerId = BookingJson.view(bookingBody()).customerId, amount = "2.46".toBigDecimal()))
        val model = BookingViewModel(auth, BookingCommands(auth, store), dispatcher)
        try {
            runCurrent()
            assertEquals(Failure.NETWORK, model.state.value.failure); assertNotNull(model.state.value.pending)
            advanceTimeBy(600_000); runCurrent()
            assertEquals("one read and six repeats", 7, api.paymentCalls.size)
        } finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }

    @Test fun unansweredPaymentMethodsAreNotAPaymentInProgressAndAreAskedAgain() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler); Dispatchers.setMain(dispatcher)
        var offline = true
        val api = object : AuthApi by BookingApi() {
            override suspend fun payment(request: PaymentIntentRequest, access: String, epoch: Long): String {
                if (offline) throw AuthException(Failure.NETWORK)
                return """{"card":true,"provider":"GOPAY"}"""
            }
            override suspend fun me(access: String, epoch: Long) = customer
        }
        val auth = AuthRepository(api, MemorySession(), dispatcher); auth.login(customer.email, "synthetic-password")
        val model = BookingViewModel(auth, BookingCommands(auth, BookingMemoryStore()), dispatcher)
        try {
            runCurrent()
            assertEquals(Failure.NETWORK, model.state.value.failure)
            assertFalse(model.state.value.paymentInProgress(auth.state.value.epoch))
            offline = false
            advanceTimeBy(4_000); runCurrent()
            assertTrue(model.state.value.cardAvailable); assertNull(model.state.value.failure)
        } finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }

    @Test fun routeDraftIsPerAccountExpiresAndKeepsNoPlaceText() {
        val blobs = mutableMapOf<UUID, ByteArray>()
        var now = Instant.parse("2026-12-24T10:00:00Z")
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = EncryptedRouteDraftStore({ account -> object : AtomicBlob {
            override fun read() = blobs[account]
            override fun replace(bytes: ByteArray) { blobs[account] = bytes }
            override fun delete() { blobs.remove(account) }
        } }, object : SecretKeyProvider { override fun get() = key; override fun delete() {} }) { now }
        val account = UUID.randomUUID()
        val pickup = RoutePoint(Coordinates.parse("48.1", "17.1")!!, "Secret Place", googlePlace = true,
            formattedAddress = "Secret Street 1", placeId = "place-1", source = "PLACES")
        store.save(account, RouteDraft(pickup, null, VehicleCategory.BUSINESS, quoteReference = UUID.randomUUID()))
        val loaded = store.load(account)!!
        assertEquals(pickup.coordinates, loaded.pickup!!.coordinates); assertEquals("place-1", loaded.pickup!!.placeId)
        assertEquals("", loaded.pickup!!.label); assertNull(loaded.pickup!!.formattedAddress)
        assertEquals(VehicleCategory.BUSINESS, loaded.vehicleCategory); assertNull(loaded.quoteReference)
        assertNull(store.load(UUID.randomUUID()))
        // Another account cannot read the record even if the file is moved to it.
        val other = UUID.randomUUID(); blobs[other] = blobs.getValue(account)
        assertNull(store.load(other))
        now = now.plus(EncryptedRouteDraftStore.KEPT_FOR)
        assertNull(store.load(account)); assertTrue(blobs.isEmpty())
    }

    @Test fun unfinishedRouteComesBackAfterProcessDeathWithoutItsPriceAndLogoutRemovesIt() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler); Dispatchers.setMain(dispatcher)
        val saved = mutableMapOf<UUID, RouteDraft>()
        val drafts = object : RouteDraftStore {
            override fun load(account: UUID) = saved[account]
            override fun save(account: UUID, draft: RouteDraft) { saved[account] = draft }
            override fun clear(account: UUID) { saved.remove(account) }
        }
        val auth = AuthRepository(BookingApi(), MemorySession(), dispatcher); auth.login(customer.email, "synthetic-password")
        fun process() = RouteViewModel(auth, eu.taxido.customer.feature.quote.QuoteRepository(auth), FakePlacesProvider(),
            FakeLocationProvider(), drafts = drafts, io = dispatcher)
        val first = process(); var second: RouteViewModel? = null
        try {
            runCurrent()
            first.point(RoutePoint(Coordinates.parse("48.1", "17.1")!!, "Nástup", source = "MAP"))
            first.category(VehicleCategory.BUSINESS); runCurrent()
            first.viewModelScope.cancel()
            second = process(); runCurrent()
            val state = second.state.value
            assertTrue(state.restored); assertNull(state.quote); assertNull(state.draft.quoteReference)
            assertEquals(Coordinates.parse("48.1", "17.1"), state.draft.pickup!!.coordinates)
            assertEquals(VehicleCategory.BUSINESS, state.draft.vehicleCategory)
            auth.logout(); runCurrent()
            assertTrue(saved.isEmpty()); assertNull(second.state.value.draft.pickup)
        } finally { first.viewModelScope.cancel(); second?.viewModelScope?.cancel(); Dispatchers.resetMain() }
    }

    @Test fun supportMailCarriesOnlyTheRideIdentifier() {
        val ride = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val encode = { value: String -> java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20") }
        assertEquals("mailto:help@taxido.test?subject=" + encode("TAXIDO – podpora") + "&body=" + encode("ID jazdy: $ride\n\n"),
            supportMailUri("help@taxido.test", ride, encode))
        assertFalse(supportMailUri("help@taxido.test", null, encode).contains("body="))
    }
}
