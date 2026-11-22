package eu.taxido.customer.feature.booking

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import eu.taxido.customer.core.maps.CustomerMapAdapter
import eu.taxido.customer.core.network.BookingScope
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.core.ui.message
import eu.taxido.customer.feature.route.*
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

fun BookingStatus.label() = when (this) {
    BookingStatus.SEARCHING -> "Hľadáme dostupného vodiča."
    BookingStatus.ASSIGNED -> "Vodič prijal jazdu."
    BookingStatus.ARRIVED -> "Vodič dorazil."
    BookingStatus.IN_PROGRESS -> "Jazda prebieha."
    BookingStatus.COMPLETED -> "Jazda bola dokončená."
    BookingStatus.CANCELLED -> "Objednávka bola zrušená."
    BookingStatus.EXPIRED -> "Hľadanie vodiča sa skončilo."
    BookingStatus.ABORTED -> "Jazda bola ukončená."
    BookingStatus.WAITING_PAYMENT -> "Objednávka čaká na platbu."
    BookingStatus.UNKNOWN -> "Stav jazdy zatiaľ nepoznáme."
}
private fun java.time.Instant.display() = DateTimeFormatter.ofPattern("d. M. yyyy · HH:mm").withZone(ZoneId.systemDefault()).format(this)

@Composable
fun RideScreen(state: RideState, scope: BookingScope, id: UUID?, model: RideViewModel,
    map: CustomerMapAdapter, select: (UUID) -> Unit, list: (BookingScope) -> Unit, home: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(model, lifecycle, scope, id) {
        fun update() = model.show(scope, id, lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        val observer = LifecycleEventObserver { _, _ -> update() }
        lifecycle.lifecycle.addObserver(observer); update()
        onDispose { lifecycle.lifecycle.removeObserver(observer); model.show(scope, id, false) }
    }
    BackHandler { if (id != null) list(scope) else home() }
    if (id == null) {
        TaxidoFormLayout(if (scope == BookingScope.ACTIVE) "Moje jazdy" else "História jázd", "Potvrdené údaje zo služby TAXIDO.") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                TaxidoButton("Aktívne", { list(BookingScope.ACTIVE) }, Modifier.weight(1f), if (scope == BookingScope.ACTIVE) TaxidoButtonVariant.PRIMARY else TaxidoButtonVariant.SECONDARY)
                TaxidoButton("História", { list(BookingScope.HISTORY) }, Modifier.weight(1f), if (scope == BookingScope.HISTORY) TaxidoButtonVariant.PRIMARY else TaxidoButtonVariant.SECONDARY)
            }
            state.failure?.let { TaxidoFormFeedback(it.message(), TaxidoFeedbackTone.ERROR) }
            if (state.loading) TaxidoFormFeedback("Načítavame jazdy…")
            if (state.loaded && state.items.isEmpty()) Text(if (scope == BookingScope.ACTIVE) "Nemáte potvrdené aktívne jazdy." else "História je zatiaľ prázdna.")
            state.items.forEach { item -> key(item.id) { BookingHistoryRow(item) { select(item.id) } } }
            if (state.cursor != null) TaxidoButton("Načítať ďalšie", model::more, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY, enabled = !state.loading)
            TaxidoButton("Obnoviť zoznam", model::refresh, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY, enabled = !state.loading)
            TaxidoButton("Späť na úvod", home, variant = TaxidoButtonVariant.TEXT)
        }
    } else {
        var cancel by remember(id) { mutableStateOf(false) }
        if (cancel) CancelConfirmationDialog({ cancel = false }, { cancel = false; model.cancel() })
        ActiveBookingScreen(state, map, { cancel = true }, model::refresh, { list(scope) }, home)
    }
}

@Composable
fun BookingHistoryRow(item: BookingListItem, open: () -> Unit) {
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
            Text(item.status.label(), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(item.createdAt.display())
            Text("${item.category.name} · ${if (item.paymentMethod == "CARD") "Karta" else "Hotovosť"} · ${item.gross.toPlainString()} €")
            TaxidoButton("Detail jazdy ${item.id.toString().take(8)}", open, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
        }
    }
}

