package eu.taxido.customer.feature.booking

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.taxido.customer.R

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
    val driverLocation by model.driverLocation.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(model, lifecycle, scope, id) {
        fun update() = model.show(scope, id, lifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED), overview = id == null)
        val observer = LifecycleEventObserver { _, _ -> update() }
        lifecycle.lifecycle.addObserver(observer); update()
        onDispose { lifecycle.lifecycle.removeObserver(observer); model.show(scope, id, false, overview = id == null) }
    }
    BackHandler { if (id != null) list(scope) else home() }
    if (id == null) {
        RideListScreen(state, scope, select, list, model::more, model::refresh, home,
            openItem = { item -> list(if (item.status.active() || item.status == BookingStatus.WAITING_PAYMENT) BookingScope.ACTIVE else BookingScope.HISTORY); select(item.id) })
    } else {
        var cancel by remember(id) { mutableStateOf(false) }
        if (cancel) CancelConfirmationDialog({ cancel = false }, { cancel = false; model.cancel() })
        ActiveBookingScreen(state, map, { cancel = true }, model::refresh, { list(scope) }, home,
            driverLocation.takeIf { scope == BookingScope.ACTIVE && state.id == id && state.detail?.id == id && state.fresh && state.detail?.status?.assigned() == true })
    }
}

@Composable
fun ActiveBookingScreen(state: RideState, map: CustomerMapAdapter, cancel: () -> Unit, refresh: () -> Unit,
    back: () -> Unit, home: () -> Unit, driverLocation: DriverLocationSnapshot? = null) {
    val detail = state.detail
    val point = driverLocation.takeIf { state.fresh && detail?.status?.assigned() == true }
    Column(Modifier.fillMaxSize()) {
        TaxidoTopBar("Detail jazdy", back) { TaxidoIconButton(R.drawable.ui_home, "Úvod", home) }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
            if (detail == null || detail.status.active()) BookingStatusPanel(state, cancel, refresh)
            else {
                Text(detail.status.receiptTitle(), fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Black,
                    modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
                Text(detail.createdAt.display(), color = LocalTaxidoColors.current.mutedForeground, fontSize = 14.sp,
                    modifier = Modifier.padding(top = 7.dp, bottom = 20.dp))
                state.failure?.let { TaxidoFormFeedback(it.message(), TaxidoFeedbackTone.ERROR) }
                if (state.cancelUnknown) TaxidoFormFeedback("Výsledok zrušenia nie je potvrdený. Jazda mohla pokračovať alebo byť zrušená. Načítajte aktuálny stav.", TaxidoFeedbackTone.WARNING)
                if (!state.fresh) TaxidoFormFeedback("Posledný potvrdený stav. Obnovujeme údaje; akcie sú do overenia nedostupné.", TaxidoFeedbackTone.WARNING)
            }
            if (detail != null) {
                if (map.configured) {
                    val draft = remember(detail) {
                        fun BookingStop.point() = RoutePoint(coordinates, displayTitle())
                        RouteDraft(detail.stops.first().point(), detail.stops.last().point(),
                            detail.stops.drop(1).dropLast(1).map { Via(it.position.toString(), it.point()) }, detail.price.category)
                    }
                    map.TrackedBookingViewport(draft, point, Modifier.fillMaxWidth().height(220.dp))
                }
                if (detail.status.assigned()) TaxidoFormFeedback(if (point != null) "Zobrazená je posledná potvrdená poloha vodiča."
                    else "Aktuálna poloha vodiča teraz nie je dostupná.")
                ReceiptSection("Trasa") {
                    detail.stops.forEach { stop ->
                        RideRouteRow(stop.name ?: stop.formattedAddress ?: stop.displayTitle(), stop.kind == "DROPOFF",
                            stop.formattedAddress.takeIf { stop.name != null })
                        Spacer(Modifier.height(12.dp))
                    }
                }
                ReceiptSection("Platba a kategória") {
                    if (detail.status == BookingStatus.COMPLETED || detail.status.active()) ReceiptPair("Cena objednávky", "${detail.price.gross.toPlainString().replace('.', ',')} €")
                    ReceiptPair("Zvolená platba", if (detail.paymentMethod == "CARD") "Karta" else "Hotovosť")
                    ReceiptPair("Kategória", detail.price.category.displayName())
                    Text("Spôsob platby neznamená potvrdenú úhradu.", fontSize = 12.sp, color = LocalTaxidoColors.current.mutedForeground,
                        modifier = Modifier.padding(top = 8.dp))
                }
                if (state.assignment != null && !detail.status.active()) ReceiptSection("Vozidlo") { AssignedDriverCard(state.assignment) }
                if (!detail.status.active()) TaxidoButton("Načítať aktuálny stav", refresh, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, enabled = !state.loading)
            }
        }
    }
}

