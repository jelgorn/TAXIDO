package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.core.location.LocationStatus
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.driver.DriverDestination
import eu.taxido.mobile.feature.driver.vehicleReady
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.recovery.recoveryOperation
import eu.taxido.mobile.feature.ride.*
import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.network.Failure
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

fun DriverState.hasFinishedSelectedOffer(allowLocationRecovery: Boolean = false): Boolean =
    !busy && pending == null && selectedId != null && detail?.let {
        it.offerId == selectedId && (it.terminal || fresh && !it.actionable &&
            it.unavailabilityReason != "GPS_UNAVAILABLE" &&
            !(allowLocationRecovery && it.unavailabilityReason == "CANDIDATE_NOT_ELIGIBLE"))
    } == true

/**
 * The offer list shows no countdown: it changes only when a listed offer can no longer be answered.
 * Null when nothing listed can run out any more.
 */
internal fun offerListChangeMillis(offers: List<OfferView>, now: Instant, elapsedNanos: Long): Long? = offers
    .flatMap { listOf(it.remaining(now, elapsedNanos).toNanos(),
        if (it.actionDeadlineNanos == Long.MAX_VALUE) 0L else it.actionDeadlineNanos - elapsedNanos) }
    .filter { it > 0 }.minOrNull()?.let { (it - 1) / 1_000_000 + 1 }

/** An unconfirmed ride command still opens the ride (the server's read decides what it shows), except over its own check. */
fun DriverState.shouldOpenActiveRide(destination: DriverDestination): Boolean =
    active != null && !busy && destination != DriverDestination.ACTIVE_RIDE &&
        (pending == null || pending.operation.isLifecycle && destination != DriverDestination.RECOVERY)

