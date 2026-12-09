package eu.taxido.customer.feature.route

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID
import kotlinx.serialization.json.*

enum class VehicleCategory { ECONOMY, BUSINESS, FIRST_CLASS, XX7 }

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
    val attributions: List<String> = emptyList(), val formattedAddress: String? = null, val placeId: String? = null) {
    override fun toString() = "RoutePoint[redacted]"
}
data class Via(val id: String = UUID.randomUUID().toString(), val point: RoutePoint? = null)
data class RouteEntry(val id: String, val title: String, val point: RoutePoint?)

/** Memory-only: no SavedStateHandle, persistence, GPS history or other-account restoration. */
data class RouteDraft(
    val pickup: RoutePoint? = null, val dropoff: RoutePoint? = null, val stops: List<Via> = emptyList(),
    val vehicleCategory: VehicleCategory = VehicleCategory.ECONOMY, val revision: Long = 0,
    val quoteReference: UUID? = null,
) {
    fun entries() = listOf(RouteEntry("pickup", "Miesto nástupu", pickup)) +
        stops.mapIndexed { index, via -> RouteEntry(via.id, "Zastávka ${index + 1}", via.point) } +
        RouteEntry("dropoff", "Cieľ jazdy", dropoff)
    fun error(): String? {
        if (stops.size > 8) return "Povolených je najviac 8 zastávok."
        if (entries().any { it.point?.googlePlace == true }) return "Pre výpočet ceny vyberte bod na mape alebo použite polohu zariadenia."
        val points = entries().map { it.point?.coordinates ?: return "Vyberte a potvrďte všetky body trasy." }
        if (points.zipWithNext().any { (a, b) -> a == b }) return "Dva susedné body musia byť odlišné."
        return null
    }
    fun point(id: String, value: RoutePoint?): RouteDraft = when {
        entries().firstOrNull { it.id == id }?.point == value -> return this
        id == "pickup" -> copy(pickup = value)
        id == "dropoff" -> copy(dropoff = value)
        stops.any { it.id == id } -> copy(stops = stops.map { if (it.id == id) it.copy(point = value) else it })
        else -> return this
    }.changed()
    fun add(): RouteDraft = if (stops.size >= 8) this else copy(stops = stops + Via()).changed()
    fun remove(id: String) = if (stops.none { it.id == id }) this else copy(stops = stops.filterNot { it.id == id }).changed()
    fun move(id: String, offset: Int): RouteDraft {
        val index = stops.indexOfFirst { it.id == id }
        if (index < 0 || offset !in listOf(-1, 1) || index + offset !in stops.indices) return this
        val next = stops.toMutableList(); val via = next.removeAt(index); next.add(index + offset, via)
        return copy(stops = next).changed()
    }
    fun category(value: VehicleCategory) = if (value == vehicleCategory) this else copy(vehicleCategory = value).changed()
    private fun changed() = copy(revision = revision + 1, quoteReference = null)
    fun request(): String {
        require(error() == null)
        return buildJsonObject {
            put("pickup", requireNotNull(pickup).coordinates.json()); put("dropoff", requireNotNull(dropoff).coordinates.json())
            put("stops", JsonArray(stops.map { requireNotNull(it.point).coordinates.json() }))
            put("serviceType", "TAXI"); put("vehicleCategory", vehicleCategory.name)
            if (entries().any { it.point?.googlePlace == true }) put("labels", buildJsonArray {
                for (entry in entries()) add(buildJsonObject {
                    entry.point?.takeIf { it.googlePlace }?.let {
                        put("source", "PLACES")
                        if (it.label.length in 1..200 && it.label.isNotBlank() && it.label.none(Char::isISOControl)) put("name", it.label)
                        it.formattedAddress?.takeIf { value -> value.length in 1..500 && value.isNotBlank() && value.none(Char::isISOControl) }?.let { put("formattedAddress", it) }
                        it.placeId?.takeIf { value -> value.length in 1..300 && value.isNotBlank() && value.none(Char::isISOControl) }?.let { put("placeId", it) }
                    }
                })
            })
        }.toString()
    }
    override fun toString() = "RouteDraft[revision=$revision]"
}