fun BookingStatus.receiptTitle() = when (this) {
    BookingStatus.COMPLETED -> "Jazda dokončená"
    BookingStatus.CANCELLED -> "Jazda zrušená"
    BookingStatus.EXPIRED -> "Objednávka vypršala"
    BookingStatus.ABORTED -> "Jazda ukončená skôr"
    else -> label()
}

@Composable
private fun ReceiptSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = LocalTaxidoColors.current.divider)
        Column(Modifier.padding(vertical = 16.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Black, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun ReceiptPair(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(label, Modifier.weight(1f), color = LocalTaxidoColors.current.mutedForeground, fontSize = 14.sp)
        Text(value, Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

fun BookingStop.displayTitle() = when (kind) {
    "PICKUP" -> "Miesto nástupu"
    "DROPOFF" -> "Cieľ jazdy"
    else -> "Zastávka $position"
}

@Composable
fun BookingStatusPanel(state: RideState, cancel: () -> Unit, refresh: () -> Unit) {
    val detail = state.detail
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            TaxidoGlyph(if (detail?.status == BookingStatus.COMPLETED) R.drawable.ui_check else R.drawable.ui_car)
            Text(detail?.status?.label() ?: "Overujeme stav jazdy…", style = TaxidoType.stepHeading,
                modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
            if (state.loading && detail == null) TaxidoLoadingSkeleton()
            if (state.cancelling) TaxidoFormFeedback("Overujeme zrušenie. Výsledok potvrdí server.")
            if (state.cancelUnknown) TaxidoFormFeedback("Výsledok zrušenia nie je potvrdený. Jazda mohla pokračovať alebo byť zrušená. Načítajte aktuálny stav.", TaxidoFeedbackTone.WARNING)
            state.failure?.let { TaxidoFormFeedback(it.message(), TaxidoFeedbackTone.ERROR) }
            if (detail != null) {
                if (!state.fresh) TaxidoFormFeedback("Posledný potvrdený stav. Obnovujeme údaje; akcie sú do overenia nedostupné.", TaxidoFeedbackTone.WARNING)
                Text(detail.createdAt.display(), color = LocalTaxidoColors.current.mutedForeground, style = MaterialTheme.typography.bodySmall)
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
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
        TaxidoGlyph(R.drawable.ui_car)
        Column {
            Text("Potvrdené vozidlo", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text("${assignment.brand} ${assignment.model}")
            Text("EČV ${assignment.registration}", style = MaterialTheme.typography.labelLarge)
            Text(assignment.category.displayName(), color = LocalTaxidoColors.current.mutedForeground)
        }
    }
}

@Composable
fun CancelConfirmationDialog(dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text("Zrušiť hľadanie vodiča?") },
        text = { Text("Ak už vodič jazdu prijal, zrušenie nemusí byť dostupné. Výsledok potvrdí služba TAXIDO.") },
        confirmButton = { TaxidoButton("Potvrdiť zrušenie", confirm, variant = TaxidoButtonVariant.DESTRUCTIVE) },
        dismissButton = { TaxidoButton("Pokračovať v hľadaní", dismiss, variant = TaxidoButtonVariant.TEXT) })
}
