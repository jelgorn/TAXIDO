package eu.taxido.mobile.feature.ride

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import eu.taxido.mobile.core.ui.design.*
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.DriverOperation
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Rendering and explicit callbacks only. I22 owns identity, freshness, reads and every mutation. */
@Composable
fun ActiveRideScreen(s: DriverState, onPrepare: (DriverOperation) -> Unit, onConfirm: () -> Unit, onCancel: () -> Unit,
    onNavigation: () -> Unit = {}, onRefresh: () -> Unit = {}, onRecovery: () -> Unit = {},
    sharingContent: @Composable () -> Unit = {}) {
    BoxWithConstraints(Modifier.fillMaxSize().semantics { paneTitle = "Aktívna jazda" }) {
        val pinnedActions = maxHeight >= 480.dp && LocalDensity.current.fontScale < 1.5f && s.ride != null
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(TaxidoSpacing.base),
                verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                val ride = s.ride
                if (ride != null) RideTask(s)
                else RideHeading(if (s.completion == null) "Aktívna jazda" else "Výsledok jazdy")
                RideReadStatus(s, onRecovery)
                sharingContent()
                if (s.pending != null && s.fresh && s.rideFresh && s.ride == null)
                    Text("Server nevrátil aktívnu jazdu. Výsledok pôvodného príkazu tým nie je potvrdený.", style = TaxidoType.supporting)
                if (!pinnedActions && ride != null) RideActions(s, onPrepare, onNavigation)
                s.completion?.let { CompletionReceipt(it) }
                s.lifecycleReceipt?.takeUnless { it.bookingId == s.completion?.bookingId }?.let { receipt ->
                    TaxidoSurface(Modifier.fillMaxWidth().testTag("lifecycle-receipt-${receipt.bookingId}")) {
                        RideHeading(if (receipt.status == "ARRIVED") "Príchod potvrdený" else "Začiatok jazdy potvrdený", small = true)
                        Text("Potvrdené serverom", color = LocalTaxidoColors.current.success)
                        RideReference("Potvrdená jazda", receipt.bookingId.toString())
                        receipt.arrivedAt?.let { Text("Príchod: ${rideTime(it)}", style = TaxidoType.supporting) }
                        receipt.startedAt?.let { Text("Začiatok: ${rideTime(it)}", style = TaxidoType.supporting) }
                        Text("Potvrdenie opisuje uvedenú jazdu a čas. Aktuálny stav sa overuje samostatne.", style = TaxidoType.supporting)
                    }
                }
                if (ride != null) {
                    RideRoute(s)
                    RideContact(s)
                    RideDetails(s)
                }
                TaxidoButton("Obnoviť údaje", onRefresh, enabled = !s.busy && !s.refreshing,
                    variant = TaxidoButtonVariant.TEXT, modifier = Modifier.fillMaxWidth())
            }
            // This slot and its label survive refresh, failed reads and busy -> idle transitions.
            if (pinnedActions) Surface(color = LocalTaxidoColors.current.surface) {
                Column(Modifier.fillMaxWidth().padding(horizontal = TaxidoSpacing.base, vertical = TaxidoSpacing.sm)) {
                    RideActions(s, onPrepare, onNavigation)
                }
            }
        }
        s.rideDecision?.let { RideConfirmation(it, s.canConfirmRide(), s.busy, onConfirm, onCancel) }
    }
}

@Composable
fun RideSharingPanel(s: DriverState, service: ShiftState, tracking: RideTrackingState, pending: Boolean,
    permission: Boolean, onStart: () -> Unit, onStop: () -> Unit) {
    TaxidoSurface(Modifier.fillMaxWidth().testTag("ride-sharing")) {
        RideHeading("Zdieľanie polohy počas jazdy", small = true)
        Text("Po zapnutí zdieľate polohu so zákazníkom tejto jazdy. ONLINE ani prijatie ponuky zdieľanie nezapína.", style = TaxidoType.supporting)
        val running = tracking.active || service.active
        Text(when {
            pending || service.status == ShiftStatus.STARTING -> "Overujeme jazdu a spúšťame zdieľanie."
            !permission -> "Chýba oprávnenie na polohu. Povoľte ho a potom znovu stlačte Zdieľať."
            service.status == ShiftStatus.NETWORK || tracking.status == LocationStatus.NETWORK -> "Zdieľanie je prerušené pripojením alebo obnovou session."
            tracking.status in setOf(LocationStatus.DISABLED, LocationStatus.UNAVAILABLE, LocationStatus.DENIED) -> "GPS nie je dostupné; poloha sa nezdieľa."
            !running -> service.reason ?: "Zdieľanie je vypnuté."
            tracking.receipt == null -> "Poloha zatiaľ nie je potvrdená serverom. Čakáme na použiteľnú GPS vzorku."
            else -> "Zdieľanie je zapnuté."
        }, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = TaxidoType.supporting)
        tracking.receipt?.let {
            Text("Server prijal polohu: ${rideTime(it.receivedAt)} · platnosť do ${rideTime(it.expiresAt)}", style = TaxidoType.supporting)
        }
        if (running || pending) TaxidoButton("Zastaviť zdieľanie", onStop,
            variant = TaxidoButtonVariant.SECONDARY, modifier = Modifier.fillMaxWidth().testTag("ride-sharing-stop"))
        else TaxidoButton("Zdieľať polohu počas jazdy", onStart, enabled = s.canPrepareRide(),
            modifier = Modifier.fillMaxWidth().testTag("ride-sharing-start"))
        Text("Po zastavení môže posledná poloha zostať dostupná do pôvodnej expirácie. Dokončenie jazdy zdieľanie ukončí.", style = TaxidoType.supporting)
    }
}

