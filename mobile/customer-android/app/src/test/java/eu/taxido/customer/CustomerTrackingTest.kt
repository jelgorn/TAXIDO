package eu.taxido.customer

import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.network.*
import eu.taxido.customer.feature.booking.*
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import mockwebserver3.*
import org.junit.Assert.*
import org.junit.Test

internal val trackingTime = Instant.parse("2026-10-31T12:00:00Z")
internal fun trackingBody(at: Instant = trackingTime, lat: String = "0", lon: String = "0") =
    """{"latitude":$lat,"longitude":$lon,"accuracyMeters":12.5,"observedAt":"$at","expiresAt":"${at.plusSeconds(45)}"}"""

@OptIn(ExperimentalCoroutinesApi::class)
class CustomerTrackingTest {
    private suspend fun TestScope.fixture(enabled: Boolean = true, base: CustomerApi = CustomerApi(),
        block: suspend TestScope.(BookingApi, AuthRepository, RideViewModel) -> Unit) {
        val dispatcher = StandardTestDispatcher(testScheduler); Dispatchers.setMain(dispatcher)
        val api = BookingApi(base); val auth = AuthRepository(api, MemorySession(), dispatcher); auth.login(customer.email, "synthetic-password")
        api.reply = { when (it) {
            is BookingRequest.Assignment -> assignmentBody()
            is BookingRequest.DriverLocation -> trackingBody(trackingTime.plusMillis(testScheduler.currentTime))
            else -> lifecycleBody("ASSIGNED")
        } }
        val model = RideViewModel(auth, BookingCommands(auth, BookingMemoryStore()), dispatcher, enabled,
            { testScheduler.currentTime }, { trackingTime.plusMillis(testScheduler.currentTime) })
        try { runCurrent(); block(api, auth, model) }
        finally { model.viewModelScope.coroutineContext.job.cancelAndJoin(); Dispatchers.resetMain() }
    }
    private fun BookingApi.trackingCount() = calls.count { it is BookingRequest.DriverLocation }

