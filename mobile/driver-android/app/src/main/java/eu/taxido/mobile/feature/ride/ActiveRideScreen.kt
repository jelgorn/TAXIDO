package eu.taxido.mobile.feature.ride

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.Approval
import eu.taxido.mobile.feature.driver.DriverSection
import eu.taxido.mobile.feature.driver.DriverState
import eu.taxido.mobile.feature.offers.DriverOperation

@Composable
fun ActiveRideScreen(s: DriverState, onPrepare: (DriverOperation) -> Unit, onConfirm: () -> Unit, onCancel: () -> Unit,
    onNavigation: () -> Unit = {}) {
    s.completion?.let { receipt ->
        Text("Server potvrdil COMPLETED", Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleLarge)
        Text("Dokončená jazda: ${receipt.bookingId}\nVodič: ${receipt.driverId}\nVozidlo: ${receipt.vehicleId}")
        Text("Príchod: ${receipt.arrivedAt}\nZačiatok: ${receipt.startedAt}\nDokončenie: ${receipt.completedAt}")
        Text("Tento receipt potvrdzuje uvedenú jazdu. Aktuálna aktívna jazda sa overuje samostatne.")
    }
    s.lifecycleReceipt?.let { Text("Server potvrdil stav ${it.status} pre jazdu ${it.bookingId}\nPríchod: ${it.arrivedAt ?: "nepotvrdený"}\nZačiatok: ${it.startedAt ?: "nepotvrdený"}") }
    if (!s.fresh || !s.rideFresh) {
        Text("Aktívna jazda čaká na nové serverové overenie.", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (s.contactFailure != null) Text("Kontakt zákazníka nie je dostupný. Obnovte aktívnu jazdu.")
        if (s.contactFailure == Failure.NETWORK) Text("Sieť je nedostupná. Kontakt nebol overený.")
        if (s.contactFailure == Failure.UNAVAILABLE) Text("Služba kontaktu je dočasne nedostupná.")
    } else {
        val ride = s.ride
        if (ride == null) Text("Server nevrátil aktívnu jazdu. Tento stav nepotvrdzuje dokončenie predchádzajúcej jazdy.")
        else {
            Text("Aktuálna jazda: ${ride.bookingId}")
            Button(onClick = onNavigation, enabled = !s.busy && s.pending == null && s.profile?.approvalStatus == Approval.APPROVED) { Text("Otvoriť navigáciu") }
            Text("Fáza jazdy: ${ride.status}\nVozidlo: ${ride.vehicleId}\nVodič: ${ride.driverId}\nPríchod: ${ride.arrivedAt ?: "nepotvrdený"}\nZačiatok: ${ride.startedAt ?: "nepotvrdený"}")
            Text("Body trasy zo servera", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Text("Presné body nie sú overené poštové adresy ani navigácia.")
            ride.stops.forEach { stop -> Text("${stop.position + 1}. ${when (stop.kind) { "PICKUP" -> "Pickup"; "DROPOFF" -> "Dropoff"; else -> "VIA" }}: ${stop.latitude}, ${stop.longitude}") }
            Text("Kontakt zákazníka", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            val contact = s.contact?.takeIf { it.bookingId == ride.bookingId && s.section == DriverSection.ACTIVE &&
                s.profile?.driverId == ride.driverId && s.profile.approvalStatus == Approval.APPROVED && s.pending == null && !s.busy }
            if (contact == null) Text("Kontakt zákazníka nie je dostupný.")
            else { Text(contact.name); Text(contact.phoneNumber) }
            if (s.profile?.approvalStatus == Approval.SUSPENDED) Text("Vodičský profil je pozastavený. Kontakt a lifecycle príkazy sú zamietnuté.")
            else if (s.profile?.approvalStatus != Approval.APPROVED) Text("Vodičský profil nie je schválený. Kontakt a lifecycle príkazy nie sú sprístupnené.")
            val operation = when (ride.status) { RideStatus.ASSIGNED -> DriverOperation.ARRIVE; RideStatus.ARRIVED -> DriverOperation.START; RideStatus.IN_PROGRESS -> DriverOperation.COMPLETE }
            Button(onClick = { onPrepare(operation) }, enabled = !s.busy && s.pending == null && s.contactFailure == null &&
                s.profile?.approvalStatus == Approval.APPROVED) { Text(rideAction(operation)) }
        }
    }
    s.rideDecision?.let { decision ->
        AlertDialog(onDismissRequest = onCancel, title = { Text(when (decision.operation) {
            DriverOperation.ARRIVE -> "Potvrdenie príchodu"; DriverOperation.START -> "Potvrdenie začiatku"; else -> "Potvrdenie dokončenia"
        }) }, text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Jazda: ${decision.ride.bookingId}")
            Text(if (decision.operation == DriverOperation.COMPLETE) "Dokončenie uzatvorí jazdu a uvoľní rezervovanú kapacitu."
                else "${rideAction(decision.operation)} pre uvedenú jazdu? Stav a čas potvrdí server.")
        } }, confirmButton = {
            TextButton(onClick = onConfirm, enabled = !s.busy && s.fresh && s.rideFresh) { Text("Potvrdiť ${decision.operation}") }
        }, dismissButton = { TextButton(onClick = onCancel) { Text("Späť") } })
    }
}

fun rideAction(operation: DriverOperation) = when (operation) {
    DriverOperation.ARRIVE -> "Potvrdiť príchod"
    DriverOperation.START -> "Začať jazdu"
    DriverOperation.COMPLETE -> "Dokončiť jazdu"
    else -> error("Not a lifecycle action")
}
