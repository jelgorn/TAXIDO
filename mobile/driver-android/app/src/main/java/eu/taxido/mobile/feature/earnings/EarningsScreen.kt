package eu.taxido.mobile.feature.earnings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.auth.authorizes
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.DriverRepository
import eu.taxido.mobile.feature.driver.DriverHistoryPayment
import eu.taxido.mobile.feature.driver.DriverReadState
import eu.taxido.mobile.feature.driver.deniedRead
import eu.taxido.mobile.feature.driver.paymentLabel
import eu.taxido.mobile.feature.driver.retryableRead
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@Composable
internal fun EarningsRoute(repository: DriverRepository, back: () -> Unit, bottomPadding: Dp = 0.dp, openHistory: () -> Unit) {
    val session by repository.auth.state.collectAsState()
    if (session.status != SessionStatus.AUTHENTICATED || session.epoch != repository.epoch || session.identity != repository.identity) {
        EarningsScreen(EarningsState.Failed(Failure.STALE), back, {}, {}, bottomPadding = bottomPadding)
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
        EarningsScreen(state, back, owner::refresh, owner::more, sandbox, openHistory, bottomPadding) { sandbox = !sandbox }
    }
}

private val slovak = Locale.forLanguageTag("sk-SK")
internal fun formatEarnings(amount: BigDecimal): String = NumberFormat.getCurrencyInstance(slovak).format(amount)

