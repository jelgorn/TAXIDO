package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.core.auth.SessionState
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.model.Role
import java.time.Instant


/** Presentation destinations only; DriverViewModel remains the only feature state owner. */
enum class DriverDestination(val title: String, val section: DriverSection) {
    HOME("Domov", DriverSection.PROFILE),
    OFFERS("Ponuky jázd", DriverSection.OFFERS),
    OFFER_LIST("Zoznam ponúk", DriverSection.OFFERS),
    ACTIVE_RIDE("Aktívna jazda", DriverSection.ACTIVE),
    PROFILE("Môj profil", DriverSection.PROFILE),
    VEHICLE("Moje vozidlo", DriverSection.VEHICLE),
    EARNINGS("Zárobky", DriverSection.PROFILE),
    HISTORY("História jázd", DriverSection.PROFILE),
    SETTINGS("Poloha a upozornenia", DriverSection.LOCATION),
    RECOVERY("Overiť pôvodný príkaz", DriverSection.PROFILE);

}


fun DriverState.canChangePresence(): Boolean = fresh && !busy && pending == null && profile != null &&
    (profile.online || profile.approvalStatus == Approval.APPROVED && vehicleReady())

fun DriverState.vehicleReady(): Boolean = vehicle?.let { it.active && it.approvalStatus == Approval.APPROVED } == true

fun DriverState.canStartShift(allowOfflineRide: Boolean = false): Boolean = fresh && !busy && pending == null &&
    profile?.approvalStatus == Approval.APPROVED && (profile.online || allowOfflineRide && active != null) && vehicleReady()

fun DriverState.canOpenOfferFromPush(session: SessionState, identity: Identity, epoch: Long): Boolean =
    fresh && !refreshing && !busy && pending == null && active == null && session.status == SessionStatus.AUTHENTICATED &&
        session.epoch == epoch && session.identity == identity && Role.DRIVER in identity.roles

/** Presentation interruption only; acceptance still belongs to DriverCommands. */
fun DriverState.incomingOfferId(destination: DriverDestination, now: Instant, elapsedNanos: Long): java.util.UUID? =
    if (fresh && !refreshing && !busy && pending == null && active == null && destination !in setOf(
        DriverDestination.OFFERS, DriverDestination.OFFER_LIST, DriverDestination.RECOVERY, DriverDestination.ACTIVE_RIDE))
        offers?.items?.firstOrNull { it.canRespond(now, elapsedNanos) }?.offerId else null
