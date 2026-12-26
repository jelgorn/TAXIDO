package eu.taxido.mobile.feature.driver

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import eu.taxido.mobile.R
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.earnings.formatEarnings
import eu.taxido.mobile.feature.earnings.SandboxBookingEarning
import eu.taxido.mobile.feature.offers.offerCategory
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

@Composable
internal fun DriverHistoryRoute(repository: DriverRepository, reads: kotlinx.coroutines.flow.StateFlow<DriverReadState>, drive: () -> Unit,
    online: Boolean,
    bottomPadding: Dp = 0.dp, detailOpen: (Boolean) -> Unit = {}) {
    val session by repository.auth.state.collectAsState()
    val scope = rememberCoroutineScope()
    val owner = remember(repository, scope) {
        DriverHistoryOwner(scope, repository::history, repository::historyDetail, repository::checkSession) { reads.value.historyGeneration }
    }
    val read = reads.collectAsState()
    val generation by remember(read) { derivedStateOf { read.value.historyGeneration } }
    var observedGeneration by remember(owner) { mutableLongStateOf(generation) }
    LaunchedEffect(owner, generation) {
        if (generation != observedGeneration && owner.state.value != DriverHistoryState()) owner.invalidate()
        observedGeneration = generation
    }
    val current = session.status == SessionStatus.AUTHENTICATED && session.epoch == repository.epoch &&
        session.identity == repository.identity
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(owner, lifecycle, current) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> if (current) owner.refresh()
                Lifecycle.Event.ON_PAUSE -> owner.clear()
                else -> Unit
            }
        }
        if (current) lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            owner.clear()
        }
    }
    val state by owner.state.collectAsState()
    val showDetail by rememberUpdatedState(detailOpen)
    val selected = state.selected != null
    LaunchedEffect(selected) { showDetail(selected) }
    DisposableEffect(owner) { onDispose { showDetail(false) } }
    DriverHistoryScreen(if (current && observedGeneration != generation) DriverHistoryState(loading = true) else if (current) state else DriverHistoryState(failure = Failure.STALE),
        drive, owner::refresh, owner::more, owner::open, owner::closeDetail, bottomPadding, online) { booking ->
        key(generation, booking) { DriverPanel { SandboxBookingEarning(repository, booking) } }
    }
}

private val historyDate = DateTimeFormatter.ofPattern("d. MMM yyyy · HH:mm", Locale.forLanguageTag("sk-SK"))
    .withZone(ZoneId.of("Europe/Bratislava"))

/**
 * [bottomPadding] is the height covered by the floating navigation; the list adds its own spacing to it.
 * [drive] only opens the map; it never changes the availability.
 */
