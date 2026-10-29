package eu.taxido.mobile

import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.home.*
import eu.taxido.mobile.feature.offers.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverShellOwnerTest {
    private fun model(repo: DriverRepository, store: DriverFixtures.Store = DriverFixtures.Store()) =
        DriverViewModel(repo, DriverCommands(store), object : ForegroundLocationSource {
            override fun events() = emptyFlow<LocationEvent>()
        }, DriverLocationTest.Clock())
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
        } finally { Dispatchers.resetMain() }
    }
    @Test fun destinationChangesAndBackNeverSubmitBusinessCommandsOrStartGps() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = DriverFixtures.repository(); val m = model(repo)
            m.foreground(true, false, false); runCurrent()
            for (target in DriverDestination.entries) {
                m.section(target.section); runCurrent()
                target.back()?.let { m.section(it.section); runCurrent() }
            }
            assertTrue(api.calls.all { it.method == "GET" })
            assertFalse(m.location.state.value.consent)
            m.foreground(false, false, false)
        } finally { Dispatchers.resetMain() }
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
        } finally { Dispatchers.resetMain() }
    }
}
