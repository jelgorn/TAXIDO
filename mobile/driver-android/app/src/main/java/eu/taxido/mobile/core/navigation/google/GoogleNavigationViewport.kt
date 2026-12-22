package eu.taxido.mobile.core.navigation.google

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import eu.taxido.mobile.R
import eu.taxido.mobile.feature.ride.ActiveRide
import eu.taxido.mobile.feature.ride.scope
import com.google.android.libraries.navigation.NavigationView

/** Provider UI stays inside the platform adapter package. Never restored without conscious route start. */
@Composable
fun GoogleNavigationViewport(activity: ComponentActivity, modifier: Modifier = Modifier, browsing: Boolean = false, ride: ActiveRide? = null, contentBottom: Int = 0, contentRight: Int = 0, recenterToken: Int = 0, locationAllowed: Boolean = false, onLocationUnavailable: () -> Unit = {}) {
    val view = remember(activity, browsing) { NavigationView(activity) }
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
                                marker.title = stopTitle(next.kind)
                            }
                        },
                        remove = { it.remove() })
                } else if (activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    try { map.followMyLocation(GoogleMap.CameraPerspective.TILTED) }
                    catch (_: SecurityException) { onLocationUnavailable() }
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
    val markers = stopMarkers
    LaunchedEffect(markers, ride?.scope, ride?.stops) {
        // The view may have been destroyed since this recomposition.
        if (markers === stopMarkers) markers?.render(ride)
    }
    DisposableEffect(view, contentBottom, contentRight, browsing) {
        var disposed = false
        if (browsing) view.getMapAsync { map ->
            if (!disposed) {
                val padding = mapViewportPadding(view.width, view.height, (96 * activity.resources.displayMetrics.density).toInt(), contentRight, contentBottom)
                map.setPadding(0, padding.top, padding.right, padding.bottom)
            }
        }
        onDispose { disposed = true }
    }
    DisposableEffect(view, locationAllowed, recenterToken, browsing) {
        var disposed = false
        if (browsing) view.getMapAsync { map ->
            if (!disposed) {
                try {
                    map.isMyLocationEnabled = locationAllowed
                    map.uiSettings.isMyLocationButtonEnabled = false // the app's own recenter button is the only one
                    // followMyLocation enables navigation UI; browsing must stay independent of Navigator.
                    if (locationAllowed) {
                        var dragged = false
                        map.setOnCameraMoveStartedListener { reason ->
                            if (reason == GoogleMap.OnCameraMoveStartedListener.REASON_GESTURE) dragged = true
                        }
                        fun centre(latitude: Double, longitude: Double, animate: Boolean) {
                            val target = CameraUpdateFactory.newLatLngZoom(LatLng(latitude, longitude), 15f)
                            if (animate && android.animation.ValueAnimator.areAnimatorsEnabled()) map.animateCamera(target, 600, null)
                            else map.moveCamera(target)
                        }
                        // The SDK getter throws NullPointerException, instead of returning null, before its first fix.
                        @Suppress("DEPRECATION")
                        val current = runCatching { map.myLocation }.getOrNull()
                        // Open where the driver is straight away; the platform's cached position is only a camera hint.
                        val known = current ?: lastKnownLocation(activity)
                        if (known != null) centre(known.latitude, known.longitude, animate = recenterToken > 0)
                        if (current == null) {
                            // The Navigation SDK may call this from its location thread, where map calls throw.
                            @Suppress("DEPRECATION")
                            map.setOnMyLocationChangeListener { first ->
                                view.post {
                                    if (disposed) return@post
                                    disposed = true // one-shot
                                    @Suppress("DEPRECATION")
                                    map.setOnMyLocationChangeListener(null)
                                    if (!dragged) centre(first.latitude, first.longitude, animate = true)
                                }
                            }
                        }
                    }
                } catch (_: SecurityException) { onLocationUnavailable() }
            }
        }
        onDispose { disposed = true; if (browsing) view.getMapAsync { map -> @Suppress("DEPRECATION") map.setOnMyLocationChangeListener(null) } }
    }
    AndroidView(factory = { view }, modifier = modifier)
}

private fun lastKnownLocation(activity: ComponentActivity): android.location.Location? = try {
    activity.getSystemService(android.location.LocationManager::class.java)?.let { manager ->
        manager.getProviders(true).mapNotNull(manager::getLastKnownLocation).maxByOrNull { it.elapsedRealtimeNanos }
    }
} catch (_: SecurityException) { null }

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
