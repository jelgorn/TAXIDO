package eu.taxido.mobile.feature.driver

import java.time.Instant
import java.util.UUID

enum class Approval { PENDING, APPROVED, REJECTED, SUSPENDED }
enum class VehicleCategory { ECONOMY, BUSINESS, FIRST_CLASS, XX7 }
data class DriverView(val driverId: UUID, val accountId: UUID, val approvalStatus: Approval, val online: Boolean,
    val approvedAt: Instant?, val createdAt: Instant, val updatedAt: Instant, val displayName: String? = null,
    val hasPhoto: Boolean = false, val ratingAverage: java.math.BigDecimal? = null, val ratingCount: Long? = null) {
    override fun toString() = "DriverView[redacted]"
}
data class VehicleView(val vehicleId: UUID, val registrationNumber: String, val brand: String, val model: String,
    val passengerCapacity: Int, val category: VehicleCategory, val approvalStatus: Approval, val active: Boolean,
    val createdAt: Instant, val updatedAt: Instant)
data class AssignedVehicleView(val assignmentId: UUID, val vehicle: VehicleView, val assignedAt: Instant, val endedAt: Instant?)
// Exact stops and customer contact are intentionally not retained by I21.
data class ActiveBooking(val bookingId: UUID, val status: String, val arrivedAt: Instant?, val startedAt: Instant?,
    val driverId: UUID, val vehicleId: UUID)
