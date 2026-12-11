package eu.taxido.customer.feature.booking

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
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
    map: CustomerMapAdapter, select: (UUID) -> Unit, list: (BookingScope) -> Unit, home: () -> Unit, help: () -> Unit) {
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
        var cancel by remember(id, state.epoch, state.detail?.status) { mutableStateOf(false) }
        if (cancel) CancelConfirmationDialog({ cancel = false }, { cancel = false; model.cancel() })
        ActiveBookingScreen(state.takeIf { it.id == id } ?: RideState(), map, { cancel = true }, model::refresh, { list(scope) }, home,
            driverLocation.takeIf { scope == BookingScope.ACTIVE && state.id == id && state.detail?.id == id &&
                it.bookingId == id && it.epoch == state.epoch && model.currentLocation(it) } ?: TrackingReading(), model::rate, help)
    }
}

@Composable
fun ActiveBookingScreen(state: RideState, map: CustomerMapAdapter, cancel: () -> Unit, refresh: () -> Unit,
    back: () -> Unit, home: () -> Unit, tracking: TrackingReading = TrackingReading(),
    rate: (Int) -> Unit = {}, help: (() -> Unit)? = null) {
    val detail = state.detail
    val point = tracking.point.takeIf { state.fresh && detail?.status?.assigned() == true }
    Column(Modifier.fillMaxSize()) {
        TaxidoTopBar("Detail jazdy", back) { TaxidoIconButton(R.drawable.ui_home, "Úvod", home) }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
            if (detail == null || detail.status.active()) BookingStatusPanel(state, cancel, refresh)
            else {
                Text(detail.status.receiptTitle(), fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Black,
                    modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
                if (detail.abortedByDriver) Text("Vodič ukončil jazdu pred jej začatím.", fontSize = 16.sp)
                Text(detail.createdAt.display(), color = LocalTaxidoColors.current.mutedForeground, fontSize = 14.sp,
                    modifier = Modifier.padding(top = 7.dp, bottom = 20.dp))
                state.failure?.let { TaxidoFormFeedback(it.message(), TaxidoFeedbackTone.ERROR) }
                if (state.cancelUnknown) TaxidoFormFeedback("Výsledok zrušenia nie je potvrdený. Jazda mohla pokračovať alebo byť zrušená. Načítajte aktuálny stav.", TaxidoFeedbackTone.WARNING)
                if (!state.fresh) TaxidoFormFeedback("Posledný potvrdený stav. Obnovujeme údaje; akcie sú do overenia nedostupné.", TaxidoFeedbackTone.WARNING)
            }
            if (detail != null) {
                if (detail.paymentMethod == "CARD" || detail.payment?.mode == "DEMO") {
                    val receipt = detail.payment
                    if (receipt?.environment == "SANDBOX") TaxidoFormFeedback(androidx.compose.ui.res.stringResource(eu.taxido.customer.R.string.payment_sandbox_receipt))
                    val message = when {
                        receipt == null -> eu.taxido.customer.R.string.payment_unconfirmed
                        receipt.mode == "DEMO" -> eu.taxido.customer.R.string.payment_historical
                        !state.fresh -> eu.taxido.customer.R.string.payment_unconfirmed
                        receipt.reconciliation != null || receipt.status in setOf("UNKNOWN","RECONCILIATION_REQUIRED","REVIEW") -> R.string.payment_under_review
                        receipt.status == "AUTHORIZED" &&
                            detail.status in setOf(BookingStatus.CANCELLED, BookingStatus.EXPIRED, BookingStatus.ABORTED) -> R.string.ride_payment_release_pending
                        receipt.status == "AUTHORIZED" -> eu.taxido.customer.R.string.payment_authorized
                        receipt.status == "CAPTURED" -> eu.taxido.customer.R.string.payment_captured
                        receipt.status == "VOIDED" -> eu.taxido.customer.R.string.payment_voided
                        receipt.status == "REFUNDED" -> eu.taxido.customer.R.string.payment_refunded
                        else -> eu.taxido.customer.R.string.payment_unconfirmed
                    }
                    TaxidoFormFeedback(androidx.compose.ui.res.stringResource(message))
                }
                if (map.configured && detail.stops.all { it.coordinates != null }) {
                    val draft = remember(detail) {
                        fun BookingStop.point() = RoutePoint(requireNotNull(coordinates), displayTitle())
                        RouteDraft(detail.stops.first().point(), detail.stops.last().point(),
                            detail.stops.drop(1).dropLast(1).map { Via(it.position.toString(), it.point()) }, detail.price.category)
                    }
                    val viewport = Modifier.fillMaxWidth().height(220.dp)
                    if (detail.status == BookingStatus.COMPLETED) {
                        map.QuoteViewport(draft, detail.routeGeometry?.road, viewport)
                        detail.routeGeometry?.let { Text("Plánovaná trasa · zdroj ${it.provider}", fontSize = 12.sp) }
                    } else map.TrackedBookingViewport(draft, point, tracking.status == TrackingStatus.STALE, viewport)
                }
                if (detail.status.assigned()) {
                    val status = if (point == null && tracking.status in setOf(TrackingStatus.CONFIRMED, TrackingStatus.STALE))
                        TrackingStatus.UNAVAILABLE else tracking.status
                    TaxidoFormFeedback(when (status) {
                        TrackingStatus.WAITING -> "Čakáme na potvrdenú polohu vodiča."
                        TrackingStatus.CONFIRMED -> if (map.configured) "Zobrazená je posledná potvrdená poloha vodiča."
                            else "Poloha vodiča je potvrdená. Mapa nie je dostupná."
                        TrackingStatus.STALE -> "Posledná potvrdená poloha vodiča je staršia."
                        TrackingStatus.EXPIRED -> "Platnosť poslednej polohy vodiča vypršala."
                        TrackingStatus.UNAVAILABLE -> "Aktuálna poloha vodiča teraz nie je dostupná."
                        TrackingStatus.NETWORK -> "Poloha vodiča sa nedá načítať. Skontrolujte pripojenie."
                    })
                }
                ReceiptSection("Trasa") {
                    detail.stops.forEach { stop ->
                        RideRouteRow(stop.name ?: stop.formattedAddress ?: stop.displayTitle(), stop.kind == "DROPOFF",
                            stop.formattedAddress.takeIf { stop.name != null })
                        Spacer(Modifier.height(12.dp))
                    }
                }
                ReceiptSection("Platba a kategória") {
                    ReceiptPair("Cena objednávky vrátane DPH", "${detail.price.gross.toPlainString().replace('.', ',')} €")
                    ReceiptPair("Zvolená platba", if (detail.paymentMethod == "CARD") "Karta" else "Hotovosť")
                    ReceiptPair("Kategória", detail.price.category.displayName())
                    Text("Spôsob platby neznamená potvrdenú úhradu.", fontSize = 12.sp, color = LocalTaxidoColors.current.mutedForeground,
                        modifier = Modifier.padding(top = 8.dp))
                }
                if (detail.status in setOf(BookingStatus.COMPLETED, BookingStatus.ABORTED))
                    ReceiptSection("Vodič a vozidlo") { BookingIdentity(state) }
                if (detail.rating != null || detail.canRate()) BookingRating(state, detail, rate)
                if (!detail.status.active()) {
                    TaxidoButton("Načítať aktuálny stav", refresh, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT,
                        enabled = !state.loading && !state.ratingBusy)
                    TaxidoButton("Späť na úvod", home, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
                }
            }
            if (help != null) TaxidoButton("Pomoc a podpora", help, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT)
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
                    BookingIdentity(state)
                }
                if (detail.status == BookingStatus.SEARCHING) TaxidoButton("Zrušiť jazdu", cancel, Modifier.fillMaxWidth(), TaxidoButtonVariant.DESTRUCTIVE,
                    enabled = state.fresh && !state.cancelling && !state.loading)
            }
            TaxidoButton("Načítať aktuálny stav", refresh, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY, enabled = !state.cancelling && !state.loading)
        }
    }
}

