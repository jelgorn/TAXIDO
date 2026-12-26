package eu.taxido.mobile.feature.earnings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import eu.taxido.mobile.feature.driver.StartDriving
import eu.taxido.mobile.feature.driver.deniedRead
import eu.taxido.mobile.feature.driver.paymentLabel
import eu.taxido.mobile.feature.driver.retryableRead
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@Composable
internal fun EarningsRoute(repository: DriverRepository, drive: () -> Unit, online: Boolean, bottomPadding: Dp = 0.dp) {
    val session by repository.auth.state.collectAsState()
    if (session.status != SessionStatus.AUTHENTICATED || session.epoch != repository.epoch || session.identity != repository.identity) {
        EarningsScreen(EarningsState.Failed(Failure.STALE), drive, {}, {}, bottomPadding = bottomPadding)
        return
    }
    val scope = rememberCoroutineScope()
    var sandbox by remember(repository) { mutableStateOf(true) }
    val owner = remember(repository, scope, sandbox) {
        if (sandbox) EarningsOwner(scope, { repository.sandboxEarningsSummary() }, repository::sandboxEarnings, repository::checkSession,
            repository::sandboxEarningsDays)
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
        EarningsScreen(state, drive, owner::refresh, owner::more, sandbox, bottomPadding, online, owner::select) { sandbox = !sandbox }
    }
}

private val slovak = Locale.forLanguageTag("sk-SK")
private val shortDate = DateTimeFormatter.ofPattern("d. M.", slovak)
private val weekday = DateTimeFormatter.ofPattern("EEEE d. M.", slovak)
internal fun formatEarnings(amount: BigDecimal): String = NumberFormat.getCurrencyInstance(slovak).format(amount)

/** Puts the label of a text button on the content edge; its touch area keeps the inner padding. */
private val alignStart = Modifier.offset(x = (-12).dp)

internal fun completedRides(count: Long) = when (count) {
    1L -> "1 dokončená jazda"
    in 2L..4L -> "$count dokončené jazdy"
    else -> "$count dokončených jázd"
}

internal fun dayDescription(date: LocalDate, day: EarningsSummary) =
    "${date.format(weekday)}, ${formatEarnings(day.totalDriverEarnings)}, ${completedRides(day.totalCompletedRides)}"

private fun periodTitle(period: EarningsPeriod, today: LocalDate) = when (period) {
    EarningsPeriod.DAY -> "Dnes · ${today.format(shortDate)}"
    EarningsPeriod.WEEK -> "Tento týždeň · od ${period.days(today).first().format(shortDate)}"
    EarningsPeriod.MONTH -> "Tento mesiac · ${today.format(DateTimeFormatter.ofPattern("LLLL yyyy", slovak))}"
}

/**
 * Order: period total, ride count, period filter, daily bars, recent records, note about the test ledger.
 * [bottomPadding] is the height covered by the floating navigation; the list adds its own spacing to it.
 * [drive] only opens the map; it never changes the availability.
 */
