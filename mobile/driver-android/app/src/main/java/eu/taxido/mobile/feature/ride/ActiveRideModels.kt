package eu.taxido.mobile.feature.ride

import eu.taxido.mobile.feature.driver.ActiveBooking
import eu.taxido.mobile.feature.offers.DriverOperation
import java.time.Instant
import java.util.UUID

enum class RideStatus { ASSIGNED, ARRIVED, IN_PROGRESS }
data class RideStop(val position: Int, val kind: String, val latitude: Double, val longitude: Double,
    val name: String? = null, val formattedAddress: String? = null) {
    fun address() = formattedAddress ?: name ?: "$latitude°, $longitude°"
    override fun toString() = "RideStop[position=$position]"
}
data class ActiveRide(val bookingId: UUID, val status: RideStatus, val arrivedAt: Instant?, val startedAt: Instant?,
    val driverId: UUID, val vehicleId: UUID, val stops: List<RideStop>, val trip: RideTrip? = null,
    val routeExpiresAt: Instant? = null) {
    fun withoutExpiredRoute(now: Instant) = if (routeExpiresAt?.isAfter(now) == false)
        copy(stops = emptyList(), trip = null, routeExpiresAt = null) else this
    fun summary() = ActiveBooking(bookingId, status.name, arrivedAt, startedAt, driverId, vehicleId)
    override fun toString() = "ActiveRide[bookingId=$bookingId,status=$status]"
}
data class RideTrip(val distanceMeters: java.math.BigDecimal?, val durationSeconds: java.math.BigDecimal?)
internal data class RideScope(val bookingId: UUID, val driverId: UUID, val vehicleId: UUID)
internal val ActiveRide.scope get() = RideScope(bookingId, driverId, vehicleId)
internal val ActiveBooking.scope get() = RideScope(bookingId, driverId, vehicleId)

class CustomerContact(val bookingId: UUID, val name: String, val phoneNumber: String) {
    override fun toString() = "CustomerContact[redacted]"
}
data class CompletionView(val bookingId: UUID, val status: String, val arrivedAt: Instant, val startedAt: Instant,
    val completedAt: Instant, val driverId: UUID, val vehicleId: UUID, val completed: Boolean)
enum class AbortReason(val label: String) {
    DRIVER_UNAVAILABLE("Nemôžem pokračovať"),
    VEHICLE_BREAKDOWN("Porucha vozidla"),
    SAFETY_INCIDENT("Bezpečnostný dôvod")
}
data class AbortView(val bookingId: UUID, val driverId: UUID, val vehicleId: UUID,
    val reason: AbortReason, val abortedAt: Instant)
data class RideDecision(val ride: ActiveRide, val operation: DriverOperation)
