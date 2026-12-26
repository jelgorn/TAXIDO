package eu.taxido.customer.feature.booking

import eu.taxido.customer.core.network.RideAction
import eu.taxido.customer.core.network.ProblemCategory
import eu.taxido.customer.feature.route.Coordinates
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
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
import eu.taxido.customer.core.ui.LoadFailure
import eu.taxido.customer.core.ui.LocalContentShown
import eu.taxido.customer.feature.route.*
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import androidx.lifecycle.compose.collectAsStateWithLifecycle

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
    map: CustomerMapAdapter, select: (UUID) -> Unit, list: (BookingScope) -> Unit, home: () -> Unit, help: () -> Unit,
    retry: () -> Unit = home) {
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
        // A dialog is its own window above any cover, so a covered screen has none; the choice is kept.
        if (cancel && LocalContentShown.current) CancelConfirmationDialog({ cancel = false }, { cancel = false; model.cancel() },
            assigned = state.detail?.status?.assigned() == true)
        var asking by remember(id, state.epoch, state.detail?.status) { mutableStateOf<RideAction?>(null) }
        if (LocalContentShown.current) when (asking) {
            RideAction.END_REQUEST -> AlertDialog(onDismissRequest = { asking = null }, title = { Text("Ukončiť jazdu predčasne?") },
                text = { Text("Požiadame vodiča, aby bezpečne zastavil a jazdu ukončil. Cena jazdy sa tým automaticky nemení.") },
                confirmButton = { TaxidoButton("Požiadať o ukončenie", { asking = null; model.request(RideAction.END_REQUEST) }) },
                dismissButton = { TaxidoButton("Pokračovať v jazde", { asking = null }, variant = TaxidoButtonVariant.TEXT) })
            RideAction.PROBLEM -> AlertDialog(onDismissRequest = { asking = null }, title = { Text("Čoho sa týka problém?") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        ProblemCategory.entries.forEach { category ->
                            TaxidoButton(category.label, { asking = null; model.request(RideAction.PROBLEM, category) },
                                Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT)
                        }
                        Text("V bezprostrednom ohrození volajte 112.")
                    }
                },
                confirmButton = {}, dismissButton = { TaxidoButton("Späť", { asking = null }, variant = TaxidoButtonVariant.TEXT) })
            else -> Unit
        }
        ActiveBookingScreen(state.takeIf { it.id == id } ?: RideState(), map, { cancel = true }, model::refresh, { list(scope) }, home,
            driverLocation.takeIf { scope == BookingScope.ACTIVE && state.id == id && state.detail?.id == id &&
                it.bookingId == id && it.epoch == state.epoch && model.currentLocation(it) } ?: TrackingReading(), model::rate, help,
            receipt = scope == BookingScope.HISTORY, retry = retry,
            action = { if (it == RideAction.REPLACEMENT) model.request(it) else asking = it })
    }
}

/**
 * [receipt] is a ride opened from history; its only way out is the back arrow. A ride followed live ends with one finishing
 * action that opens Home.
 */
