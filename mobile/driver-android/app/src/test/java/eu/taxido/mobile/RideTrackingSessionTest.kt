package eu.taxido.mobile

import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.model.*
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.DriverState
import eu.taxido.mobile.feature.offers.DriverCommands
import eu.taxido.mobile.tracking.TrackingHarness
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RideTrackingSessionTest {
    @Test fun put401PausesAndCompletesRotationBeforeResumingExistingConsentWithNewSample() = runTest {
        val h = TrackingHarness(StandardTestDispatcher(testScheduler)); val repo = h.repository()
        val shift = DriverShift(repo, h.source, h.clock, DriverCommands(DriverFixtures.Store()), backgroundScope, rideTrackingEnabled = true)
        shift.configureUi(DriverState(), true, true, false); shift.requestRideStart(true, true, h.booking); shift.activate(); runCurrent()
        var stops = 0; shift.onStop = { stops++ }
        val refresh = CompletableDeferred<Unit>(); h.onRefresh = { refresh.await() }; h.failure = Failure.UNAUTHORIZED
        val old = h.sample(); h.emit(); runCurrent()
        assertEquals(SessionStatus.REFRESHING, h.auth.state.value.status)
        assertTrue(shift.state.value.active); assertEquals(LocationStatus.NOT_READY, shift.location.rideState.value.status)
        assertNull(shift.location.rideState.value.receipt); assertEquals(0, h.listeners)
        h.advance(1); h.emit(); runCurrent(); assertEquals(1, h.puts)
        shift.configureUi(DriverState(), false, true, false) // Existing FGS may finish refresh while Activity is hidden.
        h.failure = null; refresh.complete(Unit); runCurrent()
        assertEquals(SessionStatus.AUTHENTICATED, h.auth.state.value.status)
        assertEquals(ShiftStatus.RUNNING, shift.state.value.status); assertEquals(0, stops)
        assertEquals(1, h.refreshes); assertEquals(2, h.starts); assertEquals(1, h.maximumListeners)
        assertEquals(1, h.puts); assertNull(shift.location.rideState.value.receipt)
        h.events.emit(LocationEvent.Sample(old)); runCurrent(); assertEquals(1, h.puts)
        h.advance(1); h.emit(); runCurrent(); assertEquals(1, h.puts)
        h.advance(8); h.emit(); runCurrent(); assertEquals(2, h.puts); assertNotNull(shift.location.rideState.value.receipt)
        assertEquals(1, h.maximumFlights); shift.close()
    }
    @Test fun refreshCannotReviveStopRevokedPermissionChangedIdentityOrDifferentBooking() = runTest {
        for (boundary in listOf("stop", "permission", "account", "role", "booking", "terminal", "revoked")) {
            val h = TrackingHarness(StandardTestDispatcher(testScheduler)); val repo = h.repository()
            val shift = DriverShift(repo, h.source, h.clock, DriverCommands(DriverFixtures.Store()), backgroundScope, rideTrackingEnabled = true)
            shift.configureUi(DriverState(), true, true, false); shift.requestRideStart(true, true, h.booking); shift.activate(); runCurrent()
            val refresh = CompletableDeferred<Unit>(); h.onRefresh = { refresh.await() }; h.failure = Failure.UNAUTHORIZED
            h.emit(); runCurrent(); assertEquals(SessionStatus.REFRESHING, h.auth.state.value.status)
            when (boundary) {
                "stop" -> shift.stop()
                "permission" -> shift.configureUi(DriverState(), false, false, false)
                "account" -> h.identity = Identity(UUID.randomUUID(), "other@example.test", setOf(Role.DRIVER))
                "role" -> h.identity = h.identity.copy(roles = setOf(Role.CUSTOMER))
                "booking" -> h.booking = UUID.randomUUID()
                "terminal" -> h.active = false
                "revoked" -> h.refreshFailure = Failure.UNAUTHORIZED
            }
            h.failure = null; refresh.complete(Unit); runCurrent()
            assertFalse("boundary=$boundary", shift.state.value.active)
            assertEquals(0, h.listeners); assertNull(shift.location.rideState.value.receipt)
            h.advance(60); h.emit(); runCurrent(); assertEquals(1, h.puts); shift.close()
        }
    }
    @Test fun lostRefreshReplyDuringARidePausesSharingAndResumesByItself() = runTest {
        val h = TrackingHarness(StandardTestDispatcher(testScheduler)); val repo = h.repository()
        val shift = DriverShift(repo, h.source, h.clock, DriverCommands(DriverFixtures.Store()), backgroundScope, rideTrackingEnabled = true)
        shift.configureUi(DriverState(), true, true, false); shift.requestRideStart(true, true, h.booking); shift.activate(); runCurrent()
        h.refreshFailure = Failure.NETWORK; h.failure = Failure.UNAUTHORIZED
        h.emit(); runCurrent()
        assertEquals(SessionStatus.REFRESHING, h.auth.state.value.status); assertTrue(shift.state.value.active)
        val puts = h.puts
        h.failure = null; h.advance(10); h.emit(); runCurrent()
        assertEquals("nothing is sent without a session", puts, h.puts)
        h.refreshFailure = null; h.auth.retryInterrupted(); runCurrent()
        assertEquals(SessionStatus.AUTHENTICATED, h.auth.state.value.status)
        h.advance(10); h.emit(); runCurrent()
        assertTrue(shift.state.value.active); assertEquals(puts + 1, h.puts); shift.close()
    }
    @Test fun lateOld200AfterExternalRefreshCannotPublishAndNewOwnerWaitsForCleanup() = runTest {
        val h = TrackingHarness(StandardTestDispatcher(testScheduler)); val repo = h.repository()
        val shift = DriverShift(repo, h.source, h.clock, DriverCommands(DriverFixtures.Store()), backgroundScope, rideTrackingEnabled = true)
        shift.configureUi(DriverState(), true, true, false); shift.requestRideStart(true, true, h.booking); shift.activate(); runCurrent()
        val response = CompletableDeferred<Unit>(); h.onPut = { withContext(NonCancellable) { response.await() } }
        h.emit(); runCurrent(); assertEquals(1, h.flights)
        h.expireMe = true; h.auth.revalidate(); runCurrent()
        assertTrue(shift.state.value.active); assertNull(shift.location.rideState.value.receipt)
        assertEquals(1, h.starts) // Serial gate cannot collect another source while cancelled HTTP unwinds.
        h.onPut = null; response.complete(Unit); runCurrent()
        assertNull(shift.location.rideState.value.receipt); assertEquals(2, h.starts)
        h.advance(1); h.emit(); runCurrent(); assertEquals(1, h.puts)
        h.advance(9); h.emit(); runCurrent(); assertEquals(2, h.puts); assertEquals(1, h.maximumFlights)
        shift.close()
    }
    @Test fun refreshWithoutActivatedRideCannotCreateConsentOrSource() = runTest {
        val h = TrackingHarness(StandardTestDispatcher(testScheduler)); val repo = h.repository()
        val shift = DriverShift(repo, h.source, h.clock, DriverCommands(DriverFixtures.Store()), backgroundScope)
        shift.configureUi(DriverState(), true, true, false)
        h.expireMe = true; h.auth.revalidate(); runCurrent(); h.emit(); runCurrent()
        assertEquals(0, h.starts); assertEquals(0, h.puts); assertFalse(shift.state.value.active); assertFalse(shift.activate())
        shift.close()
    }
}
