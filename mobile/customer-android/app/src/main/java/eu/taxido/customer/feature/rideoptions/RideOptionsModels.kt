package eu.taxido.customer.feature.rideoptions

import eu.taxido.customer.feature.route.Coordinates
import eu.taxido.customer.feature.route.VehicleCategory
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * Typed model of the existing public contract POST /api/v1/public/ride-options
 * (backend: PublicRideOptionsFilter / PublicRideOptionsService.Result). Nothing here is bookable:
 * the response is an estimate with acceptanceGuaranteed=false. Binding offers come only from POST /api/v1/quotes.
 */

/** Server enum PublicAvailability.State. UNPRICED additionally means "no price" for that category. */
enum class RideAvailability { UNPRICED, SERVICE_NOT_READY, NO_NEARBY_DRIVER, CANDIDATE_DETECTED, AVAILABILITY_UNKNOWN }

/** Point provenance as accepted by backend PlaceLabel (name/address are never sent from the app). */
class RideOptionsLabel(val source: String, val placeId: String? = null) {
    init {
        require(source in setOf("PLACES", "MAP", "GPS", "MANUAL", "UNKNOWN"))
        require(placeId == null || (source == "PLACES" && placeId.length <= 300 && placeId.matches(Regex("[A-Za-z0-9_-]+"))))
    }
    override fun toString() = "RideOptionsLabel[redacted]"
}

/**
 * Request body of the public endpoint. The backend rejects unknown properties, so serviceType and vehicleCategory
 * (which belong only to /api/v1/quotes) must never appear here. [labels] is either null (omitted) or one per point.
 */
class RideOptionsRequest(val pickup: Coordinates, val dropoff: Coordinates,
    val labels: List<RideOptionsLabel>? = null) {
    init {
        val points = listOf(pickup, dropoff) // A ride is a single transfer from A to B.
        require(pickup != dropoff)
        require(labels == null || labels.size == points.size)
    }

    /** Throws IllegalArgumentException when the body would exceed the backend limit of 4096 bytes. */
    fun json(): String {
        val body = buildJsonObject {
            put("pickup", pickup.json())
            put("dropoff", dropoff.json())
            if (labels != null) put("labels", buildJsonArray {
                labels.forEach { label ->
                    add(buildJsonObject {
                        put("source", JsonPrimitive(label.source))
                        if (label.placeId != null) put("placeId", JsonPrimitive(label.placeId))
                    })
                }
            })
        }.toString()
        require(body.toByteArray(Charsets.UTF_8).size <= MAX_BODY_BYTES)
        return body
    }

    override fun toString() = "RideOptionsRequest[redacted]"

    companion object { const val MAX_BODY_BYTES = 4096 }
}

/** One of exactly four categories. Priced iff [grossTotal] is present; the price is an estimate. */
class RideOptionEstimate(val category: VehicleCategory, val grossTotal: BigDecimal?, val currency: String?,
    val availability: RideAvailability) {
    init {
        require((grossTotal == null) == (availability == RideAvailability.UNPRICED))
        require((grossTotal == null) == (currency == null))
        require(grossTotal == null || grossTotal.signum() > 0)
    }
    val priced: Boolean get() = grossTotal != null
    override fun toString() = "RideOptionEstimate[redacted]"
}

/** Route summary of the single server-side route computation shared by all four categories. */
class RideRouteSummary(val distanceMeters: BigDecimal, val durationSeconds: BigDecimal, val provider: String,
    val road: List<Coordinates>?, val operationalPoints: List<Coordinates>?) {
    /** Google Routes attribution applies when the provider id starts with google_ (same rule as QuoteView). */
    val googleRoute: Boolean get() = provider.startsWith("google_")
    override fun toString() = "RideRouteSummary[redacted]"
}

class RideOptionsEstimate(val calculatedAt: Instant, val expiresAt: Instant, val route: RideRouteSummary,
    val options: List<RideOptionEstimate>) {
    init {
        require(expiresAt.isAfter(calculatedAt))
        require(options.map { it.category }.toSet() == VehicleCategory.entries.toSet() && options.size == VehicleCategory.entries.size)
    }
    /** Server-declared estimate lifetime (default PT90S, at most PT120S). */
    val lifetime: Duration get() = Duration.between(calculatedAt, expiresAt)
    fun option(category: VehicleCategory): RideOptionEstimate = options.first { it.category == category }
    override fun toString() = "RideOptionsEstimate[redacted]"
}

/**
 * An estimate together with the moment it arrived. Validity follows the server expiresAt, additionally capped by the
 * server-declared lifetime counted from arrival (as the web client does), so a slightly late response never extends it.
 */
class RideEstimateSnapshot(val estimate: RideOptionsEstimate, val receivedAt: Instant) {
    val validUntil: Instant = minOf(estimate.expiresAt, receivedAt.plus(estimate.lifetime))
    fun expired(now: Instant): Boolean = !now.isBefore(validUntil)
    override fun toString() = "RideEstimateSnapshot[redacted]"
}
