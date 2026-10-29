package eu.taxido.mobile.feature.home

import eu.taxido.mobile.core.auth.SessionState
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.model.Role
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*

/** Presentation destinations only; DriverViewModel remains the only feature state owner. */
enum class DriverDestination(val title: String, val section: DriverSection) {
    HOME("Domov", DriverSection.PROFILE),
    OFFERS("Ponuky jázd", DriverSection.OFFERS),
    ACTIVE_RIDE("Aktívna jazda", DriverSection.ACTIVE),
    PROFILE("Môj profil", DriverSection.PROFILE),
    VEHICLE("Vozidlo", DriverSection.VEHICLE),
    OPERATIONS("Prevádzkové detaily", DriverSection.LOCATION),
    RECOVERY("Overiť pôvodný príkaz", DriverSection.PROFILE);

    fun back(hasOfferDetail: Boolean = false): DriverDestination? = when {
        this == HOME -> null
        this == OFFERS && hasOfferDetail -> OFFERS
        else -> HOME
    }
}

enum class DriverSessionPresentation { BOOTSTRAPPING, LOGIN, AUTHENTICATED, ROLE_DENIED, REFRESHING,
    SESSION_EXPIRED, LOGGING_OUT, LOGOUT_UNCONFIRMED }

fun SessionState.driverPresentation(): DriverSessionPresentation = when (status) {
    SessionStatus.BOOTSTRAPPING -> DriverSessionPresentation.BOOTSTRAPPING
    SessionStatus.ANONYMOUS -> DriverSessionPresentation.LOGIN
    SessionStatus.AUTHENTICATED -> if (identity?.roles?.contains(Role.DRIVER) == true)
        DriverSessionPresentation.AUTHENTICATED else DriverSessionPresentation.ROLE_DENIED
    SessionStatus.REFRESHING -> DriverSessionPresentation.REFRESHING
    SessionStatus.SESSION_EXPIRED -> DriverSessionPresentation.SESSION_EXPIRED
    SessionStatus.LOGGING_OUT -> DriverSessionPresentation.LOGGING_OUT
    SessionStatus.LOGOUT_UNCONFIRMED -> DriverSessionPresentation.LOGOUT_UNCONFIRMED
}

enum class DriverHomePriority { BLOCKED, PENDING, ACTIVE_RIDE, OFFER, ONLINE, OFFLINE, NOT_READY }

fun DriverState.homePriority(): DriverHomePriority = when {
    failure in setOf(Failure.UNAUTHORIZED, Failure.FORBIDDEN, Failure.STALE, Failure.STORAGE) -> DriverHomePriority.BLOCKED
    pending != null -> DriverHomePriority.PENDING
    active != null -> DriverHomePriority.ACTIVE_RIDE
    fresh && offers?.items?.any { it.actionable } == true -> DriverHomePriority.OFFER
    profile?.online == true -> DriverHomePriority.ONLINE
    profile != null -> DriverHomePriority.OFFLINE
    else -> DriverHomePriority.NOT_READY
}

fun DriverState.canChangePresence(): Boolean = fresh && !busy && pending == null && profile != null &&
    (profile.online || profile.approvalStatus == Approval.APPROVED)

fun DriverState.vehicleReady(): Boolean = vehicle?.let { v -> v.active && v.approvalStatus == Approval.APPROVED &&
    assignments.any { it.endedAt == null && it.vehicle.vehicleId == v.vehicleId } } == true

fun DriverState.canStartShift(): Boolean = fresh && !busy && pending == null && active == null &&
    profile?.online == true && profile.approvalStatus == Approval.APPROVED && vehicleReady()
