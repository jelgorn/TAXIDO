package eu.taxido.mobile.feature.earnings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.DriverRepository
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.launch

@Composable
internal fun EarningsRoute(repository: DriverRepository, back: () -> Unit) {
    val session by repository.auth.state.collectAsState()
    if (session.status != SessionStatus.AUTHENTICATED || session.epoch != repository.epoch || session.identity != repository.identity) {
        EarningsScreen(EarningsState.Failed(Failure.STALE), back, {}, {})
        return
    }
    val scope = rememberCoroutineScope()
    var sandbox by remember(repository) { mutableStateOf(true) }
    val owner = remember(repository, scope, sandbox) {
        if (sandbox) EarningsOwner(scope, repository::sandboxEarningsSummary, repository::sandboxEarnings, repository::checkSession)
        else EarningsOwner(scope, repository::earningsSummary, repository::earnings, repository::checkSession)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(owner, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> owner.refresh()
                Lifecycle.Event.ON_PAUSE -> owner.clear()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            owner.clear()
        }
    }
    key(owner) {
        val state by owner.state.collectAsState()
        EarningsScreen(state, back, owner::refresh, owner::more, sandbox) { sandbox = !sandbox }
    }
}

private val slovak = Locale.forLanguageTag("sk-SK")
internal fun formatEarnings(amount: BigDecimal): String = NumberFormat.getCurrencyInstance(slovak).format(amount)

