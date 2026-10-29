package eu.taxido.mobile.feature.offers

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import eu.taxido.mobile.core.ui.design.*
import eu.taxido.mobile.feature.driver.*
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.delay

/** Presentation only. Selection, reads, confirmation and commands belong to DriverViewModel. */
@Composable
fun DriverOffersScreen(state: DriverState, onRefresh: () -> Unit, onSelect: (UUID?) -> Unit,
    onPage: (Int) -> Unit, onPrepare: (DriverOperation) -> Unit, onConfirm: () -> Unit,
    onCancel: () -> Unit, onRecovery: () -> Unit, onActiveRide: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Leave the full page scrollable when large text or a short viewport needs the action space.
        val pinnedActions = maxHeight >= 480.dp && LocalDensity.current.fontScale < 1.5f &&
            state.selectedId != null && state.detail?.actionable == true
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(TaxidoSpacing.base),
                verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                OfferHeading(if (state.selectedId == null) "Ponuky jázd" else "Detail ponuky")
                Text("Rozhodujte sa pri bezpečnom státí.", style = TaxidoType.supporting,
                    color = LocalTaxidoColors.current.mutedForeground)
                // Keep controls at the same composition positions during polling and countdown updates.
                if (state.busy) OfferNotice("Spracúvame rozhodnutie", "Počkajte na overenie výsledku serverom.")
                if (state.refreshing) Text("Obnovovanie…", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = TaxidoType.supporting)
                state.failure?.let { OfferNotice("Údaje sa nepodarilo overiť", driverFailure(it)) }
                if (!state.fresh && (state.offers != null || state.selectedId != null))
                    Text("Neaktuálny stav · pred rozhodnutím je potrebné nové serverové overenie.",
                        color = LocalTaxidoColors.current.warning, style = TaxidoType.supporting)
                state.pending?.let {
                    OfferNotice("Výsledok príkazu nie je potvrdený", "Nové rozhodnutia sú zablokované. Overte pôvodný výsledok.")
                    TaxidoButton("Overiť pôvodný príkaz", onRecovery, enabled = !state.busy, modifier = Modifier.fillMaxWidth())
                }
                state.accepted?.takeIf { state.selectedId == null || state.selectedId == it.acceptedOfferId }?.let {
                    TaxidoSurface(Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                            OfferHeading("Ponuka prijatá")
                            Text("Server potvrdil ASSIGNED", color = LocalTaxidoColors.current.success)
                            Text("Potvrdené ${offerTime(it.confirmedAt)}. Aktuálny stav overte v aktívnej jazde.", style = TaxidoType.supporting)
                            OfferReference(it.acceptedOfferId)
                            Text("Jazda: ${it.bookingId}", style = TaxidoType.supporting, color = LocalTaxidoColors.current.mutedForeground)
                            TaxidoButton("Zobraziť aktívnu jazdu", onActiveRide, enabled = !state.busy, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                state.declined?.takeIf { state.selectedId == null || state.selectedId == it.offerId }?.let {
                    TaxidoSurface(Modifier.fillMaxWidth()) {
                        OfferHeading("Ponuka odmietnutá")
                        Text("Server potvrdil DECLINED", color = LocalTaxidoColors.current.mutedForeground)
                        it.respondedAt?.let { time -> Text("Potvrdené ${offerTime(time)}", style = TaxidoType.supporting) }
                        OfferReference(it.offerId)
                    }
                }
                if (state.selectedId == null) DriverOfferList(state, onSelect, onPage)
                else {
                    DriverOfferDetail(state)
                    if (!pinnedActions && state.detail != null) OfferActions(state, onPrepare)
                }
                TaxidoButton("Obnoviť údaje", onRefresh, variant = TaxidoButtonVariant.TEXT,
                    enabled = !state.busy && !state.refreshing)
            }
            if (pinnedActions) Surface(color = LocalTaxidoColors.current.surface) {
                Column(Modifier.fillMaxWidth().padding(horizontal = TaxidoSpacing.base, vertical = TaxidoSpacing.sm)) {
                    OfferActions(state, onPrepare)
                }
            }
        }
        state.decision?.let { DriverOfferConfirmation(it, state.busy, onConfirm, onCancel) }
    }
}

