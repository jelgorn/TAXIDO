package eu.taxido.customer

import eu.taxido.customer.feature.rideoptions.*
import eu.taxido.customer.feature.route.Coordinates
import eu.taxido.customer.feature.route.VehicleCategory
import java.math.BigDecimal
import java.time.Instant

internal val rideNow: Instant = Instant.parse("2026-12-21T10:00:00Z")
internal fun ridePoint(latitude: String, longitude: String) = requireNotNull(Coordinates.parse(latitude, longitude))
internal val ridePickup = ridePoint("48.1486", "17.1077")
internal val rideDropoff = ridePoint("48.1700", "17.2000")

/** Mirrors PublicRideOptionsService.Result as Jackson serialises it (nulls present for UNPRICED). */
internal fun rideOptionsBody(
    calculatedAt: Instant = rideNow, expiresAt: Instant = rideNow.plusSeconds(90),
    categories: String = """
      {"category":"ECONOMY","grossTotal":8.90,"currency":"EUR","availability":"SERVICE_NOT_READY"},
      {"category":"BUSINESS","grossTotal":12.40,"currency":"EUR","availability":"NO_NEARBY_DRIVER"},
      {"category":"FIRST_CLASS","grossTotal":null,"currency":null,"availability":"UNPRICED"},
      {"category":"XXL","grossTotal":14.2,"currency":"EUR","availability":"AVAILABILITY_UNKNOWN"}""",
    route: String = """{"distanceMeters":12000.5,"durationSeconds":900,"provider":"google_routes","encodedPolyline":null}""",
    guaranteed: String = "false", offerToken: String? = null,
) = """{"calculatedAt":"$calculatedAt","expiresAt":"$expiresAt","route":$route,"categories":[$categories],"acceptanceGuaranteed":$guaranteed${offerToken?.let { ",\"offerToken\":\"$it\"" } ?: ""}}"""

internal fun estimateOf(vararg gross: Pair<VehicleCategory, String?>, availability: RideAvailability = RideAvailability.AVAILABILITY_UNKNOWN,
    calculatedAt: Instant = rideNow, expiresAt: Instant = rideNow.plusSeconds(90)): RideOptionsEstimate {
    val prices = gross.toMap()
    return RideOptionsEstimate(calculatedAt, expiresAt,
        RideRouteSummary(BigDecimal("12000.5"), BigDecimal("900"), "google_routes", null, null),
        VehicleCategory.entries.map { category ->
            val price = prices[category]
            if (price == null) RideOptionEstimate(category, null, null, RideAvailability.UNPRICED)
            else RideOptionEstimate(category, BigDecimal(price), "EUR", availability)
        })
}

internal fun snapshotOf(estimate: RideOptionsEstimate = estimateOf(VehicleCategory.ECONOMY to "8.90", VehicleCategory.BUSINESS to "12.40",
    VehicleCategory.XXL to "14.20")) = RideEstimateSnapshot(estimate)