@Composable
private fun BookingIdentity(state: RideState) {
    val detail = state.detail ?: return
    val driver = detail.driver
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.base),
        verticalAlignment = Alignment.CenterVertically) {
        val photo = state.photo.takeIf { state.fresh }
        if (photo == null) TaxidoGlyph(R.drawable.ui_user)
        else Image(photo.asImageBitmap(), "Fotografia vodiča", Modifier.size(48.dp).clip(CircleShape), contentScale = ContentScale.Crop)
        Column(Modifier.weight(1f)) {
            Text(driver?.name ?: "Meno vodiča nie je dostupné", style = MaterialTheme.typography.titleMedium)
            if (driver != null) {
                val count = "Hodnotení ${driver.count}"
                val average = driver.average?.toPlainString()?.replace('.', ',')
                Text(if (average == null) count else "$average z 5 · $count")
            }
        }
    }
    val vehicle = detail.vehicle
    when {
        vehicle != null -> {
            Text("${vehicle.brand} ${vehicle.model}", style = MaterialTheme.typography.titleMedium)
            Text("EČV ${vehicle.registration}", style = MaterialTheme.typography.labelLarge)
            Text(listOfNotNull(vehicle.color, vehicle.category.displayName()).joinToString(" · "),
                color = LocalTaxidoColors.current.mutedForeground)
        }
        state.assignment != null -> AssignedDriverCard(state.assignment)
        else -> Text("Údaje o pridelenom vozidle sa momentálne nedajú overiť.")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookingRating(state: RideState, detail: BookingView, rate: (Int) -> Unit) {
    var stars by remember(state.epoch, detail.id) { mutableIntStateOf(0) }
    var skipped by remember(state.epoch, detail.id) { mutableStateOf(false) }
    ReceiptSection("Hodnotenie vodiča") {
        if (detail.rating != null) Text("Uložené hodnotenie · ${detail.rating} z 5")
        else if (skipped) TaxidoButton("Ohodnotiť jazdu", { skipped = false }, variant = TaxidoButtonVariant.TEXT)
        else {
            val enabled = state.fresh && !state.ratingBusy && !state.loading
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (score in 1..5) {
                    FilterChip(selected = stars == score, onClick = { stars = score },
                        label = { Text("★ $score") }, enabled = enabled,
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$score z 5 hviezdičiek" })
                }
            }
            if (state.ratingBusy) TaxidoFormFeedback("Ukladáme hodnotenie…")
            if (state.ratingFailure != null) TaxidoFormFeedback(
                "Výsledok hodnotenia sa nepodarilo potvrdiť. Načítajte aktuálny stav jazdy.", TaxidoFeedbackTone.WARNING)
            TaxidoButton("Potvrdiť hodnotenie", { rate(stars) }, Modifier.fillMaxWidth(), enabled = enabled && stars != 0)
            TaxidoButton("Preskočiť", { skipped = true; stars = 0 }, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT,
                enabled = !state.ratingBusy)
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
