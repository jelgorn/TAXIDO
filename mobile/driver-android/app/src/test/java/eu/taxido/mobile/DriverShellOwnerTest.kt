package eu.taxido.mobile

import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverShellOwnerTest {
    private val models = mutableListOf<DriverViewModel>()
    private fun model(repo: DriverRepository, store: DriverFixtures.Store = DriverFixtures.Store()) =
        DriverViewModel(repo, DriverCommands(store, Dispatchers.Main), object : ForegroundLocationSource {
            override fun events() = emptyFlow<LocationEvent>()
        }, DriverLocationTest.Clock()).also(models::add)
    @Test fun repeatedPresenceInputProducesOneMutationAndKeepsConfirmedValueWhileWaiting() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = DriverFixtures.repository(); val m = model(repo)
            m.foreground(true, false, false); runCurrent()
            val release = CompletableDeferred<Unit>()
            api.onMutation = { release.await() }
            m.presence(false); m.presence(false); m.presence(true); runCurrent()
            assertEquals(1, api.calls.count { it.method == "PATCH" })
            assertTrue(m.state.value.profile!!.online)
            assertFalse(m.state.value.canChangePresence())
            release.complete(Unit); runCurrent()
            assertFalse(m.state.value.profile!!.online)
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun destinationChangesAndBackNeverSubmitBusinessCommandsOrStartGps() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = DriverFixtures.repository(); val m = model(repo)
            m.foreground(true, false, false); runCurrent()
            for (target in DriverDestination.entries) {
                m.section(target.section); runCurrent()
                m.section(DriverDestination.HOME.section); runCurrent()
            }
            assertTrue(api.calls.all { it.method == "GET" })
            assertFalse(m.location.state.value.consent)
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun assignmentHistoryLoadsOnVehicleEntryAndStaysOutOfPolling() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = DriverFixtures.repository()
            val m = model(repo)
            fun historyReads() = api.calls.count { it.path.endsWith("/vehicles") }
            m.foreground(true, false, false); runCurrent()
            assertEquals(0, historyReads())
            m.section(DriverSection.VEHICLE); runCurrent()
            assertEquals(1, historyReads())
            assertEquals(DriverFixtures.vehicle, m.state.value.assignments.single().vehicle.vehicleId)
            advanceTimeBy(15_000); runCurrent()
            assertEquals(1, historyReads())
            m.section(DriverSection.PROFILE)
            assertTrue(m.state.value.assignments.isEmpty())
            val release = CompletableDeferred<Unit>()
            api.onRequest = {
                if (it.path.endsWith("/vehicles")) {
                    withContext(NonCancellable) { release.await() }
                    throw eu.taxido.mobile.core.network.AuthException(eu.taxido.mobile.core.network.Failure.FORBIDDEN)
                }
            }
            m.section(DriverSection.VEHICLE); runCurrent()
            assertEquals(2, historyReads())
            m.showPushOffer(DriverJson.offer(DriverFixtures.offer(), DriverFixtures.offer))
            assertEquals(DriverSection.OFFERS, m.state.value.section)
            release.complete(Unit); runCurrent()
            assertTrue(m.state.value.assignments.isEmpty())
            assertTrue(m.state.value.fresh)
            assertNull(m.state.value.failure)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun onlineWithoutAssignedVehicleNeverSendsPresenceMutation() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = DriverFixtures.repository()
            api.profile = api.profile.replace("\"online\":true", "\"online\":false")
            api.readinessVehicle = "null"
            val m = model(repo)
            m.foreground(true, false, false); runCurrent()
            assertTrue(m.state.value.fresh)
            assertFalse(m.state.value.profile!!.online)
            m.presence(true); runCurrent()
            assertTrue(api.calls.none { it.method == "PATCH" })
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun unresolvedPresenceBlocksNewInputAfterRecoveryAndNewEpochCannotUseOldOwner() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = DriverFixtures.repository(); val store = DriverFixtures.Store().also { it.value = DriverFixtures.intent(DriverOperation.PRESENCE) }
            val m = model(repo, store); m.foreground(true, false, false); runCurrent()
            assertNotNull(m.state.value.pending)
            m.presence(false); m.presence(true); runCurrent()
            assertTrue(api.calls.all { it.method == "GET" })
            repo.auth.logout(); repo.auth.login("synthetic@example.test", "synthetic")
            val count = api.calls.size
            m.refresh(); runCurrent()
            assertEquals(count, api.calls.size)
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
}
