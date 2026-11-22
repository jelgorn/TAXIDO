package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.core.location.LocationSample
import eu.taxido.mobile.feature.ride.RideStop

/** Presentation only. The map has no authority over booking or tracking state. */
data class DriverMapState(
    val vehicle: LocationSample?,
    val stops: List<RideStop>,
    val route: String?,
    val routeUnavailable: Boolean,
    val recenter: Int
) {
    override fun toString() = "DriverMapState[redacted]"
}
