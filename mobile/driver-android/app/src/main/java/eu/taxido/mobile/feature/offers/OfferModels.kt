package eu.taxido.mobile.feature.offers

import eu.taxido.mobile.feature.driver.VehicleCategory
import java.time.Instant
import java.util.UUID

enum class OfferStatus { OFFERED, ACCEPTED, DECLINED, EXPIRED, REVOKED }
data class AreaPoint(val position: Int, val kind: String, val latitude: Double, val longitude: Double)
data class OfferView(val offerId: UUID, val bookingId: UUID, val vehicleId: UUID, val status: OfferStatus,
    val effectiveStatus: OfferStatus, val actionable: Boolean, val createdAt: Instant, val expiresAt: Instant,
    val respondedAt: Instant?, val reasonCode: String?, val unavailabilityReason: String?, val vehicleCategory: VehicleCategory,
    val routePrecision: String, val routePreview: List<AreaPoint>)
data class OfferPage(val items: List<OfferView>, val page: Int, val size: Int, val hasNext: Boolean)
data class AcceptanceView(val bookingId: UUID, val acceptedOfferId: UUID, val status: String, val driverId: UUID,
    val vehicleId: UUID, val confirmedAt: Instant)
