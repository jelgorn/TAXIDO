package eu.taxido.mobile

import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.recovery.canRetryRecovery
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

/**
 * DRIVER-COMPLETE-RECOVERY regression: an uncertain COMPLETE stays durable, is never replayed or cleared
 * automatically, and one explicit "retry original command" sends exactly one POST and settles the intent.
 * Scheduling variants cover the dispatcher, storage, shift, realtime, section and tap-timing combinations
 * that could otherwise silently drop the explicit retry.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CompleteRecoveryRegressionTest {
    private val f = DriverFixtures; private val r = RideFixtures
    private val source = object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() }
    private fun clock(scheduler: TestCoroutineScheduler): LocationClock = object : LocationClock {
        override fun elapsedNanos() = scheduler.currentTime * 1_000_000L
        override fun now() = f.time.plusMillis(scheduler.currentTime)
    }
    private fun completePosts(api: DriverFixtures.Api) =
        api.calls.count { it.method == "POST" && it.path.endsWith("/${f.booking}/complete") }
    private fun presenceChanges(api: DriverFixtures.Api) = api.calls.count { it.path.endsWith("/presence") }

    /** Returns null on success, otherwise a description of the violated invariant. */
    private fun lostReplyThenExplicitRetry(immediate: Boolean, separateStorage: Boolean, withShift: Boolean, realtime: Boolean,
        section: DriverSection, waitMillis: Long): String? {
        var outcome: String? = null
        runTest {
            Dispatchers.setMain(if (immediate) UnconfinedTestDispatcher(testScheduler) else StandardTestDispatcher(testScheduler))
            val models = mutableListOf<DriverViewModel>()
            try {
                val (repo, api) = f.repository()
                api.hasActive = true; api.activeBody = r.ride("IN_PROGRESS"); api.contactBody = r.contact()
                val store = DriverFixtures.Store()
                val storage = if (separateStorage) StandardTestDispatcher(testScheduler) else Dispatchers.Main
                val commands = DriverCommands(store, storage)
                val shift = if (withShift) DriverShift(repo, source, clock(testScheduler), commands, backgroundScope) else null
                val coordinator = if (!withShift && realtime)
                    DriverSessionCoordinator(repo, clock(testScheduler), backgroundScope, realtimeEnabled = true, jitter = { 0 }) else null
                val m = DriverViewModel(repo, commands, source, clock(testScheduler), shift = shift, sessionCoordinator = coordinator)
                    .also(models::add)
                m.section(DriverSection.ACTIVE); m.foreground(true, false, false); advanceTimeBy(1_000); runCurrent()
                api.lifecycleBody = r.completion()
                api.onMutation = { api.hasActive = false; throw AuthException(Failure.NETWORK) } // Committed, reply lost.
                m.submitRide(f.booking, DriverOperation.COMPLETE); advanceTimeBy(1_000); runCurrent()
                if (store.load()?.operation != DriverOperation.COMPLETE) { outcome = "intent not stored"; return@runTest }
                api.onMutation = null
                m.section(section); runCurrent()
                advanceTimeBy(waitMillis); runCurrent()
                var waited = 0
                while (!m.state.value.canRetryRecovery(f.account) && waited < 60_000) { advanceTimeBy(100); runCurrent(); waited += 100 }
                if (!m.state.value.canRetryRecovery(f.account)) { outcome = "retry never offered: ${m.state.value.failure}"; return@runTest }
                if (completePosts(api) != 1) { outcome = "automatic replay: posts=${completePosts(api)}"; return@runTest }
                if (store.load()?.operation != DriverOperation.COMPLETE) { outcome = "intent cleared without explicit retry"; return@runTest }
                m.retryPending(); runCurrent()
                advanceTimeBy(15_000); runCurrent()
                val posts = completePosts(api) - 1
                if (posts != 1 || store.load() != null || m.state.value.pending != null ||
                    m.state.value.completion?.bookingId != f.booking || presenceChanges(api) != 0)
                    outcome = "posts=$posts stored=${store.load()?.operation} pending=${m.state.value.pending?.operation} " +
                        "failure=${m.state.value.failure} busy=${m.state.value.busy} completion=${m.state.value.completion != null} " +
                        "presence=${presenceChanges(api)}"
                m.foreground(false, false, false)
                shift?.close()
            } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
        }
        return outcome
    }

    @Test fun lostCompleteReplyExplicitRetrySendsExactlyOnePostAcrossSchedulingAndTimings() {
        val failures = mutableListOf<String>()
        for (immediate in listOf(false, true)) for (separate in listOf(false, true)) for (shift in listOf(false, true))
            for (realtime in listOf(false, true)) for (section in listOf(DriverSection.ACTIVE, DriverSection.PROFILE)) {
                if (shift && realtime) continue // DriverShift owns its own coordinator.
                for (wait in listOf(0L, 300L, 1_000L, 2_500L, 4_900L, 5_000L, 5_100L, 7_000L, 9_900L, 10_000L, 12_000L)) {
                    val result = try { lostReplyThenExplicitRetry(immediate, separate, shift, realtime, section, wait) }
                        catch (error: Throwable) { "threw ${error.javaClass.simpleName}: ${error.message}" }
                    if (result != null) failures += "immediate=$immediate separateStorage=$separate shift=$shift " +
                        "realtime=$realtime $section wait=$wait -> $result"
                }
            }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun processDeathAfterServerCommitRestoresCompleteWithoutReplayAndRetrySettlesOnce() =
        restoredCompleteAfterProcessDeath(serverCommitted = true)

    @Test fun processDeathBeforeServerCommitRestoresCompleteWithoutReplayAndRetryCommitsOnce() =
        restoredCompleteAfterProcessDeath(serverCommitted = false)

    private fun restoredCompleteAfterProcessDeath(serverCommitted: Boolean) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val models = mutableListOf<DriverViewModel>()
        try {
            val (repo, api) = f.repository()
            api.activeBody = r.ride("IN_PROGRESS"); api.contactBody = r.contact(); api.lifecycleBody = r.completion()
            api.hasActive = !serverCommitted
            // Only the durable store survives the process: a new model and command owner start from it.
            val store = DriverFixtures.Store(); val intent = r.intent(DriverOperation.COMPLETE); store.value = intent
            val m = DriverViewModel(repo, DriverCommands(store, Dispatchers.Main), source, clock(testScheduler)).also(models::add)
            m.foreground(true, false, false); runCurrent()
            assertEquals(intent, m.state.value.pending)
            advanceTimeBy(60_000); runCurrent()
            // Reconciliation reads only: no automatic POST, no clearing, no presence change.
            assertEquals(0, api.calls.count { it.method == "POST" })
            assertEquals(intent, store.load())
            assertEquals(intent, m.state.value.pending)
            assertNull(m.state.value.completion)
            assertTrue(m.state.value.canRetryRecovery(f.account))
            api.onMutation = { api.hasActive = false }
            m.retryPending(); runCurrent(); advanceTimeBy(10_000); runCurrent()
            assertEquals(1, completePosts(api))
            assertEquals(1, api.calls.count { it.method == "POST" })
            assertNull(store.load()); assertNull(m.state.value.pending)
            assertEquals(f.booking, m.state.value.completion?.bookingId)
            assertEquals(0, presenceChanges(api))
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun networkFailureBeforeServerCommitKeepsCompleteDurableAndExplicitRetryCommitsOnce() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val models = mutableListOf<DriverViewModel>()
        try {
            val (repo, api) = f.repository()
            api.hasActive = true; api.activeBody = r.ride("IN_PROGRESS"); api.contactBody = r.contact(); api.lifecycleBody = r.completion()
            val store = DriverFixtures.Store()
            val m = DriverViewModel(repo, DriverCommands(store, Dispatchers.Main), source, clock(testScheduler)).also(models::add)
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
            api.onMutation = { throw AuthException(Failure.NETWORK) } // Not committed: the ride stays IN_PROGRESS.
            m.submitRide(f.booking, DriverOperation.COMPLETE); runCurrent()
            api.onMutation = null
            advanceTimeBy(30_000); runCurrent()
            assertEquals(1, completePosts(api))
            assertEquals(DriverOperation.COMPLETE, store.load()?.operation)
            assertEquals(DriverOperation.COMPLETE, m.state.value.pending?.operation)
            assertNull(m.state.value.completion)
            assertTrue(m.state.value.canRetryRecovery(f.account))
            api.onMutation = { api.hasActive = false }
            m.retryPending(); runCurrent(); advanceTimeBy(10_000); runCurrent()
            assertEquals(2, completePosts(api))
            assertNull(store.load()); assertNull(m.state.value.pending)
            assertEquals(f.booking, m.state.value.completion?.bookingId)
            assertEquals(0, presenceChanges(api))
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    /**
     * Device-confirmed cause (DRIVER-STATE-RECOVERY-01): the 15-minute access token expired exactly when the driver
     * confirmed the retry. Its pre-command readiness read got 401, the session rotated the token and replayed the
     * read, and the answer under the previous credential revision failed the command as STALE before any POST.
     */
    @Test fun explicitRetryWhoseReadRotatesTheAccessTokenStillSendsExactlyOnePost() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val models = mutableListOf<DriverViewModel>()
        try {
            val (repo, api) = f.repository()
            api.hasActive = true; api.activeBody = r.ride("IN_PROGRESS"); api.contactBody = r.contact(); api.lifecycleBody = r.completion()
            val store = DriverFixtures.Store()
            val m = DriverViewModel(repo, DriverCommands(store, Dispatchers.Main), source, clock(testScheduler)).also(models::add)
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); advanceTimeBy(1_000); runCurrent()
            api.onMutation = { api.hasActive = false; throw AuthException(Failure.NETWORK) } // Committed, reply lost.
            m.submitRide(f.booking, DriverOperation.COMPLETE); advanceTimeBy(1_000); runCurrent()
            assertEquals(DriverOperation.COMPLETE, store.load()?.operation)
            api.onMutation = null
            m.section(DriverSection.PROFILE); runCurrent()
            var waited = 0
            while (!m.state.value.canRetryRecovery(f.account) && waited < 60_000) { advanceTimeBy(100); runCurrent(); waited += 100 }
            assertTrue(m.state.value.canRetryRecovery(f.account))
            assertEquals(1, completePosts(api))
            var expired = true
            var refreshes = 0
            api.onRefresh = { refreshes++ }
            api.onRequest = { call ->
                if (expired && call.method == "GET" && call.path.endsWith("/readiness")) { expired = false; throw AuthException(Failure.UNAUTHORIZED) }
            }
            val revision = repo.auth.state.value.revision
            m.retryPending(); runCurrent(); advanceTimeBy(15_000); runCurrent()
            assertFalse(expired)
            assertEquals(1, refreshes)
            assertNotEquals(revision, repo.auth.state.value.revision)
            assertEquals(2, completePosts(api))
            assertNull(store.load()); assertNull(m.state.value.pending)
            assertEquals(f.booking, m.state.value.completion?.bookingId)
            assertEquals(0, presenceChanges(api))
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
}