    @Test fun strictSnapshotAndGenuineZeroCoordinates() {
        assertEquals(0.0, DriverLocationJson.parse(trackingBody(), trackingTime).latitude, 0.0)
        val invalid = listOf("", "{}", "[]", "null", trackingBody().replace("\"latitude\":0", "\"latitude\":\"0\""),
            trackingBody().replace("\"latitude\":0", "\"latitude\":true"), trackingBody().replace("\"latitude\":0", "\"latitude\":null"),
            trackingBody(lat = "91"), trackingBody(lon = "-181"), trackingBody(lat = "1e999"),
            trackingBody().replace("12.5", "0"), trackingBody().replace("12.5", "100.01"),
            trackingBody().replace("12.5", "\"12.5\""), trackingBody().replace("observedAt", "other"),
            trackingBody().replace("Z\"", "invalid\""), trackingBody().replace("}", ",\"driverId\":1}"),
            trackingBody().replace("}", ",\"latitude\":1}"),
            trackingBody(trackingTime.minusSeconds(45)), trackingBody(trackingTime.plusSeconds(3)),
            trackingBody().replace(trackingTime.plusSeconds(45).toString(), trackingTime.toString()),
            trackingBody().replace(trackingTime.plusSeconds(45).toString(), trackingTime.plusSeconds(46).toString()))
        for (body in invalid) {
            try { DriverLocationJson.parse(body, trackingTime); fail("Invalid snapshot accepted") }
            catch (error: AuthException) { assertEquals(Failure.PROTOCOL, error.failure) }
        }
        assertEquals("DriverLocationSnapshot[redacted]", DriverLocationJson.parse(trackingBody(), trackingTime).toString())
    }
    @Test fun defaultOffPreservesExistingReadsWithZeroTracking() = runTest { fixture(false) { api, _, model ->
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); advanceTimeBy(1_800_000)
        assertEquals(0, api.trackingCount()); assertEquals(360, api.calls.count { it is BookingRequest.Detail })
        assertEquals(360, api.calls.count { it is BookingRequest.Assignment }); assertNull(model.driverLocation.value.point)
    } }
    @Test fun onlyThreeConfirmedActiveStatusesCanTrack() = runTest { fixture { api, _, model ->
        for (status in BookingStatus.entries) {
            model.show(BookingScope.ACTIVE, null, false); api.calls.clear()
            api.reply = { when (it) {
                is BookingRequest.Assignment -> assignmentBody().replace("ASSIGNED", status.name)
                is BookingRequest.DriverLocation -> trackingBody(trackingTime.plusMillis(testScheduler.currentTime))
                else -> lifecycleBody(status.name)
            } }
            model.show(BookingScope.ACTIVE, bookingId, true); runCurrent()
            assertEquals(if (status.assigned()) 1 else 0, api.trackingCount())
            model.show(BookingScope.ACTIVE, null, false); advanceTimeBy(15_000)
        }
    } }
    @Test fun listHistoryAndBackgroundNeverTrackAndPauseErasesPoint() = runTest { fixture { api, _, model ->
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); assertNotNull(model.driverLocation.value.point)
        model.show(BookingScope.ACTIVE, bookingId, false); assertNull(model.driverLocation.value.point)
        advanceTimeBy(60_000); runCurrent(); assertEquals(1, api.trackingCount())
        api.reply = { if (it is BookingRequest.List) bookingPage() else lifecycleBody("ASSIGNED") }
        model.show(BookingScope.HISTORY, bookingId, true); runCurrent()
        model.show(BookingScope.ACTIVE, null, true); runCurrent(); advanceTimeBy(60_000)
        assertEquals(1, api.trackingCount())
    } }
    @Test fun fifteenSecondGateAnd204ClearsImmediately() = runTest { fixture { api, _, model ->
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); assertNotNull(model.driverLocation.value.point)
        advanceTimeBy(14_999); runCurrent(); assertEquals(1, api.trackingCount())
        val previous = api.reply; api.reply = { if (it is BookingRequest.DriverLocation) "" else previous(it) }
        advanceTimeBy(1); runCurrent(); assertEquals(2, api.trackingCount()); assertNull(model.driverLocation.value.point)
    } }
    @Test fun temporaryFailuresKeepTheOldPointOnlyUntilExpiryAndBackOff15Then30Then60() = runTest { fixture { api, _, model ->
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent()
        val previous = api.reply; val times = mutableListOf<Long>(); var failures = 0
        api.reply = { if (it is BookingRequest.DriverLocation) {
            times += testScheduler.currentTime
            throw AuthException(listOf(Failure.RATE_LIMITED, Failure.UNAVAILABLE, Failure.NETWORK)[failures++.coerceAtMost(2)])
        } else previous(it) }
        advanceTimeBy(15_000); runCurrent()
        assertNotNull(model.driverLocation.value.point); assertEquals(TrackingStatus.STALE, model.driverLocation.value.status)
        advanceTimeBy(30_000); runCurrent(); assertNull(model.driverLocation.value.point)
        advanceTimeBy(150_000); runCurrent()
        assertEquals(listOf(15_000L, 30_000L, 60_000L, 120_000L, 180_000L), times)
    } }
    @Test fun forbiddenMissingInactiveAndMalformedStopUntilDetailIsReopened() = runTest {
        for (reason in listOf(Failure.FORBIDDEN, Failure.NOT_FOUND, Failure.CONFLICT, Failure.PROTOCOL)) fixture { api, _, model ->
            val previous = api.reply; api.reply = { if (it is BookingRequest.DriverLocation) throw AuthException(reason) else previous(it) }
            model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); advanceTimeBy(120_000); runCurrent()
            assertEquals(1, api.trackingCount()); assertNull(model.driverLocation.value.point)
        }
    }
    @Test fun terminalConfirmationClearsBeforeFurtherLocationRead() = runTest { fixture { api, _, model ->
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent()
        api.reply = { lifecycleBody("COMPLETED") }; advanceTimeBy(5_000); runCurrent()
        assertNull(model.driverLocation.value.point); advanceTimeBy(60_000); assertEquals(1, api.trackingCount())
    } }
    @Test fun malformedOrExpired200ErasesPublishedPointAndStops() = runTest {
        for (body in listOf("not json", "{}", trackingBody(trackingTime.minusSeconds(60)))) fixture { api, _, model ->
            model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); assertNotNull(model.driverLocation.value.point)
            val previous = api.reply; api.reply = { if (it is BookingRequest.DriverLocation) body else previous(it) }
            advanceTimeBy(15_000); runCurrent(); assertNull(model.driverLocation.value.point)
            advanceTimeBy(60_000); runCurrent(); assertEquals(2, api.trackingCount())
        }
    }
    @Test fun delayedBookingAResponseCannotPublishOrOverlapBookingB() = runTest { fixture { api, _, model ->
        val release = CompletableDeferred<Unit>(); val other = UUID.randomUUID(); val previous = api.reply
        api.reply = { if (it is BookingRequest.DriverLocation) { withContext(NonCancellable) { release.await() }; trackingBody() }
            else previous(it).replace(bookingId.toString(), if (it is BookingRequest.Detail) it.id.toString() else other.toString()) }
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); assertEquals(1, api.trackingCount())
        model.show(BookingScope.ACTIVE, other, true); runCurrent(); advanceTimeBy(30_000); runCurrent()
        assertEquals(1, api.trackingCount()); assertNull(model.driverLocation.value.point)
        release.complete(Unit); runCurrent(); assertNull(model.driverLocation.value.point)
    } }
    @Test fun logoutAccountSwitchAndReloginRequireNewExplicitSelection() = runTest { fixture { api, auth, model ->
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); assertNotNull(model.driverLocation.value.point)
        api.identity = customer.copy(accountId = UUID.randomUUID()); auth.login(customer.email, "synthetic-password"); runCurrent()
        assertNull(model.driverLocation.value.point); advanceTimeBy(30_000); runCurrent(); assertEquals(1, api.trackingCount())
        auth.logout(); runCurrent(); assertNull(model.driverLocation.value.point)
    } }
    @Test fun fastRevalidationRejectsLate200EvenIfRefreshingWasConflated() = runTest { fixture { api, auth, model ->
        val release = CompletableDeferred<Unit>(); val previous = api.reply
        api.reply = { if (it is BookingRequest.DriverLocation) { withContext(NonCancellable) { release.await() }; trackingBody() } else previous(it) }
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent()
        auth.revalidate(); release.complete(Unit); runCurrent(); assertNull(model.driverLocation.value.point)
        assertEquals(1, api.trackingCount())
    } }
    @Test fun tracking401RotatesOnceWithoutImmediateReplayAndResumesSameDetail() = runTest { fixture { api, auth, model ->
        var first = true; val previous = api.reply
        api.reply = { if (it is BookingRequest.DriverLocation && first) { first = false; throw AuthException(Failure.UNAUTHORIZED) } else previous(it) }
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent()
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status); assertEquals(1, api.trackingCount()); assertNull(model.driverLocation.value.point)
        advanceTimeBy(15_000); runCurrent(); assertEquals(2, api.trackingCount()); assertNotNull(model.driverLocation.value.point)
    } }
    @Test fun heldRefreshPausesAndFailedIdentityRevalidationCannotResume() = runTest {
        val base = CustomerApi(); val api = BookingApi(base); val auth = AuthRepository(api, MemorySession())
        auth.login(customer.email, "synthetic-password")
        val core = CustomerTrackingCore(auth, backgroundScope, true, { testScheduler.currentTime }, { trackingTime.plusMillis(testScheduler.currentTime) })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { auth.state.collect { core.sessionChanged(it) } }
        core.show(bookingId, true, true); api.reply = { trackingBody() }
        core.read(bookingId, BookingStatus.ASSIGNED, auth.state.value.epoch); assertNotNull(core.state.value.point)
        val held = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        base.onMe = { held.complete(Unit); release.await(); throw AuthException(Failure.UNAVAILABLE) }
        api.reply = { throw AuthException(Failure.UNAUTHORIZED) }; advanceTimeBy(15_000)
        val request = launch { core.read(bookingId, BookingStatus.ASSIGNED, auth.state.value.epoch) }
        runCurrent(); held.await(); assertEquals(SessionStatus.REFRESHING, auth.state.value.status); assertNull(core.state.value.point)
        val count = api.trackingCount(); core.read(bookingId, BookingStatus.ASSIGNED, auth.state.value.epoch); assertEquals(count, api.trackingCount())
        val epoch = auth.state.value.epoch
        release.complete(Unit); request.join(); assertEquals(SessionStatus.UNAVAILABLE, auth.state.value.status)
        assertEquals(epoch, auth.state.value.epoch); assertNull(core.state.value.point)
        advanceTimeBy(60_000); core.read(bookingId, BookingStatus.ASSIGNED, auth.state.value.epoch); assertEquals(count, api.trackingCount())
    }
    @Test fun nonCustomerAndNewCoreAfterProcessLossCannotInheritSelection() = runTest {
        val api = BookingApi(); val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
        val core = CustomerTrackingCore(auth, backgroundScope, true, { testScheduler.currentTime }, { trackingTime })
        core.read(bookingId, BookingStatus.ASSIGNED, auth.state.value.epoch); assertTrue(api.calls.isEmpty())
        api.identity = customer.copy(roles = setOf(eu.taxido.customer.core.model.Role.DRIVER)); auth.login(customer.email, "synthetic-password")
        core.show(bookingId, true, true); core.read(bookingId, BookingStatus.ASSIGNED, auth.state.value.epoch); assertTrue(api.calls.isEmpty())
    }
    @Test fun delayedOldAccountResponseCannotEnterNewSession() = runTest { fixture { api, auth, model ->
        val release = CompletableDeferred<Unit>(); val previous = api.reply
        api.reply = { if (it is BookingRequest.DriverLocation) { withContext(NonCancellable) { release.await() }; trackingBody() } else previous(it) }
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent()
        api.identity = customer.copy(accountId = UUID.randomUUID()); auth.login(customer.email, "synthetic-password"); runCurrent()
        release.complete(Unit); runCurrent(); assertNull(model.driverLocation.value.point)
        advanceTimeBy(60_000); runCurrent(); assertEquals(1, api.trackingCount())
    } }
    @Test fun server204ClearsMarkerWithoutLosingItsOriginalExpiry() = runTest {
        val api = BookingApi(); val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
        val core = CustomerTrackingCore(auth, backgroundScope, true, { testScheduler.currentTime }, { trackingTime.plusMillis(testScheduler.currentTime) })
        val epoch = auth.state.value.epoch
        core.sessionChanged(auth.state.value); core.show(bookingId, true, true)
        api.reply = { trackingBody() }
        core.read(bookingId, BookingStatus.ASSIGNED, epoch); runCurrent()
        assertEquals(TrackingStatus.CONFIRMED, core.state.value.status)
        api.reply = { "" }
        advanceTimeBy(29_990)
        core.read(bookingId, BookingStatus.ASSIGNED, epoch)
        assertEquals(TrackingStatus.UNAVAILABLE, core.state.value.status); assertNull(core.state.value.point)
        advanceTimeBy(15_000); runCurrent()
        assertNull(core.state.value.point)
        core.read(bookingId, BookingStatus.ASSIGNED, epoch)
        advanceTimeBy(10); runCurrent()
        assertEquals(TrackingStatus.EXPIRED, core.state.value.status); assertNull(core.state.value.point)
    }
    @Test fun monotonicExpiryAndRollbackCannotRenewTheSamePoint() = runTest {
        val api = BookingApi(); val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
        var clock = trackingTime; val core = CustomerTrackingCore(auth, backgroundScope, true, { testScheduler.currentTime }, { clock })
        core.sessionChanged(auth.state.value); core.show(bookingId, true, true); api.reply = { trackingBody() }
        core.read(bookingId, BookingStatus.ASSIGNED, auth.state.value.epoch); assertNotNull(core.state.value.point)
        assertEquals(TrackingStatus.CONFIRMED, core.state.value.status)
        advanceTimeBy(30_000); runCurrent()
        assertEquals(TrackingStatus.STALE, core.state.value.status)
        assertNotNull(core.state.value.point)
        advanceTimeBy(14_999); runCurrent(); assertNotNull(core.state.value.point)
        clock = trackingTime.minusSeconds(3600); advanceTimeBy(1); runCurrent(); assertNull(core.state.value.point)
        assertEquals(TrackingStatus.EXPIRED, core.state.value.status)
        core.read(bookingId, BookingStatus.ASSIGNED, auth.state.value.epoch); assertNull(core.state.value.point)
    }
    @Test fun pointExpiringInFlightDoesNotStopTheNextFreshRead() = runTest {
        val api = BookingApi(); val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
        fun now() = trackingTime.plusMillis(testScheduler.currentTime)
        val core = CustomerTrackingCore(auth, backgroundScope, true, { testScheduler.currentTime }, ::now)
        val epoch = auth.state.value.epoch
        core.sessionChanged(auth.state.value); core.show(bookingId, true, true)
        api.reply = { delay(2_000); trackingBody(trackingTime.minusSeconds(44)) }
        core.read(bookingId, BookingStatus.ASSIGNED, epoch)
        assertEquals(TrackingStatus.EXPIRED, core.state.value.status)
        assertNull(core.state.value.point)
        advanceTimeBy(13_000)
        api.reply = { trackingBody(now()) }
        core.read(bookingId, BookingStatus.ASSIGNED, epoch)
        assertEquals(TrackingStatus.CONFIRMED, core.state.value.status)
        assertNotNull(core.state.value.point)
    }
    @Test fun thirtyMinuteCombinedBudgetIsMeasuredOnExistingLoop() = runTest {
        var me = 0; val base = CustomerApi().apply { onMe = { me++ } }
        fixture(base = base) { api, _, model ->
        val initialMe = me
        var empty = 0; var unchanged = 0; var changed = 0; var last: String? = null; var count = 0
        val previous = api.reply
        api.reply = { if (it is BookingRequest.DriverLocation) {
            count++
            if (count % 4 == 0) { empty++; "" } else {
                val body = trackingBody(trackingTime.plusSeconds((testScheduler.currentTime / 30_000) * 30))
                if (body == last) unchanged++ else changed++
                last = body; body
            }
        } else previous(it) }
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); advanceTimeBy(1_800_000)
        assertEquals(120, api.trackingCount()); assertEquals(360, api.calls.count { it is BookingRequest.Detail })
        assertEquals(360, api.calls.count { it is BookingRequest.Assignment }); assertEquals(840, api.calls.size)
        assertEquals(initialMe, me); assertEquals(0, base.refreshes); assertEquals(0, base.reads); assertEquals(0, base.mutations)
        assertEquals(30, empty); assertEquals(30, unchanged); assertEquals(60, changed)
        println("I26-CUST01 virtual 30min: tracking=120 detail=360 assignment=360 auth/refresh=0 total=840 changed=60 unchanged=30 empty=30 networkFailures=0 backoff=0")
    } }
    @Test fun thirtyMinuteOutageStillCountsSharedReadsAndBoundedBackoff() = runTest { fixture { api, _, model ->
        val previous = api.reply
        api.reply = { if (it is BookingRequest.DriverLocation) throw AuthException(Failure.NETWORK) else previous(it) }
        model.show(BookingScope.ACTIVE, bookingId, true); runCurrent(); advanceTimeBy(1_800_000)
        assertEquals(32, api.trackingCount()); assertEquals(360, api.calls.count { it is BookingRequest.Detail })
        assertEquals(360, api.calls.count { it is BookingRequest.Assignment }); assertEquals(752, api.calls.size)
        assertNull(model.driverLocation.value.point)
    } }
    @Test fun typedTransportSeparates204FromEmpty200AndNeverRetries503() = runTest {
        MockWebServer().use { server ->
            server.start(); val api = MobileHttpApi(server.url("/").toString(), true)
            val request = BookingRequest.DriverLocation(bookingId)
            server.enqueue(MockResponse.Builder().code(204).build()); assertEquals("", api.booking(request, "synthetic-access", 1))
            val sent = server.takeRequest(); assertEquals("GET", sent.method); assertEquals("/api/v1/bookings/$bookingId/driver-location", sent.target)
            assertEquals("Bearer synthetic-access", sent.headers["Authorization"]); assertNull(sent.headers["Idempotency-Key"])
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(trackingBody()).build())
            assertEquals(0.0, DriverLocationJson.parse(api.booking(request, "synthetic-access", 1), trackingTime).longitude, 0.0)
            for ((status, failure) in listOf(200 to Failure.PROTOCOL, 401 to Failure.UNAUTHORIZED, 403 to Failure.FORBIDDEN,
                404 to Failure.NOT_FOUND, 409 to Failure.CONFLICT, 429 to Failure.RATE_LIMITED, 503 to Failure.UNAVAILABLE)) {
                server.enqueue(MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").addHeader("Retry-After", "0").build())
                try { api.booking(request, "synthetic-access", 1); fail() } catch (error: AuthException) { assertEquals(failure, error.failure) }
            }
            assertEquals(9, server.requestCount)
        }
    }
}
