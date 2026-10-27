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
import java.time.Instant
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow

class AndroidLocationClock : LocationClock {
    override fun now(): Instant = Instant.now()
    override fun elapsedNanos() = SystemClock.elapsedRealtimeNanos()
}

class AndroidLocationSource(private val context: Context, private val intervalMillis: Long = 5000) : ForegroundLocationSource {
    init { require(intervalMillis in 5000..10000) }
    override fun events() = callbackFlow {
        val manager = context.getSystemService(LocationManager::class.java)
        fun permitted() = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!permitted()) { trySend(LocationEvent.Status(LocationStatus.DENIED)); close(); return }
                if (!location.hasAccuracy()) { trySend(LocationEvent.Status(LocationStatus.INVALID)); return }
                trySend(LocationEvent.Sample(LocationSample(location.latitude, location.longitude, location.accuracy.toDouble(),
                    Instant.ofEpochMilli(location.time), location.elapsedRealtimeNanos)))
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
        try {
            if (!permitted()) { trySend(LocationEvent.Status(LocationStatus.DENIED)); close() }
            else {
                ops.startWatchingMode(AppOpsManager.OPSTR_COARSE_LOCATION, context.packageName, permissionWatcher)
                ops.startWatchingMode(AppOpsManager.OPSTR_FINE_LOCATION, context.packageName, permissionWatcher)
                val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                val providers = listOfNotNull(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER.takeIf { fine })
                    .filter { manager.allProviders.contains(it) }
                val enabled = if (Build.VERSION.SDK_INT >= 28) manager.isLocationEnabled
                    else manager.allProviders.any { manager.isProviderEnabled(it) }
                if (providers.isEmpty()) trySend(LocationEvent.Status(if (enabled) LocationStatus.UNAVAILABLE else LocationStatus.DISABLED))
                else {
                    // Register even when disabled so a provider enabled in Settings can recover in-place.
                    providers.forEach { manager.requestLocationUpdates(it, intervalMillis, 0f, listener, Looper.getMainLooper()) }
                    if (providers.none { manager.isProviderEnabled(it) }) trySend(LocationEvent.Status(LocationStatus.DISABLED))
                }
            }
        } catch (_: SecurityException) { trySend(LocationEvent.Status(LocationStatus.DENIED)); close() }
        catch (_: IllegalArgumentException) { trySend(LocationEvent.Status(LocationStatus.UNAVAILABLE)); close() }
        awaitClose { manager.removeUpdates(listener); ops.stopWatchingMode(permissionWatcher) }
    }
}
