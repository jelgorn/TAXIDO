package eu.taxido.mobile

import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.feature.ride.*
import eu.taxido.mobile.navigation.FakeDriverNavigationEngine
import java.io.File
import java.util.UUID
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DriverNavigationTest {
    private val f = DriverFixtures
    private fun ride(status: String = "ASSIGNED") = ActiveRideJson.ride(RideFixtures.ride(status), f.driver)
    private fun plan(status: String = "ASSIGNED", epoch: Long = 7, generation: Long = 1) = NavigationPlan.from(
        ride(status), f.account, epoch, generation, f.booking, f.driver, f.vehicle)
    private fun invalid(block: () -> Unit) { try { block(); fail("Invalid plan accepted") } catch (_: IllegalArgumentException) { } }

    @Test fun aRideIsExactlyOneTransferFromAToB() {
        val r = ride("IN_PROGRESS")
        val p = NavigationPlan.from(r, f.account, 7, 1, f.booking, f.driver, f.vehicle)
        assertEquals(r.stops.drop(1), p.stops); assertEquals(NavigationPhase.JOURNEY, p.phase)
        assertEquals(listOf("PICKUP"), plan().stops.map { it.kind })
        for (extra in listOf(r.stops.take(1), r.stops + RideStop(2, "DROPOFF", 48.5, 17.5), listOf(r.stops[0], RideStop(1, "VIA", 48.3, 17.3), RideStop(2, "DROPOFF", 48.5, 17.5))))
            invalid { NavigationPlan.from(r.copy(stops = extra), f.account, 7, 1, f.booking, f.driver, f.vehicle) }
    }
    @Test fun invalidCoordinatesOrderingDuplicatesAndIdentityFailClosed() {
        val r = ride("IN_PROGRESS")
        fun build(value: ActiveRide) = NavigationPlan.from(value, f.account, 7, 1, f.booking, f.driver, f.vehicle)
        for (coordinate in listOf(Double.NaN, Double.POSITIVE_INFINITY, 91.0)) invalid { build(r.copy(stops = r.stops.map { it.copy(latitude = coordinate) })) }
        invalid { build(r.copy(stops = r.stops.reversed())) }
        invalid { build(r.copy(stops = r.stops.map { it.copy(position = 0) })) }
        invalid { build(r.copy(stops = r.stops.map { it.copy(latitude = 48.0, longitude = 17.0) })) }
        invalid { build(r.copy(bookingId = UUID.randomUUID())) }
        invalid { build(r.copy(driverId = UUID.randomUUID())) }
        invalid { build(r.copy(vehicleId = UUID.randomUUID())) }
        invalid { build(ride("ARRIVED")) }
        invalid { plan(epoch = -1) }
    }
    @Test fun repeatedRefreshAndCompositionDoNotPurchaseRoutesAndPhaseChangeStops() = runTest {
        val fake = FakeDriverNavigationEngine()
        val owner = DriverNavigationOwner(fake, backgroundScope, { true }, { testScheduler.currentTime })
        owner.start(plan())
        repeat(50) { owner.reconcile(plan(generation = it + 2L)); owner.start(plan(generation = it + 2L)) }
        assertEquals(1, fake.requests); assertEquals(1, owner.destinationsRequested)
        owner.reconcile(null) // Server ARRIVED has no navigable plan.
        assertEquals(NavigationStatus.STOPPED, owner.state.value.status)
        owner.start(plan("IN_PROGRESS"))
        assertEquals(listOf("DROPOFF"), fake.plan!!.stops.map { it.kind })
        assertEquals(2, owner.routeRequests); assertEquals(2, owner.destinationsRequested)
        owner.stop()
    }
    @Test fun arrivalRequiresMatchingDestinationAndNeverMutatesBooking() = runTest {
        val fake = FakeDriverNavigationEngine()
        val owner = DriverNavigationOwner(fake, backgroundScope, { true }, { testScheduler.currentTime })
        owner.start(plan("IN_PROGRESS"))
        fake.arrival!!(99); assertEquals(NavigationStatus.GUIDING, owner.state.value.status)
        fake.arrival!!(1); fake.arrival!!(1)
        assertEquals(NavigationStatus.ARRIVED_AT_WAYPOINT, owner.state.value.status); assertEquals(1, fake.requests)
        assertEquals(RideStatus.IN_PROGRESS, owner.state.value.plan!!.serverStatus)
        owner.stop(); assertNull(owner.state.value.plan)
    }
    @Test fun delayedCallbacksAfterLogoutAndDifferentOwnerCannotGuide() = runTest {
        val fake = FakeDriverNavigationEngine().also { it.deferRoute = true }
        var valid = true
        val owner = DriverNavigationOwner(fake, backgroundScope, { valid }, { testScheduler.currentTime })
        owner.start(plan()); val callback = fake.routeCallback!!
        valid = false; callback(NavigationStatus.ROUTE_READY)
        assertEquals(0, fake.starts); assertNull(owner.state.value.plan)
        valid = true; owner.start(plan(epoch = 8)); callback(NavigationStatus.ROUTE_READY)
        assertEquals(0, fake.starts)
        fake.routeCallback!!(NavigationStatus.ROUTE_READY); assertEquals(1, fake.starts)
        owner.reconcile(plan(epoch = 9)); assertNull(owner.state.value.plan)
        owner.stop()
    }
    @Test fun failuresHaveNoSuccessfulEtaAndNoAutomaticRetry() = runTest {
        for (failure in listOf(NavigationStatus.NO_ROUTE, NavigationStatus.LOCATION_UNAVAILABLE, NavigationStatus.NETWORK_UNAVAILABLE,
            NavigationStatus.QUOTA_EXCEEDED, NavigationStatus.TIMEOUT, NavigationStatus.FAILED)) {
            val fake = FakeDriverNavigationEngine().also { it.routeResult = failure }
            val owner = DriverNavigationOwner(fake, backgroundScope, { true }, { testScheduler.currentTime })
            owner.start(plan()); advanceTimeBy(60_000)
            assertEquals(failure, owner.state.value.status); assertNull(owner.state.value.seconds)
            assertEquals(1, fake.requests); assertEquals(0, fake.starts); owner.stop()
        }
    }
    @Test fun configurationTermsTimeoutAndExpiredServerLease() = runTest {
        val absent = FakeDriverNavigationEngine(false)
        val a = DriverNavigationOwner(absent, backgroundScope, { true }, { testScheduler.currentTime })
        a.start(plan()); assertEquals(NavigationStatus.NOT_CONFIGURED, a.state.value.status); assertNull(absent.initializeCallback)
        val fake = FakeDriverNavigationEngine().also { it.deferInit = true }
        val owner = DriverNavigationOwner(fake, backgroundScope, { true }, { testScheduler.currentTime })
        owner.start(plan()); advanceTimeBy(10_000); owner.reconcile(plan(generation = 2)); advanceTimeBy(10_000); owner.reconcile(plan(generation = 3))
        advanceTimeBy(10_001); assertEquals(NavigationStatus.TIMEOUT, owner.state.value.status)
        owner.start(plan()); fake.initializeCallback!!(NavigationStatus.TERMS_REQUIRED)
        assertEquals(0, fake.requests); assertEquals(0, fake.starts)
        owner.stop(); owner.start(plan()); advanceTimeBy(15_001)
        assertEquals(NavigationStatus.STOPPED, owner.state.value.status); assertNull(owner.state.value.plan)
    }
    @Test fun rejectedTermsAndStaleSnapshotCannotResumeOrExtendLease() = runTest {
        val fake = FakeDriverNavigationEngine().also { it.initResult = NavigationStatus.PAUSED }
        val owner = DriverNavigationOwner(fake, backgroundScope, { true }, { testScheduler.currentTime })
        owner.start(plan()); assertEquals(NavigationStatus.PAUSED, owner.state.value.status)
        assertNull(owner.state.value.plan); assertEquals(0, fake.requests)
        fake.initResult = NavigationStatus.READY
        fake.deferInit = true
        owner.start(plan(generation = 5)); advanceTimeBy(10_000); owner.reconcile(plan(generation = 4))
        advanceTimeBy(5_001); assertNull(owner.state.value.plan)
        assertEquals(NavigationStatus.STOPPED, owner.state.value.status)
    }
    @Test fun runningGuidanceOutlivesAnOutageAndKeepsOneSession() = runTest {
        val fake = FakeDriverNavigationEngine()
        val owner = DriverNavigationOwner(fake, backgroundScope, { true }, { testScheduler.currentTime })
        owner.start(plan()); advanceTimeBy(600_000)
        assertEquals(NavigationStatus.GUIDING, owner.state.value.status)
        owner.reconcile(plan(generation = 2)); owner.start(plan(generation = 3))
        assertEquals(1, fake.requests)
        owner.stop()
    }
    @Test fun suspendedGuidanceContinuesTheSameLegWithoutAnotherDestination() = runTest {
        val fake = FakeDriverNavigationEngine()
        val owner = DriverNavigationOwner(fake, backgroundScope, { true }, { testScheduler.currentTime })
        owner.start(plan()); owner.mute(); val cleanups = fake.cleanups
        repeat(5) {
            owner.suspend(); assertNull(owner.state.value.plan); assertEquals(NavigationStatus.STOPPED, owner.state.value.status)
            fake.arrival!!(0); fake.progress!!(5, 5); assertNull("a silenced leg reports nothing", owner.state.value.plan)
            advanceTimeBy(120_000); owner.reconcile(plan(generation = it + 2L)); owner.start(plan(generation = it + 2L))
            assertEquals(NavigationStatus.GUIDING, owner.state.value.status)
        }
        assertEquals("one billed destination", 1, fake.requests); assertEquals(6, fake.starts); assertEquals(cleanups, fake.cleanups)
        assertTrue(owner.state.value.muted)
        fake.progress!!(100, 50); assertEquals(50, owner.state.value.seconds)
        fake.arrival!!(0); assertEquals(NavigationStatus.ARRIVED_AT_WAYPOINT, owner.state.value.status)
        owner.suspend(); owner.start(plan(generation = 9)); assertEquals(NavigationStatus.ARRIVED_AT_WAYPOINT, owner.state.value.status)
        assertEquals(1, fake.requests); owner.stop()
    }
    @Test fun suspendedGuidanceIsReleasedByTimeSessionAnotherLegOrAnEndedRide() = runTest {
        for (end in listOf("time", "session", "ride", "leg", "stop", "gps")) {
            val fake = FakeDriverNavigationEngine(); var valid = true; var gps: NavigationStatus? = null
            val owner = DriverNavigationOwner(fake, backgroundScope, { valid }, { testScheduler.currentTime }, { gps })
            owner.start(plan()); owner.suspend(); val cleanups = fake.cleanups
            when (end) {
                "time" -> advanceTimeBy(601_001)
                "session" -> { valid = false; advanceTimeBy(1_001); valid = true }
                "ride" -> owner.reconcile(null)
                "leg" -> owner.reconcile(plan("IN_PROGRESS", generation = 2))
                "stop" -> owner.stop()
                else -> { gps = NavigationStatus.LOCATION_UNAVAILABLE; owner.start(plan()); gps = null }
            }
            assertTrue(end, fake.cleanups > cleanups); assertNull(end, fake.plan)
            owner.start(plan(generation = 3)); assertEquals(end, 2, fake.requests); owner.stop()
        }
    }
    @Test fun suspendingAnUnfinishedStartReleasesIt() = runTest {
        val fake = FakeDriverNavigationEngine().also { it.deferRoute = true }
        val owner = DriverNavigationOwner(fake, backgroundScope, { true }, { testScheduler.currentTime })
        owner.start(plan()); val late = fake.routeCallback!!; owner.suspend(); late(NavigationStatus.ROUTE_READY)
        assertEquals(0, fake.starts); assertNull(fake.plan); assertNull(owner.state.value.plan)
    }
    @Test fun progressReroutingMuteAndCancellationHaveNoExtraRequests() = runTest {
        val fake = FakeDriverNavigationEngine()
        val owner = DriverNavigationOwner(fake, backgroundScope, { true }, { testScheduler.currentTime })
        owner.start(plan()); fake.progress!!(100, 50); assertEquals(50, owner.state.value.seconds)
        fake.rerouting!!(true); assertNull(owner.state.value.seconds)
        fake.rerouting!!(false); assertEquals(1, fake.requests)
        owner.mute(); assertTrue(fake.muted)
        val arrival = fake.arrival!!; owner.stop(); arrival(0)
        assertEquals(NavigationStatus.STOPPED, owner.state.value.status)
    }
    @Test fun lossOfPreciseLocationClearsGuidanceAndRestorationNeedsAnotherExplicitStart() = runTest {
        val fake = FakeDriverNavigationEngine()
        var gpsProblem: NavigationStatus? = null
        val owner = DriverNavigationOwner(fake, backgroundScope, { true }, { testScheduler.currentTime }, { gpsProblem })
        owner.start(plan())
        val oldArrival = requireNotNull(fake.arrival)
        gpsProblem = NavigationStatus.LOCATION_UNAVAILABLE
        advanceTimeBy(1_001)
        assertEquals(NavigationStatus.LOCATION_UNAVAILABLE, owner.state.value.status)
        assertNull(owner.state.value.plan)
        assertNull(fake.plan)
        gpsProblem = null
        oldArrival(0)
        owner.reconcile(plan(generation = 2))
        advanceTimeBy(2_000)
        assertEquals(1, fake.requests)
        assertEquals(1, fake.starts)
        assertNull(owner.state.value.plan)
    }
    @Test fun providerImportsAndFakeStayOutsideBusinessAndProductionBoundary() {
        val main = File("src/main/java/eu/taxido/mobile")
        assertTrue(main.isDirectory)
        main.walkTopDown().filter { it.extension == "kt" && !it.invariantSeparatorsPath.contains("/core/navigation/google/") }.forEach {
            assertFalse(it.path, it.readText().contains("import com.google.android.libraries.navigation"))
            assertFalse(it.path, it.readText().contains("import com.google.android.gms.maps"))
            assertFalse(it.path, it.readText().contains("FakeDriverNavigationEngine"))
        }
        File(main, "core/navigation").walkTopDown().filter { it.extension == "kt" }.forEach {
            for (forbidden in listOf("DriverCommands", "CustomerContact", "repository.location", "LocationSample", "AuthRepository"))
                assertFalse("${it.path}: $forbidden", it.readText().contains(forbidden))
        }
    }
    @Test fun muteWaitsForReadyNavigatorAndNewOwnerResetsThePreviousAudioMode() = runTest {
        val fake = FakeDriverNavigationEngine().also { it.deferInit = true; it.muted = true }
        val owner = DriverNavigationOwner(fake, backgroundScope, { true }, { testScheduler.currentTime })
        owner.start(plan()); owner.mute(); assertFalse(owner.state.value.muted)
        fake.initializeCallback!!(NavigationStatus.READY); assertFalse(fake.muted)
        owner.mute(); assertTrue(fake.muted)
        owner.stop(); owner.start(plan()); fake.initializeCallback!!(NavigationStatus.READY)
        assertFalse(fake.muted); assertFalse(owner.state.value.muted); owner.stop()
    }
}
