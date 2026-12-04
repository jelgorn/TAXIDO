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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

@Composable
internal fun DriverHistoryRoute(repository: DriverRepository, reads: kotlinx.coroutines.flow.StateFlow<DriverReadState>, back: () -> Unit) {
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
        back, owner::refresh, owner::more, owner::open, owner::closeDetail) { booking ->
        key(generation, booking) { DriverPanel { SandboxBookingEarning(repository, booking) } }
    }
}

private val historyDate = DateTimeFormatter.ofPattern("d. MMM yyyy · HH:mm", Locale.forLanguageTag("sk-SK"))
    .withZone(ZoneId.of("Europe/Bratislava"))

@Composable
internal fun DriverHistoryScreen(state: DriverHistoryState, back: () -> Unit, refresh: () -> Unit,
    more: () -> Unit, open: (UUID) -> Unit, closeDetail: () -> Unit,
    earning: @Composable (UUID) -> Unit = {}) {
    val selected = state.selected
    val detail = state.detail
    val listState = rememberLazyListState()
    val scroll = if (selected == null) listState else key(selected) { rememberLazyListState() }
    val goBack = if (selected == null) back else closeDetail
    BackHandler(selected != null, onBack = goBack)
    LazyColumn(Modifier.fillMaxSize().testTag("driver-history"), state = scroll,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DriverIconButton("back", "Späť", goBack)
                DriverHeading(if (selected == null) "História jázd" else "Detail jazdy", 22,
                    Modifier.weight(1f).semantics { heading() }, heavy = true)
            }
        }
        val page = state.page
        val failure = state.failure
        when {
            state.loading && (selected != null || page == null) -> item { HistoryProgress() }
            selected != null && detail != null -> {
                item { HistoryDetails(detail) }
                item { earning(selected) }
                item { DriverTextButton("Obnoviť detail", { open(selected) }) }
            }
            selected != null && failure != null -> item { HistoryError(failure) { open(selected) } }
            page == null && failure != null -> item { HistoryError(failure, refresh) }
            page == null -> item { HistoryProgress() }
            else -> {
                if (page.items.isEmpty()) item {
                    DriverEmptyState(R.drawable.empty_rides, "Zatiaľ bez jázd",
                        "Tu sa zobrazia dokončené a ukončené priradené jazdy.")
                }
                items(page.items, key = { it.bookingId }) { ride ->
                    DriverPanel(Modifier.fillMaxWidth().testTag("history-ride-${ride.bookingId}")
                        .clickable(role = Role.Button) { open(ride.bookingId) }) {
                        RideHeader(ride)
                        Spacer(Modifier.height(8.dp))
                        HistoryStop(ride.stops.first())
                        HistoryStop(ride.stops.last())
                        Spacer(Modifier.height(8.dp))
                        DriverText("Cena jazdy · ${formatEarnings(ride.grossTotal)}", 16, true)
                    }
                }
                if (failure != null) item { HistoryError(failure, more) }
                else if (state.loading) item { HistoryProgress() }
                else if (page.hasMore) item { DriverButton("Načítať ďalšie jazdy", more, secondary = true) }
                item { DriverTextButton("Obnoviť históriu", refresh) }
            }
        }
    }
}

@Composable private fun RideHeader(ride: DriverHistoryRide) {
    DriverHeading(if (ride.status == "COMPLETED") "Jazda dokončená" else "Jazda ukončená", 18, bold = true)
    DriverText(historyDate.format(ride.endedAt), 14, color = DriverStyle.muted)
}

@Composable private fun HistoryStop(stop: DriverHistoryStop) {
    val label = when (stop.kind) {
        "PICKUP" -> "Miesto nástupu"
        "DROPOFF" -> "Cieľ jazdy"
        else -> "Zastávka ${stop.position}"
    }
    DriverText(label, 14, color = DriverStyle.muted)
    DriverText(stop.name ?: stop.formattedAddress ?: "Adresa nie je v histórii dostupná.", 16)
    if (stop.name != null && stop.formattedAddress != null && stop.name != stop.formattedAddress)
        DriverText(stop.formattedAddress, 14, color = DriverStyle.muted)
}

@Composable private fun HistoryDetails(detail: DriverHistoryDetail) {
    val ride = detail.ride
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        DriverPanel {
            RideHeader(ride)
            DriverText("ID objednávky", 14, color = DriverStyle.muted)
            DriverText(ride.bookingId.toString(), 14, modifier = Modifier.testTag("history-booking-id"))
            DriverText("Kategória · ${when(ride.vehicleCategory) {
                "ECONOMY" -> "Economy"; "BUSINESS" -> "Business"; "FIRST_CLASS" -> "First Class"; else -> ride.vehicleCategory
            }}", 16)
            DriverText(detail.vehicle?.let { "${it.description} · ${it.registrationNumber}" }
                ?: "Historické vozidlo nie je dostupné.", 14)
            HistoryTime("Vytvorenie", ride.createdAt)
            HistoryTime("Príchod", ride.arrivedAt)
            HistoryTime("Začiatok", ride.startedAt)
        }
        DriverPanel {
            DriverHeading("Trasa", 18, bold = true)
            for (stop in ride.stops) {
                Spacer(Modifier.height(8.dp))
                HistoryStop(stop)
            }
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

private fun paymentLabel(payment: DriverHistoryPayment): String = when (payment.mode) {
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

@Composable private fun HistoryProgress() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(24.dp), color = DriverStyle.accent)
        DriverText("Načítavame históriu…", 15)
    }
}

@Composable private fun HistoryError(failure: Failure, retry: () -> Unit) {
    val accessLost = failure in setOf(Failure.STALE, Failure.UNAUTHORIZED, Failure.FORBIDDEN)
    DriverEmptyState(R.drawable.empty_rides, "História sa nenačítala",
        if (accessLost) "Aktuálna relácia nemá prístup k histórii." else "Skúste načítať údaje znova.") {
        if (!accessLost) DriverButton("Skúsiť znova", retry, secondary = true)
    }
}
