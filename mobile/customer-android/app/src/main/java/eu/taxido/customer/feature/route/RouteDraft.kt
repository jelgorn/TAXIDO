package eu.taxido.customer.feature.route

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID
import kotlinx.serialization.json.*

enum class VehicleCategory { ECONOMY, BUSINESS, FIRST_CLASS, XXL }

@ConsistentCopyVisibility
data class Coordinates private constructor(val latitude: BigDecimal, val longitude: BigDecimal) {
    companion object {
        fun parse(latitude: String, longitude: String): Coordinates? = try {
            fun value(text: String, limit: Int): BigDecimal {
                require(text.length in 1..32 && text.matches(Regex("-?[0-9]{1,3}(\\.[0-9]{1,7})?")))
                return text.toBigDecimal().stripTrailingZeros().also { require(it.abs() <= limit.toBigDecimal()) }
            }
            Coordinates(value(latitude, 90), value(longitude, 180))
        } catch (_: IllegalArgumentException) { null }
        fun from(latitude: Double, longitude: Double): Coordinates? {
            if (!latitude.isFinite() || !longitude.isFinite() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
            return parse(BigDecimal.valueOf(latitude).setScale(7, RoundingMode.HALF_UP).toPlainString(),
                BigDecimal.valueOf(longitude).setScale(7, RoundingMode.HALF_UP).toPlainString())
        }
    }
    fun json() = buildJsonObject { put("latitude", JsonPrimitive(latitude)); put("longitude", JsonPrimitive(longitude)) }
    override fun toString() = "Coordinates[redacted]"
}

data class RoutePoint(val coordinates: Coordinates, val label: String, val googlePlace: Boolean = false,
    val attributions: List<String> = emptyList(), val formattedAddress: String? = null, val placeId: String? = null, val source: String = "UNKNOWN") {
    override fun toString() = "RoutePoint[redacted]"
}
data class RouteEntry(val id: String, val title: String, val point: RoutePoint?)

/** Memory-only: no SavedStateHandle, persistence, GPS history or other-account restoration. */
data class RouteDraft(
    val pickup: RoutePoint? = null, val dropoff: RoutePoint? = null,
    val vehicleCategory: VehicleCategory = VehicleCategory.ECONOMY, val revision: Long = 0,
    val quoteReference: UUID? = null,
) {
    /** A ride is exactly one transfer from A to B: no intermediate stops exist in the product. */
    fun entries() = listOf(RouteEntry("pickup", "Miesto nástupu", pickup), RouteEntry("dropoff", "Cieľ jazdy", dropoff))
    fun error(): String? {
        if (entries().any { it.point?.let { point -> point.googlePlace && point.placeId.isNullOrBlank() } == true })
            return "Vyberte miesto z výsledkov vyhľadávania, bod na mape alebo polohu zariadenia."
        val points = entries().map { it.point?.coordinates ?: return "Vyberte a potvrďte všetky body trasy." }
        if (points.zipWithNext().any { (a, b) -> a == b }) return "Dva susedné body musia byť odlišné."
        return null
    }
    fun point(id: String, value: RoutePoint?): RouteDraft = when {
        entries().firstOrNull { it.id == id }?.point == value -> return this
        id == "pickup" -> copy(pickup = value)
        id == "dropoff" -> copy(dropoff = value)
        else -> return this
    }.changed()
    /** Public estimate request for the confirmed A-to-B route; labels carry provenance only, never names or addresses. */
    fun rideOptionsRequest(): eu.taxido.customer.feature.rideoptions.RideOptionsRequest? {
        val from = pickup?.coordinates ?: return null; val to = dropoff?.coordinates ?: return null
        if (error() != null) return null
        val labels = runCatching {
            listOf(pickup, dropoff).map { point ->
                requireNotNull(point)
                eu.taxido.customer.feature.rideoptions.RideOptionsLabel(if (point.googlePlace) "PLACES" else point.source,
                    if (point.googlePlace) point.placeId else null)
            }
        }.getOrNull()
        return runCatching { eu.taxido.customer.feature.rideoptions.RideOptionsRequest(from, to, labels) }.getOrNull()
    }
    /** Reverses the two ends of the transfer. */
    fun swap(): RouteDraft = if (pickup == dropoff) this else copy(pickup = dropoff, dropoff = pickup).changed()
    fun category(value: VehicleCategory) = if (value == vehicleCategory) this else copy(vehicleCategory = value).changed()
    private fun changed() = copy(revision = revision + 1, quoteReference = null)
    /** [offerToken] names the estimate of this same route, so the server prices the category without another route lookup. */
    fun request(offerToken: String? = null): String {
        require(error() == null)
        return buildJsonObject {
            put("pickup", requireNotNull(pickup).coordinates.json()); put("dropoff", requireNotNull(dropoff).coordinates.json())
            put("serviceType", "TAXI"); put("vehicleCategory", vehicleCategory.name)
            if (offerToken != null) put("offerToken", offerToken)
            put("labels",buildJsonArray {
                for (entry in entries()) {
                    val point = requireNotNull(entry.point)
                    add(buildJsonObject {
                        put("source", if (point.googlePlace) "PLACES" else point.source)
                        if (point.googlePlace) put("placeId", requireNotNull(point.placeId))
                    })
                }
            })
        }.toString()
    }
    override fun toString() = "RouteDraft[revision=$revision]"
}