@Composable
private fun RideTask(s: DriverState) {
    val ride = requireNotNull(s.ride)
    Column(Modifier.testTag("active-ride-${ride.bookingId}").semantics { stateDescription = ridePhase(ride.status) },
        verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
        Text(if (s.hasVerifiedRide()) "AKTUÁLNA JAZDA" else "POSLEDNÝ ZNÁMY STAV", style = TaxidoType.supporting,
            color = LocalTaxidoColors.current.mutedForeground)
        RideHeading(ridePhase(ride.status))
        if (s.completion != null && s.completion.bookingId != ride.bookingId)
            RideReference("Aktuálna jazda", ride.bookingId.toString())
        Surface(color = LocalTaxidoColors.current.selected, contentColor = LocalTaxidoColors.current.onSelected,
            shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().padding(TaxidoSpacing.base), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                val target = if (ride.status == RideStatus.IN_PROGRESS) ride.stops.last() else ride.stops.first()
                Text(if (ride.status == RideStatus.IN_PROGRESS) "Cieľ jazdy" else "Miesto vyzdvihnutia", style = TaxidoType.supporting)
                Text(if (ride.status == RideStatus.IN_PROGRESS) "Cieľ zo servera" else "Vyzdvihnutie zo servera", style = TaxidoType.sectionHeading)
                if (s.hasVerifiedRide()) Text(stopCoordinates(target), style = TaxidoType.body)
                else Text("Presný bod čaká na aktuálne overenie.", style = TaxidoType.supporting)
                Text("Poštová adresa nie je dostupná.", style = TaxidoType.supporting)
                if (ride.status == RideStatus.IN_PROGRESS && ride.stops.size > 2)
                    Text("Medzizastávky: ${ride.stops.size - 2} · dodržte poradie servera.", style = TaxidoType.supporting)
            }
        }
        Text(when (ride.status) {
            RideStatus.ASSIGNED -> "Smerujte na miesto vyzdvihnutia. Príchod potvrďte až po bezpečnom zastavení."
            RideStatus.ARRIVED -> "Server potvrdil príchod. Jazdu začnite až po nastúpení cestujúceho."
            RideStatus.IN_PROGRESS -> "Pokračujte cez zastávky do cieľa. Jazdu dokončite až po bezpečnom zastavení."
        }, style = TaxidoType.supporting)
    }
}

