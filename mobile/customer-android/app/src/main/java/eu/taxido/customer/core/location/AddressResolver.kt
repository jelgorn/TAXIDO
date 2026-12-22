package eu.taxido.customer.core.location

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import eu.taxido.customer.feature.route.Coordinates
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Presentation only: a readable name for a chosen point. It never moves or replaces the coordinates. */
fun interface AddressResolver {
    suspend fun address(point: Coordinates): String?
}

/** Platform geocoder: no extra API key, endpoint or billed Google web service. */
class AndroidAddressResolver(private val context: Context) : AddressResolver {
    override suspend fun address(point: Coordinates): String? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.forLanguageTag("sk-SK"))
        val latitude = point.latitude.toDouble(); val longitude = point.longitude.toDouble()
        val result: Address? = try {
            if (Build.VERSION.SDK_INT >= 33) suspendCancellableCoroutine { continuation ->
                geocoder.getFromLocation(latitude, longitude, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) { if (continuation.isActive) continuation.resume(addresses.firstOrNull()) }
                    override fun onError(errorMessage: String?) { if (continuation.isActive) continuation.resume(null) }
                })
            } else withContext(Dispatchers.IO) { @Suppress("DEPRECATION") geocoder.getFromLocation(latitude, longitude, 1)?.firstOrNull() }
        } catch (_: java.io.IOException) { null } catch (_: IllegalArgumentException) { null }
        return result?.getAddressLine(0)?.trim()?.takeIf { it.isNotEmpty() }?.take(200)
    }
}
