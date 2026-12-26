package eu.taxido.mobile

import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.model.Role
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.DriverCommands
import eu.taxido.mobile.tracking.TrackingHarness
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RideTrackingTest {
    @Test fun rideConsentIsBoundToDisplayedBookingAndSingleStartingTicket() = runTest {
        val h = TrackingHarness(); val repo = h.repository()
        val shift = DriverShift(repo, h.source, h.clock, DriverCommands(DriverFixtures.Store()), backgroundScope, rideTrackingEnabled = true)
        shift.configureUi(DriverState(), true, true, false)
        assertFalse(shift.requestRideStart(true, true, UUID.randomUUID()))
        assertFalse(shift.activate()); assertEquals(0, h.starts)
        assertTrue(shift.requestRideStart(true, true, h.booking))
        assertEquals(ShiftStatus.STARTING, shift.state.value.status)
        assertFalse(shift.requestRideStart(true, true, h.booking))
        h.advance(5) // A delayed main-thread watchdog must not extend the ticket.
        assertFalse(shift.activate()); assertEquals(0, h.starts)
        assertTrue(shift.requestRideStart(true, true, h.booking))
        advanceTimeBy(4_001); runCurrent()
        assertFalse(shift.activate()); assertEquals(0, h.puts)
        shift.close()
    }
    @Test fun concurrentStartStopBackgroundPermissionAndTerminalDuringPreflightCannotActivate() = runTest {
        for (boundary in listOf("stop", "background", "permission", "terminal", "provider", "booking")) {
            val h = TrackingHarness(); val repo = h.repository()
            var problem: LocationStatus? = null
            val shift = DriverShift(repo, h.source, h.clock, DriverCommands(DriverFixtures.Store()), backgroundScope,
                { problem }, rideTrackingEnabled = true)
            shift.configureUi(DriverState(), true, true, false)
            val held = CompletableDeferred<Unit>()
            h.onGet = { held.await() }
            val original = h.booking
            val start = async { shift.requestRideStart(true, true, original) }; runCurrent()
            assertFalse(shift.requestRideStart(true, true, original))
            when (boundary) {
                "stop" -> shift.stop()
                "background" -> shift.configureUi(DriverState(), false, true, false)
                "permission" -> shift.configureUi(DriverState(), true, false, false)
                "terminal" -> shift.observeActive(null, null)
                "provider" -> problem = LocationStatus.DISABLED
                "booking" -> h.booking = UUID.randomUUID()
            }
            held.complete(Unit); runCurrent()
            assertFalse(boundary, start.await()); assertFalse(shift.activate())
            assertEquals(0, h.starts); assertEquals(0, h.puts); shift.close()
        }
    }
    @Test fun policyTenFifteenThirtySecondsAccuracyAndDistance() {
        val h = TrackingHarness(); val p = RideUploadPolicy()
        val first = h.sample(); assertNull(p.select(first, h.clock)); p.attempted(h.clock.elapsedNanos()); p.accepted(first)
        h.advance(9); assertEquals(LocationStatus.UPLOADING, p.select(h.sample(48.001), h.clock))
        h.advance(1); assertEquals(LocationStatus.UPLOADING, p.select(h.sample(48.001), h.clock))
        h.advance(5); assertNull(p.select(h.sample(48.001), h.clock))
        val stationary = RideUploadPolicy(); val point = h.sample(accuracy = 20.0)
        stationary.select(point, h.clock); stationary.attempted(h.clock.elapsedNanos()); stationary.accepted(point)
        h.advance(15); assertEquals(LocationStatus.CONFIRMED, stationary.select(h.sample(48.0003, 20.0), h.clock))
        h.advance(14); assertEquals(LocationStatus.CONFIRMED, stationary.select(h.sample(48.0002, 20.0), h.clock))
        h.advance(1); assertNull(stationary.select(h.sample(48.0001, 20.0), h.clock))
    }
    @Test fun staleDuplicateClockJumpAndInaccuracyCannotProduceHeartbeat() {
        val h = TrackingHarness(); val p = RideUploadPolicy(); val old = h.sample()
        assertNull(p.select(old, h.clock)); assertEquals(LocationStatus.STALE, p.select(old, h.clock))
        h.advance(30); assertEquals(LocationStatus.STALE, p.select(old, h.clock))
        assertEquals(LocationStatus.INACCURATE, p.select(h.sample(accuracy = 101.0), h.clock))
        val skewed = LocationSample(48.0, 17.0, 5.0, h.clock.now().minusSeconds(5), h.clock.elapsedNanos())
        assertEquals(LocationStatus.INVALID, p.select(skewed, h.clock))
    }
    @Test fun defaultOffAndExplicitActivationContract() = runTest {
        val h = TrackingHarness(); val repo = h.repository()
        val shift = DriverShift(repo, h.source, h.clock, DriverCommands(DriverFixtures.Store()), backgroundScope)
        shift.configureUi(DriverState(), true, true, false)
        assertFalse(shift.requestRideStart(true, true, h.booking)); assertFalse(shift.activate())
        h.emit(); runCurrent(); assertEquals(0, h.puts); assertEquals(0, h.starts); assertEquals(0, h.gets)
        shift.close()
        val enabled = DriverShift(repo, h.source, h.clock, DriverCommands(DriverFixtures.Store()), backgroundScope, rideTrackingEnabled = true)
        enabled.configureUi(DriverState(), true, true, false)
        assertFalse(enabled.requestRideStart(true, false, h.booking)); assertFalse(enabled.requestRideStart(false, true, h.booking))
        assertTrue(enabled.requestRideStart(true, true, h.booking)); assertEquals(0, h.starts)
        assertTrue(enabled.activate()); runCurrent(); h.emit(); runCurrent(); assertEquals(1, h.puts)
        enabled.configureUi(DriverState(), false, true, false); runCurrent()
        h.advance(30); advanceTimeBy(30_000); runCurrent()
        h.emit(); runCurrent(); assertEquals(2, h.puts)
        enabled.stop(); runCurrent(); assertEquals(0, h.listeners); assertNull(enabled.location.rideState.value.receipt)
    }
    @Test fun dispatchHandoffWaitsForCancelledHttpAndListenerBeforeRide() = runTest {
        val h = TrackingHarness(); val repo = h.repository(); val owner = DriverLocationOwner(h.source, h.clock, repo, backgroundScope)
        owner.configure(true, h.driver, true, false); owner.consent(true); runCurrent()
        h.onPut = { try { awaitCancellation() } finally { withContext(NonCancellable) { delay(100) } } }
        h.emit(); runCurrent(); assertEquals(1, h.flights)
        owner.activateRide(h.driver, h.booking) { true }; runCurrent()
        assertEquals(1, h.starts) // New listener cannot start before previous upload has unwound.
        h.onPut = null; advanceTimeBy(101); runCurrent(); h.advance(1); h.emit(); runCurrent()
        assertEquals(TrackingPurpose.ACTIVE_RIDE, owner.purpose)
        assertEquals(1, h.maximumFlights); assertEquals(1, h.maximumListeners); assertEquals(1, h.cancelled)
        assertEquals(2, h.puts); assertTrue(h.paths.last().contains("/bookings/"))
        owner.close(); runCurrent(); assertEquals(h.starts, h.stops)
    }
    @Test fun oneFlightDropsSamplesAndStopSuppressesLateReceipt() = runTest {
        val h = TrackingHarness(); val owner = DriverLocationOwner(h.source, h.clock, h.repository(), backgroundScope)
        val late = CompletableDeferred<Unit>()
        h.onPut = { withContext(NonCancellable) { late.await() } }
        owner.activateRide(h.driver, h.booking) { true }; runCurrent(); h.emit(); runCurrent()
        repeat(10) { h.advance(1); h.emit(); runCurrent() }
        assertEquals(1, h.puts); owner.close(); late.complete(Unit); runCurrent()
        assertNull(owner.rideState.value.receipt); assertFalse(owner.rideState.value.active); assertEquals(0, h.listeners)
    }
    @Test fun rateLimitUsesNewSampleAfterTenSecondsWithoutReplay() = runTest {
        val h = TrackingHarness(); val owner = DriverLocationOwner(h.source, h.clock, h.repository(), backgroundScope)
        owner.activateRide(h.driver, h.booking) { true }; runCurrent(); h.failure = Failure.RATE_LIMITED
        val old = h.sample(); h.emit(); runCurrent(); h.failure = null
        h.advance(9); h.emit(); runCurrent(); assertEquals(1, h.puts)
        h.advance(1); h.events.emit(LocationEvent.Sample(old)); runCurrent(); assertEquals(1, h.puts)
        h.emit(48.001); runCurrent(); assertEquals(2, h.puts); assertEquals(1, owner.counters.rejectedUploads)
        owner.close()
    }
    @Test fun networkAnd503RevalidateThenRequireNewMeasurementAndBoundRetry() = runTest {
        for (failure in listOf(Failure.NETWORK, Failure.UNAVAILABLE)) {
            val h = TrackingHarness(); val repo = h.repository()
            val shift = DriverShift(repo, h.source, h.clock, DriverCommands(DriverFixtures.Store()), backgroundScope,
                rideTrackingEnabled = true)
            shift.configureUi(DriverState(), true, true, false)
            assertTrue(shift.requestRideStart(true, true, h.booking)); assertTrue(shift.activate()); runCurrent()
            val owner = shift.location
            h.failure = failure
            val old = h.sample()
            h.emit(); runCurrent(); assertEquals(1, h.puts)
            h.advance(9); advanceTimeBy(9_000); runCurrent()
            h.failure = null; h.emit(); runCurrent(); assertEquals(1, h.puts)
            h.advance(1); advanceTimeBy(1_000); runCurrent()
            h.events.emit(LocationEvent.Sample(old)); runCurrent(); assertEquals(1, h.puts)
            h.emit(); runCurrent(); assertEquals(2, h.puts)
            h.failure = failure
            repeat(5) {
                h.advance(60); advanceTimeBy(60_000); runCurrent()
                h.emit(); runCurrent()
            }
            assertFalse(owner.rideState.value.active); assertEquals(0, h.listeners)
            assertEquals(6, owner.counters.networkFailures)
            assertEquals(5, owner.counters.backoffs)
            assertEquals(7, h.puts)
            assertTrue(h.gets > 0)
            assertTrue(h.paths.all { it.endsWith("/readiness") || it.endsWith("/location") })
            assertEquals(1, h.maximumFlights); assertEquals(1, h.maximumListeners)
            val count = h.puts; h.advance(600); h.emit(); runCurrent(); assertEquals(count, h.puts)
            shift.close()
        }
    }
    @Test fun conflict404And409RevalidateNoBusinessMutation() = runTest {
        for (failure in listOf(Failure.NOT_FOUND, Failure.CONFLICT)) {
            val h = TrackingHarness(); val repo = h.repository()
            val shift = DriverShift(repo, h.source, h.clock, DriverCommands(DriverFixtures.Store()), backgroundScope,
                rideTrackingEnabled = true)
            shift.configureUi(DriverState(), true, true, false)
            assertTrue(shift.requestRideStart(true, true, h.booking)); assertTrue(shift.activate()); runCurrent()
            h.failure = failure
            val before = h.gets
            h.emit(); runCurrent()
            assertTrue(h.gets > before); assertTrue(shift.location.rideState.value.active)
            h.failure = null; h.advance(10); advanceTimeBy(10_000); runCurrent(); h.emit(); runCurrent()
            assertEquals(2, h.puts)
            h.advance(30); advanceTimeBy(29_000); runCurrent()
            h.active = false; h.failure = failure; h.emit(); runCurrent()
            assertFalse(shift.location.rideState.value.active); assertNull(shift.location.rideState.value.receipt)
            // The ended ride makes the running shift wait for offers again.
            assertTrue(h.paths.all { it.endsWith("/location") || it.endsWith("/readiness") || it.endsWith("/offers") }); shift.close()
        }
    }
    @Test fun forbiddenPermissionAndAccountChangeStop() = runTest {
        for (failure in listOf(Failure.FORBIDDEN)) {
            val h = TrackingHarness(); val owner = DriverLocationOwner(h.source, h.clock, h.repository(), backgroundScope)
            owner.activateRide(h.driver, h.booking) { true }; runCurrent(); h.failure = failure; h.emit(); runCurrent()
            assertFalse(owner.rideState.value.active); assertEquals(0, h.listeners); owner.close()
        }
        val h = TrackingHarness(); val repo = h.repository()
        val shift = DriverShift(repo, h.source, h.clock, DriverCommands(DriverFixtures.Store()), backgroundScope, rideTrackingEnabled = true)
        shift.configureUi(DriverState(), true, true, false); assertTrue(shift.requestRideStart(true, true, h.booking)); shift.activate(); runCurrent()
        h.events.emit(LocationEvent.Status(LocationStatus.DENIED)); runCurrent(); assertFalse(shift.state.value.active)
        shift.configureUi(DriverState(), true, true, false); assertTrue(shift.requestRideStart(true, true, h.booking)); shift.activate(); runCurrent()
        h.identity = Identity(UUID.randomUUID(), "other@example.test", setOf(Role.DRIVER))
        h.auth.login("other@example.test", "synthetic"); runCurrent(); assertFalse(shift.state.value.active); assertEquals(0, h.listeners)
        shift.close()
    }
    @Test fun bookingChangeAndCompletionStopButArriveStartKeepSameRide() = runTest {
        val h = TrackingHarness(); val repo = h.repository()
        val shift = DriverShift(repo, h.source, h.clock, DriverCommands(DriverFixtures.Store()), backgroundScope, rideTrackingEnabled = true)
        shift.configureUi(DriverState(), true, true, false); shift.requestRideStart(true, true, h.booking); shift.activate(); runCurrent()
        for (status in listOf("ASSIGNED", "ARRIVED", "IN_PROGRESS")) {
            h.status = status; shift.observeActive(repo.profile(), repo.trackingActive(h.driver)); runCurrent()
            assertTrue(shift.state.value.active)
        }
        h.booking = UUID.randomUUID(); shift.observeActive(repo.profile(), repo.trackingActive(h.driver)); runCurrent()
        assertFalse(shift.state.value.active); assertNull(shift.location.rideState.value.receipt)
        shift.requestRideStart(true, true, h.booking); shift.activate(); runCurrent(); h.active = false
        shift.observeActive(repo.profile(), repo.trackingActive(h.driver)); runCurrent(); assertFalse(shift.state.value.active)
        shift.close()
    }
    @Test fun receiptExpiryUsesElapsedAndNoSampleMeansNoHeartbeat() = runTest {
        val h = TrackingHarness(); val owner = DriverLocationOwner(h.source, h.clock, h.repository(), backgroundScope)
        owner.activateRide(h.driver, h.booking) { true }; runCurrent(); h.emit(); runCurrent()
        assertNotNull(owner.rideState.value.receipt)
        h.clock.elapsed += 45_000_000_000L; advanceTimeBy(1001); runCurrent()
        assertNull(owner.rideState.value.receipt); assertEquals(1, h.puts)
        owner.close(); val restored = DriverLocationOwner(h.source, h.clock, h.repository(), backgroundScope)
        runCurrent(); assertFalse(restored.rideState.value.active); assertEquals(1, h.starts); restored.close()
    }
    @Test fun thirtyMinuteSyntheticMovingThenStationaryBudget() = runTest {
        val h = TrackingHarness(); val owner = DriverLocationOwner(h.source, h.clock, h.repository(), backgroundScope)
        owner.activateRide(h.driver, h.booking) { true }; runCurrent()
        repeat(360) { step ->
            if (step > 0) h.advance(5)
            h.emit(if (step < 180) 48.0 + step * 0.0003 else 48.0 + 179 * 0.0003 + (step % 3 - 1) * 0.00001)
            runCurrent()
        }
        h.advance(5); owner.close(); runCurrent()
        assertEquals(360, owner.counters.samples); assertEquals(90, h.puts)
        assertEquals(90, owner.counters.acceptedUploads); assertEquals(0, h.gets)
        assertEquals(3.0, owner.counters.requestsPerMinute(), 0.001)
        assertEquals(1, h.maximumListeners); assertEquals(1, h.maximumFlights)
        assertEquals(270, owner.counters.stationary + owner.counters.throttled)
        assertEquals(1, owner.counters.activations); assertEquals(1, owner.counters.deactivations)
        println("I26 synthetic: callbacks=360 PUT=90 skipped=270 HTTP=90 failures=0 maxListeners=1 maxFlights=1 activations=1 deactivations=1 durationMinutes=30")
    }
    @Test fun slowHttpStillReservesTenSecondsAfterServerReceipt() = runTest {
        val h = TrackingHarness(); val owner = DriverLocationOwner(h.source, h.clock, h.repository(), backgroundScope)
        owner.activateRide(h.driver, h.booking) { true }; runCurrent()
        val response = CompletableDeferred<Unit>(); h.onPut = { response.await() }
        h.emit(); runCurrent(); h.advance(20); response.complete(Unit); runCurrent(); h.onPut = null
        h.advance(9); h.emit(48.001); runCurrent(); assertEquals(1, h.puts)
        h.advance(1); h.emit(48.002); runCurrent(); assertEquals(2, h.puts); owner.close()
    }
    @Test fun bookingBRejectsPointCapturedBeforeHandoffAndLateAReceipt() = runTest {
        val h = TrackingHarness(); val owner = DriverLocationOwner(h.source, h.clock, h.repository(), backgroundScope)
        owner.activateRide(h.driver, h.booking) { true }; runCurrent()
        val response = CompletableDeferred<Unit>(); h.onPut = { withContext(NonCancellable) { response.await() } }
        h.emit(); runCurrent(); val a = h.sample(); val bookingB = UUID.randomUUID()
        owner.activateRide(h.driver, bookingB) { true }; h.onPut = null; response.complete(Unit); runCurrent()
        h.events.emit(LocationEvent.Sample(a)); runCurrent(); assertEquals(1, h.puts); assertNull(owner.rideState.value.receipt)
        h.advance(1); h.emit(); runCurrent(); assertEquals(2, h.puts)
        assertTrue(h.paths.last().contains(bookingB.toString())); assertEquals(1, h.maximumListeners); owner.close()
    }
    @Test fun unchangedMeAndSafeCredentialRefreshPreserveActivatedRide() = runTest {
        val h = TrackingHarness(StandardTestDispatcher(testScheduler)); val repo = h.repository()
        val shift = DriverShift(repo, h.source, h.clock, DriverCommands(DriverFixtures.Store()), backgroundScope, rideTrackingEnabled = true)
        shift.configureUi(DriverState(), true, true, false); shift.requestRideStart(true, true, h.booking); shift.activate(); runCurrent()
        val revision = h.auth.state.value.revision
        h.auth.revalidate(); runCurrent(); assertEquals(revision, h.auth.state.value.revision); assertTrue(shift.state.value.active)
        h.failure = Failure.UNAUTHORIZED; h.emit(); runCurrent()
        assertTrue(shift.state.value.active); assertTrue(h.auth.state.value.revision > revision)
        assertEquals(1, h.puts); assertNull(shift.location.rideState.value.receipt)
        h.failure = null; h.advance(1); h.emit(); runCurrent(); assertEquals(1, h.puts)
        h.advance(9); h.emit(); runCurrent(); assertEquals(2, h.puts); shift.close()
    }
    @Test fun applicationGateSerializesReplacementAccountOwners() = runTest {
        val h = TrackingHarness(); val repo = h.repository(); val gate = kotlinx.coroutines.sync.Mutex()
        val a = DriverLocationOwner(h.source, h.clock, repo, backgroundScope, pipeline = gate)
        val b = DriverLocationOwner(h.source, h.clock, repo, backgroundScope, pipeline = gate)
        a.activateRide(h.driver, h.booking) { true }; runCurrent()
        h.onPut = { try { awaitCancellation() } finally { withContext(NonCancellable) { delay(100) } } }
        h.emit(); runCurrent(); a.close(); b.activateRide(h.driver, UUID.randomUUID()) { true }; runCurrent()
        assertEquals(1, h.starts); assertEquals(1, h.flights)
        h.onPut = null; advanceTimeBy(101); runCurrent(); h.advance(1); h.emit(); runCurrent()
        assertEquals(2, h.starts); assertEquals(1, h.maximumListeners); assertEquals(1, h.maximumFlights)
        b.close()
    }
}
