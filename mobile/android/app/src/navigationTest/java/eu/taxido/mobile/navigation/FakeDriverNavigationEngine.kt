package eu.taxido.mobile.navigation

import eu.taxido.mobile.core.navigation.*

/** Test APK/JVM source only. Never selected by runtime configuration. */
class FakeDriverNavigationEngine(override val configured: Boolean = true) : DriverNavigationEngine {
    var initResult = NavigationStatus.READY
    var routeResult = NavigationStatus.ROUTE_READY
    var deferInit = false
    var deferRoute = false
    var initializeCallback: ((NavigationStatus) -> Unit)? = null
    var routeCallback: ((NavigationStatus) -> Unit)? = null
    var arrival: ((Int) -> Unit)? = null
    var progress: ((Int, Int) -> Unit)? = null
    var rerouting: ((Boolean) -> Unit)? = null
    var plan: NavigationPlan? = null
    var requests = 0
    var starts = 0
    var stops = 0
    var advances = 0
    var cleanups = 0
    var muted = false
    override fun initialize(onStatus: (NavigationStatus) -> Unit) {
        initializeCallback = onStatus
        if (!deferInit) onStatus(initResult)
    }
    override fun prepareRoute(plan: NavigationPlan, onResult: (NavigationStatus) -> Unit) {
        this.plan = plan; requests++; routeCallback = onResult
        if (!deferRoute) onResult(routeResult)
    }
    override fun listen(onArrival: (Int) -> Unit, onProgress: (Int, Int) -> Unit, onRerouting: (Boolean) -> Unit) {
        arrival = onArrival; progress = onProgress; rerouting = onRerouting
    }
    override fun startGuidance() { starts++ }
    override fun stopGuidance() { stops++ }
    override fun advanceWaypoint() { advances++ }
    override fun mute(value: Boolean) { muted = value }
    override fun cleanup() { cleanups++; stops++; plan = null }
}
