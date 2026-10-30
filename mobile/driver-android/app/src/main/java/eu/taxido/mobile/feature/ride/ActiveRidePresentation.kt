package eu.taxido.mobile.feature.ride

import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.DriverOperation

/** Transient presentation over the existing epoch-owned DriverState; never a command state machine. */
enum class ActiveRidePresentation { INITIAL_LOADING, REFRESHING, FRESH_ACTIVE, STALE, NETWORK_ERROR,
    SERVER_ERROR, ABSENT, SUSPENDED, PENDING_UNKNOWN, CONFIRMED_RECEIPT }

fun DriverState.activeRidePresentation(): ActiveRidePresentation = when {
    pending != null -> ActiveRidePresentation.PENDING_UNKNOWN
    profile?.approvalStatus == Approval.SUSPENDED -> ActiveRidePresentation.SUSPENDED
    refreshing -> if (ride == null && completion == null && !fresh) ActiveRidePresentation.INITIAL_LOADING
        else ActiveRidePresentation.REFRESHING
    failure == Failure.NETWORK || contactFailure == Failure.NETWORK -> ActiveRidePresentation.NETWORK_ERROR
    failure != null || contactFailure != null -> ActiveRidePresentation.SERVER_ERROR
    !fresh && profile == null && ride == null && completion == null -> ActiveRidePresentation.INITIAL_LOADING
    !fresh || !rideFresh || section != DriverSection.ACTIVE -> if (completion != null && ride == null)
        ActiveRidePresentation.CONFIRMED_RECEIPT else ActiveRidePresentation.STALE
    ride != null -> ActiveRidePresentation.FRESH_ACTIVE
    completion != null -> ActiveRidePresentation.CONFIRMED_RECEIPT
    else -> ActiveRidePresentation.ABSENT
}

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

fun rideAction(operation: DriverOperation): String = when (operation) {
    DriverOperation.ARRIVE -> "Potvrdiť príchod"
    DriverOperation.START -> "Začať jazdu"
    DriverOperation.COMPLETE -> "Dokončiť jazdu"
    else -> error("Not a lifecycle action")
}

fun rideConfirmation(operation: DriverOperation): String = when (operation) {
    DriverOperation.ARRIVE -> "Áno, potvrdiť príchod"
    DriverOperation.START -> "Áno, začať jazdu"
    DriverOperation.COMPLETE -> "Áno, dokončiť jazdu"
    else -> error("Not a lifecycle action")
}
