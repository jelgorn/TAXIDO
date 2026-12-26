package eu.taxido.mobile.core.navigation.google

import android.app.Activity
import android.os.Handler
import android.os.Looper
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.common.ConnectionResult
import com.google.android.libraries.navigation.*
import eu.taxido.mobile.core.navigation.*

/** The only Navigator owner. Constructing this adapter does not initialize Google or calculate routes. */
class GoogleDriverNavigationEngine(activity: Activity, override val configured: Boolean) : DriverNavigationEngine {
    companion object {
        // Google getNavigator cannot be cancelled. Never race a second Activity against a late singleton callback.
        private var pendingInitialization = false
    }
    private val main = Handler(Looper.getMainLooper())
    private val activityRef = java.lang.ref.WeakReference(activity)
    private var navigator: Navigator? = null
    private var generation = 0L
    private var waypoints: List<Pair<Waypoint, Int>> = emptyList()
    private var arrival: Navigator.ArrivalListener? = null
    private var progress: Navigator.RemainingTimeOrDistanceChangedListener? = null
    private var rerouting: Navigator.ReroutingListener? = null
    private var routeChanged: Navigator.RouteChangedListener? = null
    private fun dispatch(block: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block) }

    override fun initialize(onStatus: (NavigationStatus) -> Unit) {
        if (!configured) { onStatus(NavigationStatus.NOT_CONFIGURED); return }
        val activity = activityRef.get()?.takeUnless { it.isFinishing || it.isDestroyed }
            ?: run { onStatus(NavigationStatus.UNAVAILABLE); return }
        if (pendingInitialization) { onStatus(NavigationStatus.UNAVAILABLE); return }
        if (GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(activity) != ConnectionResult.SUCCESS) {
            onStatus(NavigationStatus.UNAVAILABLE); return
        }
        val expected = generation
        pendingInitialization = true
        try {
            if (!NavigationApi.areTermsAccepted(activity.application)) onStatus(NavigationStatus.TERMS_REQUIRED)
            // Default check remains ENABLED; Google owns the unmodified consent and safety dialog.
            NavigationApi.getNavigator(activity, object : NavigationApi.NavigatorListener {
                override fun onNavigatorReady(value: Navigator) = dispatch {
                    pendingInitialization = false
                    if (expected != generation) { release(value); return@dispatch }
                    navigator = value
                    try {
                        value.setTaskRemovedBehavior(Navigator.TaskRemovedBehavior.QUIT_SERVICE)
                        value.setHeadsUpNotificationEnabled(false) // Foreground-only policy; guidance is suspended on Activity pause.
                        onStatus(NavigationStatus.READY)
                    } catch (_: RuntimeException) { cleanup(); onStatus(NavigationStatus.UNAVAILABLE) }
                }
                override fun onError(errorCode: Int) = dispatch {
                    pendingInitialization = false
                    if (expected == generation) onStatus(when (errorCode) {
                        NavigationApi.ErrorCode.TERMS_NOT_ACCEPTED -> NavigationStatus.PAUSED
                        NavigationApi.ErrorCode.LOCATION_PERMISSION_MISSING -> NavigationStatus.LOCATION_UNAVAILABLE
                        NavigationApi.ErrorCode.NETWORK_ERROR -> NavigationStatus.NETWORK_UNAVAILABLE
                        else -> NavigationStatus.UNAVAILABLE
                    })
                }
            })
        } catch (_: RuntimeException) { pendingInitialization = false; onStatus(NavigationStatus.UNAVAILABLE) }
    }
    override fun prepareRoute(plan: NavigationPlan, onResult: (NavigationStatus) -> Unit) {
        val value = navigator ?: run { onResult(NavigationStatus.UNAVAILABLE); return }
        val expected = generation
        waypoints = plan.stops.map { stop -> Waypoint.Builder().setLatLng(stop.latitude, stop.longitude)
            .setTitle("${stop.kind} ${stop.position + 1}").build() to stop.position }
        val callback = RouteDescriptionLoadCallback { description -> dispatch {
            if (expected == generation) onResult(when (description.routeStatus) {
                Navigator.RouteStatus.OK -> NavigationStatus.ROUTE_READY
                Navigator.RouteStatus.NO_ROUTE_FOUND -> NavigationStatus.NO_ROUTE
                Navigator.RouteStatus.NETWORK_ERROR -> NavigationStatus.NETWORK_UNAVAILABLE
                Navigator.RouteStatus.QUOTA_CHECK_FAILED -> NavigationStatus.QUOTA_EXCEEDED
                Navigator.RouteStatus.LOCATION_DISABLED, Navigator.RouteStatus.LOCATION_UNKNOWN -> NavigationStatus.LOCATION_UNAVAILABLE
                Navigator.RouteStatus.ROUTE_CANCELED -> NavigationStatus.STOPPED
                Navigator.RouteStatus.ROUTING_TIMEOUT -> NavigationStatus.TIMEOUT
                else -> NavigationStatus.FAILED
            })
        } }
        if (waypoints.size == 1) value.setDestination(waypoints.single().first, callback)
        else value.setDestinations(waypoints.map { it.first }, callback)
    }
    override fun listen(onArrival: (Int) -> Unit, onProgress: (Int, Int) -> Unit, onRerouting: (Boolean) -> Unit) {
        val value = requireNotNull(navigator)
        val expected = generation
        arrival = Navigator.ArrivalListener { event -> dispatch {
            if (expected == generation) waypoints.firstOrNull { it.first == event.waypoint }?.let { onArrival(it.second) }
        } }.also(value::addArrivalListener)
        progress = Navigator.RemainingTimeOrDistanceChangedListener { dispatch {
            if (expected == generation) value.currentTimeAndDistance?.let { onProgress(it.meters, it.seconds) }
        } }.also { value.addRemainingTimeOrDistanceChangedListener(1, 1, it) }
        rerouting = Navigator.ReroutingListener { dispatch { if (expected == generation) onRerouting(true) } }.also(value::addReroutingListener)
        routeChanged = Navigator.RouteChangedListener { dispatch { if (expected == generation) onRerouting(false) } }.also(value::addRouteChangedListener)
    }
    override fun startGuidance() { navigator?.startGuidance() }
    override fun stopGuidance() { navigator?.stopGuidance() }
    override fun mute(value: Boolean) {
        navigator?.setAudioGuidanceSettings(AudioGuidanceSettings.Builder().setGuidanceMode(
            if (value) AudioGuidanceSettings.GuidanceMode.SILENT else AudioGuidanceSettings.GuidanceMode.VOICE_ALERTS_AND_GUIDANCE)
            // The SDK refuses to build the settings without a volume.
            .setVolumeLevel(AudioGuidanceSettings.VolumeLevel.NORMAL).build())
    }
    override fun cleanup() {
        generation++
        navigator?.let { value ->
            runCatching { arrival?.let(value::removeArrivalListener) }
            runCatching { progress?.let(value::removeRemainingTimeOrDistanceChangedListener) }
            runCatching { rerouting?.let(value::removeReroutingListener) }
            runCatching { routeChanged?.let(value::removeRouteChangedListener) }
            release(value)
        }
        navigator = null; arrival = null; progress = null; rerouting = null; routeChanged = null; waypoints = emptyList()
    }
    private fun release(value: Navigator) {
        runCatching { value.stopGuidance() }
        runCatching { value.clearDestinations() }
        runCatching { value.cleanup() }
    }
}