@Composable
private fun DriverOfferList(state: DriverState, onSelect: (UUID?) -> Unit, onPage: (Int) -> Unit) {
    val page = state.offers
    when {
        page == null && state.failure == null -> OfferNotice("Načítavame ponuky", "Čakáme na údaje zo servera.")
        page == null -> Text("Zoznam ponúk nie je dostupný.")
        page.items.isEmpty() -> TaxidoSurface(Modifier.fillMaxWidth()) {
            OfferHeading("Zatiaľ nemáte ponuky jázd")
            Text("Nové ponuky sa objavia po serverovom overení. Dostupnosť pre jazdy skontrolujte na Domove.")
        }
        else -> page.items.forEach { offer -> key(offer.offerId) {
            DriverOfferCard(offer, state.fresh, !state.busy && state.pending == null) { onSelect(offer.offerId) }
        } }
    }
    // These are server pages, never a local slice. Keep previous available after a failed page read.
    Text("Strana ${(page?.page ?: state.page) + 1}", style = TaxidoType.supporting)
    val enabled = !state.busy && !state.refreshing && state.pending == null
    TaxidoButton("Predchádzajúca strana", { onPage(state.page - 1) }, variant = TaxidoButtonVariant.TEXT,
        enabled = enabled && state.page > 0)
    TaxidoButton("Ďalšia strana", { onPage(state.page + 1) }, variant = TaxidoButtonVariant.SECONDARY,
        enabled = enabled && state.fresh && page?.hasNext == true && state.page < 10000)
}

@Composable
fun DriverOfferCard(offer: OfferView, fresh: Boolean, enabled: Boolean, onOpen: () -> Unit) {
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
            OfferStatusLabel(offer)
            Text("Ponuka jazdy · ${offerCategory(offer.vehicleCategory)}", Modifier.semantics { heading() }, style = TaxidoType.sectionHeading)
            Text("Platnosť do ${offerTime(offer.expiresAt)}", style = TaxidoType.supporting)
            Text(if (!fresh) "Dostupnosť čaká na overenie" else if (offer.actionable) "Dostupná na rozhodnutie" else "Nie je dostupná na rozhodnutie",
                style = TaxidoType.supporting, color = LocalTaxidoColors.current.mutedForeground)
            TaxidoButton("Otvoriť detail", onOpen, variant = TaxidoButtonVariant.SECONDARY,
                enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("offer-open-${offer.offerId}"))
        }
    }
}

@Composable
private fun DriverOfferDetail(state: DriverState) {
    val offer = state.detail
    if (offer == null) {
        OfferNotice(if (state.failure == null) "Načítavame detail ponuky" else "Detail ponuky nie je dostupný",
            "Rozhodnutie bude dostupné až po čerstvom overení tejto ponuky.")
        return
    }
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
            OfferStatusLabel(offer)
            OfferHeading("Ponuka jazdy · ${offerCategory(offer.vehicleCategory)}")
            OfferValidity(offer.expiresAt)
            Text(if (offer.actionable && state.fresh) "Server ponuku označil ako dostupnú. Pred potvrdením ju znova overíme."
                else "Ponuka teraz nie je dostupná na rozhodnutie.")
            HorizontalDivider(color = LocalTaxidoColors.current.divider)
            Text("Približný priebeh trasy", Modifier.semantics { heading() }, style = TaxidoType.sectionHeading)
            Text("Oblasti s presnosťou 0,01°. Nejde o presné adresy ani navigačnú trasu.", style = TaxidoType.supporting,
                color = LocalTaxidoColors.current.mutedForeground)
            offer.routePreview.forEach { point -> key(point.position) {
                Column {
                    Text(when (point.kind) {
                        "PICKUP" -> "Oblasť nástupu"
                        "DROPOFF" -> "Oblasť cieľa"
                        else -> "Priebežná oblasť · ${point.position}"
                    }, style = TaxidoType.button)
                    Text(String.format(Locale.ROOT, "%.2f°, %.2f°", point.latitude, point.longitude), style = TaxidoType.supporting)
                }
            } }
            if (offer.routePreview.isEmpty()) Text("Približné body trasy nie sú dostupné.")
            Text("Presné miesta budú dostupné v aktívnej jazde po potvrdenom prijatí.", style = TaxidoType.supporting)
            OfferReference(offer.offerId)
        }
    }
}

@Composable
private fun OfferActions(state: DriverState, onPrepare: (DriverOperation) -> Unit) {
    val enabled = state.canDecideOffer()
    TaxidoButton("Prijať túto ponuku", { onPrepare(DriverOperation.ACCEPT) }, enabled = enabled,
        modifier = Modifier.fillMaxWidth())
    TaxidoButton("Odmietnuť túto ponuku", { onPrepare(DriverOperation.DECLINE) }, enabled = enabled,
        variant = TaxidoButtonVariant.TEXT, modifier = Modifier.fillMaxWidth())
}

