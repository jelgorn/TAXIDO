package eu.taxido.mobile.core.navigation

import eu.taxido.mobile.feature.ride.ActiveRide
import eu.taxido.mobile.feature.ride.RideStatus
import eu.taxido.mobile.feature.ride.RideStop
import java.util.UUID

enum class NavigationPhase { PICKUP, JOURNEY }
enum class NavigationStatus { NOT_CONFIGURED, UNAVAILABLE, INITIALIZING, TERMS_REQUIRED, READY, ROUTE_LOADING,
    ROUTE_READY, GUIDING, ARRIVED_AT_WAYPOINT, PAUSED, NO_ROUTE, LOCATION_UNAVAILABLE, NETWORK_UNAVAILABLE,
    QUOTA_EXCEEDED, TIMEOUT, FAILED, STOPPED }

/** Memory only. No contact, offer preview, provider route geometry or location history. */
class NavigationPlan private constructor(val accountId: UUID, val driverId: UUID, val vehicleId: UUID,
    val bookingId: UUID, val epoch: Long, val serverStatus: RideStatus, val phase: NavigationPhase,
    val stops: List<RideStop>, val snapshotGeneration: Long) {
    fun sameRoute(other: NavigationPlan) = accountId == other.accountId && driverId == other.driverId &&
        vehicleId == other.vehicleId && bookingId == other.bookingId && epoch == other.epoch &&
        serverStatus == other.serverStatus && phase == other.phase && stops == other.stops
    override fun toString() = "NavigationPlan[phase=$phase,stops=${stops.size}]"
    companion object {
        fun from(ride: ActiveRide, accountId: UUID, epoch: Long, generation: Long,
            bookingId: UUID, driverId: UUID, vehicleId: UUID): NavigationPlan {
            require(ride.bookingId == bookingId && ride.driverId == driverId && ride.vehicleId == vehicleId)
            require(epoch >= 0 && generation > 0 && ride.status != RideStatus.ARRIVED)
            require(ride.stops.size in 2..10)
            ride.stops.forEachIndexed { index, stop ->
                require(stop.position == index && stop.kind == when (index) { 0 -> "PICKUP"; ride.stops.lastIndex -> "DROPOFF"; else -> "VIA" })
                require(stop.latitude.isFinite() && stop.longitude.isFinite() && stop.latitude in -90.0..90.0 && stop.longitude in -180.0..180.0)
            }
            val stops = if (ride.status == RideStatus.ASSIGNED) ride.stops.take(1) else ride.stops.drop(1)
            require(stops.zipWithNext().none { (a, b) -> a.latitude == b.latitude && a.longitude == b.longitude })
            return NavigationPlan(accountId, driverId, vehicleId, bookingId, epoch, ride.status,
                if (ride.status == RideStatus.ASSIGNED) NavigationPhase.PICKUP else NavigationPhase.JOURNEY, stops.toList(), generation)
        }
    }
}

data class NavigationState(val status: NavigationStatus = NavigationStatus.STOPPED, val plan: NavigationPlan? = null,
    val waypointIndex: Int = 0, val meters: Int? = null, val seconds: Int? = null, val muted: Boolean = false,
    val rerouting: Boolean = false) {
    val target get() = plan?.stops?.getOrNull(waypointIndex)
}

/** Main-thread platform boundary. Callbacks may arrive after cancellation; the owner fences them. */
interface DriverNavigationEngine {
    val configured: Boolean
    fun initialize(onStatus: (NavigationStatus) -> Unit)
    fun prepareRoute(plan: NavigationPlan, onResult: (NavigationStatus) -> Unit)
    fun listen(onArrival: (Int) -> Unit, onProgress: (Int, Int) -> Unit, onRerouting: (Boolean) -> Unit)
    fun startGuidance()
    fun stopGuidance()
    fun advanceWaypoint()
    fun mute(value: Boolean)
    fun cleanup()
}