@Composable
internal fun DriverHistoryScreen(state: DriverHistoryState, drive: () -> Unit, refresh: () -> Unit,
    more: () -> Unit, open: (UUID) -> Unit, closeDetail: () -> Unit,
    bottomPadding: Dp = 0.dp, online: Boolean = false, earning: @Composable (UUID) -> Unit = {}) {
    val selected = state.selected
    val detail = state.detail
    val listState = rememberLazyListState()
    val scroll = if (selected == null) listState else key(selected) { rememberLazyListState() }
    BackHandler(selected != null, onBack = closeDetail)
    // No gesture in the detail: refresh() reloads the list and would close it.
    DriverRefreshBox(state.refreshing, refresh, Modifier.fillMaxSize(),
        enabled = selected == null && state.failure?.deniedRead != true) {
        LazyColumn(Modifier.fillMaxSize().testTag("driver-history"), state = scroll,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp + bottomPadding),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                if (selected == null) DriverSectionHeader("História jázd") {
                    if (state.page != null) DriverRefreshAction("Obnoviť históriu", refresh, !state.refreshing)
                } else DriverSectionHeader("Detail jazdy", closeDetail) {
                    if (detail != null) DriverRefreshAction("Obnoviť detail", { open(selected) })
                }
            }
            val page = state.page
            val failure = state.failure
            when {
                state.loading && selected != null -> item { HistoryDetailSkeleton() }
                selected != null && detail != null -> {
                    item { HistoryDetails(detail) }
                    item { earning(selected) }
                }
                selected != null && failure != null -> item { HistoryError(failure) { open(selected) } }
                page == null && failure != null -> item { HistoryError(failure, refresh) }
                page == null -> item { HistorySkeleton() }
                else -> {
                    state.refreshFailure?.let { item { DriverRefreshFailure(it, refresh) } }
                    if (page.items.isEmpty()) item {
                        DriverEmptyState("Zatiaľ žiadne jazdy", "Vaše dokončené jazdy sa zobrazia tu.",
                            illustration = R.drawable.illustration_ride_history) { StartDriving(online, drive) }
                    }
                    items(page.items, key = { it.bookingId }) { ride ->
                        DriverPanel(Modifier.fillMaxWidth().testTag("history-ride-${ride.bookingId}")
                            .clickable(role = Role.Button) { open(ride.bookingId) }) {
                            RideHeader(ride)
                            Spacer(Modifier.height(8.dp))
                            DriverText("Cena jazdy · ${formatEarnings(ride.grossTotal)}", 16, true)
                        }
                    }
                    if (failure != null) item { HistoryError(failure, more) }
                    else if (state.loading || page.hasMore) item {
                        DriverButton(if (state.loading) "Načítavame ďalšie jazdy…" else "Načítať ďalšie jazdy", more,
                            secondary = true, loading = state.loading)
                    }
                }
            }
        }
    }
}

/** Opens the map. Going online stays a separate, confirmed step there. */
@Composable internal fun StartDriving(online: Boolean, drive: () -> Unit) =
    DriverButton(if (online) "Späť na mapu" else "Začať jazdiť", drive)

@Composable private fun RideHeader(ride: DriverHistoryRide) {
    DriverHeading(if (ride.status == "COMPLETED") "Jazda dokončená" else "Jazda ukončená", 18, bold = true)
    DriverText(historyDate.format(ride.endedAt), 14, color = DriverStyle.muted)
    // No empty block, and no gap for it, when neither street may be told.
    if (ride.pickupStreet != null || ride.destinationStreet != null) Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(stopSpacing)) {
        // A place the server may not tell is left out altogether.
        ride.pickupStreet?.let { RouteStopRow("Nástup", it, compact = true, connected = ride.destinationStreet != null) }
        ride.destinationStreet?.let { RouteStopRow("Cieľ", it, destination = true, compact = true) }
    }
}

/** Same lines as the two stops in [RideHeader]. */
@Composable private fun StopsSkeleton() {
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(stopSpacing)) {
        repeat(2) {
            Column { DriverSkeletonLine(13, .2f); DriverSkeletonLine(16, .55f) }
        }
    }
}

@Composable private fun HistoryDetails(detail: DriverHistoryDetail) {
    val ride = detail.ride
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        DriverPanel(Modifier.testTag("history-detail-${ride.bookingId}")) {
            RideHeader(ride)
            DriverText("Kategória · ${offerCategory(VehicleCategory.valueOf(ride.vehicleCategory))}", 16)
            DriverText(detail.vehicle?.let { "${it.description} · ${it.registrationNumber}" }
                ?: "Historické vozidlo nie je dostupné.", 14)
            HistoryTime("Vytvorenie", ride.createdAt)
            HistoryTime("Príchod", ride.arrivedAt)
            HistoryTime("Začiatok", ride.startedAt)
        }
        val distance = ride.trip?.distanceMeters
        val duration = ride.trip?.durationSeconds
        if (distance != null || duration != null) DriverPanel {
            DriverHeading("Odhad trasy", 18, bold = true)
            val numbers = java.text.NumberFormat.getNumberInstance(java.util.Locale.forLanguageTag("sk-SK"))
            distance?.let { DriverText("Vzdialenosť · ${numbers.format(it.movePointLeft(3))} km", 16) }
            duration?.let { DriverText("Trvanie · ${numbers.format(it.divide(java.math.BigDecimal(60), 1, java.math.RoundingMode.HALF_UP))} min", 16) }
        }
        DriverPanel {
            DriverHeading("Platba", 18, bold = true)
            DriverText("Cena jazdy · ${formatEarnings(ride.grossTotal)}", 16, true, modifier = Modifier.testTag("history-fare"))
            DriverText(paymentLabel(detail.payment), 16, modifier = Modifier.testTag("history-payment-status"))
            if (detail.payment.environment == "SANDBOX")
                DriverText("GoPay · testovacia platba", 14, color = DriverStyle.muted)
            if (detail.payment.review == "PENDING") DriverText(HELD_EARNING_NOTE, 14)
            else when (detail.payment.reconciliation) {
                "UNKNOWN" -> DriverText("Výsledok platobnej operácie zatiaľ nie je potvrdený.", 14)
                "REVIEW" -> DriverText("Platobná operácia vyžaduje kontrolu.", 14)
            }
        }
    }
}

