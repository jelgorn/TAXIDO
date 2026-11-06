package eu.taxido.mobile

import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.DriverCommands
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverShiftTest {
    private val f = DriverFixtures
    private class Source : ForegroundLocationSource {
        val events = MutableSharedFlow<LocationEvent>(extraBufferCapacity = 10)
        var listeners = 0; var maximum = 0
        override fun events() = flow {
            listeners++; maximum = maxOf(maximum, listeners)
            try { emitAll(events) } finally { listeners-- }
        }
    }
    private class Harness(val test: TestScope, val repo: DriverRepository, val api: DriverFixtures.Api, immediate: Boolean = false) {
        val source = Source()
        val store = DriverFixtures.Store()
        var problem: LocationStatus? = null
        var clockOffsetMillis = 0L
        val clock = object : LocationClock {
            override fun now() = DriverFixtures.time.plusMillis(test.testScheduler.currentTime + clockOffsetMillis)
            override fun elapsedNanos() = 100_000_000_000L + (test.testScheduler.currentTime + clockOffsetMillis) * 1_000_000L
        }
        val shift = DriverShift(repo, source, clock, DriverCommands(store, StandardTestDispatcher(test.testScheduler)),
            if (immediate) CoroutineScope(test.backgroundScope.coroutineContext + UnconfinedTestDispatcher(test.testScheduler)) else test.backgroundScope,
            { problem })
        val ready = DriverState(profile = DriverJson.driver(DriverFixtures.profile, DriverFixtures.account),
            vehicle = DriverJson.vehicle(DriverFixtures.car), assignments = DriverJson.vehicles(DriverFixtures.assignments), fresh = true)
        fun ui(value: DriverState = ready, visible: Boolean = true, permission: Boolean = true, approximate: Boolean = false) =
            shift.configureUi(value, visible, permission, approximate)
        suspend fun start() { ui(); assertTrue(shift.requestStart(true)); assertTrue(shift.activate()); test.runCurrent() }
        suspend fun sample() {
            source.events.emit(LocationEvent.Sample(LocationSample(48.0, 17.0, 15.0, clock.now(), clock.elapsedNanos())))
            test.runCurrent()
        }
        fun uploads() = api.calls.count { it.method == "PUT" }
    }
    private suspend fun TestScope.harness(): Harness {
        val (repo, api) = f.repository(); return Harness(this, repo, api)
    }
    @Test fun startRequiresVisibleFreshApprovedOnlineVehicleAndNoPending() = runTest {
        val h = harness(); runCurrent()
        val invalid = listOf(h.ready.copy(fresh = false), h.ready.copy(busy = true), h.ready.copy(vehicle = null),
            h.ready.copy(assignments = emptyList()), h.ready.copy(pending = f.intent()),
            h.ready.copy(profile = h.ready.profile!!.copy(online = false)))
        for (s in invalid) { h.ui(s); assertFalse(h.shift.requestStart(true)); assertEquals(0, h.source.listeners) }
        h.ui(visible = false); assertFalse(h.shift.requestStart(true))
        h.ui(); assertFalse(h.shift.requestStart(false)); assertEquals(0, h.uploads())
    }
    @Test fun missingPermissionDisabledAndUnavailableDoNotCollect() = runTest {
        val h = harness(); runCurrent()
        h.ui(permission = false); assertFalse(h.shift.requestStart(true))
        for (problem in listOf(LocationStatus.DENIED, LocationStatus.DISABLED, LocationStatus.UNAVAILABLE)) {
            h.problem = problem; h.ui(); assertFalse(h.shift.requestStart(true))
        }
        assertEquals(0, h.source.maximum); assertEquals(0, h.uploads())
    }
    @Test fun doubleStartStopAndActivityHandoffKeepOneOwner() = runTest {
        val h = harness(); runCurrent(); h.ui(); h.shift.consentUi(true); runCurrent()
        assertEquals(1, h.source.listeners)
        assertTrue(h.shift.requestStart(true)); assertFalse(h.shift.requestStart(true))
        assertTrue(h.shift.activate()); assertFalse(h.shift.activate()); runCurrent()
        assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status); assertEquals(1, h.source.maximum)
        h.shift.stop(); h.shift.stop(); runCurrent()
        assertEquals(0, h.source.listeners); assertNull(h.shift.location.state.value.receipt); assertFalse(h.shift.location.state.value.consent)
    }
    @Test fun backgroundAndActivityRecreationDoNotStopServiceOrAddListener() = runTest {
        val h = harness(); h.start()
        h.ui(DriverState(), visible = false); runCurrent(); assertEquals(1, h.source.listeners)
        h.ui(); runCurrent(); assertEquals(1, h.source.maximum)
        advanceTimeBy(10_001); runCurrent(); assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
        assertEquals(1, h.source.maximum); h.shift.stop()
    }
    @Test fun approximatePermissionStillRequiresAccuracyAndNeverInventsFix() = runTest {
        val h = harness(); h.start(); h.ui(approximate = true); runCurrent()
        h.source.events.emit(LocationEvent.Sample(LocationSample(48.0, 17.0, 500.0, h.clock.now(), h.clock.elapsedNanos())))
        runCurrent(); assertEquals(LocationStatus.INACCURATE, h.shift.location.state.value.status)
        assertTrue(h.shift.location.state.value.approximate); assertEquals(0, h.uploads()); h.shift.stop()
    }
    @Test fun startupTimeoutAndFreshProcessNeverAutoStart() = runTest {
        val h = harness(); runCurrent(); assertFalse(h.shift.activate()); h.ui(); assertTrue(h.shift.requestStart(true))
        advanceTimeBy(4_001); runCurrent(); assertEquals(ShiftStatus.SERVICE_INTERRUPTED, h.shift.state.value.status)
        assertFalse(h.shift.activate()); assertEquals(0, h.source.maximum)
    }
    @Test fun networkOutagePausesUploadAndFreshReadsRecoverWithoutQueue() = runTest {
        val h = harness(); h.start(); h.sample(); assertEquals(1, h.uploads())
        h.api.failure = Failure.UNAVAILABLE
        advanceTimeBy(10_001); runCurrent(); assertEquals(ShiftStatus.NETWORK, h.shift.state.value.status)
        assertEquals(0, h.source.listeners); assertNull(h.shift.location.state.value.receipt)
        assertEquals(SessionStatus.AUTHENTICATED, h.repo.auth.state.value.status)
        h.api.failure = null; advanceTimeBy(10_001); runCurrent()
        assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status); assertEquals(1, h.uploads()); h.shift.stop()
    }
    @Test fun permissionRevokeCancelsInflightAndStopsService() = runTest {
        val h = harness(); h.start(); var cancelled = false
        h.api.onMutation = { try { awaitCancellation() } finally { cancelled = true } }
        h.sample(); assertEquals(LocationStatus.UPLOADING, h.shift.location.state.value.status)
        h.problem = LocationStatus.DENIED; advanceTimeBy(1_001); runCurrent()
        assertTrue(cancelled); assertEquals(0, h.source.listeners); assertFalse(h.shift.state.value.active)
    }
    @Test fun logoutAndAccountSwitchCannotUploadOrResurrectConsent() = runTest {
        val h = harness(); h.start(); h.repo.auth.logout(); runCurrent()
        assertEquals(ShiftStatus.SESSION_INVALID, h.shift.state.value.status); assertEquals(0, h.source.listeners)
        h.repo.auth.login("synthetic@example.test", "synthetic"); runCurrent(); h.sample()
        assertEquals(0, h.uploads()); assertFalse(h.shift.location.state.value.consent)
    }
    @Test fun identityRevocationAndEpochMismatchFailClosed() = runTest {
        val h = harness(); h.start(); h.api.identity = h.api.identity.copy(roles = emptySet())
        advanceTimeBy(10_001); runCurrent()
        assertEquals(ShiftStatus.SESSION_INVALID, h.shift.state.value.status); assertEquals(0, h.source.listeners)
        assertEquals(SessionStatus.SESSION_EXPIRED, h.repo.auth.state.value.status)
    }
    @Test fun suspensionOfflineAndPendingCommandStopAtReadBoundary() = runTest {
        for (mode in 0..2) {
            val h = harness(); h.start()
            when (mode) {
                0 -> h.api.profile = f.profile.replace("APPROVED", "SUSPENDED")
                1 -> h.api.profile = f.profile.replace("\"online\":true", "\"online\":false")
                else -> h.store.value = f.intent()
            }
            advanceTimeBy(10_001); runCurrent(); assertFalse(h.shift.state.value.active); assertEquals(0, h.source.listeners)
        }
    }
    @Test fun activeRideStopsCollectionAndCompletionCannotRestartIt() = runTest {
        val h = harness(); h.start(); h.api.hasActive = true
        advanceTimeBy(10_001); runCurrent(); assertEquals(ShiftStatus.ACTIVE_RIDE, h.shift.state.value.status)
        h.api.hasActive = false; h.ui(); advanceTimeBy(60_000); runCurrent()
        assertEquals(0, h.source.listeners); assertFalse(h.shift.location.state.value.consent); assertFalse(h.shift.activate())
    }
    @Test fun upload401RefreshIsNotReplayedAnd403Stops() = runTest {
        for (failure in listOf(Failure.UNAUTHORIZED, Failure.FORBIDDEN)) {
            val h = harness(); h.start(); h.api.mutateFailure = failure; h.sample(); runCurrent()
            assertEquals(1, h.uploads()); assertFalse(h.shift.state.value.active); assertEquals(0, h.source.listeners)
        }
    }
    @Test fun stopDoesNotSendOfflineMutationAndNextSampleCannotUpload() = runTest {
        val h = harness(); h.start(); h.sample(); h.shift.stop(); runCurrent(); h.sample()
        assertEquals(1, h.uploads()); assertTrue(h.api.calls.none { it.method == "PATCH" || it.method == "POST" })
        assertNull(h.shift.location.state.value.receipt)
    }
    @Test fun immediateMainDispatcherDoesNotMistakeConsentTransitionForStop() = runTest {
        val (repo, api) = f.repository(); val h = Harness(this, repo, api, immediate = true)
        h.start(); assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
        assertEquals(1, h.source.listeners); h.shift.stop(); assertEquals(0, h.source.listeners)
    }
    @Test fun immediatePreflightRejectionCancelsAllServiceReads() = runTest {
        val (repo, api) = f.repository(); val h = Harness(this, repo, api, immediate = true)
        api.hasActive = true; h.ui(); assertTrue(h.shift.requestStart(true)); assertTrue(h.shift.activate()); runCurrent()
        assertEquals(ShiftStatus.ACTIVE_RIDE, h.shift.state.value.status)
        val reads = api.calls.size; advanceTimeBy(60_000); runCurrent(); assertEquals(reads, api.calls.size)
        assertEquals(0, h.source.listeners)
    }
    @Test fun backgroundRaceBetweenTicketAndActivationCannotCollect() = runTest {
        val h = harness(); runCurrent(); h.ui(); assertTrue(h.shift.requestStart(true))
        h.ui(visible = false); assertFalse(h.shift.activate()); runCurrent()
        assertFalse(h.shift.state.value.active); assertEquals(0, h.source.maximum)
    }
    @Test fun readLeaseExpiresWhileServerReadIsStalled() = runTest {
        val h = harness(); h.start()
        h.api.onRequest = { if (it.method == "GET") awaitCancellation() }
        advanceTimeBy(15_001); runCurrent()
        assertEquals(ShiftStatus.NETWORK, h.shift.state.value.status); assertEquals(0, h.source.listeners)
        advanceTimeBy(4_000); runCurrent(); assertEquals(0, h.uploads()); h.shift.stop()
    }
    @Test fun dozeDelayedWatchdogCannotUploadAfterLeaseExpiry() = runTest {
        val h = harness(); h.start()
        h.clockOffsetMillis = 16_000 // Monotonic clock advances while coroutine timers remain suspended.
        h.sample()
        assertEquals(0, h.uploads()); assertEquals(LocationStatus.NOT_READY, h.shift.location.state.value.status)
        h.shift.stop()
    }
    @Test fun externalActiveRideAlsoErasesForegroundConsentBeforeCompletion() = runTest {
        val h = harness(); runCurrent(); h.ui(); h.shift.consentUi(true); runCurrent()
        assertEquals(1, h.source.listeners)
        h.ui(h.ready.copy(active = DriverJson.active(f.active, f.driver))); runCurrent()
        assertEquals(0, h.source.listeners); assertFalse(h.shift.location.state.value.consent)
        h.ui(); runCurrent(); assertEquals(0, h.source.listeners)
    }
}