/** [bottomPadding] is the height covered by the floating navigation; the list adds its own spacing to it. */
@Composable
fun EarningsScreen(state: EarningsState, back: () -> Unit, refresh: () -> Unit, loadMore: () -> Unit,
    sandboxSelected: Boolean = false, openHistory: (() -> Unit)? = null,
    bottomPadding: Dp = 0.dp, switchLedger: (() -> Unit)? = null) {
    val date = remember(sandboxSelected) { DateTimeFormatter.ofPattern("d. MMM · HH:mm", slovak)
        .withZone(if (sandboxSelected) ZoneId.of("Europe/Bratislava") else ZoneId.systemDefault()) }
    var breakdown by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    DriverRefreshBox((state as? EarningsState.Ready)?.refreshing == true, refresh, Modifier.fillMaxSize(),
        enabled = (state as? EarningsState.Failed)?.failure?.deniedRead != true) {
        LazyColumn(Modifier.fillMaxSize().testTag("earnings-list"), state = listState,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp + bottomPadding),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item { DriverSectionHeader("Zárobky", back) }
            openHistory?.let { item { DriverButton("História jázd", it, secondary = true) } }
            if (state !is EarningsState.Failed || !state.failure.deniedRead) item {
                DriverText(if (sandboxSelected) "Sandbox · demo evidencia, nevyplatiteľná"
                    else "Historická DEMO evidencia · nevyplatiteľná", 14, color = DriverStyle.muted)
            }
            if (switchLedger != null) item {
                DriverTextButton(if (sandboxSelected) "Historická DEMO evidencia" else "Sandbox zárobky", switchLedger)
            }
            when (state) {
                EarningsState.Initial, EarningsState.Loading, EarningsState.Refreshing -> item {
                    EarningsSkeleton(if (state == EarningsState.Refreshing) "Obnovujeme zárobky…" else "Načítavame zárobky…")
                }
                is EarningsState.Failed -> item {
                    DriverEmptyState(eu.taxido.mobile.R.drawable.empty_earnings, "Zárobky sa nenačítali", failureText(state.failure)) {
                        if (!state.failure.deniedRead) DriverButton("Skúsiť znova", refresh, secondary = true)
                    }
                }
                is EarningsState.Ready -> {
                    state.refreshFailure?.let { item { DriverRefreshFailure(it, refresh) } }
                    item {
                        val summary = state.summary
                        summary.sandbox?.let {
                            DriverText("Dnešný evidovaný zárobok · ${it.date.format(DateTimeFormatter.ofPattern("d. M. yyyy", slovak))}", 14, color = DriverStyle.muted)
                            if (it.day.totalCompletedRides > 0) {
                                DriverHeading(formatEarnings(it.day.totalDriverEarnings), 34, Modifier.testTag("earnings-today"), heavy = true)
                                DriverText("Dokončené jazdy dnes · ${it.day.totalCompletedRides}", 14)
                            } else DriverText("Dnes bez zaevidovaných jázd", 16)
                            if (it.reconciliationRequired > 0)
                                DriverText("Jazdy čakajúce na kontrolu platby · ${it.reconciliationRequired}", 14)
                            Spacer(Modifier.height(20.dp))
                        }
                        DriverText("Evidovaný zárobok za celé obdobie", 14, color = DriverStyle.muted)
                        Spacer(Modifier.height(8.dp))
                        if (summary.sandbox == null || summary.totalCompletedRides > 0)
                            DriverHeading(formatEarnings(summary.totalDriverEarnings), 34, Modifier.testTag("earnings-total"), heavy = true)
                        else DriverText("Zatiaľ bez evidovaného zárobku", 16)
                        Spacer(Modifier.height(8.dp))
                        Spacer(Modifier.height(24.dp))
                        HorizontalDivider(color = DriverStyle.border)
                        Row(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            DriverText("Dokončené jazdy", 16)
                            DriverText(summary.totalCompletedRides.toString(), 18, true)
                        }
                        HorizontalDivider(color = DriverStyle.border)
                        DriverTextButton(if (breakdown) "Skryť rozpis" else "Rozpis zárobkov", { breakdown = !breakdown })
                        if (breakdown) {
                            summary.sandbox?.day?.let { day ->
                                Amount("Dnes potvrdené v Sandboxe", day.confirmedDemoEarnings)
                                Amount("Dnes čaká na potvrdenie", day.pendingDemoConfirmation)
                            }
                            Amount(if (summary.sandbox == null) "Potvrdené v DEMO" else "Za celé obdobie potvrdené v Sandboxe",
                                summary.confirmedDemoEarnings, Modifier.testTag("earnings-confirmed"))
                            Amount("Za celé obdobie čaká na potvrdenie", summary.pendingDemoConfirmation, Modifier.testTag("earnings-pending"))
                            Amount(if (summary.sandbox == null) "Hrubá hodnota jázd" else "Cena jázd s DPH po korekciách", summary.grossRideValue)
                            Amount("Provízia TAXIDO", summary.totalPlatformCommission)
                        }
                    }
                    item { DriverHeading("Evidencia zárobkov", 18, Modifier.semantics { heading() }) }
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
                        DriverTextButton("Obnoviť zárobky", {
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

/** Total, ride count and the first records; no amounts are suggested. */
@Composable
private fun EarningsSkeleton(label: String) {
    DriverSkeleton(label = label, spacing = 16.dp) {
        DriverSkeletonLine(14, .65f)
        DriverSkeletonLine(34, .45f)
        Spacer(Modifier.height(8.dp))
        DriverSkeletonLine(16)
        Spacer(Modifier.height(8.dp))
        DriverSkeletonLine(18, .5f)
        repeat(3) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DriverSkeletonLine(18)
                DriverSkeletonLine(14, .3f)
                DriverSkeletonLine(13, .45f)
            }
        }
    }
}

@Composable
internal fun SandboxBookingEarning(repository: DriverRepository, booking: UUID) {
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
        current != null -> SandboxBreakdown(current)
        loading -> DriverText("Načítavame zárobok…", 13, color = DriverStyle.muted)
        failed -> DriverText("Zárobok sa nepodarilo načítať.", 13, color = DriverStyle.muted)
        else -> DriverText("Evidovaný zárobok nie je dostupný.", 13, color = DriverStyle.muted)
    }
}

internal data class CompletionFinance(val payment: DriverHistoryPayment?, val earning: DriverEarning?, val failed: Boolean)

internal suspend fun loadCompletionFinance(
    payment: suspend () -> DriverHistoryPayment,
    earning: suspend () -> DriverEarning?,
): CompletionFinance = coroutineScope {
    suspend fun <T> read(request: suspend () -> T): Result<T> {
        var attempt = 0
        while (true) {
            try {
                return withTimeoutOrNull(3_000) { Result.success(request()) } ?: throw AuthException(Failure.NETWORK)
            } catch (error: AuthException) {
                currentCoroutineContext().ensureActive()
                if (!error.failure.retryableRead || attempt == 2 || error.retryAfterMillis > 2_000)
                    return Result.failure(error)
                delay(maxOf(500L shl attempt++, error.retryAfterMillis))
            }
        }
    }
    val paymentRead = async { read(payment) }
    val earningRead = read(earning)
    val receipt = paymentRead.await()
    if (listOf(receipt, earningRead).any { (it.exceptionOrNull() as? AuthException)?.failure?.deniedRead == true })
        CompletionFinance(null, null, true)
    else CompletionFinance(receipt.getOrNull(), earningRead.getOrNull(), receipt.isFailure || earningRead.isFailure)
}

internal suspend fun observeCompletionFinance(
    repository: DriverRepository, booking: UUID, revision: Long, reads: StateFlow<DriverReadState>,
    refresh: StateFlow<Long>, publish: (CompletionFinance?) -> Unit,
) {
    fun generation(state: DriverReadState) =
        state.snapshotGeneration to state.checkpoint?.revisions?.get("PAYMENT" to booking)
    val generations = reads.map(::generation).distinctUntilChanged()
    val authorization = repository.auth.state.map {
        it.authorizes(repository.epoch, revision) && it.identity == repository.identity
    }.distinctUntilChanged()
    combine(generations, refresh, authorization, ::Triple).collectLatest { (expected, request, authorized) ->
        publish(null)
        if (!authorized) return@collectLatest
        val result = loadCompletionFinance(
            payment = {
                repository.historyDetail(booking).let {
                    if (it.ride.status != "COMPLETED") throw AuthException(Failure.PROTOCOL)
                    it.payment
                }
            },
            earning = { repository.sandboxEarning(booking) },
        )
        currentCoroutineContext().ensureActive()
        val current = repository.auth.state.value
        if (current.authorizes(repository.epoch, revision) && current.identity == repository.identity &&
            expected == generation(reads.value) && request == refresh.value) publish(result)
    }
}

@Composable
internal fun CompletionFinancialPanel(repository: DriverRepository, booking: UUID, reads: StateFlow<DriverReadState>) {
    val session by repository.auth.state.collectAsState()
    if (!session.authorizes(repository.epoch, session.revision) || session.identity != repository.identity) return
    val revision = session.revision
    val scope = rememberCoroutineScope()
    val refresh = remember(repository, booking, revision) { MutableStateFlow(0L) }
    var finance by remember(refresh) { mutableStateOf<CompletionFinance?>(null) }
    LifecycleResumeEffect(refresh, reads) {
        val work = scope.launch { observeCompletionFinance(repository, booking, revision, reads, refresh) { finance = it } }
        onPauseOrDispose {
            work.cancel()
            finance = null
        }
    }
    val current = finance
    if (current == null) {
        DriverText("Načítavame platbu a zárobok…", 13, color = DriverStyle.muted)
        return
    }
    current.payment?.let { payment ->
        DriverText(paymentLabel(payment), 13, modifier = Modifier.testTag("completion-payment-status"))
        if (payment.environment == "SANDBOX") DriverText("GoPay Sandbox · testovací platobný stav", 13, color = DriverStyle.muted)
        if (payment.reconciliation != null || payment.status == "RECONCILIATION_REQUIRED")
            DriverText("Platobná operácia čaká na overenie.", 13, color = DriverStyle.muted)
    } ?: DriverText("Stav úhrady sa nepodarilo overiť.", 13, color = DriverStyle.muted)
    current.earning?.let { earning ->
        val terms = requireNotNull(earning.sandbox)
        DriverText("Evidovaný demo zárobok · ${formatEarnings(terms.netDriverEarning)}",
            15, true, modifier = Modifier.testTag("completion-earning"))
        DriverText(earningStatus(earning.status) + " · nevyplatiteľné", 13, color = DriverStyle.muted)
    }
    if (current.earning == null && (current.payment != null || !current.failed))
        DriverText(if (current.failed) "Zárobok sa nepodarilo načítať." else "Evidovaný zárobok nie je dostupný.",
            13, color = DriverStyle.muted)
    val pendingPayment = current.payment?.status in setOf(null, "UNSETTLED", "AUTHORIZED", "DEMO_AUTHORIZED", "UNKNOWN", "RECONCILIATION_REQUIRED") ||
        current.payment?.reconciliation != null
    val pendingEarning = current.earning?.status in setOf(null, EarningsStatus.PENDING, EarningsStatus.UNKNOWN, EarningsStatus.REVIEW)
    if (current.failed || pendingPayment || pendingEarning) DriverTextButton("Obnoviť úhradu a zárobok", { refresh.value++ })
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
