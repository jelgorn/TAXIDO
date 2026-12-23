package eu.taxido.customer.core.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import eu.taxido.customer.feature.route.Coordinates
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

enum class LocationFailure { DENIED, DISABLED, TIMEOUT, UNAVAILABLE, STALE }
class LocationException(val reason: LocationFailure) : Exception(reason.name)
data class LocationFix(val coordinates: Coordinates, val approximate: Boolean, val accuracyMeters: Float, val ageMillis: Long) {
    fun valid() = ageMillis in 0..60_000 && accuracyMeters.isFinite() && accuracyMeters > 0 && accuracyMeters <= if (approximate) 5000f else 200f
    override fun toString() = "LocationFix[redacted]"
}
interface CustomerLocationProvider { suspend fun current(): LocationFix }

/** One foreground, explicitly requested sample. No updates, upload, service or history. */
class AndroidCustomerLocationProvider(private val context: Context) : CustomerLocationProvider {
    override suspend fun current(): LocationFix {
        val precise = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!precise && !coarse) throw LocationException(LocationFailure.DENIED)
        val manager = context.getSystemService(LocationManager::class.java) ?: throw LocationException(LocationFailure.UNAVAILABLE)
        if (!LocationManagerCompat.isLocationEnabled(manager)) throw LocationException(LocationFailure.DISABLED)
        val provider = when {
            precise && manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> throw LocationException(LocationFailure.UNAVAILABLE)
        }
        return suspendCancellableCoroutine { continuation ->
            val cancellation = CancellationSignal()
            continuation.invokeOnCancellation { cancellation.cancel() }
            try {
                LocationManagerCompat.getCurrentLocation(manager, provider, cancellation, ContextCompat.getMainExecutor(context)) { location ->
                    if (!continuation.isActive) return@getCurrentLocation
                    val point = location?.let { Coordinates.from(it.latitude, it.longitude) }
                    if (location == null || point == null) continuation.resumeWithException(LocationException(LocationFailure.UNAVAILABLE))
                    else {
                        val fix = LocationFix(point, !precise, location.accuracy, (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000)
                        if (fix.valid()) continuation.resume(fix) else continuation.resumeWithException(LocationException(LocationFailure.STALE))
                    }
                }
            } catch (_: SecurityException) { continuation.resumeWithException(LocationException(LocationFailure.DENIED)) }
            catch (_: IllegalArgumentException) { continuation.resumeWithException(LocationException(LocationFailure.UNAVAILABLE)) }
        }
    }
}

/** The platform's cached position, only to aim the camera while the fresh sample is on its way. Never stored or sent. */
fun lastKnownPosition(context: Context): Pair<Coordinates, Boolean>? {
    val precise = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    if (!precise && !coarse) return null
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    val newest = try { manager.getProviders(true).mapNotNull(manager::getLastKnownLocation).maxByOrNull { it.elapsedRealtimeNanos } }
        catch (_: SecurityException) { null } ?: return null
    return Coordinates.from(newest.latitude, newest.longitude)?.let { it to !precise }
}
