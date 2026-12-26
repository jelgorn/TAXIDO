package eu.taxido.mobile.core.navigation.google

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapColorScheme
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import eu.taxido.mobile.R
import eu.taxido.mobile.feature.ride.ActiveRide
import eu.taxido.mobile.feature.ride.scope
import com.google.android.libraries.navigation.ForceNightMode
import com.google.android.libraries.navigation.NavigationApi
import com.google.android.libraries.navigation.RoadSnappedLocationProvider
import com.google.android.libraries.navigation.NavigationView
import com.google.android.libraries.navigation.StylingOptions

/** Provider UI stays inside the platform adapter package. Never restored without conscious route start. */
@Composable
fun GoogleNavigationViewport(activity: ComponentActivity, modifier: Modifier = Modifier, browsing: Boolean = false, ride: ActiveRide? = null, contentBottom: Int = 0, contentRight: Int = 0, recenterToken: Int = 0, locationAllowed: Boolean = false, onLocationUnavailable: () -> Unit = {}) {
    val view = remember(activity, browsing) { NavigationView(activity) }
    val night = isSystemInDarkTheme()
    var stopMarkers by remember(view) { mutableStateOf<RideStopMarkers<Marker>?>(null) }
    DisposableEffect(view, activity, browsing) {
        var started = false
        var resumed = false
        var destroyed = false
        fun resume() {
            if (!started) { view.onStart(); started = true }
            if (!resumed) { view.onResume(); resumed = true }
        }
        fun pause() { if (resumed) { view.onPause(); resumed = false } }
        fun stop() { pause(); if (started) { view.onStop(); started = false } }
        fun destroy() {
            if (destroyed) return
            destroyed = true
            stopMarkers?.forget()
            stopMarkers = null
            stop()
            view.onDestroy()
        }
        view.onCreate(null)
        if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { view.onStart(); started = true }
        if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) resume()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> if (!started) { view.onStart(); started = true }
                Lifecycle.Event.ON_RESUME -> resume()
                Lifecycle.Event.ON_PAUSE -> pause()
                Lifecycle.Event.ON_STOP -> stop()
                Lifecycle.Event.ON_DESTROY -> destroy()
                else -> Unit
            }
        }
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        val callbacks = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) { if (!destroyed) view.onConfigurationChanged(newConfig) }
            override fun onLowMemory() { if (!destroyed) view.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE) }
            override fun onTrimMemory(level: Int) { if (!destroyed) view.onTrimMemory(level) }
        }
        // Forward the SDK save hook, but intentionally discard route UI after recreation/session change.
        val saveKey = if (browsing) "driver.map.viewport" else "mn01.navigation.viewport"
        activity.savedStateRegistry.registerSavedStateProvider(saveKey) { view.onSaveInstanceState(Bundle()); Bundle() }
        activity.registerComponentCallbacks(callbacks)
        activity.lifecycle.addObserver(observer)
        view.setNavigationUiEnabled(!browsing)
        if (!browsing) {
            view.setStylingOptions(guidanceStyle)
            view.setReportIncidentButtonEnabled(false)
        }
        view.getMapAsync { map ->
            if (!destroyed) {
                if (browsing) {
                    map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(48.1486, 17.1077), 12f))
                    map.uiSettings.isMyLocationButtonEnabled = true
                    stopMarkers = RideStopMarkers(
                        add = { pin -> map.addMarker(MarkerOptions().position(pin.position())
                            .icon(stopIcon(activity, pin.kind)).anchor(0.5f, 0.5f).title(stopTitle(pin.kind))) },
                        update = { marker, previous, next ->
                            if (previous.latitude != next.latitude || previous.longitude != next.longitude) marker.position = next.position()
                            if (previous.kind != next.kind) {
                                marker.setIcon(stopIcon(activity, next.kind))
                                marker.setAnchor(0.5f, 0.5f)
                                marker.title = stopTitle(next.kind)
                            }
                        },
                        remove = { it.remove() })
                } else if (activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    // Seen after a return to the app: the one request was not honoured and the map stayed on the whole
                    // world. It is asked again during the first seconds, unless the driver has taken the map.
                    var touched = false
                    map.setOnCameraMoveStartedListener { reason ->
                        if (reason == GoogleMap.OnCameraMoveStartedListener.REASON_GESTURE) touched = true
                    }
                    fun follow(again: Int) {
                        if (destroyed || touched) return
                        try {
                            if (again == FOLLOW_CHECKS || !map.isCameraFollowingMyLocation)
                                map.followMyLocation(GoogleMap.CameraPerspective.TILTED)
                        } catch (_: SecurityException) { onLocationUnavailable(); return }
                        if (again > 0) view.postDelayed({ follow(again - 1) }, 1_000L)
                    }
                    follow(FOLLOW_CHECKS)
                } else if (!browsing) onLocationUnavailable()
            }
        }
        onDispose {
            activity.lifecycle.removeObserver(observer)
            activity.unregisterComponentCallbacks(callbacks)
            activity.savedStateRegistry.unregisterSavedStateProvider(saveKey)
            destroy()
        }
    }
    DisposableEffect(view, browsing) {
        // The SDK asks for a layout while one is running and that request gets lost: the turn card then stays empty and
        // the arrival card sits at the top until something else causes a layout. What is still waiting is asked again,
        // a few times at most, so a child that is never laid out cannot keep the screen busy.
        var asked = 0
        val missed = ViewTreeObserver.OnPreDrawListener {
            if (!view.waitsForLayout()) asked = 0
            else if (!view.isLayoutRequested && asked < 10) { asked++; view.post { view.requestLayout() } }
            true
        }
        // On the window: a view that left it has another observer, and the listener would keep the whole map alive.
        val window = activity.window.decorView
        if (!browsing) window.viewTreeObserver.addOnPreDrawListener(missed)
        onDispose { window.viewTreeObserver.removeOnPreDrawListener(missed) }
    }
    DisposableEffect(view, night, browsing) {
        var disposed = false
        // Guidance follows the app's own light or dark theme, not the time of day.
        view.setForceNightMode(if (night) ForceNightMode.FORCE_NIGHT else ForceNightMode.FORCE_DAY)
        view.getMapAsync { map ->
            if (!disposed) map.mapColorScheme = if (night) MapColorScheme.DARK else MapColorScheme.LIGHT
        }
        onDispose { disposed = true }
    }
    val markers = stopMarkers
    LaunchedEffect(markers, ride?.scope, ride?.stops) {
        // The view may have been destroyed since this recomposition.
        if (markers === stopMarkers) markers?.render(ride)
    }
    DisposableEffect(view, contentBottom, contentRight, browsing) {
        var disposed = false
        // Guidance needs it too: without it the car and the arrival card sit underneath the ride panel.
        view.getMapAsync { map ->
            if (!disposed) {
                val top = if (browsing) (96 * activity.resources.displayMetrics.density).toInt() else 0
                val padding = mapViewportPadding(view.width, view.height, top, contentRight, contentBottom)
                map.setPadding(0, padding.top, padding.right, padding.bottom)
            }
        }
        onDispose { disposed = true }
    }
    val owner = remember(view) { mutableStateOf<DriverPosition?>(null) }
    DisposableEffect(view, locationAllowed, browsing) {
        var disposed = false
        var position: DriverPosition? = null
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) position?.listen() else if (event == Lifecycle.Event.ON_PAUSE) position?.stop()
        }
        view.getMapAsync { map ->
            map.uiSettings.isMyLocationButtonEnabled = false // the app's own recenter button is the only one
            // Browsing: the vehicle replaces the provider's dot. Guidance: the SDK's indicator stays until the
            // vehicle can stand on the road-snapped position, and comes back whenever the vehicle cannot.
            @Suppress("MissingPermission")
            if (locationAllowed) map.isMyLocationEnabled = !browsing
            if (!disposed && locationAllowed) {
                val own = if (browsing) DriverPosition(activity) else roadSnapped(activity)?.let { roads ->
                    var ours = false
                    DriverPosition(activity, roads) { shown ->
                        if (!disposed && shown != ours) {
                            ours = shown
                            @Suppress("MissingPermission")
                            map.isMyLocationEnabled = !shown
                        }
                    }
                }
                position = own
                owner.value = own
                own?.attach(map)
                activity.lifecycle.addObserver(observer)
            }
        }
        onDispose { disposed = true; activity.lifecycle.removeObserver(observer); position?.remove(); owner.value = null }
    }
    DisposableEffect(view, locationAllowed, recenterToken, browsing) {
        var disposed = false
        if (browsing && locationAllowed) view.getMapAsync { if (!disposed) owner.value?.centre(animate = recenterToken > 0) }
        onDispose { disposed = true }
    }
    // Browsing and guidance each have their own map view; without the key the destroyed one would stay on screen, black.
    key(view) { AndroidView(factory = { view }, modifier = modifier) }
}

