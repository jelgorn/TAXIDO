package eu.taxido.mobile.feature.driver

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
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
import kotlinx.coroutines.launch

@Composable
internal fun DriverHistoryRoute(repository: DriverRepository, reads: kotlinx.coroutines.flow.StateFlow<DriverReadState>, back: () -> Unit,
    bottomPadding: Dp = 0.dp) {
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
    DriverHistoryScreen(if (current && observedGeneration != generation) DriverHistoryState(loading = true) else if (current) state else DriverHistoryState(failure = Failure.STALE),
        back, owner::refresh, owner::more, owner::open, owner::closeDetail, bottomPadding) { booking ->
        key(generation, booking) { DriverPanel { SandboxBookingEarning(repository, booking) } }
    }
}

private val historyDate = DateTimeFormatter.ofPattern("d. MMM yyyy · HH:mm", Locale.forLanguageTag("sk-SK"))
    .withZone(ZoneId.of("Europe/Bratislava"))

/** [bottomPadding] is the height covered by the floating navigation; the list adds its own spacing to it. */
@Composable
internal fun DriverHistoryScreen(state: DriverHistoryState, back: () -> Unit, refresh: () -> Unit,
    more: () -> Unit, open: (UUID) -> Unit, closeDetail: () -> Unit,
    bottomPadding: Dp = 0.dp, earning: @Composable (UUID) -> Unit = {}) {
    val selected = state.selected
    val detail = state.detail
    val listState = rememberLazyListState()
    val scroll = if (selected == null) listState else key(selected) { rememberLazyListState() }
    val goBack = if (selected == null) back else closeDetail
    val scope = rememberCoroutineScope()
    BackHandler(selected != null, onBack = goBack)
    // No gesture in the detail: refresh() reloads the list and would close it.
    DriverRefreshBox(state.refreshing, refresh, Modifier.fillMaxSize(),
        enabled = selected == null && state.failure?.deniedRead != true) {
        LazyColumn(Modifier.fillMaxSize().testTag("driver-history"), state = scroll,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp + bottomPadding),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item { DriverSectionHeader(if (selected == null) "História jázd" else "Detail jazdy", goBack) }
            val page = state.page
            val failure = state.failure
            when {
                state.loading && selected != null -> item { HistoryDetailSkeleton() }
                selected != null && detail != null -> {
                    item { HistoryDetails(detail) }
                    item { earning(selected) }
                    item { DriverTextButton("Obnoviť detail", { open(selected) }) }
                }
                selected != null && failure != null -> item { HistoryError(failure) { open(selected) } }
                page == null && failure != null -> item { HistoryError(failure, refresh) }
                page == null -> item { HistorySkeleton() }
                else -> {
                    state.refreshFailure?.let { item { DriverRefreshFailure(it, refresh) } }
                    if (page.items.isEmpty()) item {
                        DriverEmptyState(R.drawable.empty_rides, "Zatiaľ bez jázd",
                            "Tu sa zobrazia dokončené a ukončené priradené jazdy.")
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
                    else if (state.loading) item { HistoryProgress() }
                    else if (page.hasMore) item { DriverButton("Načítať ďalšie jazdy", more, secondary = true) }
                    item {
                        DriverTextButton("Obnoviť históriu", {
                            // The progress and a possible failure are shown at the top.
                            scope.launch { listState.animateScrollToItem(0) }
                            refresh()
                        }, enabled = !state.refreshing)
                    }
                }
            }
        }
    }
}

@Composable private fun RideHeader(ride: DriverHistoryRide) {
    DriverHeading(if (ride.status == "COMPLETED") "Jazda dokončená" else "Jazda ukončená", 18, bold = true)
    DriverText(historyDate.format(ride.endedAt), 14, color = DriverStyle.muted)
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
            DriverText(if (ride.paymentMethod == "CARD") "Karta" else "Historická hotovosť", 16)
            DriverText(paymentLabel(detail.payment), 16, modifier = Modifier.testTag("history-payment-status"))
            if (detail.payment.environment == "SANDBOX")
                DriverText("GoPay Sandbox · testovací platobný stav", 14, color = DriverStyle.muted)
            when (detail.payment.reconciliation) {
                "UNKNOWN" -> DriverText("Výsledok platobnej operácie zatiaľ nie je potvrdený.", 14)
                "REVIEW" -> DriverText("Platobná operácia vyžaduje kontrolu.", 14)
            }
        }
    }
}

internal fun paymentLabel(payment: DriverHistoryPayment): String = when (payment.mode) {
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

@Composable private fun HistoryProgress() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(24.dp), color = DriverStyle.accent)
        DriverText("Načítavame históriu…", 15)
    }
}

@Composable private fun HistoryError(failure: Failure, retry: () -> Unit) {
    val accessLost = failure in setOf(Failure.STALE, Failure.UNAUTHORIZED, Failure.FORBIDDEN)
    val message = when (failure) {
        Failure.STALE, Failure.UNAUTHORIZED -> "Prihláste sa znova a otvorte históriu."
        Failure.FORBIDDEN -> "Aktuálny účet nemá prístup k histórii."
        else -> driverFailure(failure)
    }
    DriverEmptyState(R.drawable.empty_rides, "História sa nenačítala", message) {
        if (!accessLost) DriverButton("Skúsiť znova", retry, secondary = true)
    }
}
