package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.core.auth.SessionState
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.model.Role
import java.time.Instant


/** Presentation destinations only; DriverViewModel remains the only feature state owner. */
enum class DriverDestination(val title: String, val section: DriverSection) {
    HOME("Jazdiť", DriverSection.PROFILE),
    OFFERS("Ponuky jázd", DriverSection.OFFERS),
    OFFER_LIST("Zoznam ponúk", DriverSection.OFFERS),
    ACTIVE_RIDE("Aktívna jazda", DriverSection.ACTIVE),
    PROFILE("Môj účet", DriverSection.PROFILE),
    VEHICLE("Moje vozidlo", DriverSection.VEHICLE),
    EARNINGS("Zárobky", DriverSection.PROFILE),
    HISTORY("História jázd", DriverSection.PROFILE),
    HELP("Pomoc", DriverSection.PROFILE),
    SETTINGS("Poloha a upozornenia", DriverSection.LOCATION),
    RECOVERY("Overiť pôvodný príkaz", DriverSection.PROFILE);

}

/** Main sections in the order of the navigation pill. */
internal val driverSections = listOf(DriverDestination.HOME, DriverDestination.HISTORY, DriverDestination.EARNINGS, DriverDestination.PROFILE)

/** Pages opened from a main section. They slide in and slide back out. */
internal val DriverDestination.nested: Boolean get() = this in setOf(DriverDestination.OFFER_LIST, DriverDestination.VEHICLE,
    DriverDestination.SETTINGS, DriverDestination.HELP)

/**
 * The only visibility rule of the navigation pill: the section to mark, or null while the pill is hidden.
 * Signed-out and session screens never compose the workspace, so they have no pill at all.
 */
internal fun DriverState.navigationSection(destination: DriverDestination, dialogOpen: Boolean = false,
    keyboardOpen: Boolean = false): DriverDestination? = when {
    dialogOpen || keyboardOpen || active != null || ride != null || rideDecision != null -> null
    destination in setOf(DriverDestination.OFFERS, DriverDestination.ACTIVE_RIDE, DriverDestination.RECOVERY) -> null
    // The first readiness read may still find an active ride.
    destination == DriverDestination.HOME && profile == null && !fresh && pending == null -> null
    destination == DriverDestination.OFFER_LIST -> DriverDestination.HOME
    destination.nested -> DriverDestination.PROFILE
    // Without a driver profile every section shows the account.
    profile == null && fresh -> DriverDestination.PROFILE
    else -> destination
}

/** A failed readiness refresh stops navigation, so a manual one is offered only without a ride or an open command. */
internal fun DriverState.canPullAccount(): Boolean = active == null && ride == null && pending == null && !busy


fun DriverState.canChangePresence(): Boolean = fresh && !busy && pending == null && active == null && profile != null &&
    (profile.online || profile.approvalStatus == Approval.APPROVED && vehicleReady())

fun DriverState.vehicleReady(): Boolean = vehicle?.let { it.active && it.approvalStatus == Approval.APPROVED } == true

fun DriverState.canStartShift(): Boolean = fresh && !busy && pending == null &&
    profile?.online == true && profile.approvalStatus == Approval.APPROVED && vehicleReady()

fun DriverState.canOpenOfferFromPush(session: SessionState, identity: Identity, epoch: Long): Boolean =
    fresh && !refreshing && !busy && pending == null && active == null && session.status == SessionStatus.AUTHENTICATED &&
        session.epoch == epoch && session.identity == identity && Role.DRIVER in identity.roles

/** Presentation interruption only; acceptance still belongs to DriverCommands. */
fun DriverState.canReturnAfterCompletion(bookingId: java.util.UUID?): Boolean =
    bookingId != null && completion?.bookingId == bookingId && fresh && !refreshing && !busy &&
        pending == null && active == null && ride == null && profile != null

fun DriverState.incomingOfferId(destination: DriverDestination, now: Instant, elapsedNanos: Long,
    completedBookingId: java.util.UUID? = null): java.util.UUID? =
    if (fresh && !refreshing && !busy && pending == null && active == null && destination !in setOf(
        DriverDestination.OFFERS, DriverDestination.OFFER_LIST, DriverDestination.RECOVERY) &&
        (destination != DriverDestination.ACTIVE_RIDE || canReturnAfterCompletion(completedBookingId)))
        offers?.items?.firstOrNull {
            (destination != DriverDestination.ACTIVE_RIDE || it.bookingId != completedBookingId) && it.canRespond(now, elapsedNanos)
        }?.offerId else null
