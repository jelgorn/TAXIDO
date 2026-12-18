package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.core.location.LocationStatus
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.driver.DriverDestination
import eu.taxido.mobile.feature.driver.vehicleReady
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.ride.*
import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.network.Failure
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

fun DriverState.hasFinishedSelectedOffer(): Boolean = fresh && !busy && pending == null && selectedId != null &&
    detail?.let { it.offerId == selectedId && !it.actionable } == true

fun DriverState.shouldOpenActiveRide(destination: DriverDestination): Boolean =
    active != null && !busy && pending == null && destination != DriverDestination.ACTIVE_RIDE

/** Active ride details keep their last verified values while readiness is rechecked. */
fun DriverState.toDriverUiState(destination: DriverDestination, identity: Identity, now: Instant, bookingId: UUID? = null,
    elapsedNanos: Long = System.nanoTime()): DriverUiState {
    val displayedRide = ride?.takeIf { destination == DriverDestination.ACTIVE_RIDE }
    val phase = when {
        profile == null && fresh -> DriverPage.PROFILE
        destination == DriverDestination.PROFILE -> DriverPage.PROFILE
        destination == DriverDestination.VEHICLE -> DriverPage.VEHICLE
        destination == DriverDestination.EARNINGS -> DriverPage.EARNINGS
        destination == DriverDestination.HISTORY -> DriverPage.HISTORY
        destination == DriverDestination.OFFERS -> DriverPage.OFFER
        destination == DriverDestination.ACTIVE_RIDE && ride != null -> when(ride.status) {
            RideStatus.ASSIGNED -> DriverPage.PICKUP; RideStatus.ARRIVED -> DriverPage.ARRIVED; RideStatus.IN_PROGRESS -> DriverPage.ACTIVE
        }
        active != null -> when(active.status) { "ARRIVED" -> DriverPage.ARRIVED; "IN_PROGRESS" -> DriverPage.ACTIVE; else -> DriverPage.PICKUP }
        destination == DriverDestination.ACTIVE_RIDE && bookingId != null && aborted?.bookingId == bookingId && pending == null -> DriverPage.ABORTED
        destination == DriverDestination.ACTIVE_RIDE && completion?.bookingId == bookingId && bookingId != null && pending == null -> DriverPage.COMPLETED
        profile?.online == true -> DriverPage.ONLINE
        else -> DriverPage.OFFLINE
    }
    val offer = detail?.takeIf { phase == DriverPage.OFFER && it.offerId == selectedId && fresh }
    val remaining = offer?.remaining(now, elapsedNanos) ?: Duration.ZERO
    val expired = offer?.effectiveStatus == OfferStatus.EXPIRED || offer?.actionable == true && remaining <= Duration.ZERO
    fun stop(kind: String): String = displayedRide?.stops?.firstOrNull { it.kind == kind }?.address()
        ?: offer?.routePreview?.firstOrNull { it.kind == kind }?.let { "${it.latitude}°, ${it.longitude}°" } ?: "—"
    fun car(v: VehicleView) = DriverVehicleUi("${v.brand} ${v.model}", v.registrationNumber, offerCategory(v.category),
        v.approvalStatus == Approval.APPROVED, v.passengerCapacity)
    val own = profile?.takeIf { fresh && it.accountId == identity.accountId }
    val trip = displayedRide?.trip
    val tripEstimate = trip?.let {
        listOfNotNull(it.distanceMeters?.movePointLeft(3)?.stripTrailingZeros()?.toPlainString()?.let { km -> "$km km" },
            it.durationSeconds?.divide(60.toBigDecimal(), 1, java.math.RoundingMode.HALF_UP)?.stripTrailingZeros()?.toPlainString()?.let { min -> "$min min" })
            .takeIf { values -> values.isNotEmpty() }?.joinToString(" · ")
    }
    return DriverUiState(phase, name = own?.displayName ?: "—", email = identity.email, approval = when(profile?.approvalStatus) {
        Approval.APPROVED -> "Schválený vodič"; Approval.SUSPENDED -> "Účet pozastavený"; Approval.REJECTED -> "Účet nie je schválený"; null -> "Profil zatiaľ nie je dostupný"; else -> "Čaká na schválenie"
    }, vehicle = vehicle?.let(::car) ?: DriverVehicleUi(category="—"), alternatives = assignments.filter { it.endedAt == null && it.vehicle.vehicleId != vehicle?.vehicleId }.map { car(it.vehicle) },
        pickup = stop("PICKUP"), destination = stop("DROPOFF"), customer = visibleRideContact()?.name,
        viaStops = displayedRide?.stops?.filter { it.kind == "VIA" }?.map(RideStop::address).orEmpty(),
        driverRating = own?.ratingCount?.let { count ->
            val average = own.ratingAverage?.toPlainString()?.replace('.', ',')
            if (average == null) "Hodnotení $count" else "$average z 5 · Hodnotení $count"
        },
        tripEstimate = tripEstimate,
        category = offer?.vehicleCategory?.let(::offerCategory) ?: vehicle?.category?.let(::offerCategory) ?: "—",
        seconds = if (offer?.actionable == true && remaining > Duration.ZERO) remaining.seconds + if (remaining.nano > 0) 1 else 0 else 0,
        lifetime = offer?.let { Duration.between(it.createdAt, it.expiresAt).seconds.coerceAtLeast(1) } ?: 15,
        busy = when { pending != null -> "Overujeme stav jazdy…"; busy && arrivalSubmitting -> "Potvrdzujeme príchod…"
            busy -> "Overujeme stav jazdy…"; else -> "" },
        arrivalOutcome = displayedRide?.let { arrivalOutcome(it) } ?: ArrivalOutcome.GPS_UNAVAILABLE,
        enabled = when(phase) { DriverPage.OFFER -> canDecideOffer() && remaining > Duration.ZERO; DriverPage.PICKUP,DriverPage.ARRIVED,DriverPage.ACTIVE -> canPrepareRide(); DriverPage.COMPLETED, DriverPage.ABORTED -> pending == null && !busy; else -> canChangePresence() },
        feedback = when { pending != null -> "pending"; expired -> "expired"; failure == Failure.NETWORK -> "connection"; failure != null -> "server"; !fresh && displayedRide == null -> "Overujeme stav jazdy…"; else -> "" },
        feedbackMessage = if(pending!=null) null else if(expired) "Čas na prijatie ponuky uplynul."
            else failure?.takeUnless { it in setOf(Failure.NETWORK,Failure.UNAVAILABLE) }?.let(::driverFailure),
        inlineError = when { profile?.approvalStatus == Approval.SUSPENDED -> "Účet je pozastavený."; profile?.approvalStatus == Approval.REJECTED -> "Účet nie je schválený."; profile?.approvalStatus == Approval.PENDING -> "Účet zatiaľ nie je schválený."; profile != null && !vehicleReady() -> "Požiadajte správcu o priradenie schváleného vozidla."; else -> "" },
        completedAt = completion?.completedAt?.let { DateTimeFormatter.ofPattern("H:mm").withZone(ZoneId.systemDefault()).format(it) } ?: "—",
        confirmation = when { decision != null && !expired -> if(decision.operation == DriverOperation.ACCEPT) "Prijať jazdu?" else "Odmietnuť ponuku?";
            rideDecision != null -> when(rideDecision.operation) { DriverOperation.ABORT -> null; DriverOperation.COMPLETE -> "Dokončiť jazdu?"; DriverOperation.START -> "Začať jazdu?"; else -> "Som na mieste?" }; else -> null },
        canAbort = phase in setOf(DriverPage.PICKUP, DriverPage.ARRIVED) && canPrepareRide(),
        abortBookingId = rideDecision?.ride?.bookingId.takeIf { rideDecision?.operation == DriverOperation.ABORT },
        vehicleLocked = profile?.online == true || active != null,
        rideStale = displayedRide != null && !hasVerifiedRide(),
        rideBookingId = displayedRide?.bookingId,
        contactStatus = when {
            displayedRide == null -> null
            contactFailure != null -> "Kontakt je nedostupný."
            contactLoading -> "Načítava sa kontakt…"
            else -> null
        })
}