@Composable
fun EarningsScreen(state: EarningsState, drive: () -> Unit, refresh: () -> Unit, loadMore: () -> Unit,
    sandboxSelected: Boolean = false, bottomPadding: Dp = 0.dp, online: Boolean = false,
    select: (EarningsPeriod) -> Unit = {}, switchLedger: (() -> Unit)? = null) {
    val time = remember(sandboxSelected) { DateTimeFormatter.ofPattern("d. MMM · HH:mm", slovak)
        .withZone(if (sandboxSelected) ZoneId.of("Europe/Bratislava") else ZoneId.systemDefault()) }
    val ready = state as? EarningsState.Ready
    var breakdown by remember { mutableStateOf(false) }
    var byDay by remember { mutableStateOf(false) }
    var picked by remember(ready?.period, ready?.today) { mutableStateOf<LocalDate?>(null) }
    val denied = (state as? EarningsState.Failed)?.failure?.deniedRead == true
    DriverRefreshBox(ready?.refreshing == true, refresh, Modifier.fillMaxSize(), enabled = !denied) {
        LazyColumn(Modifier.fillMaxSize().testTag("earnings-list"),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp + bottomPadding),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item { DriverSectionHeader("Zárobky") {
                if (ready != null) DriverRefreshAction("Obnoviť zárobky", refresh, !ready.refreshing)
            } }
            when (state) {
                EarningsState.Initial, EarningsState.Loading, EarningsState.Refreshing -> item {
                    EarningsSkeleton(if (state == EarningsState.Refreshing) "Obnovujeme zárobky…" else "Načítavame zárobky…", sandboxSelected)
                }
                is EarningsState.Failed -> item {
                    DriverErrorState(state.failure, "Zárobky sa nenačítali", failureText(state.failure), refresh.takeUnless { denied })
                }
                is EarningsState.Ready -> {
                    val summary = state.summary
                    val today = state.today
                    val days = state.periodDays
                    val day = days?.firstOrNull { it.first == picked }
                    val shown = if (today == null) summary else day?.second ?: days?.map { it.second }?.total()
                    val empty = state.history.items.isEmpty() && summary.totalCompletedRides == 0L
                    state.refreshFailure?.let { item { DriverRefreshFailure(it, refresh) } }
                    item {
                        when {
                            shown != null -> PeriodTotal(when {
                                today == null -> "Za celé obdobie"
                                day != null -> day.first.format(weekday)
                                else -> periodTitle(state.period, today)
                            }, shown, when {
                                today == null -> "earnings-total"
                                day == null && state.period == EarningsPeriod.DAY -> "earnings-today"
                                else -> "earnings-period"
                            })
                            state.periodFailure != null -> PeriodFailure(state.periodFailure) { select(state.period) }
                            else -> DriverSkeleton(label = "Načítavame zárobky za obdobie…", spacing = 4.dp) { PeriodSkeleton() }
                        }
                    }
                    // The switch stays even before the first ride, so the driver sees which periods exist.
                    if (today != null) {
                        item { PeriodFilter(state.period, select) }
                        if (state.period != EarningsPeriod.DAY && days == null && state.periodFailure == null) item {
                            DriverSkeleton(Modifier.clearAndSetSemantics { }) { DriverSkeletonBlock(Modifier.fillMaxWidth().height(144.dp)) }
                        }
                        if (state.period != EarningsPeriod.DAY && days != null && days.any { it.second.totalCompletedRides > 0 }) item {
                            Column {
                                EarningsChart(state.period, days, picked) { picked = it }
                                DriverTextButton(if (byDay) "Skryť dni" else "Po dňoch", { byDay = !byDay }, alignStart)
                                if (byDay) DayList(days)
                            }
                        }
                    }
                    if (shown != null && !empty) item {
                        DriverTextButton(if (breakdown) "Skryť rozpis" else "Rozpis zárobkov", { breakdown = !breakdown }, alignStart)
                        if (breakdown) Breakdown(shown, summary.takeIf { today != null })
                    }
                    if (today != null && !empty) item {
                        AmountRow("Za celé obdobie", summary.totalDriverEarnings, "earnings-total")
                        summary.sandbox?.reconciliationRequired?.takeIf { it > 0 }?.let {
                            DriverText("Jazdy čakajúce na kontrolu platby · $it", 14, color = DriverStyle.muted)
                        }
                    }
                    if (empty) item {
                        DriverEmptyState("Zatiaľ bez zárobkov", "Zárobky z dokončených jázd sa zobrazia tu.",
                            illustration = eu.taxido.mobile.R.drawable.illustration_driver_wallet) { StartDriving(online, drive) }
                    } else item { DriverHeading("Posledné zárobky", 18, bold = true) }
                    items(state.history.items, key = { it.earningId.toString() }) { EarningEntry(it, time) }
                    if (state.pageFailure != null || state.history.hasMore) item {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            state.pageFailure?.let { EarningsNotice(failureText(it)) }
                            if (state.history.hasMore && state.history.page < 10000) DriverButton(when {
                                state.loadingMore -> "Načítavame ďalšie…"
                                state.pageFailure != null -> "Skúsiť znova"
                                else -> "Načítať ďalšie"
                            }, loadMore, secondary = true, loading = state.loadingMore)
                            else if (state.history.hasMore) DriverText("Staršie záznamy sa v aplikácii nezobrazujú.", 14, color = DriverStyle.muted)
                        }
                    }
                }
            }
            if (ready != null || state is EarningsState.Failed && !denied) item {
                Column {
                    DriverText(if (sandboxSelected) "Testovacia evidencia. Zárobky nie sú vyplatiteľné."
                        else "Historická testovacia evidencia. Zárobky nie sú vyplatiteľné.", 13, color = DriverStyle.muted)
                    if (switchLedger != null) DriverTextButton(if (sandboxSelected) "Zobraziť historickú evidenciu" else "Zobraziť aktuálnu evidenciu",
                        switchLedger, alignStart, color = DriverStyle.muted, size = 14)
                }
            }
        }
    }
}

