package eu.taxido.mobile

import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverViewModelTest {
    private val f = DriverFixtures
    private fun model(repo: DriverRepository, store: DriverFixtures.Store = DriverFixtures.Store()) = DriverViewModel(repo, DriverCommands(store),
        object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() }, DriverLocationTest.Clock())
    @Test fun pollBackoffForegroundRefreshAndPaginationUseOneReadFlight() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = f.repository(); val m = model(repo)
            m.foreground(true, false, false); runCurrent()
            assertTrue(m.state.value.fresh); assertEquals(1, api.calls.count { it.path.endsWith("/offers") })
            advanceTimeBy(5000); runCurrent(); assertEquals(2, api.calls.count { it.path.endsWith("/offers") })
            m.page(1); runCurrent(); assertEquals(OfferQuery(1, 20), api.calls.last { it.path.endsWith("/offers") }.query)
            api.failure = Failure.UNAVAILABLE; advanceTimeBy(5000); runCurrent(); val count = api.calls.size
            advanceTimeBy(9999); runCurrent(); assertEquals(count, api.calls.size)
            advanceTimeBy(1); runCurrent(); assertEquals(count + 1, api.calls.size)
            m.foreground(false, false, false); val stopped = api.calls.size; advanceTimeBy(60000); runCurrent(); assertEquals(stopped, api.calls.size)
            api.failure = null; m.foreground(true, false, false); runCurrent(); assertTrue(m.state.value.fresh)
            m.foreground(false, false, false)
        } finally { Dispatchers.resetMain() }
    }
    @Test fun confirmationRevalidatesDetailAndDoubleTapCannotIssueOppositeCommand() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = f.repository(); val m = model(repo)
            m.foreground(true, false, false); runCurrent(); m.selectOffer(f.offer); runCurrent()
            m.prepare(DriverOperation.ACCEPT); runCurrent(); assertNotNull(m.state.value.decision)
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            api.onMutation = { entered.complete(Unit); release.await() }
            m.confirm(); m.confirm(); m.prepare(DriverOperation.DECLINE); runCurrent(); entered.await()
            assertTrue(m.state.value.busy); assertEquals(1, api.calls.count { it.method == "POST" })
            release.complete(Unit); runCurrent(); assertEquals("ASSIGNED", m.state.value.accepted!!.status)
            assertNull(m.state.value.pending); m.foreground(false, false, false)
        } finally { Dispatchers.resetMain() }
    }
    @Test fun expiryDuringConfirmationCannotSendPost() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = f.repository(); val m = model(repo)
            m.foreground(true, false, false); runCurrent(); m.selectOffer(f.offer); runCurrent(); m.prepare(DriverOperation.ACCEPT); runCurrent()
            api.status = "EXPIRED"; m.confirm(); runCurrent()
            assertEquals(0, api.calls.count { it.method == "POST" }); assertNull(m.state.value.accepted)
            m.foreground(false, false, false)
        } finally { Dispatchers.resetMain() }
    }
    @Test fun staleSuspendedReadCannotRepopulateAfterPauseAndLogout() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = f.repository(); val m = model(repo); val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            api.onRequest = { withContext(NonCancellable) { entered.complete(Unit); release.await() } }
            m.foreground(true, false, false); runCurrent(); entered.await()
            m.foreground(false, false, false); repo.auth.logout(); release.complete(Unit); runCurrent()
            assertNull(m.state.value.profile); assertFalse(m.state.value.fresh); assertFalse(m.location.state.value.consent)
        } finally { Dispatchers.resetMain() }
    }
    @Test fun notificationSelectionCannotBypassPendingAcceptOrComplete() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.COMPLETE)) {
                val (repo, api) = f.repository(); val store = DriverFixtures.Store(); store.value = f.intent(operation)
                val m = model(repo, store); m.foreground(true, false, false); runCurrent()
                assertEquals(operation, m.state.value.pending!!.operation)
                m.section(DriverSection.OFFERS); m.selectOffer(java.util.UUID.randomUUID())
                m.prepare(DriverOperation.ACCEPT); m.confirm(); m.refresh(); runCurrent()
                assertEquals(operation, store.value!!.operation); assertNull(m.state.value.decision)
                assertEquals(0, api.calls.count { it.method == "POST" }); m.foreground(false, false, false)
            }
        } finally { Dispatchers.resetMain() }
    }
}