fun locationLabel(status: LocationStatus): String = when (status) {
    LocationStatus.OFF -> "Zdieľanie vypnuté"
    LocationStatus.WAITING_PERMISSION -> "Čaká sa na povolenie"
    LocationStatus.DENIED -> "Prístup odmietnutý"
    LocationStatus.DISABLED -> "Lokalizácia zariadenia vypnutá"
    LocationStatus.UNAVAILABLE -> "Polohu sa nepodarilo zistiť"
    LocationStatus.NOT_READY -> "Zdieľanie pozastavené; vyžaduje foreground, ONLINE a pripravený profil a vozidlo"
    LocationStatus.SEARCHING -> "Hľadá sa poloha"
    LocationStatus.INACCURATE -> "Poloha nepresná"
    LocationStatus.STALE -> "Poloha zastaraná"
    LocationStatus.INVALID -> "Poloha alebo čas zariadenia nie sú platné"
    LocationStatus.UPLOADING -> "Odosielanie"
    LocationStatus.CONFIRMED -> "Server potvrdil aktuálny sample"
    LocationStatus.REJECTED -> "Upload zamietnutý"
    LocationStatus.NETWORK -> "Sieť nedostupná"
}
fun driverFailure(failure: Failure) = when (failure) {
    Failure.NETWORK -> "Sieť je nedostupná. Výsledok príkazu sa nepredpokladá."
    Failure.STORAGE -> "Bezpečný záznam sa nedá načítať. Ďalšia akcia je zablokovaná."
    Failure.UNAVAILABLE -> "Server je dočasne nedostupný."
    Failure.CONFLICT -> "Serverový stav sa zmenil. Obnovte údaje."
    Failure.FORBIDDEN -> "Vodičské oprávnenie bolo odmietnuté."
    Failure.RATE_LIMITED -> "Príliš veľa požiadaviek. Počkajte na obnovenie."
    Failure.NOT_FOUND -> "Požadovaný záznam nie je dostupný."
    else -> "Údaje alebo výsledok sa nepodarilo bezpečne overiť."
}