@Composable
private fun PeriodTotal(title: String, value: EarningsSummary, tag: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DriverText(title, 15, color = DriverStyle.muted, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        BasicText(formatEarnings(value.totalDriverEarnings), Modifier.fillMaxWidth().testTag(tag),
            style = DriverStyle.style(44, true, DriverStyle.text, 1.2f).copy(fontWeight = FontWeight.Black, letterSpacing = (-.5).sp),
            maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = 44.sp))
        DriverText(completedRides(value.totalCompletedRides), 16)
        averagePerRide(value)?.let { DriverText("Priemer na jazdu ${formatEarnings(it)}", 15, color = DriverStyle.muted) }
    }
}

/** Server totals divided for reading only; nothing is stored or paid from it. */
internal fun averagePerRide(value: EarningsSummary): BigDecimal? = value.totalCompletedRides.takeIf { it > 0 }
    ?.let { value.totalDriverEarnings.divide(it.toBigDecimal(), 2, java.math.RoundingMode.HALF_UP) }

/** Same lines as [PeriodTotal]. */
@Composable
private fun ColumnScope.PeriodSkeleton() {
    DriverSkeletonLine(15, .45f)
    DriverSkeletonLine(38, .55f)
    DriverSkeletonLine(16, .4f)
}

@Composable
private fun PeriodFailure(failure: Failure, retry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DriverFeedback(if (failure == Failure.NETWORK) "connection" else "server",
            if (failure == Failure.NETWORK) "Bez pripojenia. Zvolené obdobie sa nenačítalo." else "Zvolené obdobie sa nepodarilo načítať.")
        DriverTextButton("Skúsiť znova", retry, alignStart)
    }
}

/** Wraps at large fonts instead of cutting the labels. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PeriodFilter(selected: EarningsPeriod, select: (EarningsPeriod) -> Unit) {
    val view = LocalView.current
    val scheme = DriverStyle.palette.scheme
    val shape = RoundedCornerShape(12.dp)
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (period in EarningsPeriod.entries) {
            val on = period == selected
            Box(Modifier.heightIn(min = 48.dp)
                .semantics { this.selected = on }
                .driverClickable(shape, role = Role.RadioButton) { if (!on) { DriverHaptics.select(view); select(period) } }
                .background(if (on) scheme.onSurface else scheme.surface, shape)
                .border(1.dp, if (on) scheme.onSurface else scheme.outline, shape)
                .padding(horizontal = 18.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                DriverText(period.label, 15, on, if (on) scheme.surface else scheme.onSurface)
            }
        }
    }
}

/** The bars as text, newest first. Days without a ride are left out and say so. */
@Composable
private fun DayList(days: List<Pair<LocalDate, EarningsSummary>>) {
    Column(Modifier.testTag("earnings-days"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val worked = days.filter { it.second.totalCompletedRides > 0 }.asReversed()
        worked.forEach { (date, value) ->
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f)) {
                    DriverText(date.format(weekday), 15)
                    DriverText(completedRides(value.totalCompletedRides), 13, color = DriverStyle.muted)
                }
                DriverText(formatEarnings(value.totalDriverEarnings), 16, true)
            }
        }
        if (worked.size < days.size) DriverText("Ostatné dni sú bez dokončených jázd.", 13, color = DriverStyle.muted)
    }
}

/** [allTime] is null when [shown] already covers the whole ledger. */
@Composable
private fun Breakdown(shown: EarningsSummary, allTime: EarningsSummary?) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AmountRow("Cena jázd vrátane DPH", shown.grossRideValue)
        AmountRow("Provízia TAXIDO", shown.totalPlatformCommission)
        AmountRow("Potvrdené zárobky", shown.confirmedDemoEarnings, "earnings-confirmed".takeIf { allTime == null })
        AmountRow("Zatiaľ nepotvrdené", shown.pendingDemoConfirmation, "earnings-pending".takeIf { allTime == null })
        if (allTime != null) {
            AmountRow("Potvrdené za celé obdobie", allTime.confirmedDemoEarnings, "earnings-confirmed")
            AmountRow("Nepotvrdené za celé obdobie", allTime.pendingDemoConfirmation, "earnings-pending")
        }
    }
}

@Composable
private fun AmountRow(label: String, value: BigDecimal, tag: String? = null) {
    Row((if (tag == null) Modifier else Modifier.testTag(tag)).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        DriverText(label, 15, color = DriverStyle.muted, modifier = Modifier.weight(1f))
        DriverText(formatEarnings(value), 15, true)
    }
}

