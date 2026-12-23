package eu.taxido.mobile.feature.offers

import eu.taxido.mobile.feature.driver.VehicleCategory
import java.time.Duration
import java.time.Instant
import java.util.UUID

enum class OfferStatus { OFFERED, ACCEPTED, DECLINED, EXPIRED, REVOKED }
data class AreaPoint(val position: Int, val kind: String, val latitude: Double, val longitude: Double)
data class OfferTripEstimate(val durationMinutes: Int, val distanceKilometers: Int)
data class OfferPayment(val amount: java.math.BigDecimal, val currency: String, val method: String)
data class OfferView(val offerId: UUID, val bookingId: UUID, val vehicleId: UUID, val status: OfferStatus,
    val effectiveStatus: OfferStatus, val actionable: Boolean, val createdAt: Instant, val expiresAt: Instant,
    val respondedAt: Instant?, val reasonCode: String?, val unavailabilityReason: String?, val vehicleCategory: VehicleCategory,
    val routePrecision: String, val routePreview: List<AreaPoint>, val serverNow: Instant? = null,
    val requestStartedNanos: Long = 0, val actionDeadlineNanos: Long = Long.MAX_VALUE,
    val tripEstimate: OfferTripEstimate? = null, val payment: OfferPayment? = null) {
    val terminal get() = status != OfferStatus.OFFERED || effectiveStatus == OfferStatus.EXPIRED ||
        effectiveStatus == OfferStatus.REVOKED && unavailabilityReason == "BOOKING_NOT_READY"

    fun remaining(now: Instant, elapsedNanos: Long): Duration =
        if (serverNow == null) Duration.between(now, expiresAt)
        else Duration.between(serverNow, expiresAt).minusNanos(elapsedNanos - requestStartedNanos)

    fun canRespond(now: Instant, elapsedNanos: Long): Boolean =
        actionable && elapsedNanos < actionDeadlineNanos && remaining(now, elapsedNanos) > Duration.ZERO

    fun canDecline(now: Instant, elapsedNanos: Long): Boolean = canRespond(now, elapsedNanos) ||
        status == OfferStatus.OFFERED && effectiveStatus == OfferStatus.OFFERED &&
        unavailabilityReason == "GPS_UNAVAILABLE" && elapsedNanos < actionDeadlineNanos &&
        remaining(now, elapsedNanos) > Duration.ZERO
}
data class OfferPage(val items: List<OfferView>, val page: Int, val size: Int, val hasNext: Boolean)
data class AcceptanceView(val bookingId: UUID, val acceptedOfferId: UUID, val status: String, val driverId: UUID,
    val vehicleId: UUID, val confirmedAt: Instant)