@Composable
fun ActiveBookingScreen(state: RideState, map: CustomerMapAdapter, cancel: () -> Unit, refresh: () -> Unit,
    back: () -> Unit, home: () -> Unit, tracking: TrackingReading = TrackingReading(),
    rate: (Int) -> Unit = {}, help: (() -> Unit)? = null, receipt: Boolean = false,
    retry: () -> Unit = home, action: (RideAction) -> Unit = {}) {
    val detail = state.detail
    if (receipt && detail == null && state.failure == null) {
        Column(Modifier.fillMaxSize()) {
            TaxidoTopBar("Detail jazdy", back)
            ReceiptSkeleton(map.configured)
        }
        return
    }
    if (detail == null && state.failure != null && !state.loading) {
        Column(Modifier.fillMaxSize()) {
            TaxidoTopBar("Detail jazdy", back)
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                LoadFailure("Stav jazdy sa nepodarilo načítať", state.failure, refresh)
                if (help != null) TaxidoButton("Pomoc a podpora", help, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT)
            }
        }
        return
    }
    val point = tracking.point.takeIf { (state.fresh || tracking.status == TrackingStatus.STALE) && detail?.status?.assigned() == true }
    val mapReady = map.configured && detail != null && detail.stops.all { it.coordinates != null }
    val panel = activeRidePanelModel(state, tracking, mapAvailable = map.configured && (detail == null || mapReady))
    if (panel != null) {
        // One shared adaptive panel over the existing map; the host bounds its height.
        Column(Modifier.fillMaxSize()) {
            TaxidoTopBar("Detail jazdy", back)
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val panelMax = if (mapReady) maxHeight * 0.66f else maxHeight
                val density = LocalDensity.current
                var panelHeight by remember { mutableStateOf(0.dp) }
                if (mapReady && detail != null) {
                    val draft = remember(detail) {
                        fun BookingStop.point() = RoutePoint(requireNotNull(coordinates), displayTitle())
                        RouteDraft(detail.stops.first().point(), detail.stops.last().point(), vehicleCategory = detail.price.category)
                    }
                    // The map keeps its points above the panel.
                    CompositionLocalProvider(eu.taxido.customer.core.maps.LocalMapCovered provides panelHeight,
                        eu.taxido.customer.core.maps.LocalMapFocus provides rideFocus(detail.status, detail.stops)) {
                        map.TrackedBookingViewport(draft, panel.mapDriverPoint, panel.mapDriverPointOld, Modifier.fillMaxSize())
                    }
                }
                ActiveRidePanel(panel, cancel, refresh, Modifier.align(Alignment.BottomCenter).heightIn(max = panelMax)
                    .onSizeChanged { panelHeight = with(density) { it.height.toDp() } },
                    onSupport = help, onRetry = retry.takeIf { !receipt }, driverPhoto = state.photo.takeIf { state.fresh }, onAction = action)
            }
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        TaxidoTopBar("Detail jazdy", back)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
            if (detail == null || detail.status.active()) BookingStatusPanel(state, cancel, refresh)
            else {
                Text(detail.status.receiptTitle(), fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Black,
                    modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
                if (detail.abortedByDriver) Text("Vodič ukončil jazdu pred jej začatím.", fontSize = 16.sp)
                if (detail.status == BookingStatus.ABORTED && detail.startedAt != null)
                    Text("Jazda bola predčasne ukončená pre problém počas cesty.", fontSize = 16.sp)
                Text(detail.createdAt.display(), color = LocalTaxidoColors.current.mutedForeground, fontSize = 14.sp,
                    modifier = Modifier.padding(top = 7.dp, bottom = 20.dp))
                TaxidoFormFeedback(state.failure?.message(), TaxidoFeedbackTone.ERROR)
                if (state.cancelUnknown) TaxidoFormFeedback("Výsledok zrušenia nie je potvrdený. Jazda mohla pokračovať alebo byť zrušená. Načítajte aktuálny stav.", TaxidoFeedbackTone.WARNING)
                if (!state.fresh) TaxidoFormFeedback("Posledný potvrdený stav. Obnovujeme údaje; akcie sú do overenia nedostupné.", TaxidoFeedbackTone.WARNING)
            }
            if (detail != null) {
                if (map.configured && detail.stops.all { it.coordinates != null }) {
                    val draft = remember(detail) {
                        fun BookingStop.point() = RoutePoint(requireNotNull(coordinates), displayTitle())
                        RouteDraft(detail.stops.first().point(), detail.stops.last().point(), vehicleCategory = detail.price.category)
                    }
                    val viewport = Modifier.fillMaxWidth().padding(bottom = TaxidoSpacing.md).height(220.dp).clip(MaterialTheme.shapes.large)
                    if (detail.status == BookingStatus.COMPLETED) {
                        map.QuoteViewport(draft, detail.routeGeometry?.road, viewport)
                        detail.routeGeometry?.let { Text("Plánovaná trasa · zdroj ${it.provider}", fontSize = 12.sp) }
                    } else CompositionLocalProvider(eu.taxido.customer.core.maps.LocalMapFocus provides rideFocus(detail.status, detail.stops)) {
                        map.TrackedBookingViewport(draft, point, tracking.status == TrackingStatus.STALE, viewport)
                    }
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
                CompletedRideRouteSection(detail)
                CompletedRidePaymentSection(detail, state.fresh)
                if (detail.status in setOf(BookingStatus.COMPLETED, BookingStatus.ABORTED))
                    CompletedRideSection("Vodič a vozidlo", carded = false) { BookingIdentity(state) }
                if (detail.rating != null || detail.canRate()) RideRatingSection(state, detail, rate)
                if (!detail.status.active()) {
                    TaxidoButton("Načítať aktuálny stav", refresh, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT,
                        enabled = !state.loading && !state.ratingBusy)
                    if (!receipt) TaxidoButton("Hotovo", home, Modifier.fillMaxWidth())
                }
            }
            if (help != null) TaxidoButton("Pomoc a podpora", help, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT)
        }
    }
}