@Composable
private fun RideReadStatus(s: DriverState, onRecovery: () -> Unit) {
    val state = s.activeRidePresentation()
    val (title, message) = when (state) {
        ActiveRidePresentation.INITIAL_LOADING -> "Načítavame jazdu" to "Čakáme na aktuálne údaje zo servera."
        ActiveRidePresentation.REFRESHING -> "Overujeme aktuálny stav" to "Počas overovania sú úkony a kontakt dočasne nedostupné."
        ActiveRidePresentation.FRESH_ACTIVE -> "Overené serverom" to "Úkony vykonávajte pri bezpečnom státí."
        ActiveRidePresentation.STALE -> "Údaje čakajú na overenie" to "Posledný známy stav nepovoľuje ďalší úkon. Obnovte údaje."
        ActiveRidePresentation.NETWORK_ERROR -> "Pripojenie nie je dostupné" to "Stav jazdy sa lokálne nemení. Obnovte údaje po návrate spojenia."
        ActiveRidePresentation.SERVER_ERROR -> "Údaje sa nepodarilo overiť" to driverFailure(s.failure ?: s.contactFailure!!)
        ActiveRidePresentation.ABSENT -> "Nemáte aktívnu jazdu" to "Server nevrátil aktívnu jazdu. Tento výsledok sám nepotvrdzuje dokončenie predchádzajúcej jazdy."
        ActiveRidePresentation.SUSPENDED -> "Vodičský profil je pozastavený" to "Kontakt a úkony jazdy sú zablokované."
        ActiveRidePresentation.PENDING_UNKNOWN -> "Výsledok príkazu nie je potvrdený" to
            if (s.pending?.operation == DriverOperation.COMPLETE) "Výsledok dokončenia nie je potvrdený. Chýbajúca alebo iná aktívna jazda nepotvrdzuje dokončenie pôvodnej jazdy."
            else "Nové úkony sú zablokované. Overte pôvodný výsledok v obnove."
        ActiveRidePresentation.CONFIRMED_RECEIPT -> "Výsledok potvrdený serverom" to
            if (s.fresh && s.rideFresh) "Server nevrátil aktívnu jazdu. Potvrdenie dokončenia patrí iba uvedenej jazde."
            else "Aktuálna aktívna jazda sa ešte overuje samostatne."
    }
    val c = LocalTaxidoColors.current
    Surface(color = when (state) {
        ActiveRidePresentation.FRESH_ACTIVE, ActiveRidePresentation.CONFIRMED_RECEIPT -> c.successBackground
        ActiveRidePresentation.NETWORK_ERROR, ActiveRidePresentation.SERVER_ERROR -> c.dangerBackground
        ActiveRidePresentation.STALE, ActiveRidePresentation.SUSPENDED, ActiveRidePresentation.PENDING_UNKNOWN -> c.warningBackground
        else -> c.surfaceAlt
    }, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(TaxidoSpacing.base), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
            Text(title, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = TaxidoType.button)
            Text(if (s.busy) "Spracúvame úkon. Počkajte na potvrdenie serverom." else message, style = TaxidoType.supporting)
            if (s.pending != null) {
                s.pending.bookingId?.let { RideReference("Pôvodná jazda", it.toString()) }
                TaxidoButton("Overiť pôvodný príkaz", onRecovery, enabled = !s.busy,
                    variant = TaxidoButtonVariant.SECONDARY, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun RideActions(s: DriverState, onPrepare: (DriverOperation) -> Unit, onNavigation: () -> Unit) {
    val ride = requireNotNull(s.ride)
    val operation = ride.status.nextRideOperation()
    TaxidoButton(rideAction(operation), { onPrepare(operation) }, enabled = s.canPrepareRide(),
        modifier = Modifier.fillMaxWidth().testTag("ride-primary-${ride.bookingId}"))
    TaxidoButton("Otvoriť navigáciu", onNavigation, variant = TaxidoButtonVariant.TEXT,
        enabled = s.canPrepareRide() && ride.status != RideStatus.ARRIVED, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun RideRoute(s: DriverState) {
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
            RideHeading("Trasa a zastávky", small = true)
            Text("Mapový náhľad tu nie je dostupný. Navigácia sa otvára samostatne.", style = TaxidoType.supporting)
            if (s.hasVerifiedRide()) {
                Text("Presné body zo servera nie sú overené poštové adresy.", style = TaxidoType.supporting)
                requireNotNull(s.ride).stops.forEach { stop -> key(stop.position) {
                    Row(horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                        Text("${stop.position + 1}", color = LocalTaxidoColors.current.primary, style = TaxidoType.sectionHeading)
                        Column(Modifier.weight(1f)) {
                            Text(when (stop.kind) { "PICKUP" -> "Vyzdvihnutie"; "DROPOFF" -> "Cieľ"; else -> "Medzizastávka ${stop.position}" }, style = TaxidoType.button)
                            Text(stopCoordinates(stop), style = TaxidoType.supporting)
                        }
                    }
                } }
            } else Text("Presné zastávky zobrazíme po novom serverovom overení.", style = TaxidoType.supporting)
        }
    }
}

@Composable
private fun RideContact(s: DriverState) {
    TaxidoSurface(Modifier.fillMaxWidth()) {
        RideHeading("Kontakt zákazníka", small = true)
        val contact = s.visibleRideContact()
        if (contact == null) Text("Kontakt zákazníka nie je dostupný.", style = TaxidoType.supporting)
        else {
            Text(contact.name, style = TaxidoType.button)
            Text(contact.phoneNumber, style = TaxidoType.body)
        }
        if (s.contactFailure != null) Text("Nedostupný kontakt nepotvrdzuje ukončenie jazdy.", style = TaxidoType.supporting)
    }
}

@Composable
private fun RideDetails(s: DriverState) {
    val ride = requireNotNull(s.ride)
    var expanded by remember(ride.bookingId) { mutableStateOf(false) }
    TaxidoSurface(Modifier.fillMaxWidth()) {
        RideHeading("Vozidlo a jazda", small = true)
        val vehicle = s.vehicle?.takeIf { it.vehicleId == ride.vehicleId }
        if (vehicle != null) {
            Text("${vehicle.brand} ${vehicle.model}", style = TaxidoType.button)
            Text(vehicle.registrationNumber, style = TaxidoType.body)
        } else Text("Podrobnosti priradeného vozidla nie sú dostupné.", style = TaxidoType.supporting)
        Text(if (s.hasVerifiedRide()) "Priradenie potvrdené serverom." else "Priradenie čaká na nové overenie.", style = TaxidoType.supporting)
        TaxidoButton(if (expanded) "Skryť podrobnosti jazdy" else "Podrobnosti jazdy", { expanded = !expanded }, variant = TaxidoButtonVariant.TEXT)
        if (expanded) {
            RideReference("Aktuálna jazda", ride.bookingId.toString())
            RideReference("Priradené vozidlo", ride.vehicleId.toString())
            ride.arrivedAt?.let { Text("Príchod: ${rideTime(it)}", style = TaxidoType.supporting) }
            ride.startedAt?.let { Text("Začiatok: ${rideTime(it)}", style = TaxidoType.supporting) }
        }
    }
}

@Composable
private fun CompletionReceipt(receipt: CompletionView) {
    TaxidoSurface(Modifier.fillMaxWidth().testTag("completion-${receipt.bookingId}")) {
        Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
            Text("DOKONČENÉ", color = LocalTaxidoColors.current.success, style = TaxidoType.button)
            RideHeading("Jazda dokončená")
            Text("Dokončenie potvrdil server.", color = LocalTaxidoColors.current.success)
            RideReference("Dokončená jazda", receipt.bookingId.toString())
            Text("Príchod: ${rideTime(receipt.arrivedAt)}\nZačiatok: ${rideTime(receipt.startedAt)}\nDokončenie: ${rideTime(receipt.completedAt)}", style = TaxidoType.supporting)
            Text("Potvrdenie patrí tejto jazde. Prípadná ďalšia aktívna jazda sa zobrazuje samostatne.", style = TaxidoType.supporting)
        }
    }
}

@Composable
private fun RideConfirmation(decision: RideDecision, enabled: Boolean, busy: Boolean, onConfirm: () -> Unit, onCancel: () -> Unit) {
    Dialog(onDismissRequest = { if (!busy) onCancel() }) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = LocalTaxidoColors.current.surface) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(TaxidoSpacing.lg)
                .semantics { paneTitle = rideAction(decision.operation) }, verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                RideHeading(rideAction(decision.operation))
                RideReference("Potvrdzovaná jazda", decision.ride.bookingId.toString())
                Text(when (decision.operation) {
                    DriverOperation.ARRIVE -> "Potvrďte, že ste bezpečne zastavili na mieste vyzdvihnutia. Príchod aj jeho čas musí potvrdiť server."
                    DriverOperation.START -> "Začnite až po nastúpení cestujúceho. Príchod navigácie sám nezačína jazdu. Začiatok aj jeho čas musí potvrdiť server."
                    else -> "Po príchode do cieľa bezpečne zastavte. Dokončenie uzatvorí jazdu a uvoľní rezervovanú kapacitu až po potvrdení serverom."
                })
                Text("Späť zatvorí potvrdenie bez odoslania.", style = TaxidoType.supporting)
                TaxidoButton(rideConfirmation(decision.operation), onConfirm, enabled = enabled, loading = busy,
                    modifier = Modifier.fillMaxWidth())
                TaxidoButton("Späť", onCancel, enabled = !busy, variant = TaxidoButtonVariant.TEXT, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun RideHeading(label: String, small: Boolean = false) {
    Text(label, Modifier.semantics { heading() }, style = if (small) TaxidoType.sectionHeading else TaxidoType.stepHeading)
}

@Composable
private fun RideReference(label: String, id: String) {
    Text("$label: $id", style = TaxidoType.supporting, color = LocalTaxidoColors.current.mutedForeground)
}

private fun stopCoordinates(stop: RideStop): String = "${stop.latitude}°, ${stop.longitude}°"
private fun rideTime(time: Instant): String = DateTimeFormatter.ofPattern("d. M. yyyy · HH:mm:ss z")
    .withZone(ZoneId.systemDefault()).format(time)
