package eu.taxido.mobile.core.location

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** A point the server sent without a readable name. Presentation only: it never moves or replaces coordinates. */
data class UnnamedPoint(val latitude: Double, val longitude: Double)

fun interface PlaceNames {
    /** [areaOnly] names the neighbourhood of an approximate offer point, never a street or a house. */
    suspend fun name(point: UnnamedPoint, areaOnly: Boolean): String?
}

/** Absent in previews and tests, so neither ever calls a geocoder. */
val LocalPlaceNames = staticCompositionLocalOf<PlaceNames?> { null }

@Composable
fun placeName(point: UnnamedPoint?, fallback: String, areaOnly: Boolean = false): String {
    val names = LocalPlaceNames.current
    val name by produceState<String?>(null, names, point, areaOnly) {
        value = null
        if (names != null && point != null) value = names.name(point, areaOnly)
    }
    return name ?: fallback
}

/** Platform geocoder: no extra API key, endpoint or billed Google web service. */
class AndroidPlaceNames(private val context: Context) : PlaceNames {
    override suspend fun name(point: UnnamedPoint, areaOnly: Boolean): String? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.forLanguageTag("sk-SK"))
        val result: Address? = try {
            if (Build.VERSION.SDK_INT >= 33) suspendCancellableCoroutine { continuation ->
                geocoder.getFromLocation(point.latitude, point.longitude, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) { if (continuation.isActive) continuation.resume(addresses.firstOrNull()) }
                    override fun onError(errorMessage: String?) { if (continuation.isActive) continuation.resume(null) }
                })
            } else withContext(Dispatchers.IO) { @Suppress("DEPRECATION") geocoder.getFromLocation(point.latitude, point.longitude, 1)?.firstOrNull() }
        } catch (_: java.io.IOException) { null } catch (_: IllegalArgumentException) { null }
        return result?.let {
            if (areaOnly) areaName(it.subLocality, it.locality)
            else streetName(it.thoroughfare, it.subThoroughfare ?: it.featureName, it.locality)
        }
    }
}

internal fun areaName(district: String?, city: String?): String? =
    listOfNotNull(district?.trim()?.takeIf { it.isNotEmpty() && it != city }, city?.trim()?.takeIf { it.isNotEmpty() })
        .joinToString(", ").ifEmpty { null }?.take(200)

/** "Street number, City". Without a street only the city is certain enough to show. */
internal fun streetName(street: String?, number: String?, city: String?): String? {
    val line = street?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { listOfNotNull(it, number?.takeIf { n -> n.isNotBlank() && n != it }).joinToString(" ") }
    return listOfNotNull(line, city?.trim()?.takeIf { it.isNotEmpty() }).joinToString(", ").ifEmpty { null }?.take(200)
}