/** A record of the current ledger opens its breakdown; the historical ledger has nothing more to show. */
@Composable
private fun EarningEntry(earning: DriverEarning, time: DateTimeFormatter) {
    var expanded by remember(earning.bookingId) { mutableStateOf(false) }
    val turn by animateFloatAsState(if (expanded) 90f else 0f, DriverMotion.state(), label = "earningChevron")
    Column(Modifier.testTag("earnings-entry"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row((if (earning.sandbox == null) Modifier else Modifier
            .driverClickable(RoundedCornerShape(8.dp), label = if (expanded) "Skryť rozpis jazdy" else "Rozpis jazdy") { expanded = !expanded }
            .semantics { if (expanded) collapse { expanded = false; true } else expand { expanded = true; true } })
            .fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                DriverText(time.format(earning.completedAt), 15)
                DriverText(earningStatus(earning.status), 13, color = DriverStyle.muted)
            }
            DriverText(formatEarnings(earning.sandbox?.netDriverEarning ?: earning.driverEarning), 17, true)
            if (earning.sandbox != null) Box(Modifier.rotate(turn)) { DriverIcon(DriverIcons.open, 20, DriverStyle.muted) }
        }
        if (expanded) SandboxBreakdown(earning, heading = false)
    }
}

/** Total, ride count, filter and the first records; no amounts are suggested. */
@Composable
private fun EarningsSkeleton(label: String, periods: Boolean) {
    DriverSkeleton(label = label, spacing = 16.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { PeriodSkeleton() }
        if (periods) DriverSkeletonBlock(Modifier.width(248.dp).height(48.dp), 12.dp)
        Spacer(Modifier.height(8.dp))
        DriverSkeletonLine(18, .5f)
        repeat(3) {
            Column(Modifier.heightIn(min = 56.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DriverSkeletonLine(15)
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
        if (payment.environment == "SANDBOX") DriverText("GoPay · testovacia platba", 13, color = DriverStyle.muted)
        if (payment.review == "PENDING")
            DriverText(eu.taxido.mobile.feature.driver.HELD_EARNING_NOTE, 13, modifier = Modifier.testTag("completion-held-note"))
        else if (payment.reconciliation != null || payment.status == "RECONCILIATION_REQUIRED")
            DriverText("Platobná operácia čaká na overenie.", 13, color = DriverStyle.muted)
    } ?: DriverText("Stav úhrady sa nepodarilo overiť.", 13, color = DriverStyle.muted)
    current.earning?.let { earning ->
        val terms = requireNotNull(earning.sandbox)
        DriverText("Zárobok · ${formatEarnings(terms.netDriverEarning)}",
            15, true, modifier = Modifier.testTag("completion-earning"))
        DriverText(earningStatus(earning.status) + " · testovacia evidencia, nevyplatiteľné", 13, color = DriverStyle.muted)
    }
    if (current.earning == null && current.payment?.review == null && (current.payment != null || !current.failed))
        DriverText(if (current.failed) "Zárobok sa nepodarilo načítať." else "Evidovaný zárobok nie je dostupný.",
            13, color = DriverStyle.muted)
    val pendingPayment = current.payment?.status in setOf(null, "UNSETTLED", "AUTHORIZED", "DEMO_AUTHORIZED", "UNKNOWN", "RECONCILIATION_REQUIRED") ||
        current.payment?.reconciliation != null
    val pendingEarning = current.earning?.status in setOf(null, EarningsStatus.PENDING, EarningsStatus.UNKNOWN, EarningsStatus.REVIEW)
    if (current.failed || pendingPayment || pendingEarning) DriverTextButton("Obnoviť úhradu a zárobok", { refresh.value++ })
}

@Composable
private fun SandboxBreakdown(earning: DriverEarning, heading: Boolean = true) {
    val terms = requireNotNull(earning.sandbox)
    Column(Modifier.testTag("sandbox-booking-earning"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (heading) {
            DriverHeading("Zárobok", 18, bold = true)
            DriverText("Testovacia evidencia · nevyplatiteľné", 13, color = DriverStyle.muted)
        }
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
    EarningsStatus.PAYMENT_CONFIRMED_DEMO -> "Potvrdené"
    EarningsStatus.EARNING_RECORDED, EarningsStatus.PENDING -> "Čaká na potvrdenie"
    EarningsStatus.CONFIRMED -> "Potvrdené"
    EarningsStatus.UNKNOWN -> "Zárobok sa preveruje"
    EarningsStatus.REVIEW -> "Platobný incident · zárobok nepotvrdený"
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