/** Active ride details keep their last verified values while readiness is rechecked. */
fun DriverState.toDriverUiState(destination: DriverDestination, identity: Identity, now: Instant, bookingId: UUID? = null,
    elapsedNanos: Long = System.nanoTime()): DriverUiState {
    val displayedRide = ride?.takeIf { destination == DriverDestination.ACTIVE_RIDE }
    val phase = when {
        destination == DriverDestination.HELP && active == null -> DriverPage.HELP
        profile == null && fresh && active == null -> DriverPage.PROFILE
        destination == DriverDestination.PROFILE && active == null -> DriverPage.PROFILE
        destination == DriverDestination.VEHICLE && active == null -> DriverPage.VEHICLE
        destination == DriverDestination.EARNINGS && active == null -> DriverPage.EARNINGS
        destination == DriverDestination.HISTORY && active == null -> DriverPage.HISTORY
        destination == DriverDestination.OFFERS -> DriverPage.OFFER
        destination == DriverDestination.ACTIVE_RIDE && ride != null -> when(ride.status) {
            RideStatus.ASSIGNED -> DriverPage.PICKUP; RideStatus.ARRIVED -> DriverPage.ARRIVED; RideStatus.IN_PROGRESS -> DriverPage.ACTIVE
        }
        active != null -> when(active.status) { "ARRIVED" -> DriverPage.ARRIVED; "IN_PROGRESS" -> DriverPage.ACTIVE; else -> DriverPage.PICKUP }
        destination == DriverDestination.ACTIVE_RIDE && bookingId != null && aborted?.bookingId == bookingId && pending == null -> DriverPage.ABORTED
        destination == DriverDestination.ACTIVE_RIDE && completion?.bookingId == bookingId && bookingId != null && pending == null -> DriverPage.COMPLETED
        destination == DriverDestination.ACTIVE_RIDE && bookingId != null && fresh && !refreshing && pending == null -> DriverPage.CANCELLED
        profile?.online == true -> DriverPage.ONLINE
        else -> DriverPage.OFFLINE
    }
    val offer = detail?.takeIf { phase == DriverPage.OFFER && it.offerId == selectedId && fresh }
    val visibleFailure = failure ?: offerFailure.takeIf { phase == DriverPage.OFFER }
    val operationFailure = operationError?.takeIf { pending == null && visibleFailure == null }
    val remaining = offer?.remaining(now, elapsedNanos) ?: Duration.ZERO
    val expired = offer?.effectiveStatus == OfferStatus.EXPIRED || offer?.actionable == true && remaining <= Duration.ZERO
    fun stop(kind: String): String = displayedRide?.stops?.firstOrNull { it.kind == kind }?.address() ?: "—"
    fun unnamed(kind: String) = displayedRide?.stops?.firstOrNull { it.kind == kind && it.name == null && it.formattedAddress == null }
        ?.let { eu.taxido.mobile.core.location.UnnamedPoint(it.latitude.toString().toDouble(), it.longitude.toString().toDouble()) }
    fun area(kind: String) = offer?.takeIf { it.actionable && !expired }?.routePreview?.firstOrNull { it.kind == kind }
        ?.let { eu.taxido.mobile.core.location.UnnamedPoint(it.latitude, it.longitude) }
    fun car(v: VehicleView) = DriverVehicleUi("${v.brand} ${v.model}", v.registrationNumber, offerCategory(v.category),
        v.approvalStatus == Approval.APPROVED, v.passengerCapacity, v.approvalStatus)
    val own = profile?.takeIf { fresh && it.accountId == identity.accountId }
    val trip = displayedRide?.trip
    val localTime = DateTimeFormatter.ofPattern("H:mm").withZone(ZoneId.of("Europe/Bratislava"))
    val confirmedCompletion = completion?.takeIf { phase == DriverPage.COMPLETED && it.bookingId == bookingId }
    val tripEstimate = trip?.let {
        listOfNotNull(it.distanceMeters?.movePointLeft(3)?.stripTrailingZeros()?.toPlainString()?.let { km -> "$km km" },
            it.durationSeconds?.divide(60.toBigDecimal(), 1, java.math.RoundingMode.HALF_UP)?.stripTrailingZeros()?.toPlainString()?.let { min -> "$min min" })
            .takeIf { values -> values.isNotEmpty() }?.joinToString(" · ")
    }
    return DriverUiState(phase, name = own?.displayName ?: "—", email = identity.email, approval = when(profile?.approvalStatus) {
        Approval.APPROVED -> "Schválený vodič"; Approval.SUSPENDED -> "Účet pozastavený"; Approval.REJECTED -> "Účet nie je schválený"; null -> "Profil zatiaľ nie je dostupný"; else -> "Čaká na schválenie"
    }, vehicle = vehicle?.let(::car) ?: DriverVehicleUi(category="—"), alternatives = assignments.filter { it.endedAt == null && it.vehicle.vehicleId != vehicle?.vehicleId }.map { car(it.vehicle) },
        pickup = stop("PICKUP"), destination = stop("DROPOFF"), customer = visibleRideContact()?.name,
        driverRating = own?.ratingCount?.let { count ->
            val average = own.ratingAverage?.toPlainString()?.replace('.', ',')
            if (average == null) "Hodnotení $count" else "$average z 5 · Hodnotení $count"
        },
        tripEstimate = tripEstimate,
        offerPrice = offer?.payment?.takeIf { offer.actionable && !expired }?.let {
            eu.taxido.mobile.feature.earnings.formatEarnings(it.amount)
        },
        pickupPoint = unnamed("PICKUP"), destinationPoint = unnamed("DROPOFF"),
        offerPickupArea = area("PICKUP"), offerDestinationArea = area("DROPOFF"),
        tripMetric = offer?.tripEstimate?.takeIf { offer.actionable && !expired }?.let {
            "Približne ${it.durationMinutes} min · ${it.distanceKilometers} km"
        },
        category = offer?.vehicleCategory?.let(::offerCategory) ?: vehicle?.category?.let(::offerCategory) ?: "—",
        seconds = if (offer != null && !offer.terminal && remaining > Duration.ZERO) remaining.seconds + if (remaining.nano > 0) 1 else 0 else 0,
        lifetime = offer?.let { Duration.between(it.createdAt, it.expiresAt).seconds.coerceAtLeast(1) } ?: 15,
        busy = when { busy && arrivalSubmitting -> "Potvrdzujeme príchod…"
            busy && phase in setOf(DriverPage.OFFLINE, DriverPage.ONLINE) -> "Overujeme dostupnosť…"
            busy -> "Overujeme stav jazdy…"; else -> "" },
        arrivalOutcome = displayedRide?.let { arrivalOutcome(it) } ?: ArrivalOutcome.GPS_UNAVAILABLE,
        enabled = when(phase) { DriverPage.OFFER -> visibleFailure == null && canDecideOffer() && offer?.canDecline(now, elapsedNanos) == true; DriverPage.PICKUP,DriverPage.ARRIVED,DriverPage.ACTIVE -> canPrepareRide(); DriverPage.COMPLETED, DriverPage.ABORTED, DriverPage.CANCELLED -> pending == null && !busy; else -> canChangePresence() },
        feedback = when { pending != null -> "pending"; expired -> "expired"; visibleFailure == Failure.NETWORK -> "connection"; visibleFailure != null -> "server"; operationFailure != null -> "operation"; !fresh && displayedRide == null -> "checking"; else -> "" },
        feedbackMessage = when {
            pending != null -> PENDING_COMMAND_MESSAGE
            expired -> "Čas na prijatie ponuky uplynul."
            visibleFailure != null -> readinessFailure(visibleFailure)
            operationFailure != null -> operationMessage(operationFailure)
            else -> null
        },
        homeReadinessIssue = if (phase == DriverPage.OFFLINE || phase == DriverPage.ONLINE) homeReadinessIssue() else null,
        availabilityVerified = fresh,
        completedAt = confirmedCompletion?.completedAt?.let(localTime::format) ?: "—",
        arrivedAtLabel = displayedRide?.arrivedAt?.takeIf { phase == DriverPage.ARRIVED }?.let(localTime::format),
        completedTripTime = confirmedCompletion?.let {
            val seconds = Duration.between(it.startedAt, it.completedAt).seconds
            if (seconds < 60) "Menej ako 1 min jazdy" else "${seconds / 60} min jazdy"
        },
        canAbort = phase in setOf(DriverPage.PICKUP, DriverPage.ARRIVED, DriverPage.ACTIVE) && canPrepareRide(),
        endRequested = displayedRide?.endRequested == true,
        abortBookingId = rideDecision?.ride?.bookingId.takeIf { rideDecision?.operation == DriverOperation.ABORT },
        vehicleLocked = profile?.online == true || active != null,
        rideStale = (displayedRide != null || active != null) && !hasVerifiedRide(),
        rideBookingId = displayedRide?.bookingId,
        contactStatus = when {
            displayedRide == null -> null
            contactFailure != null -> "Kontakt je nedostupný."
            contactLoading -> "Načítava sa kontakt…"
            visibleRideContact() != null && !hasVerifiedRide() -> "Posledný potvrdený kontakt"
            else -> null
        })
}

