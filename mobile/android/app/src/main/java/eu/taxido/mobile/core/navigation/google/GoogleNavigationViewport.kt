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
import com.google.android.gms.maps.GoogleMap
import com.google.android.libraries.navigation.NavigationView

/** Provider UI stays inside the platform adapter package. Never restored without conscious route start. */
@Composable
fun GoogleNavigationViewport(activity: ComponentActivity, modifier: Modifier = Modifier, onLocationUnavailable: () -> Unit = {}) {
    val view = remember(activity) { NavigationView(activity) }
    DisposableEffect(view, activity) {
        var started = false
        var resumed = false
        var destroyed = false
        fun resume() {
            if (!started) { view.onStart(); started = true }
            if (!resumed) { view.onResume(); resumed = true }
        }
        fun pause() { if (resumed) { view.onPause(); resumed = false } }
        fun stop() { pause(); if (started) { view.onStop(); started = false } }
        fun destroy() { if (!destroyed) { stop(); view.onDestroy(); destroyed = true } }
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
        val saveKey = "mn01.navigation.viewport"
        activity.savedStateRegistry.registerSavedStateProvider(saveKey) { view.onSaveInstanceState(Bundle()); Bundle() }
        activity.registerComponentCallbacks(callbacks)
        activity.lifecycle.addObserver(observer)
        view.setNavigationUiEnabled(true)
        view.getMapAsync { map ->
            if (!destroyed) {
                if (activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    try { map.followMyLocation(GoogleMap.CameraPerspective.TILTED) }
                    catch (_: SecurityException) { onLocationUnavailable() }
                } else onLocationUnavailable()
            }
        }
        onDispose {
            activity.lifecycle.removeObserver(observer)
            activity.unregisterComponentCallbacks(callbacks)
            activity.savedStateRegistry.unregisterSavedStateProvider(saveKey)
            destroy()
        }
    }
    AndroidView(factory = { view }, modifier = modifier)
}
