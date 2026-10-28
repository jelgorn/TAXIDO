package eu.taxido.mobile.feature.ride

import eu.taxido.mobile.feature.driver.ActiveBooking
import eu.taxido.mobile.feature.offers.DriverOperation
import java.time.Instant
import java.util.UUID

enum class RideStatus { ASSIGNED, ARRIVED, IN_PROGRESS }
data class RideStop(val position: Int, val kind: String, val latitude: Double, val longitude: Double) {
    override fun toString() = "RideStop[position=$position]"
}
data class ActiveRide(val bookingId: UUID, val status: RideStatus, val arrivedAt: Instant?, val startedAt: Instant?,
    val driverId: UUID, val vehicleId: UUID, val stops: List<RideStop>) {
    fun summary() = ActiveBooking(bookingId, status.name, arrivedAt, startedAt, driverId, vehicleId)
    override fun toString() = "ActiveRide[bookingId=$bookingId,status=$status]"
}
class CustomerContact(val bookingId: UUID, val name: String, val phoneNumber: String) {
    override fun toString() = "CustomerContact[redacted]"
}
data class CompletionView(val bookingId: UUID, val status: String, val arrivedAt: Instant, val startedAt: Instant,
    val completedAt: Instant, val driverId: UUID, val vehicleId: UUID, val completed: Boolean)
data class RideDecision(val ride: ActiveRide, val operation: DriverOperation)