internal const val PENDING_COMMAND_MESSAGE = "Poslednú zmenu sa zatiaľ nepodarilo potvrdiť. Zostáva uložená, overte jej výsledok."

private fun operationMessage(error: OperationError): String = error.operation?.let {
    "Akcia „${recoveryOperation(it, error.online)}“ sa nepodarila. ${driverFailure(error.failure)}"
} ?: driverFailure(error.failure)

private fun DriverState.homeReadinessIssue(): HomeReadinessIssue? = when {
    pending != null -> HomeReadinessIssue(PENDING_COMMAND_MESSAGE, ReadinessAction.RECOVERY)
    failure != null -> HomeReadinessIssue(readinessFailure(failure), ReadinessAction.RETRY)
    profile?.approvalStatus == Approval.SUSPENDED -> HomeReadinessIssue("Účet je pozastavený.", ReadinessAction.PROFILE)
    profile?.approvalStatus == Approval.REJECTED -> HomeReadinessIssue("Účet nie je schválený.", ReadinessAction.PROFILE)
    profile?.approvalStatus == Approval.PENDING -> HomeReadinessIssue("Účet zatiaľ nie je schválený.", ReadinessAction.PROFILE)
    profile != null && vehicle == null -> HomeReadinessIssue("Správca vám musí priradiť schválené vozidlo.", ReadinessAction.VEHICLE)
    vehicle?.approvalStatus?.let { it != Approval.APPROVED } == true ->
        HomeReadinessIssue("Priradené vozidlo nie je schválené.", ReadinessAction.VEHICLE)
    vehicle?.active == false -> HomeReadinessIssue("Priradené vozidlo nie je aktívne.", ReadinessAction.VEHICLE)
    else -> null
}

fun locationLabel(status: LocationStatus): String = when (status) {
    LocationStatus.OFF -> "Zdieľanie vypnuté"
    LocationStatus.WAITING_PERMISSION -> "Čaká sa na povolenie"
    LocationStatus.DENIED -> "Prístup odmietnutý"
    LocationStatus.DISABLED -> "Lokalizácia zariadenia vypnutá"
    LocationStatus.UNAVAILABLE -> "Polohu sa nepodarilo zistiť"
    LocationStatus.NOT_READY -> "Zdieľanie čaká na overenie dostupnosti vodiča"
    LocationStatus.SEARCHING -> "Hľadá sa poloha"
    LocationStatus.INACCURATE -> "Poloha nepresná"
    LocationStatus.STALE -> "Poloha zastaraná"
    LocationStatus.INVALID -> "Poloha alebo čas zariadenia nie sú platné"
    LocationStatus.UPLOADING -> "Poloha sa odosiela"
    LocationStatus.CONFIRMED -> "Poloha je aktuálna"
    LocationStatus.REJECTED -> "Polohu sa nepodarilo potvrdiť"
    LocationStatus.NETWORK -> "Sieť nedostupná"
}
internal fun readinessFailure(failure: Failure) = when (failure) {
    Failure.NETWORK -> "Bez pripojenia. Stav overíme po obnovení spojenia."
    Failure.UNAVAILABLE, Failure.RATE_LIMITED -> "Služba je dočasne nedostupná. Stav skúsime overiť znova."
    else -> driverFailure(failure)
}

fun driverFailure(failure: Failure) = when (failure) {
    Failure.NETWORK -> "Skontrolujte pripojenie a skúste znova."
    Failure.STORAGE -> "Uložené údaje sa nepodarilo bezpečne načítať."
    Failure.UNAVAILABLE -> "Služba je dočasne nedostupná."
    Failure.CONFLICT -> "Stav sa medzitým zmenil. Obnovte údaje."
    Failure.FORBIDDEN -> "Vodičské oprávnenie bolo odmietnuté."
    Failure.UNAUTHORIZED, Failure.STALE -> "Prihlásenie sa nepodarilo overiť."
    Failure.RATE_LIMITED -> "Príliš veľa požiadaviek. Počkajte na obnovenie."
    Failure.NOT_FOUND -> "Požadovaný záznam nie je dostupný."
    else -> "Údaje alebo výsledok sa nepodarilo bezpečne overiť."
}
