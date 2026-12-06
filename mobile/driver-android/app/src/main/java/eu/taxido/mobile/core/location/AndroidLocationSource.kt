package eu.taxido.mobile.core.location

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.Build
import android.os.SystemClock
import android.util.Log
import eu.taxido.mobile.BuildConfig
import java.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

class AndroidLocationClock : LocationClock {
    override fun now(): Instant = Instant.now()
    override fun elapsedNanos() = SystemClock.elapsedRealtimeNanos()
}

class AndroidLocationSource(private val context: Context, private val intervalMillis: Long = 5000) : ForegroundLocationSource {
    init { require(intervalMillis in 5000..10000) }
    override fun events() = locationEvents(null)
    override fun events(intervalMillis: StateFlow<Long>) = locationEvents(intervalMillis)

    private fun locationEvents(intervals: StateFlow<Long>?) = callbackFlow<LocationEvent> {
        val manager = context.getSystemService(LocationManager::class.java)
        fun fineGranted() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        fun permitted() = fineGranted() || (intervals == null &&
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED)
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (BuildConfig.DEBUG) Log.d("TaxidoLocation", "event=CALLBACK provider=${location.provider?.takeIf { it in setOf("gps", "network", "passive", "fused") } ?: "other"} fixNs=${location.elapsedRealtimeNanos} callbackNs=${SystemClock.elapsedRealtimeNanos()} observedAt=${Instant.ofEpochMilli(location.time)} accuracy=${if (location.hasAccuracy()) location.accuracy else -1f} mock=${location.isFromMockProvider}")
                if (!permitted()) { trySend(LocationEvent.Status(LocationStatus.DENIED)); close(); return }
                if (!location.hasAccuracy() && intervals == null) { trySend(LocationEvent.Status(LocationStatus.INVALID)); return }
                val heading = location.bearing.toDouble().takeIf {
                    location.hasBearing() && location.hasBearingAccuracy() && location.bearingAccuracyDegrees <= 25f &&
                        location.hasSpeed() && location.speed >= 2f && it.isFinite() && it in 0.0..360.0
                }
                val speed = location.speed.toDouble().takeIf {
                    intervals != null && location.hasSpeed() && location.hasSpeedAccuracy() &&
                        location.speedAccuracyMetersPerSecond in 0f..1.5f
                }
                val accuracy = if (location.hasAccuracy()) location.accuracy.toDouble() else 0.0
                trySend(LocationEvent.Sample(LocationSample(location.latitude, location.longitude, accuracy,
                    Instant.ofEpochMilli(location.time), location.elapsedRealtimeNanos, heading, speed)))
            }
            override fun onProviderDisabled(provider: String) {
                if (!manager.isProviderEnabled(LocationManager.GPS_PROVIDER) && !manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                    trySend(LocationEvent.Status(LocationStatus.DISABLED))
            }
            override fun onProviderEnabled(provider: String) { trySend(LocationEvent.Status(LocationStatus.SEARCHING)) }
        }
        val ops = context.getSystemService(AppOpsManager::class.java)
        val permissionWatcher = AppOpsManager.OnOpChangedListener { _, packageName ->
            if (packageName == context.packageName && !permitted()) {
                manager.removeUpdates(listener)
                trySend(LocationEvent.Status(LocationStatus.DENIED)); close()
            }
        }
        var intervalUpdates: Job? = null
        try {
            if (!permitted()) { trySend(LocationEvent.Status(LocationStatus.DENIED)); close() }
            else {
                ops.startWatchingMode(AppOpsManager.OPSTR_COARSE_LOCATION, context.packageName, permissionWatcher)
                ops.startWatchingMode(AppOpsManager.OPSTR_FINE_LOCATION, context.packageName, permissionWatcher)
                val fine = fineGranted()
                val providers = listOfNotNull(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER.takeIf { fine })
                    .filter { manager.allProviders.contains(it) }
                val enabled = if (Build.VERSION.SDK_INT >= 28) manager.isLocationEnabled
                    else manager.allProviders.any { manager.isProviderEnabled(it) }
                if (providers.isEmpty()) trySend(LocationEvent.Status(if (enabled) LocationStatus.UNAVAILABLE else LocationStatus.DISABLED))
                else {
                    // Register even when disabled so a provider enabled in Settings can recover in-place.
                    fun register(interval: Long) {
                        providers.forEach { manager.requestLocationUpdates(it, interval, 0f, listener, Looper.getMainLooper()) }
                    }
                    var registeredInterval = intervals?.value ?: intervalMillis
                    register(registeredInterval)
                    if (BuildConfig.DEBUG) Log.d("TaxidoLocation", "event=REGISTER atNs=${SystemClock.elapsedRealtimeNanos()} providers=${providers.joinToString(",")}")
                    if (providers.none { manager.isProviderEnabled(it) }) trySend(LocationEvent.Status(LocationStatus.DISABLED))
                    if (intervals != null) intervalUpdates = launch {
                        intervals.collect { next ->
                            if (next != registeredInterval) {
                                try {
                                    if (!permitted()) throw SecurityException()
                                    register(next)
                                    registeredInterval = next
                                } catch (_: SecurityException) {
                                    trySend(LocationEvent.Status(LocationStatus.DENIED)); close()
                                } catch (_: IllegalArgumentException) {
                                    trySend(LocationEvent.Status(LocationStatus.UNAVAILABLE)); close()
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: SecurityException) { trySend(LocationEvent.Status(LocationStatus.DENIED)); close() }
        catch (_: IllegalArgumentException) { trySend(LocationEvent.Status(LocationStatus.UNAVAILABLE)); close() }
        awaitClose {
            intervalUpdates?.cancel()
            manager.removeUpdates(listener); ops.stopWatchingMode(permissionWatcher)
            if (BuildConfig.DEBUG) Log.d("TaxidoLocation", "event=UNREGISTER atNs=${SystemClock.elapsedRealtimeNanos()}")
        }
    }
}
