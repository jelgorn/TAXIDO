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
    private var verifiedUntil = 0L
    private var lastSnapshotGeneration = 0L
    var routeRequests = 0
        private set
    var destinationsRequested = 0
        private set

    fun reconcile(plan: NavigationPlan?) {
        val current = state.value.plan ?: return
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
        stop()
        environment()?.let { stop(it); return }
        val expected = token
        lastSnapshotGeneration = plan.snapshotGeneration
        verifiedUntil = elapsedMillis() + 15_000
        mutable.value = NavigationState(NavigationStatus.INITIALIZING, plan)
        watch = scope.launch {
            while (isActive) {
                delay(1000)
                if (!sessionValid(plan) || elapsedMillis() >= verifiedUntil) { stop(); break }
                environment()?.let { stop(it) }
            }
        }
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
    private fun timeout(expected: Long) {
        deadline?.cancel()
        deadline = scope.launch { delay(30_000); if (current(expected)) stop(NavigationStatus.TIMEOUT) }
    }
    private fun current(expected: Long): Boolean {
        if (token != expected || state.value.plan == null) return false
        if (!sessionValid(requireNotNull(state.value.plan)) || elapsedMillis() >= verifiedUntil) { stop(); return false }
        return true
    }
    private fun arrival(expected: Long, position: Int) {
        val s = state.value
        if (!current(expected) || s.status != NavigationStatus.GUIDING || position != s.target?.position) return
        if (!provider { engine.stopGuidance() }) return
        mutable.value = s.copy(status = NavigationStatus.ARRIVED_AT_WAYPOINT, meters = null, seconds = null, rerouting = false)
    }
    fun advanceWaypoint() {
        val s = state.value
        if (!current(token) || s.status != NavigationStatus.ARRIVED_AT_WAYPOINT || s.waypointIndex >= (s.plan?.stops?.lastIndex ?: 0)) return
        if (!provider {
            engine.advanceWaypoint() // Only the explicit VIA button invokes continueToNextDestination.
            engine.startGuidance()
        }) return
        mutable.value = s.copy(status = NavigationStatus.GUIDING, waypointIndex = s.waypointIndex + 1)
    }
    fun mute() {
        if (state.value.status !in setOf(NavigationStatus.GUIDING, NavigationStatus.ARRIVED_AT_WAYPOINT)) return
        val value = !state.value.muted
        if (provider { engine.mute(value) }) mutable.value = state.value.copy(muted = value)
    }
    private fun provider(block: () -> Unit): Boolean = try { block(); true }
        catch (_: RuntimeException) { stop(NavigationStatus.FAILED); false }
    fun stop(status: NavigationStatus = NavigationStatus.STOPPED) {
        token++; deadline?.cancel(); deadline = null; watch?.cancel(); watch = null
        try { engine.cleanup() } catch (_: RuntimeException) { /* Cleanup failure cannot restore the previous owner. */ }
        mutable.value = NavigationState(if (engine.configured) status else NavigationStatus.NOT_CONFIGURED)
    }
}
