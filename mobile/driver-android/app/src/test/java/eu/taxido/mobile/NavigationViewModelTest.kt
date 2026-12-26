package eu.taxido.mobile

import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.DriverCommands
import eu.taxido.mobile.navigation.FakeDriverNavigationEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NavigationViewModelTest {
    private val models = mutableListOf<DriverViewModel>()
    @Test fun explicitNavigationRevalidatesThenRefreshDeduplicatesAndServerPhaseOrFailureStops() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = DriverFixtures.repository()
            api.hasActive = true; api.activeBody = RideFixtures.ride(); api.contactBody = RideFixtures.contact()
            val fake = FakeDriverNavigationEngine()
            val navigation = DriverNavigationOwner(fake, backgroundScope,
                { it.epoch == repo.epoch && it.accountId == repo.identity.accountId }, { testScheduler.currentTime })
            val model = DriverViewModel(repo, DriverCommands(DriverFixtures.Store(), Dispatchers.Main),
                object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() }, DriverLocationTest.Clock(), navigation = navigation).also(models::add)
            model.foreground(true, true, false); model.section(DriverSection.ACTIVE); runCurrent()
            assertEquals(0, fake.requests)
            val reads = api.calls.count { it.path.endsWith("/readiness") }
            model.navigate(); runCurrent()
            assertTrue(api.calls.count { it.path.endsWith("/readiness") } > reads)
            assertEquals(1, fake.requests)
            model.refresh(); runCurrent(); model.navigate(); runCurrent(); assertEquals(1, fake.requests)
            fake.arrival!!(0); assertFalse(api.calls.any { it.method != "GET" })
            // Ten phone calls on the way: every return continues the bought route after a fresh server read.
            repeat(10) {
                model.foreground(false, true, false); runCurrent(); assertNull(navigation.state.value.plan)
                model.foreground(true, true, false); runCurrent(); model.navigate(); runCurrent()
                assertNotNull(navigation.state.value.plan)
            }
            assertEquals(1, fake.requests)
            api.activeBody = RideFixtures.ride("ARRIVED"); model.refresh(); runCurrent()
            assertNull(navigation.state.value.plan); model.navigate(); runCurrent(); assertEquals(1, fake.requests)
            api.activeBody = RideFixtures.ride("IN_PROGRESS"); model.refresh(); runCurrent(); model.navigate(); runCurrent()
            assertEquals(listOf("DROPOFF"), fake.plan!!.stops.map { it.kind })
            val requests = fake.requests
            api.failure = Failure.NETWORK; model.refresh(); runCurrent(); advanceTimeBy(60_000); runCurrent()
            assertEquals(listOf("DROPOFF"), navigation.state.value.plan!!.stops.map { it.kind })
            assertEquals(requests, fake.requests)
            api.failure = Failure.FORBIDDEN; model.refresh(); runCurrent(); assertNull(navigation.state.value.plan)
            assertFalse(api.calls.any { it.method != "GET" })
            model.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun wrongAccountAndEpochNeverInitializeEvenAfterProcessDeath() = runTest {
        val fake = FakeDriverNavigationEngine()
        val owner = DriverNavigationOwner(fake, backgroundScope,
            { it.accountId == DriverFixtures.account && it.epoch == 9L }, { testScheduler.currentTime })
        val ride = eu.taxido.mobile.feature.ride.ActiveRideJson.ride(RideFixtures.ride(), DriverFixtures.driver)
        for ((account, epoch) in listOf(java.util.UUID.randomUUID() to 9L, DriverFixtures.account to 8L)) {
            owner.start(NavigationPlan.from(ride, account, epoch, 1, ride.bookingId, ride.driverId, ride.vehicleId))
            assertNull(fake.initializeCallback); assertEquals(0, fake.requests)
        }
    }
}
