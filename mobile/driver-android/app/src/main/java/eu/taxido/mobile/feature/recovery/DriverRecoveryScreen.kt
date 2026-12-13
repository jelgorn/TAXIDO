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
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.login.*
import eu.taxido.mobile.feature.session.*
import eu.taxido.mobile.feature.settings.*
import androidx.compose.foundation.background
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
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
    Column(Modifier.fillMaxSize().background(DriverStyle.background).verticalScroll(rememberScrollState()).padding(20.dp)
        .semantics { paneTitle = "Obnova pôvodného príkazu" }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DriverText("BEZPEČNÁ OBNOVA", color = DriverStyle.muted)
        DriverText(if (state.pending != null)
            "Výsledok posledného príkazu zatiaľ nevieme potvrdiť." else if (presentation == RecoveryPresentation.CONFIRMED_RESULT)
            "Potvrdený výsledok" else "Obnova príkazu", modifier = Modifier.semantics { heading() }, size = 22, bold = true)
        DriverPanel(Modifier.fillMaxWidth().testTag("recovery-status").semantics {
            liveRegion = LiveRegionMode.Polite; stateDescription = presentation.name
        }) {
            DriverText(recoveryMessage(presentation), color = when (presentation) {
                RecoveryPresentation.CONFIRMED_RESULT -> androidx.compose.ui.graphics.Color(0xFF9BCEB1)
                RecoveryPresentation.STORAGE_FAILURE, RecoveryPresentation.AUTH_INVALID, RecoveryPresentation.ACCOUNT_MISMATCH,
                RecoveryPresentation.PROTOCOL_FAILURE -> androidx.compose.ui.graphics.Color(0xFFF2B7B1)
                else -> DriverStyle.accent
            })
            state.recoveredRideCommand?.takeIf {
                it.accountId == accountId && presentation in setOf(RecoveryPresentation.CONFIRMED_RESULT, RecoveryPresentation.RIDE_ENDED)
            }?.let {
                DriverText(recoveryOperation(it), bold = true)
                DriverText("Pôvodná jazda: ${it.bookingId}", color = DriverStyle.muted)
            }
            if (state.busy || state.refreshing) { LinearProgressIndicator(Modifier.fillMaxWidth(),color=DriverStyle.accent); DriverText("Overovanie prebieha…") }
        }
        if (showIntent) state.pending?.let { intent ->
            DriverPanel(Modifier.fillMaxWidth()) {
                DriverText(recoveryOperation(intent), modifier = Modifier.semantics { heading() }, size = 18, bold = true)
                DriverText("Pôvodný zámer: ${rideTime(intent.createdAt)}", color = DriverStyle.muted)
                DriverText(when (intent.operation) {
                    DriverOperation.PRESENCE -> "Overujeme pôvodnú zmenu dostupnosti vodiča."
                    DriverOperation.ACCEPT -> "Overte pôvodnú ponuku po obnovení spojenia. Overenie nepotrebuje GPS. Počas overovania nemožno prijať ďalšiu ponuku."
                    DriverOperation.DECLINE -> "Overujeme odmietnutie pôvodnej ponuky. Expirácia sama odmietnutie nepotvrdzuje."
                    DriverOperation.ARRIVE -> "Overujeme príchod k pôvodnej jazde. Navigačný príchod nie je potvrdením servera."
                    DriverOperation.START -> "Overujeme začatie pôvodnej jazdy. Výsledok neurčuje lokálne tlačidlo."
                    DriverOperation.COMPLETE -> "Výsledok dokončenia nie je potvrdený. Chýbajúca aktívna jazda ani nová jazda B nepotvrdzuje dokončenie pôvodnej A."
                    DriverOperation.ABORT -> "Výsledok zrušenia sa overuje z potvrdenia pôvodnej jazdy."
                })
                intent.abortReason?.let { DriverText(it.label) }
                RecoveryReference(intent)
            }
        }
        if (state.pending != null || presentation !in setOf(RecoveryPresentation.EMPTY, RecoveryPresentation.CONFIRMED_RESULT)) {
            DriverText("Overenie iba číta stav. Neodosiela druhý príkaz.", color = DriverStyle.muted)
            DriverButton("Overiť výsledok", onReconcile, enabled = !state.busy && presentation !in setOf(
                RecoveryPresentation.AUTH_INVALID, RecoveryPresentation.ACCOUNT_MISMATCH), loading = state.busy,
                modifier = Modifier.fillMaxWidth())
            if (showIntent && state.pending?.operation != DriverOperation.ACCEPT) DriverButton("Zopakovať pôvodný príkaz", { confirmation = state.pending },
                enabled = state.canRetryRecovery(accountId), secondary = true,
                modifier = Modifier.fillMaxWidth())
        }
        // Receipts remain separate from uncertainty. A previous receipt never resolves a pending intent.
        if (state.pending == null && presentation == RecoveryPresentation.CONFIRMED_RESULT && state.recoveredRideCommand == null) {
            state.aborted?.let {
                DriverPanel(Modifier.fillMaxWidth()) {
                    DriverText("Zrušenie potvrdené", size = 18, bold = true)
                    DriverText("Server ukončil jazdu ${it.bookingId}.")
                    DriverText(rideTime(it.abortedAt))
                }
            }
            state.completion?.let {
                DriverPanel(Modifier.fillMaxWidth()) {
                    DriverText("Jazda dokončená", size = 18, bold = true)
                    DriverText("Dokončená jazda: ${it.bookingId}")
                    DriverText("Dokončenie potvrdil server: ${rideTime(it.completedAt)}")
                }
            }
            state.accepted?.let { DriverText("Server potvrdil prijatie ponuky ${it.acceptedOfferId}. Jazda: ${it.bookingId}. Potvrdené: ${rideTime(it.confirmedAt)}") }
            state.declined?.let { DriverText("Server potvrdil odmietnutie ponuky ${it.offerId}.") }
            if (state.decisionOutcome == DecisionOutcome.CONFIRMED_COMMITTED && state.accepted == null && state.declined == null)
                DriverText("Pôvodné rozhodnutie je potvrdené historickým stavom ponuky. Aktuálna jazda sa overuje samostatne.")
            state.lifecycleReceipt?.let { DriverText("Serverový stav jazdy ${it.bookingId}: ${it.status}.") }
        }
        if (state.pending == null && state.fresh && state.profile != null)
            DriverText("Overená dostupnosť: ${if (state.profile.online) "ONLINE" else "OFFLINE"}.", color = DriverStyle.muted)
        DriverText("Späť iba opustí obrazovku. Pôvodný zámer sa tým nevymaže.", color = DriverStyle.muted)
        DriverButton("Zobraziť aktívnu jazdu", onActiveRide, enabled = !state.busy,
            secondary = true, modifier = Modifier.fillMaxWidth())
    }
    // Bind confirmation to the entire immutable original intent, including timestamp and identities.
    confirmation?.takeIf { it == state.pending && state.canRetryRecovery(accountId) }?.let { original ->
        Dialog(onDismissRequest = { confirmation = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().testTag("recovery-retry-confirmation")) {
                DriverDialog("Zopakovať pôvodný príkaz?",
                    "Opakovanie sa vzťahuje výhradne na tento pôvodný príkaz. Nevytvorí nový zámer ani neovláda novú jazdu alebo inú ponuku. Výsledok overí server.",
                    "Áno, zopakovať pôvodný príkaz", {
                        if (state.pending == original && state.canRetryRecovery(accountId)) { confirmation = null; onRetry(original) }
                    }, { confirmation = null }, details = {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            DriverHeading(recoveryOperation(original),18)
                            DriverText("Pôvodný zámer: ${original.createdAt}",14,color=DriverStyle.muted)
                            RecoveryReference(original)
                            DriverText("Vodič: ${original.driverId}\nVozidlo: ${original.vehicleId ?: "nevzťahuje sa"}",14,color=DriverStyle.muted)
                        }
                    })
            }
        }
    }
}

@Composable
private fun RecoveryReference(intent: PendingCommand) {
    DriverText("Presná referencia pôvodnej operácie: ${intent.operation}", color = DriverStyle.muted)
    intent.offerId?.let { DriverText("Pôvodná ponuka: $it", color = DriverStyle.muted) }
    intent.bookingId?.let { DriverText("Pôvodná jazda: $it", color = DriverStyle.muted) }
}

private fun rideTime(time: Instant): String = DateTimeFormatter.ofPattern("d. M. yyyy · HH:mm:ss z")
    .withZone(ZoneId.systemDefault()).format(time)
