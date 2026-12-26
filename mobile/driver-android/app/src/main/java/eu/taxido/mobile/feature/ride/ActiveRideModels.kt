package eu.taxido.mobile.feature.ride

import eu.taxido.mobile.feature.driver.ActiveBooking
import eu.taxido.mobile.feature.offers.DriverOperation
import java.time.Instant
import java.util.UUID

enum class RideStatus { ASSIGNED, ARRIVED, IN_PROGRESS }
enum class ArrivalMode { STANDARD, MANUAL }
enum class ArrivalOutcome {
    INSIDE_ZONE, OUTSIDE_ZONE, TOO_FAR, GPS_STALE, GPS_INACCURATE, GPS_UNAVAILABLE, PICKUP_UNAVAILABLE;

    val mode get() = if (this == INSIDE_ZONE) ArrivalMode.STANDARD else ArrivalMode.MANUAL
    val warning get() = when (this) {
        INSIDE_ZONE -> null
        OUTSIDE_ZONE -> "Podľa GPS ste ešte nedorazili na miesto nástupu."
        TOO_FAR -> "Ste príliš ďaleko od miesta nástupu, príchod sa zatiaľ nedá potvrdiť. Priblížte sa a skúste to znova."
        GPS_INACCURATE -> "GPS poloha nie je dostatočne presná."
        GPS_STALE -> "GPS poloha už nie je aktuálna."
        GPS_UNAVAILABLE -> "GPS poloha nie je dostupná."
        PICKUP_UNAVAILABLE -> "Poloha nástupu nie je dostupná."
    }
    val canRecheckLocation get() = this == TOO_FAR || this == GPS_STALE || this == GPS_INACCURATE || this == GPS_UNAVAILABLE

    companion object {
        fun rejection(code: String?): ArrivalOutcome? = entries.firstOrNull { it != INSIDE_ZONE && "ARRIVAL_${it.name}" == code }
    }
}
data class ArrivalCheck(val outcome: ArrivalOutcome, val radiusMeters: Int)
data class RideStop(val position: Int, val kind: String, val latitude: Double, val longitude: Double,
    val name: String? = null, val formattedAddress: String? = null) {
    fun address() = formattedAddress ?: name ?: "$latitude°, $longitude°"
    override fun toString() = "RideStop[position=$position]"
}
data class ActiveRide(val bookingId: UUID, val status: RideStatus, val arrivedAt: Instant?, val startedAt: Instant?,
    val driverId: UUID, val vehicleId: UUID, val stops: List<RideStop>, val trip: RideTrip? = null,
    val arrival: ArrivalCheck? = null, val endRequested: Boolean = false) {
    fun summary() = ActiveBooking(bookingId, status.name, arrivedAt, startedAt, driverId, vehicleId)
    override fun toString() = "ActiveRide[bookingId=$bookingId,status=$status]"
}
data class RideTrip(val distanceMeters: java.math.BigDecimal?, val durationSeconds: java.math.BigDecimal?)
internal data class RideScope(val bookingId: UUID, val driverId: UUID, val vehicleId: UUID)
internal val ActiveRide.scope get() = RideScope(bookingId, driverId, vehicleId)
internal val ActiveBooking.scope get() = RideScope(bookingId, driverId, vehicleId)
internal fun ActiveRide.sameRideDetails(other: ActiveRide?) = copy(arrival = null) == other?.copy(arrival = null)

class CustomerContact(val bookingId: UUID, val name: String, val phoneNumber: String) {
    override fun toString() = "CustomerContact[redacted]"
}
data class CompletionView(val bookingId: UUID, val status: String, val arrivedAt: Instant, val startedAt: Instant,
    val completedAt: Instant, val driverId: UUID, val vehicleId: UUID, val completed: Boolean)
enum class AbortReason(val label: String) {
    DRIVER_UNAVAILABLE("Nemôžem pokračovať"),
    VEHICLE_BREAKDOWN("Porucha vozidla"),
    SAFETY_INCIDENT("Bezpečnostný dôvod"),
    CUSTOMER_NO_SHOW("Zákazník sa nedostavil"),
    PICKUP_UNREACHABLE("Nedostupné miesto vyzdvihnutia"),
    OTHER("Iný dôvod");
    /** Reasons about the pickup make no sense once the customer is on board. */
    val beforeStartOnly get() = this == CUSTOMER_NO_SHOW || this == PICKUP_UNREACHABLE
}
data class AbortView(val bookingId: UUID, val driverId: UUID, val vehicleId: UUID,
    val reason: AbortReason, val abortedAt: Instant)
data class RideDecision(val ride: ActiveRide, val operation: DriverOperation)