@Composable
fun EarningsScreen(state: EarningsState, back: () -> Unit, refresh: () -> Unit, loadMore: () -> Unit,
    sandboxSelected: Boolean = false, switchLedger: (() -> Unit)? = null) {
    val date = remember(sandboxSelected) { DateTimeFormatter.ofPattern("d. MMM · HH:mm", slovak)
        .withZone(if (sandboxSelected) ZoneId.of("Europe/Bratislava") else ZoneId.systemDefault()) }
    var breakdown by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize().testTag("earnings-list"),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item { Row(verticalAlignment = Alignment.CenterVertically) { DriverIconButton("back", "Späť", back); DriverHeading("Zárobky", 22, heavy = true) } }
        if (switchLedger != null) item {
            DriverTextButton(if (sandboxSelected) "Historická DEMO evidencia" else "Sandbox zárobky", switchLedger)
        }
        when (state) {
            EarningsState.Initial, EarningsState.Loading, EarningsState.Refreshing -> item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = DriverStyle.accent)
                    DriverText(if (state == EarningsState.Refreshing) "Obnovujeme zárobky…" else "Načítavame zárobky…", 15)
                }
            }
            is EarningsState.Failed -> item {
                DriverEmptyState(eu.taxido.mobile.R.drawable.empty_earnings, "Zárobky sa nenačítali", failureText(state.failure)) {
                    if (state.failure != Failure.STALE && state.failure != Failure.UNAUTHORIZED) DriverButton("Skúsiť znova", refresh, secondary = true)
                }
            }
            is EarningsState.Ready -> {
                item {
                    val summary = state.summary
                    summary.sandbox?.let {
                        DriverText("Dnes · ${it.date.format(DateTimeFormatter.ofPattern("d. M. yyyy", slovak))}", 14, color = DriverStyle.muted)
                        if (it.day.totalCompletedRides > 0) {
                            DriverHeading(formatEarnings(it.day.totalDriverEarnings), 34, Modifier.testTag("earnings-today"), heavy = true)
                            DriverText("Dokončené jazdy dnes · ${it.day.totalCompletedRides}", 14)
                        } else DriverText("Dnes bez zaevidovaných jázd", 16)
                        DriverText("Sandbox · demo evidencia, nevyplatiteľná", 13, color = DriverStyle.muted)
                        if (it.reconciliationRequired > 0)
                            DriverText("Jazdy čakajúce na kontrolu platby · ${it.reconciliationRequired}", 14)
                        Spacer(Modifier.height(20.dp))
                    }
                    DriverText("Celé obdobie", 14, color = DriverStyle.muted)
                    Spacer(Modifier.height(8.dp))
                    if (summary.sandbox == null || summary.totalCompletedRides > 0)
                        DriverHeading(formatEarnings(summary.totalDriverEarnings), 34, Modifier.testTag("earnings-total"), heavy = true)
                    else DriverText("Zatiaľ bez evidovaného zárobku", 16)
                    Spacer(Modifier.height(8.dp))
                    if (summary.sandbox == null)
                        DriverText("Historická DEMO evidencia. Nejde o zostatok na vyplatenie.", 13, color = DriverStyle.muted)
                    Spacer(Modifier.height(24.dp))
                    HorizontalDivider(color = DriverStyle.border)
                    Row(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        DriverText("Dokončené jazdy", 16)
                        DriverText(summary.totalCompletedRides.toString(), 18, true)
                    }
                    HorizontalDivider(color = DriverStyle.border)
                    DriverTextButton(if (breakdown) "Skryť rozpis" else "Rozpis zárobkov", { breakdown = !breakdown })
                    if (breakdown) {
                        Amount(if (summary.sandbox == null) "Potvrdené v DEMO" else "Potvrdený zárobok",
                            summary.confirmedDemoEarnings, Modifier.testTag("earnings-confirmed"))
                        Amount("Čaká na potvrdenie", summary.pendingDemoConfirmation, Modifier.testTag("earnings-pending"))
                        Amount(if (summary.sandbox == null) "Hrubá hodnota jázd" else "Cena jázd s DPH po korekciách", summary.grossRideValue)
                        Amount("Provízia TAXIDO", summary.totalPlatformCommission)
                    }
                }
                item { DriverHeading("História zárobkov", 18, Modifier.semantics { heading() }) }
                if (state.history.items.isEmpty()) item {
                    DriverEmptyState(eu.taxido.mobile.R.drawable.empty_earnings, "Zatiaľ bez záznamov", "Evidované zárobky sa zobrazia tu.")
                }
                items(state.history.items, key = { it.earningId.toString() }) { earning ->
                    var expanded by remember(earning.bookingId) { mutableStateOf(false) }
                    Column(Modifier.testTag("earnings-entry"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            DriverText(date.format(earning.completedAt),14,color=DriverStyle.muted,modifier=Modifier.weight(1f))
                            DriverText(formatEarnings(earning.sandbox?.netDriverEarning ?: earning.driverEarning),18,true)
                        }
                        DriverText(if (earning.paymentMethod == EarningsPaymentMethod.CASH) "Hotovosť" else "Karta",14)
                        DriverText(earningStatus(earning.status),13,color=DriverStyle.muted)
                        if (earning.sandbox != null) {
                            DriverTextButton(if (expanded) "Skryť rozpis jazdy" else "Rozpis jazdy", { expanded = !expanded })
                            if (expanded) SandboxBreakdown(earning)
                        }
                        HorizontalDivider(color = DriverStyle.border)
                    }
                }
                item {
                    state.pageFailure?.let { EarningsNotice(failureText(it)) }
                    if (state.history.hasMore && state.history.page < 10000) DriverButton(if (state.pageFailure == null) "Načítať ďalšie" else "Skúsiť znova", loadMore, secondary = true, loading = state.loadingMore)
                    else if (state.history.hasMore) DriverText("Dosiahli ste limit prezerania histórie.",14,color=DriverStyle.muted)
                    DriverTextButton("Obnoviť zárobky",refresh)
                }
            }
        }
    }
}