/** The local clock is a display hint; it never changes effectiveStatus or authorizes a command. */
@Composable
private fun OfferValidity(expiresAt: Instant) {
    var now by remember(expiresAt) { mutableStateOf(Instant.now()) }
    LaunchedEffect(expiresAt) { while (true) { delay(1000); now = Instant.now() } }
    Text("Platnosť do ${offerTime(expiresAt)}", style = TaxidoType.button)
    Text(offerRemaining(expiresAt, now), style = TaxidoType.supporting, color = LocalTaxidoColors.current.mutedForeground)
}

@Composable
fun DriverOfferConfirmation(decision: OfferDecision, busy: Boolean, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val accept = decision.operation == DriverOperation.ACCEPT
    Dialog(onDismissRequest = { if (!busy) onCancel() }) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = LocalTaxidoColors.current.surface) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(TaxidoSpacing.lg)
                .semantics { paneTitle = if (accept) "Potvrdiť prijatie" else "Potvrdiť odmietnutie" },
                verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                OfferHeading(if (accept) "Potvrdiť prijatie" else "Potvrdiť odmietnutie")
                Text("Ponuka jazdy · ${offerCategory(decision.offer.vehicleCategory)}", style = TaxidoType.sectionHeading)
                Text("Platnosť do ${offerTime(decision.offer.expiresAt)}", style = TaxidoType.supporting)
                OfferReference(decision.offer.offerId)
                Text(if (accept) "Prijatím sa zaväzujete vykonať túto jazdu. Pridelenie platí až po potvrdení serverom."
                    else "Odmietnutím túto ponuku neprijmete. Výsledok odmietnutia musí potvrdiť server.")
                Text("Rozhodnutie znovu overí server. Späť zatvorí potvrdenie bez odoslania.", style = TaxidoType.supporting)
                TaxidoButton(if (accept) "Áno, prijať ponuku" else "Áno, odmietnuť ponuku", onConfirm,
                    enabled = !busy, loading = busy, modifier = Modifier.fillMaxWidth(),
                    variant = if (accept) TaxidoButtonVariant.PRIMARY else TaxidoButtonVariant.DESTRUCTIVE)
                TaxidoButton("Späť", onCancel, enabled = !busy, variant = TaxidoButtonVariant.TEXT,
                    modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun OfferStatusLabel(offer: OfferView) {
    val c = LocalTaxidoColors.current
    Surface(color = if (offer.effectiveStatus == OfferStatus.ACCEPTED) c.successBackground else c.surfaceAlt,
        contentColor = if (offer.effectiveStatus == OfferStatus.ACCEPTED) c.success else c.mutedForeground,
        shape = MaterialTheme.shapes.small) {
        Text(offerStatus(offer.effectiveStatus), Modifier.padding(horizontal = TaxidoSpacing.md, vertical = TaxidoSpacing.sm),
            style = TaxidoType.supporting)
    }
}

@Composable
private fun OfferHeading(label: String) { Text(label, Modifier.semantics { heading() }, style = TaxidoType.stepHeading) }

@Composable
private fun OfferReference(id: UUID) {
    Text("Referencia ponuky: $id", style = TaxidoType.supporting, color = LocalTaxidoColors.current.mutedForeground)
}

@Composable
private fun OfferNotice(title: String, message: String) {
    Surface(color = LocalTaxidoColors.current.surfaceAlt, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(TaxidoSpacing.base), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
            Text(title, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = TaxidoType.sectionHeading)
            Text(message, style = TaxidoType.supporting)
        }
    }
}

fun DriverState.canDecideOffer(): Boolean = fresh && !busy && pending == null && decision == null &&
    selectedId != null && detail?.offerId == selectedId && detail.actionable

fun offerCategory(category: VehicleCategory): String = when (category) {
    VehicleCategory.ECONOMY -> "Economy"
    VehicleCategory.BUSINESS -> "Business"
    VehicleCategory.FIRST_CLASS -> "First Class"
    VehicleCategory.XX7 -> "XX7"
}

fun offerStatus(status: OfferStatus): String = when (status) {
    OfferStatus.OFFERED -> "Ponúknutá · OFFERED"
    OfferStatus.ACCEPTED -> "Prijatá · ACCEPTED"
    OfferStatus.DECLINED -> "Odmietnutá · DECLINED"
    OfferStatus.EXPIRED -> "Platnosť uplynula · EXPIRED"
    OfferStatus.REVOKED -> "Odvolaná · REVOKED"
}

fun offerRemaining(expiresAt: Instant, now: Instant): String {
    val seconds = Duration.between(now, expiresAt).seconds
    return if (seconds > 0) "Zostáva približne $seconds s · dostupnosť overuje server."
        else "Čas platnosti podľa zariadenia uplynul · dostupnosť overuje server."
}

private fun offerTime(time: Instant): String = DateTimeFormatter.ofPattern("d. M. HH:mm:ss")
    .withZone(ZoneId.systemDefault()).format(time)
