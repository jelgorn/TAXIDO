package eu.taxido.customer.feature.booking

import eu.taxido.customer.core.network.RideAction
import java.time.ZoneId
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.ui.message
import eu.taxido.customer.feature.route.VehicleCategory
import eu.taxido.customer.feature.route.displayName
import java.time.Instant

/**
 * Pure presentation mapping for the active-ride bottom panel (Customer UI-04..UI-06).
 *
 * Input is only existing typed state: [RideState] (server detail, assignment, fresh/loading/
 * failure flags) and the [TrackingReading] the host already filtered for the selected booking.
 * This file owns no state, network, polling, SSE, GPS or tracking lifecycle. It never invents
 * an ETA, a driver photo, a rating or a live position: the typed models carry no authoritative
 * ETA, so none is presented.
 */
enum class ActiveRidePhase { VERIFYING, SEARCHING, NO_DRIVER_FOUND, ASSIGNED, ARRIVED, IN_PROGRESS }

enum class ActiveRideNoticeKind {
    OFFLINE, SERVER_UNAVAILABLE, FAILURE, CANCEL_UNKNOWN, CANCELLING, DRIVER_UNREACHABLE, END_REQUESTED, UNDER_REVIEW, REFRESHING, NOT_VERIFIED,
    MAP_UNAVAILABLE, RESTORED,
}

enum class ActiveRideTone { INFO, SUCCESS, WARNING, ERROR }

data class ActiveRideNotice(val kind: ActiveRideNoticeKind, val text: String, val tone: ActiveRideTone)

/**
 * Driver-position wording. LAST_CONFIRMED and LAST_CONFIRMED_OLD are server points that were
 * valid when observed; neither is ever described as current or live.
 */
enum class DriverLocationNotice { WAITING, LAST_CONFIRMED, LAST_CONFIRMED_OLD, EXPIRED, UNAVAILABLE, NETWORK }

data class ActiveRideVehicle(val registration: String, val title: String, val details: String?) {
    override fun toString() = "ActiveRideVehicle[redacted]"
}

data class ActiveRideDriver(val name: String, val rating: String, val photoVerified: Boolean) {
    override fun toString() = "ActiveRideDriver[redacted]"
}

/** A→B only: historic VIA stops are never presented. */
data class ActiveRideRoute(val pickup: String, val pickupDetail: String?, val dropoff: String, val dropoffDetail: String?) {
    override fun toString() = "ActiveRideRoute[redacted]"
}

data class ActiveRideLocation(val notice: DriverLocationNotice, val text: String, val observedAt: Instant?) {
    override fun toString() = "ActiveRideLocation[$notice]"
}

/** What was ordered, shown while no car is assigned yet. */
data class ActiveRideOrder(val category: VehicleCategory, val price: String) {
    override fun toString() = "ActiveRideOrder[redacted]"
}

data class ActiveRidePanelModel(
    val phase: ActiveRidePhase,
    /** Server status wording ([BookingStatus.label]); never derived from SDK or tracking callbacks. */
    val title: String,
    val supporting: String?,
    val notices: List<ActiveRideNotice>,
    val vehicle: ActiveRideVehicle?,
    /** True when the phase expects vehicle data, but neither detail nor assignment verified it. */
    val vehicleUnverified: Boolean,
    val driver: ActiveRideDriver?,
    val location: ActiveRideLocation?,
    val route: ActiveRideRoute?,
    val order: ActiveRideOrder?,
    val cancelOffered: Boolean,
    val cancelEnabled: Boolean,
    /** Self-service steps besides cancellation that the server currently allows for this ride. */
    val actions: List<RideAction>,
    val refreshEnabled: Boolean,
    val refreshing: Boolean,
    val showLoadingSkeleton: Boolean,
    /** For the existing map viewport only: the confirmed server point, or null. */
    val mapDriverPoint: DriverLocationSnapshot?,
    val mapDriverPointOld: Boolean,
) {
    override fun toString() = "ActiveRidePanelModel[$phase]"
}

internal const val DRIVER_NAME_UNAVAILABLE = "Meno vodiča nie je dostupné"
internal const val LAST_CONFIRMED_LOCATION = "Posledná potvrdená poloha vodiča"