@Composable
internal fun SandboxBookingEarning(repository: DriverRepository, booking: UUID, compact: Boolean = false) {
    val session by repository.auth.state.collectAsState()
    if (session.status != SessionStatus.AUTHENTICATED || session.epoch != repository.epoch || session.identity != repository.identity) return
    val scope = rememberCoroutineScope()
    var earning by remember(repository, booking) { mutableStateOf<DriverEarning?>(null) }
    var loading by remember(repository, booking) { mutableStateOf(true) }
    var failed by remember(repository, booking) { mutableStateOf(false) }
    LifecycleResumeEffect(repository, booking) {
        val read = scope.launch {
            loading = true
            failed = false
            try {
                earning = repository.sandboxEarning(booking)
            } catch (_: AuthException) {
                failed = true
            } finally { loading = false }
        }
        onPauseOrDispose {
            read.cancel()
            earning = null
        }
    }
    val current = earning
    when {
        current != null -> if (compact) {
            val terms = requireNotNull(current.sandbox)
            DriverText("Cena s DPH · ${formatEarnings(current.grossAmount)}", 13, color = DriverStyle.muted)
            DriverText("Provízia TAXIDO · ${formatRate(terms.rate)} · ${formatEarnings(current.platformCommission)}",
                13, color = DriverStyle.muted, modifier = Modifier.testTag("completion-commission"))
            if (terms.adjustment.signum() != 0)
                DriverText("Korekcia · ${formatEarnings(terms.adjustment)}", 13, color = DriverStyle.muted)
            DriverText("Demo zárobok · ${formatEarnings(terms.netDriverEarning)}",
                15, true, modifier = Modifier.testTag("completion-earning"))
            DriverText(earningStatus(current.status) + " · nevyplatiteľné", 13, color = DriverStyle.muted)
        } else SandboxBreakdown(current)
        loading -> DriverText("Načítavame zárobok…", 13, color = DriverStyle.muted)
        failed -> DriverText("Zárobok sa nepodarilo načítať.", 13, color = DriverStyle.muted)
        else -> DriverText("Evidovaný zárobok nie je dostupný.", 13, color = DriverStyle.muted)
    }
}

@Composable
private fun SandboxBreakdown(earning: DriverEarning) {
    val terms = requireNotNull(earning.sandbox)
    Column(Modifier.testTag("sandbox-booking-earning"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DriverHeading("Demo zárobok", 18, bold = true)
        DriverText("Sandbox · nevyplatiteľné", 13, color = DriverStyle.muted)
        Amount("Cena jazdy vrátane DPH", earning.grossAmount)
        Amount("Provízia TAXIDO · ${formatRate(terms.rate)}", earning.platformCommission, Modifier.testTag("sandbox-commission"))
        Amount("Pôvodný zárobok", earning.driverEarning)
        if (terms.adjustment.signum() != 0) Amount("Korekcia", terms.adjustment)
        Amount("Evidovaný zárobok", terms.netDriverEarning, Modifier.testTag("sandbox-earning-value"))
        DriverText(earningStatus(earning.status), 14, modifier = Modifier.testTag("sandbox-entry-status"))
    }
}

private fun formatRate(rate: BigDecimal): String =
    NumberFormat.getPercentInstance(slovak).apply { maximumFractionDigits = 6 }.format(rate)

private fun earningStatus(status: EarningsStatus) = when (status) {
    EarningsStatus.PAYMENT_CONFIRMED_DEMO -> "Potvrdené v DEMO"
    EarningsStatus.EARNING_RECORDED, EarningsStatus.PENDING -> "Čaká na potvrdenie"
    EarningsStatus.CONFIRMED -> "Potvrdené v Sandboxe"
    EarningsStatus.UNKNOWN -> "Výsledok platby zatiaľ nepotvrdený"
    EarningsStatus.REVIEW -> "Čaká na kontrolu platby"
    EarningsStatus.VOIDED -> "Autorizácia uvoľnená"
    EarningsStatus.REFUNDED -> "Platba vrátená"
}

@Composable
private fun Amount(label: String, value: BigDecimal, modifier: Modifier = Modifier) {
    Column(modifier.padding(bottom = 8.dp)) {
        DriverText(label, 14, color = DriverStyle.muted)
        DriverText(formatEarnings(value), 16, true)
    }
}

@Composable
private fun EarningsNotice(text: String) {
    DriverText(text, 15, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

private fun failureText(failure: Failure) = when (failure) {
    Failure.NETWORK -> "Zárobky sa nepodarilo načítať. Skontrolujte pripojenie."
    Failure.FORBIDDEN -> "Na zobrazenie zárobkov potrebujete schválený profil vodiča."
    Failure.STALE, Failure.UNAUTHORIZED -> "Na zobrazenie zárobkov sa znova prihláste."
    Failure.UNAVAILABLE, Failure.RATE_LIMITED -> "Služba zárobkov je dočasne nedostupná."
    Failure.PROTOCOL -> "Zárobky sa nepodarilo overiť. Skúste to znova."
    else -> "Zárobky sa nepodarilo načítať."
}