internal const val HELD_EARNING_NOTE = "Za túto jazdu zatiaľ nemáte zárobok, o platbe rozhodne podpora. Môžete pokračovať v práci."

internal fun paymentLabel(payment: DriverHistoryPayment): String = if (payment.review == "PENDING" &&
    payment.status != "VOIDED" && payment.status != "REFUNDED") "Platbu preveruje podpora · zatiaľ nezaplatená"
else if (payment.review == "RELEASED" && payment.status == "VOIDED") "Po preverení uvoľnená · za jazdu nie je zárobok"
else when (payment.mode) {
    "DEMO" -> if (payment.status == "DEMO_SUCCEEDED") "Historická DEMO platba potvrdená" else "Historická DEMO platba nepotvrdená"
    "GOPAY" -> when (payment.status) {
        "AUTHORIZED" -> "Autorizovaná · úhrada nepotvrdená"
        "CAPTURED" -> "Úhrada potvrdená"
        "VOIDED" -> "Autorizácia uvoľnená"
        "REFUNDED" -> "Platba vrátená"
        else -> "Stav úhrady nepotvrdený"
    }
    else -> "Stav platby nie je dostupný"
}

@Composable private fun HistoryTime(label: String, time: Instant?) {
    if (time != null) DriverText("$label · ${historyDate.format(time)}", 14, color = DriverStyle.muted)
}

/** Same panels and lines as the ride cards. */
@Composable private fun HistorySkeleton() {
    DriverSkeleton(label = "Načítavame históriu…", spacing = 16.dp) {
        repeat(3) {
            DriverPanel {
                DriverSkeletonLine(18, .5f)
                DriverSkeletonLine(14, .6f)
                StopsSkeleton()
                Spacer(Modifier.height(8.dp))
                DriverSkeletonLine(16, .45f)
            }
        }
    }
}

@Composable private fun HistoryDetailSkeleton() {
    DriverSkeleton(label = "Načítavame detail jazdy…", spacing = 16.dp) {
        DriverPanel {
            DriverSkeletonLine(18, .5f)
            DriverSkeletonLine(14, .6f)
            StopsSkeleton()
            DriverSkeletonLine(16, .55f)
            DriverSkeletonLine(14, .7f)
            DriverSkeletonLine(14, .6f)
        }
        DriverPanel {
            DriverSkeletonLine(18, .3f)
            DriverSkeletonLine(16, .5f)
            DriverSkeletonLine(16, .25f)
            DriverSkeletonLine(16, .6f)
        }
    }
}

@Composable private fun HistoryError(failure: Failure, retry: () -> Unit) {
    val accessLost = failure in setOf(Failure.STALE, Failure.UNAUTHORIZED, Failure.FORBIDDEN)
    val message = when (failure) {
        Failure.STALE, Failure.UNAUTHORIZED -> "Prihláste sa znova a otvorte históriu."
        Failure.FORBIDDEN -> "Aktuálny účet nemá prístup k histórii."
        else -> driverFailure(failure)
    }
    DriverErrorState(failure, "História sa nenačítala", message, retry.takeUnless { accessLost })
}