/**
 * Maps typed ride state to the panel model, or null when the ride is not an active-ride panel
 * case (COMPLETED, CANCELLED, ABORTED, WAITING_PAYMENT stay with their existing screens).
 *
 * [mapAvailable] is the host's existing map check (adapter configured and all stops have
 * coordinates). [restoredAfterRecovery] is supplied by the host's existing recovery handoff;
 * [RideState] has no such flag.
 */
fun activeRidePanelModel(state: RideState, tracking: TrackingReading = TrackingReading(),
    mapAvailable: Boolean = true, restoredAfterRecovery: Boolean = false): ActiveRidePanelModel? {
    val detail = state.detail
    val phase = when (detail?.status) {
        null, BookingStatus.UNKNOWN -> ActiveRidePhase.VERIFYING
        BookingStatus.SEARCHING -> ActiveRidePhase.SEARCHING
        // EXPIRED is reachable only from SEARCHING (backend BookingStateMachine).
        BookingStatus.EXPIRED -> ActiveRidePhase.NO_DRIVER_FOUND
        BookingStatus.ASSIGNED -> ActiveRidePhase.ASSIGNED
        BookingStatus.ARRIVED -> ActiveRidePhase.ARRIVED
        BookingStatus.IN_PROGRESS -> ActiveRidePhase.IN_PROGRESS
        BookingStatus.COMPLETED, BookingStatus.CANCELLED, BookingStatus.ABORTED, BookingStatus.WAITING_PAYMENT -> return null
    }
    val assigned = detail?.status?.assigned() == true
    // EXPIRED is reachable only from SEARCHING by the server search deadline: dispatch found no driver.
    val recovery = detail?.recovery
    val pending = recovery?.replacementPending == true
    val title = if (pending) "Vodič nie je k dispozícii" else if (phase == ActiveRidePhase.NO_DRIVER_FOUND) "Momentálne nie sú dostupní vodiči" else detail?.status?.label() ?: "Overujeme stav jazdy…"
    val vehicle = if (detail == null || !assigned) null else detail.vehicle?.let { v ->
        ActiveRideVehicle(v.registration, "${v.brand} ${v.model}",
            listOfNotNull(v.color, v.category.displayName()).joinToString(" · "))
    } ?: state.assignment?.takeIf { it.bookingId == detail.id }?.let { a ->
        ActiveRideVehicle(a.registration, "${a.brand} ${a.model}", a.category.displayName())
    }
    val supporting = if (pending) listOfNotNull(releaseText(recovery?.releaseReason),
        "Môžeme nájsť náhradného vodiča. Cena aj rezervácia platby zostávajú rovnaké, storno poplatok sa neúčtuje.",
        recovery?.decisionDeadline?.let { "Bez rozhodnutia do ${DECISION_TIME.format(it.atZone(ZoneId.systemDefault()))} sa objednávka ukončí a rezervácia sa uvoľní." }
    ).joinToString(" ") else when (phase) {
        ActiveRidePhase.VERIFYING -> "Stav jazdy potvrdí služba TAXIDO."
        ActiveRidePhase.SEARCHING -> "Objednávku sme prijali. Vodiča prideľuje služba TAXIDO."
        ActiveRidePhase.NO_DRIVER_FOUND -> "Jazdu zatiaľ nikto neprijal. Trasa zostáva pripravená."
        ActiveRidePhase.ASSIGNED -> if (vehicle != null) "Vozidlo spoznáte podľa EČV." else null
        ActiveRidePhase.ARRIVED -> "Vodič čaká na mieste nástupu."
        ActiveRidePhase.IN_PROGRESS -> null
    }

    // Same guard as ActiveBookingScreen: only a fresh, assigned ride may show a driver point.
    // A point is drawable only together with a CONFIRMED/STALE reading.
    val point = tracking.point.takeIf { (state.fresh || tracking.status == TrackingStatus.STALE) && assigned &&
        tracking.status in setOf(TrackingStatus.CONFIRMED, TrackingStatus.STALE) }
    val location = if (!assigned) null else {
        val status = if (point == null && tracking.status in setOf(TrackingStatus.CONFIRMED, TrackingStatus.STALE))
            TrackingStatus.UNAVAILABLE else tracking.status
        when (status) {
            TrackingStatus.WAITING -> ActiveRideLocation(DriverLocationNotice.WAITING, "Čakáme na potvrdenú polohu vodiča.", null)
            TrackingStatus.CONFIRMED -> ActiveRideLocation(DriverLocationNotice.LAST_CONFIRMED,
                if (mapAvailable) "$LAST_CONFIRMED_LOCATION je zobrazená na mape."
                else "$LAST_CONFIRMED_LOCATION je známa, mapa ju však teraz nemôže zobraziť.", point?.observedAt)
            TrackingStatus.STALE -> ActiveRideLocation(DriverLocationNotice.LAST_CONFIRMED_OLD,
                "$LAST_CONFIRMED_LOCATION je staršia a nemusí zodpovedať skutočnej polohe vozidla.", point?.observedAt)
            TrackingStatus.EXPIRED -> ActiveRideLocation(DriverLocationNotice.EXPIRED,
                "Platnosť poslednej potvrdenej polohy vodiča vypršala.", null)
            TrackingStatus.UNAVAILABLE -> ActiveRideLocation(DriverLocationNotice.UNAVAILABLE,
                "Poloha vodiča teraz nie je dostupná.", null)
            TrackingStatus.NETWORK -> ActiveRideLocation(DriverLocationNotice.NETWORK,
                "Polohu vodiča sa nepodarilo načítať. Skontrolujte pripojenie.", null)
        }
    }

    val notices = buildList {
        when (val failure = state.failure) {
            null -> Unit
            Failure.NETWORK -> add(ActiveRideNotice(ActiveRideNoticeKind.OFFLINE,
                "Ste offline alebo sa spojenie prerušilo. " + if (detail == null) "Skontrolujte pripojenie." else "Zobrazujeme posledný potvrdený stav jazdy.", ActiveRideTone.ERROR))
            Failure.UNAVAILABLE, Failure.RATE_LIMITED -> add(ActiveRideNotice(ActiveRideNoticeKind.SERVER_UNAVAILABLE,
                "Služba TAXIDO je dočasne nedostupná. " + if (detail == null) "Skúste to o chvíľu." else "Zobrazujeme posledný potvrdený stav jazdy.", ActiveRideTone.ERROR))
            else -> add(ActiveRideNotice(ActiveRideNoticeKind.FAILURE, failure.message(), ActiveRideTone.ERROR))
        }
        if (state.cancelUnknown) add(ActiveRideNotice(ActiveRideNoticeKind.CANCEL_UNKNOWN,
            "Výsledok zrušenia nie je potvrdený. Jazda mohla pokračovať alebo byť zrušená. Načítajte aktuálny stav.", ActiveRideTone.WARNING))
        if (state.cancelling) add(ActiveRideNotice(ActiveRideNoticeKind.CANCELLING,
            "Overujeme zrušenie jazdy…", ActiveRideTone.INFO))
        if (state.requesting) add(ActiveRideNotice(ActiveRideNoticeKind.REFRESHING, "Odosielame požiadavku…", ActiveRideTone.INFO))
        if (recovery?.driverUnreachable == true) add(ActiveRideNotice(ActiveRideNoticeKind.DRIVER_UNREACHABLE,
            if (detail.status == BookingStatus.IN_PROGRESS) "Od vodiča dlhšie neprichádzajú údaje. Jazda zostáva evidovaná a preveríme ju."
            else "Vodič je momentálne nedostupný. Môžete počkať, vybrať náhradného vodiča alebo objednávku zrušiť.", ActiveRideTone.WARNING))
        if (recovery?.endRequested == true) add(ActiveRideNotice(ActiveRideNoticeKind.END_REQUESTED,
            "Žiadosť o predčasné ukončenie sme zaznamenali. Jazdu ukončí vodič po bezpečnom zastavení.", ActiveRideTone.INFO))
        if (recovery?.underReview == true) add(ActiveRideNotice(ActiveRideNoticeKind.UNDER_REVIEW,
            "Jazdu preveruje prevádzka TAXIDO.", ActiveRideTone.INFO))
        if (detail != null && state.loading) add(ActiveRideNotice(ActiveRideNoticeKind.REFRESHING,
            "Obnovujeme stav jazdy. Akcie sú do overenia nedostupné.", ActiveRideTone.INFO))
        else if (detail != null && !state.fresh && !state.cancelling) add(ActiveRideNotice(ActiveRideNoticeKind.NOT_VERIFIED,
            "Zobrazujeme posledný potvrdený stav. Akcie sú do overenia nedostupné.", ActiveRideTone.WARNING))
        if (!mapAvailable && detail != null && phase != ActiveRidePhase.NO_DRIVER_FOUND)
            add(ActiveRideNotice(ActiveRideNoticeKind.MAP_UNAVAILABLE,
                "Mapa nie je dostupná. Stav jazdy sa zobrazuje aj bez nej.", ActiveRideTone.INFO))
        if (restoredAfterRecovery && detail != null) add(if (state.fresh)
            ActiveRideNotice(ActiveRideNoticeKind.RESTORED, "Jazdu sme po prerušení obnovili. Stav je potvrdený.", ActiveRideTone.SUCCESS)
            else ActiveRideNotice(ActiveRideNoticeKind.RESTORED, "Jazdu obnovujeme po prerušení. Stav ešte overujeme.", ActiveRideTone.INFO))
    }

    val driver = detail?.driver?.takeIf { assigned }?.let { d ->
        val average = d.average?.toPlainString()?.replace('.', ',')
        ActiveRideDriver(d.name ?: DRIVER_NAME_UNAVAILABLE,
            when {
                d.count == 0L -> "Zatiaľ bez hodnotení"
                average == null -> "Hodnotení ${d.count}"
                else -> "$average z 5 · Hodnotení ${d.count}"
            },
            photoVerified = d.hasPhoto && state.fresh && state.photo != null)
    }
    val route = detail?.stops?.takeIf { it.size >= 2 }?.let { stops ->
        val a = stops.first(); val b = stops.last()
        ActiveRideRoute(a.name ?: a.formattedAddress ?: a.displayTitle(), a.formattedAddress.takeIf { a.name != null },
            b.name ?: b.formattedAddress ?: b.displayTitle(), b.formattedAddress.takeIf { b.name != null })
    }

    // Mirrors RideViewModel.cancel: cancellation is open until the ride starts.
    val cancelOffered = detail?.cancellable() == true
    val riding = detail?.status == BookingStatus.IN_PROGRESS
    val actions = buildList {
        if (pending || recovery?.driverUnreachable == true && !riding) add(RideAction.REPLACEMENT)
        if (riding && recovery?.endRequested != true) add(RideAction.END_REQUEST)
        if (riding) add(RideAction.PROBLEM)
    }
    return ActiveRidePanelModel(
        phase = phase, title = title, supporting = supporting, notices = notices,
        vehicle = vehicle, vehicleUnverified = assigned && vehicle == null, driver = driver,
        location = location, route = route,
        order = detail?.takeIf { phase == ActiveRidePhase.SEARCHING }?.let { ActiveRideOrder(it.price.category, "${it.priceText()} s DPH") },
        cancelOffered = cancelOffered,
        cancelEnabled = cancelOffered && state.fresh && !state.cancelling && !state.requesting && !state.loading,
        actions = actions,
        refreshEnabled = !state.cancelling && !state.requesting && !state.loading,
        // The first read has a skeleton; a spinner in the button belongs only to a refresh of shown content.
        refreshing = state.loading && detail != null,
        showLoadingSkeleton = detail == null && state.loading,
        mapDriverPoint = point,
        mapDriverPointOld = point != null && tracking.status == TrackingStatus.STALE,
    )
}

private val DECISION_TIME = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
private fun releaseText(reason: String?) = when (reason) {
    "CUSTOMER_NO_SHOW" -> "Vodič uviedol, že sa s vami na mieste nástupu nestretol."
    "VEHICLE_BREAKDOWN" -> "Vodič má technický problém s vozidlom."
    "PICKUP_UNREACHABLE" -> "Vodič sa nevie dostať k miestu vyzdvihnutia."
    "SAFETY_INCIDENT" -> "Vodič zrušil jazdu z bezpečnostného dôvodu."
    "DRIVER_UNAVAILABLE", "OTHER" -> "Vodič jazdu zrušil."
    "DRIVER_CONNECTION_LOST" -> "Stratili sme spojenie s vodičom."
    "DRIVER_SUSPENDED", "OPERATOR_RELEASED" -> "Priradenie vodiča ukončila prevádzka."
    else -> null
}
