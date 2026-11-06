package eu.taxido.mobile.feature.ride

import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.DriverOperation

fun RideStatus.nextRideOperation(): DriverOperation = when (this) {
    RideStatus.ASSIGNED -> DriverOperation.ARRIVE
    RideStatus.ARRIVED -> DriverOperation.START
    RideStatus.IN_PROGRESS -> DriverOperation.COMPLETE
}

fun ridePhase(status: RideStatus): String = when (status) {
    RideStatus.ASSIGNED -> "Cesta k zákazníkovi"
    RideStatus.ARRIVED -> "Na mieste vyzdvihnutia"
    RideStatus.IN_PROGRESS -> "Jazda prebieha"
}

fun DriverState.hasVerifiedRide(): Boolean = section == DriverSection.ACTIVE && fresh && rideFresh && !refreshing &&
    contactFailure == null && failure == null && ride != null && profile?.driverId == ride.driverId

fun DriverState.canPrepareRide(): Boolean = hasVerifiedRide() && !busy && pending == null && rideDecision == null && decision == null &&
    profile?.approvalStatus == Approval.APPROVED

fun DriverState.visibleRideContact(): CustomerContact? = contact?.takeIf {
    canPrepareRide() && it.bookingId == ride?.bookingId
}

fun DriverState.canConfirmRide(): Boolean = rideDecision?.let {
    hasVerifiedRide() && !busy && pending == null && profile?.approvalStatus == Approval.APPROVED &&
        ride == it.ride && it.operation == it.ride.status.nextRideOperation()
} == true