@Composable
fun ActiveBookingScreen(state: RideState, map: CustomerMapAdapter, cancel: () -> Unit, refresh: () -> Unit,
    back: () -> Unit, home: () -> Unit) {
    val detail = state.detail
    val font = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 500.dp || font > 1.3f
        Column(if (compact) Modifier.fillMaxSize().verticalScroll(rememberScrollState()) else Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = TaxidoSpacing.base), horizontalArrangement = Arrangement.SpaceBetween) {
                TaxidoButton("Moje jazdy", back, variant = TaxidoButtonVariant.TEXT)
                TaxidoButton("Úvod", home, variant = TaxidoButtonVariant.TEXT)
            }
            if (detail != null) {
                val draft = remember(detail) {
                    fun BookingStop.point() = RoutePoint(coordinates, kind)
                    RouteDraft(detail.stops.first().point(), detail.stops.last().point(),
                        detail.stops.drop(1).dropLast(1).map { Via(it.position.toString(), it.point()) }, detail.price.category)
                }
                map.BookingViewport(draft, if (compact) Modifier.fillMaxWidth().height(160.dp) else Modifier.fillMaxWidth().weight(0.4f))
            }
            Column(if (compact) Modifier.fillMaxWidth().padding(TaxidoSpacing.base)
                else Modifier.fillMaxWidth().weight(0.6f).verticalScroll(rememberScrollState()).padding(TaxidoSpacing.base),
                verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
                BookingStatusPanel(state, cancel, refresh)
            }
        }
    }
}

@Composable
fun BookingStatusPanel(state: RideState, cancel: () -> Unit, refresh: () -> Unit) {
    val detail = state.detail
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            Text(detail?.status?.label() ?: "Overujeme stav jazdy…", style = TaxidoType.stepHeading,
                modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
            if (state.cancelling) TaxidoFormFeedback("Overujeme zrušenie. Výsledok potvrdí server.")
            if (state.cancelUnknown) TaxidoFormFeedback("Výsledok zrušenia nie je potvrdený. Jazda mohla pokračovať alebo byť zrušená. Načítajte aktuálny stav.", TaxidoFeedbackTone.WARNING)
            state.failure?.let { TaxidoFormFeedback(it.message(), TaxidoFeedbackTone.ERROR) }
            if (detail != null) {
                if (!state.fresh) Text("Posledný potvrdený stav. Obnovujeme údaje; akcie sú do overenia nedostupné.")
                Text("${detail.price.gross.toPlainString()} € s DPH", style = TaxidoType.price)
                Text("${detail.price.category.name} · ${if (detail.paymentMethod == "CARD") "Karta" else "Hotovosť"}")
                Text("Vytvorené ${detail.createdAt.display()}")
                Text("Spôsob platby neznamená potvrdenú úhradu.")
                Text("Potvrdené body trasy", style = MaterialTheme.typography.titleMedium)
                detail.stops.forEach { Text("${it.kind} ${it.position + 1} · ${it.coordinates.latitude.toPlainString()}, ${it.coordinates.longitude.toPlainString()}") }
                if (detail.status == BookingStatus.SEARCHING) Text("Pridelenie potvrdí až prijatie jazdy vodičom.")
                if (detail.status.assigned()) {
                    if (state.assignment != null) AssignedDriverCard(state.assignment)
                    else Text("Údaje o pridelenom vozidle sa momentálne nedajú overiť.")
                }
                if (detail.status == BookingStatus.SEARCHING) TaxidoButton("Zrušiť jazdu", cancel, Modifier.fillMaxWidth(), TaxidoButtonVariant.DESTRUCTIVE,
                    enabled = state.fresh && !state.cancelling && !state.loading)
            }
            TaxidoButton("Načítať aktuálny stav", refresh, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY, enabled = !state.cancelling && !state.loading)
        }
    }
}

@Composable
fun AssignedDriverCard(assignment: BookingAssignment) {
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Text("Potvrdené vozidlo", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Text("${assignment.brand} ${assignment.model}")
        Text("EČV ${assignment.registration}")
        Text(assignment.category.name)
    }
}

@Composable
fun CancelConfirmationDialog(dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text("Zrušiť hľadanie vodiča?") },
        text = { Text("Odošleme požiadavku na zrušenie. Ak už vodič jazdu prijal, server môže zrušenie odmietnuť.") },
        confirmButton = { TaxidoButton("Potvrdiť zrušenie", confirm, variant = TaxidoButtonVariant.DESTRUCTIVE) },
        dismissButton = { TaxidoButton("Pokračovať v hľadaní", dismiss, variant = TaxidoButtonVariant.TEXT) })
}