private const val FOLLOW_CHECKS = 10

private fun View.waitsForLayout(): Boolean = visibility != View.GONE &&
    (isLayoutRequested || this is ViewGroup && (0 until childCount).any { getChildAt(it).waitsForLayout() })

private fun roadSnapped(activity: ComponentActivity): RoadSnappedLocationProvider? =
    try { NavigationApi.getRoadSnappedLocationProvider(activity.application) } catch (_: RuntimeException) { null }

// TAXIDO black and yellow instead of the provider's green and blue header.
private val guidanceStyle = StylingOptions()
    .primaryDayModeThemeColor(0xFF111111.toInt()).secondaryDayModeThemeColor(0xFF262626.toInt())
    .primaryNightModeThemeColor(0xFF111111.toInt()).secondaryNightModeThemeColor(0xFF262626.toInt())
    .headerLargeManeuverIconColor(0xFFFFD200.toInt()).headerSmallManeuverIconColor(0xFFFFD200.toInt())
    .headerInstructionsTextColor(0xFFFFFFFF.toInt()).headerNextStepTextColor(0xFFFFFFFF.toInt())
    .headerDistanceValueTextColor(0xFFFFD200.toInt()).headerDistanceUnitsTextColor(0xFFFFFFFF.toInt())
    .headerGuidanceRecommendedLaneColor(0xFFFFD200.toInt())

// The pickup ring is centred on the place; the destination needle touches it with its tip (51 of 52).
private fun StopPin.position() = LatLng(latitude, longitude)
private fun stopIcon(activity: ComponentActivity, kind: String) =
    BitmapDescriptorFactory.fromBitmap(stopMarker(activity, kind == "PICKUP"))
private fun stopTitle(kind: String) = when (kind) {
    "PICKUP" -> "Vyzdvihnutie"
    else -> "Cieľ"
}

private fun stopMarker(activity: ComponentActivity, pickup: Boolean): android.graphics.Bitmap {
    val drawable = requireNotNull(activity.getDrawable(if (pickup) R.drawable.pickup_marker else R.drawable.dropoff_marker))
    val bitmap = android.graphics.Bitmap.createBitmap(drawable.intrinsicWidth, drawable.intrinsicHeight, android.graphics.Bitmap.Config.ARGB_8888)
    drawable.setBounds(0, 0, bitmap.width, bitmap.height)
    drawable.draw(android.graphics.Canvas(bitmap))
    return bitmap
}
