package eu.taxido.mobile.feature.recovery

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.window.Dialog
import eu.taxido.mobile.core.ui.design.*
import eu.taxido.mobile.feature.driver.DriverState
import eu.taxido.mobile.feature.offers.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** No reads or writes on composition, Back or dismiss. Callbacks belong to the original ViewModel. */
@Composable
fun DriverRecoveryScreen(state: DriverState, accountId: UUID, onReconcile: () -> Unit, onRetry: (PendingCommand) -> Unit,
    onActiveRide: () -> Unit = {}) {
    val presentation = state.recoveryPresentation(accountId)
    val showIntent = state.canShowRecoveryIntent(accountId)
    val canRetry = state.canRetryRecovery(accountId)
    var confirmation by remember(state.pending, accountId, canRetry) { mutableStateOf<PendingCommand?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(TaxidoSpacing.base)
        .semantics { paneTitle = "Obnova pôvodného príkazu" }, verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
        Text("BEZPEČNÁ OBNOVA", style = TaxidoType.supporting)
        Text(if (state.pending != null)
            "Výsledok posledného príkazu zatiaľ nevieme potvrdiť." else if (presentation == RecoveryPresentation.CONFIRMED_RESULT)
            "Potvrdený výsledok" else "Obnova príkazu", Modifier.semantics { heading() }, style = TaxidoType.stepHeading)
        TaxidoSurface(Modifier.fillMaxWidth().testTag("recovery-status").semantics {
            liveRegion = LiveRegionMode.Polite; stateDescription = presentation.name
        }) {
            Text(recoveryMessage(presentation), color = when (presentation) {
                RecoveryPresentation.CONFIRMED_RESULT -> LocalTaxidoColors.current.success
                RecoveryPresentation.STORAGE_FAILURE, RecoveryPresentation.AUTH_INVALID, RecoveryPresentation.ACCOUNT_MISMATCH,
                RecoveryPresentation.PROTOCOL_FAILURE -> LocalTaxidoColors.current.danger
                else -> LocalTaxidoColors.current.warning
            })
            if (state.busy || state.refreshing) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Overovanie prebieha…") }
        }
        if (showIntent) state.pending?.let { intent ->
            TaxidoSurface(Modifier.fillMaxWidth()) {
                Text(recoveryOperation(intent), Modifier.semantics { heading() }, style = TaxidoType.sectionHeading)
                Text("Pôvodný zámer: ${rideTime(intent.createdAt)}", style = TaxidoType.supporting)
                Text(when (intent.operation) {
                    DriverOperation.PRESENCE -> "Overujeme pôvodnú zmenu dostupnosti vodiča."
                    DriverOperation.ACCEPT -> "Overujeme prijatie pôvodnej ponuky. Ďalšiu ponuku zatiaľ nemožno prijať."
                    DriverOperation.DECLINE -> "Overujeme odmietnutie pôvodnej ponuky. Expirácia sama odmietnutie nepotvrdzuje."
                    DriverOperation.ARRIVE -> "Overujeme príchod k pôvodnej jazde. Navigačný príchod nie je potvrdením servera."
                    DriverOperation.START -> "Overujeme začatie pôvodnej jazdy. Výsledok neurčuje lokálne tlačidlo."
                    DriverOperation.COMPLETE -> "Výsledok dokončenia nie je potvrdený. Chýbajúca aktívna jazda ani nová jazda B nepotvrdzuje dokončenie pôvodnej A."
                })
                RecoveryReference(intent)
            }
        }
        if (state.pending != null || presentation !in setOf(RecoveryPresentation.EMPTY, RecoveryPresentation.CONFIRMED_RESULT)) {
            Text("Overenie iba číta stav. Neodosiela druhý príkaz.", style = TaxidoType.supporting)
            TaxidoButton("Overiť výsledok", onReconcile, enabled = !state.busy && presentation !in setOf(
                RecoveryPresentation.AUTH_INVALID, RecoveryPresentation.ACCOUNT_MISMATCH), loading = state.busy,
                modifier = Modifier.fillMaxWidth())
            if (showIntent) TaxidoButton("Zopakovať pôvodný príkaz", { confirmation = state.pending },
                enabled = state.canRetryRecovery(accountId), variant = TaxidoButtonVariant.SECONDARY,
                modifier = Modifier.fillMaxWidth())
        }
        // Receipts remain separate from uncertainty. A previous receipt never resolves a pending intent.
        if (state.pending == null && presentation == RecoveryPresentation.CONFIRMED_RESULT) {
            state.completion?.let {
                TaxidoSurface(Modifier.fillMaxWidth()) {
                    Text("Jazda dokončená", style = TaxidoType.sectionHeading)
                    Text("Dokončená jazda: ${it.bookingId}")
                    Text("Dokončenie potvrdil server: ${rideTime(it.completedAt)}")
                }
            }
            state.accepted?.let { Text("Server potvrdil prijatie ponuky ${it.acceptedOfferId}. Jazda: ${it.bookingId}. Potvrdené: ${rideTime(it.confirmedAt)}") }
            state.declined?.let { Text("Server potvrdil odmietnutie ponuky ${it.offerId}.") }
            state.lifecycleReceipt?.let { Text("Serverový stav jazdy ${it.bookingId}: ${it.status}.") }
        }
        if (state.pending == null && state.fresh && state.profile != null)
            Text("Overená dostupnosť: ${if (state.profile.online) "ONLINE" else "OFFLINE"}.", style = TaxidoType.supporting)
        Text("Späť iba opustí obrazovku. Pôvodný zámer sa tým nevymaže.", style = TaxidoType.supporting)
        TaxidoButton("Zobraziť aktívnu jazdu", onActiveRide, enabled = !state.busy,
            variant = TaxidoButtonVariant.TEXT, modifier = Modifier.fillMaxWidth())
    }
    // Bind confirmation to the entire immutable original intent, including timestamp and identities.
    confirmation?.takeIf { it == state.pending && state.canRetryRecovery(accountId) }?.let { original ->
        Dialog(onDismissRequest = { confirmation = null }) {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = LocalTaxidoColors.current.surface) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(TaxidoSpacing.base)
                    .testTag("recovery-retry-confirmation"), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                    Text("Zopakovať pôvodný príkaz?", Modifier.semantics { heading() }, style = TaxidoType.sectionHeading)
                    Text(recoveryOperation(original), style = TaxidoType.sectionHeading)
                    Text("Opakovanie sa vzťahuje výhradne na tento pôvodný príkaz. Nevytvorí nový zámer ani neovláda novú jazdu alebo inú ponuku. Výsledok overí server.")
                    Text("Pôvodný zámer: ${original.createdAt}", style = TaxidoType.supporting)
                    RecoveryReference(original)
                    Text("Vodič: ${original.driverId}\nVozidlo: ${original.vehicleId ?: "nevzťahuje sa"}", style = TaxidoType.supporting)
                    TaxidoButton("Áno, zopakovať pôvodný príkaz", {
                        if (state.pending == original && state.canRetryRecovery(accountId)) { confirmation = null; onRetry(original) }
                    }, modifier = Modifier.fillMaxWidth())
                    TaxidoButton("Späť", { confirmation = null }, variant = TaxidoButtonVariant.TEXT,
                        modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun RecoveryReference(intent: PendingCommand) {
    Text("Presná referencia pôvodnej operácie: ${intent.operation}", style = TaxidoType.supporting)
    intent.offerId?.let { Text("Pôvodná ponuka: $it", style = TaxidoType.supporting) }
    intent.bookingId?.let { Text("Pôvodná jazda: $it", style = TaxidoType.supporting) }
}

private fun rideTime(time: Instant): String = DateTimeFormatter.ofPattern("d. M. yyyy · HH:mm:ss z")
    .withZone(ZoneId.systemDefault()).format(time)
