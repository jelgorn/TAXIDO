package eu.taxido.mobile.core.navigation

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** One state machine. No repository, command writer, contact storage or dispatch location source. */
class DriverNavigationOwner(private val engine: DriverNavigationEngine, private val scope: CoroutineScope,
    private val sessionValid: (NavigationPlan) -> Boolean, private val elapsedMillis: () -> Long,
    private val environment: () -> NavigationStatus? = { null }) {
    private val mutable = MutableStateFlow(NavigationState(if (engine.configured) NavigationStatus.STOPPED else NavigationStatus.NOT_CONFIGURED))
    val state = mutable.asStateFlow()
    private var token = 0L
    private var deadline: Job? = null
    private var watch: Job? = null
    /** Guidance set aside by [suspend]; its destination stays in the provider, so continuing buys no second route. */
    private var held: NavigationState? = null
    private var verifiedUntil = 0L
    private var lastSnapshotGeneration = 0L
    var routeRequests = 0
        private set
    var destinationsRequested = 0
        private set

    fun reconcile(plan: NavigationPlan?) {
        val current = state.value.plan ?: held?.plan ?: return
        if (plan == null || !current.sameRoute(plan) || !sessionValid(current)) stop()
        else if (plan.snapshotGeneration > lastSnapshotGeneration) {
            lastSnapshotGeneration = plan.snapshotGeneration
            verifiedUntil = elapsedMillis() + 15_000
        }
    }
    fun start(plan: NavigationPlan) {
        if (!sessionValid(plan)) { stop(); return }
        if (!engine.configured) { stop(NavigationStatus.NOT_CONFIGURED); return }
        if (state.value.plan?.sameRoute(plan) == true) return // Refresh/recomposition never purchases a route.
        val paused = held?.takeIf { it.plan?.sameRoute(plan) == true && environment() == null }
        if (paused != null) { resume(paused, plan); return }
        stop()
        environment()?.let { stop(it); return }
        val expected = token
        lastSnapshotGeneration = plan.snapshotGeneration
        verifiedUntil = elapsedMillis() + 15_000
        mutable.value = NavigationState(NavigationStatus.INITIALIZING, plan)
        watch(plan)
        timeout(expected)
        provider { engine.initialize callback@{ status ->
            if (!current(expected)) return@callback
            if (status == NavigationStatus.READY && state.value.status !in setOf(NavigationStatus.INITIALIZING, NavigationStatus.TERMS_REQUIRED)) return@callback
            provider {
            when (status) {
                NavigationStatus.TERMS_REQUIRED -> { mutable.value = state.value.copy(status = status) }
                NavigationStatus.READY -> {
                    mutable.value = state.value.copy(status = NavigationStatus.READY)
                    engine.mute(false)
                    engine.listen({ position -> arrival(expected, position) }, { meters, seconds ->
                        if (current(expected) && state.value.status == NavigationStatus.GUIDING && meters >= 0 && seconds >= 0)
                            mutable.value = state.value.copy(meters = meters, seconds = seconds)
                    }, { rerouting ->
                        if (current(expected) && state.value.status == NavigationStatus.GUIDING)
                            mutable.value = state.value.copy(rerouting = rerouting, meters = null, seconds = null)
                    })
                    mutable.value = state.value.copy(status = NavigationStatus.ROUTE_LOADING)
                    routeRequests++; destinationsRequested += plan.stops.size
                    timeout(expected)
                    engine.prepareRoute(plan) { result -> provider {
                        if (current(expected) && state.value.status == NavigationStatus.ROUTE_LOADING) {
                            deadline?.cancel()
                            if (result == NavigationStatus.ROUTE_READY) {
                                mutable.value = state.value.copy(status = result)
                                engine.startGuidance()
                                mutable.value = state.value.copy(status = NavigationStatus.GUIDING)
                            } else stop(result)
                        }
                    } }
                }
                else -> stop(status)
            }
        } } }
    }
    private fun watch(plan: NavigationPlan) {
        watch?.cancel()
        watch = scope.launch {
            while (isActive) {
                delay(1000)
                if (!sessionValid(plan) || leaseExpired()) { stop(); break }
                environment()?.let { stop(it) }
            }
        }
    }
    /**
     * Silences running guidance while the app is in the background or a command is in flight. The provider bills every new
     * destination, so the same leg continues with the one it already has; anything else, or [HOLD_MILLIS], releases it.
     */
    fun suspend() {
        val current = state.value
        val plan = current.plan ?: return
        if (current.status != NavigationStatus.GUIDING && current.status != NavigationStatus.ARRIVED_AT_WAYPOINT) { stop(); return }
        if (!provider { engine.stopGuidance() }) return
        held = current
        mutable.value = NavigationState(NavigationStatus.STOPPED)
        val until = elapsedMillis() + HOLD_MILLIS
        watch?.cancel()
        watch = scope.launch {
            while (isActive) {
                delay(1000)
                if (!sessionValid(plan) || elapsedMillis() >= until) { stop(); break }
            }
        }
    }
    private fun resume(paused: NavigationState, plan: NavigationPlan) {
        held = null
        lastSnapshotGeneration = plan.snapshotGeneration
        verifiedUntil = elapsedMillis() + 15_000
        mutable.value = paused.copy(plan = plan, meters = null, seconds = null, rerouting = false)
        watch(plan)
        if (paused.status == NavigationStatus.GUIDING) provider { engine.startGuidance() }
    }
    // The lease guards preparing a route from a stale ride. Guidance that already runs outlives an outage; the next
    // verified snapshot reconciles it.
    private fun leaseExpired() = elapsedMillis() >= verifiedUntil &&
        state.value.status != NavigationStatus.GUIDING && state.value.status != NavigationStatus.ARRIVED_AT_WAYPOINT
    private fun timeout(expected: Long) {
        deadline?.cancel()
        deadline = scope.launch { delay(30_000); if (current(expected)) stop(NavigationStatus.TIMEOUT) }
    }
    private fun current(expected: Long): Boolean {
        if (token != expected || state.value.plan == null) return false
        if (!sessionValid(requireNotNull(state.value.plan)) || leaseExpired()) { stop(); return false }
        return true
    }
    private fun arrival(expected: Long, position: Int) {
        val s = state.value
        if (!current(expected) || s.status != NavigationStatus.GUIDING || position != s.target?.position) return
        if (!provider { engine.stopGuidance() }) return
        mutable.value = s.copy(status = NavigationStatus.ARRIVED_AT_WAYPOINT, meters = null, seconds = null, rerouting = false)
    }
    fun mute() {
        if (state.value.status !in setOf(NavigationStatus.GUIDING, NavigationStatus.ARRIVED_AT_WAYPOINT)) return
        val value = !state.value.muted
        if (provider { engine.mute(value) }) mutable.value = state.value.copy(muted = value)
    }
    private fun provider(block: () -> Unit): Boolean = try { block(); true }
        catch (_: RuntimeException) { stop(NavigationStatus.FAILED); false }
    fun stop(status: NavigationStatus = NavigationStatus.STOPPED) {
        token++; held = null; deadline?.cancel(); deadline = null; watch?.cancel(); watch = null
        try { engine.cleanup() } catch (_: RuntimeException) { /* Cleanup failure cannot restore the previous owner. */ }
        mutable.value = NavigationState(if (engine.configured) status else NavigationStatus.NOT_CONFIGURED)
    }

    private companion object { const val HOLD_MILLIS = 600_000L }
}