/** Heading, date, map and the first sections of a receipt; no invented values. */
@Composable
private fun ReceiptSkeleton(map: Boolean) = TaxidoLoadingSkeleton(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), "Načítavame detail jazdy") {
    val base = LocalTextStyle.current
    val small = base.copy(fontSize = 14.sp)
    Column {
        TaxidoSkeletonLine(.7f, base.copy(fontSize = 28.sp, lineHeight = 32.sp))
        TaxidoSkeletonLine(.4f, small, Modifier.padding(top = 7.dp, bottom = 20.dp))
        if (map) TaxidoSkeletonBlock(Modifier.fillMaxWidth().height(220.dp))
        // Two route ends, then the three payment rows.
        for ((rows, gap, style) in listOf(Triple(2, TaxidoSpacing.sm, TaxidoType.body), Triple(3, 9.dp, small))) {
            HorizontalDivider(color = LocalTaxidoColors.current.divider)
            Column(Modifier.padding(vertical = 16.dp)) {
                TaxidoSkeletonLine(.3f, base.copy(fontSize = 15.sp), Modifier.padding(bottom = 12.dp))
                repeat(rows) { TaxidoSkeletonLine(1f, style, Modifier.heightIn(min = if (rows == 2) 40.dp else 0.dp).padding(vertical = gap)) }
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
            TaxidoGlyph(if (detail?.status == BookingStatus.COMPLETED) TaxidoIcons.Success else TaxidoIcons.Car)
            Text(detail?.status?.label() ?: "Overujeme stav jazdy…", style = TaxidoType.stepHeading,
                modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
            if (state.loading && detail == null) ActiveRideSkeleton()
            if (state.cancelling) TaxidoFormFeedback("Overujeme zrušenie jazdy…")
            if (state.cancelUnknown) TaxidoFormFeedback("Výsledok zrušenia nie je potvrdený. Jazda mohla pokračovať alebo byť zrušená. Načítajte aktuálny stav.", TaxidoFeedbackTone.WARNING)
            state.failure?.let { TaxidoFormFeedback(it.message(), TaxidoFeedbackTone.ERROR) }
            if (detail != null) {
                if (!state.fresh) TaxidoFormFeedback("Posledný potvrdený stav. Obnovujeme údaje; akcie sú do overenia nedostupné.", TaxidoFeedbackTone.WARNING)
                Text(detail.createdAt.display(), color = LocalTaxidoColors.current.mutedForeground, style = MaterialTheme.typography.bodySmall)
                if (detail.status.assigned()) {
                    BookingIdentity(state)
                }
                if (detail.cancellable()) TaxidoButton("Zrušiť jazdu", cancel, Modifier.fillMaxWidth(), TaxidoButtonVariant.DESTRUCTIVE,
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
    val average = driver?.average?.toPlainString()?.replace('.', ',')
    val vehicle = detail.vehicle?.let { v ->
        ActiveRideVehicle(v.registration, "${v.brand} ${v.model}",
            listOfNotNull(v.color, v.category.displayName()).joinToString(" · "))
    } ?: state.assignment?.let { a ->
        ActiveRideVehicle(a.registration, "${a.brand} ${a.model}", a.category.displayName())
    }
    RideVehicleDriverCard(vehicle, ActiveRideDriver(driver?.name ?: DRIVER_NAME_UNAVAILABLE,
        driver?.let { if (average == null) "Hodnotení ${it.count}" else "$average z 5 · Hodnotení ${it.count}" }.orEmpty(),
        photoVerified = state.fresh), state.photo.takeIf { state.fresh })
    if (vehicle == null) Text("Údaje o pridelenom vozidle sa momentálne nedajú overiť.")
}

@Composable
fun CancelConfirmationDialog(dismiss: () -> Unit, confirm: () -> Unit, assigned: Boolean = false) {
    val view = androidx.compose.ui.platform.LocalView.current
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (assigned) "Zrušiť jazdu?" else "Zrušiť hľadanie vodiča?") },
        text = { Text(if (assigned) "Vodiča uvoľníme a rezerváciu platby zrušíme. Storno poplatok sa neúčtuje."
            else "Ak už vodič jazdu prijal, zrušíme aj jeho priradenie. Výsledok potvrdí služba TAXIDO.") },
        confirmButton = { TaxidoButton("Potvrdiť zrušenie", { ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.CONFIRM); confirm() }, variant = TaxidoButtonVariant.DESTRUCTIVE) },
        dismissButton = { TaxidoButton(if (assigned) "Ponechať jazdu" else "Pokračovať v hľadaní", dismiss, variant = TaxidoButtonVariant.TEXT) })
}

/** The place this leg of the ride leads to: the pickup until boarding, then the destination. */
internal fun rideFocus(status: BookingStatus, stops: List<BookingStop>): Coordinates? = when (status) {
    BookingStatus.ASSIGNED, BookingStatus.ARRIVED -> stops.firstOrNull()?.coordinates
    BookingStatus.IN_PROGRESS -> stops.lastOrNull()?.coordinates
    else -> null
}
