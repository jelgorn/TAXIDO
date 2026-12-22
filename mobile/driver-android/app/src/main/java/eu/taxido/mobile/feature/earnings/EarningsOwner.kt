package eu.taxido.mobile.feature.earnings

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.deniedRead
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Calendar periods in the accounting zone of the server, from their first day up to today. */
enum class EarningsPeriod(val label: String) {
    DAY("Dnes"), WEEK("Týždeň"), MONTH("Mesiac");

    fun days(today: LocalDate): List<LocalDate> {
        val first = when (this) {
            DAY -> today
            WEEK -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            MONTH -> today.withDayOfMonth(1)
        }
        return generateSequence(first) { it.plusDays(1) }.takeWhile { it <= today }.toList()
    }
}

sealed interface EarningsState {
    data object Initial : EarningsState
    data object Loading : EarningsState
    /** Retry after [Failed], when there is no content to keep. A reload over content is [Ready.refreshing]. */
    data object Refreshing : EarningsState
    data class Failed(val failure: Failure) : EarningsState

    /**
     * [days] holds server totals of whole accounting days. A period is shown only when every one of its days is there;
     * it is never added up from the paged [history].
     */
    data class Ready(val summary: EarningsSummary, val history: EarningsPage, val loadingMore: Boolean = false,
        val pageFailure: Failure? = null, val refreshing: Boolean = false,
        val refreshFailure: Failure? = null, val period: EarningsPeriod = EarningsPeriod.DAY,
        val days: Map<LocalDate, EarningsSummary> = emptyMap(), val periodFailure: Failure? = null) : EarningsState {
        val today: LocalDate? get() = summary.sandbox?.date

        /** Null until the server totals of every day of the period are known; still loading unless [periodFailure] is set. */
        val periodDays: List<Pair<LocalDate, EarningsSummary>>?
            get() = today?.let { period.days(it) }?.map { it to (days[it] ?: return null) }
    }
}

internal fun List<EarningsSummary>.total(): EarningsSummary = reduce { a, b ->
    EarningsSummary(a.currency, a.totalCompletedRides + b.totalCompletedRides, a.grossRideValue + b.grossRideValue,
        a.totalPlatformCommission + b.totalPlatformCommission, a.totalDriverEarnings + b.totalDriverEarnings,
        a.pendingDemoConfirmation + b.pendingDemoConfirmation, a.confirmedDemoEarnings + b.confirmedDemoEarnings)
}

/** Called on the UI scope. Disposing the destination invalidates its request generation and its private data. */
class EarningsOwner(
    private val scope: CoroutineScope,
    private val summary: suspend () -> EarningsSummary,
    private val history: suspend (Int, Int) -> EarningsPage,
    private val checkSession: () -> Unit,
    /** Summary of one accounting day; null for a ledger that has only all-time totals. */
    private val day: (suspend (LocalDate) -> EarningsSummary)? = null,
) {
    /** The ledger changed between two day reads, so the days would not belong together. */
    private class LedgerMoved : Exception()

    private val mutable = MutableStateFlow<EarningsState>(EarningsState.Initial)
    val state = mutable.asStateFlow()
    private var generation = 0L
    private var work: Job? = null
    private var periodWork: Job? = null
    private var period = EarningsPeriod.DAY

    /** Joins a refresh already in flight; otherwise reloads and keeps the visible content until it succeeds. */
    fun refresh() {
        val previous = mutable.value
        val ready = previous as? EarningsState.Ready
        if (previous == EarningsState.Loading || previous == EarningsState.Refreshing || ready?.refreshing == true) return
        val current = ++generation
        work?.cancel()
        periodWork?.cancel()
        mutable.value = ready?.copy(loadingMore = false, pageFailure = null, refreshing = true, refreshFailure = null, periodFailure = null)
            ?: if (previous == EarningsState.Initial) EarningsState.Loading else EarningsState.Refreshing
        work = scope.launch {
            try {
                checkSession()
                var totals = summary()
                val first = history(0, 20)
                currentCoroutineContext().ensureActive()
                checkSession()
                if (generation != current) return@launch
                var days = knownDays(totals, ready)
                // Without earlier content the first totals are shown right away and the period fills in.
                if (ready == null) mutable.value = EarningsState.Ready(totals, first, period = period, days = days)
                var moved = false
                while (missing(totals, days).isNotEmpty()) try {
                    days = days + readDays(totals, missing(totals, days))
                } catch (_: LedgerMoved) {
                    if (moved) throw AuthException(Failure.UNAVAILABLE)
                    moved = true
                    totals = summary()
                    days = knownDays(totals, null)
                }
                val page = if (moved) history(0, 20) else first
                currentCoroutineContext().ensureActive()
                checkSession()
                if (generation == current) mutable.value = EarningsState.Ready(totals, page, period = period, days = days)
            } catch (error: AuthException) {
                currentCoroutineContext().ensureActive()
                if (generation == current) fail(error.failure)
            }
        }
    }

    /** Shows [selected]; missing days are read from the server once. */
    fun select(selected: EarningsPeriod) {
        if (day == null) return
        period = selected
        val ready = mutable.value as? EarningsState.Ready ?: return
        val next = ready.copy(period = selected, periodFailure = null)
        mutable.value = next
        // A refresh in flight finishes with the period that is selected at its end.
        if (next.periodDays != null || ready.refreshing || work?.isActive == true && !ready.loadingMore) return
        periodWork?.cancel()
        val current = generation
        periodWork = scope.launch {
            try {
                checkSession()
                val read = readDays(ready.summary, missing(ready.summary, ready.days))
                currentCoroutineContext().ensureActive()
                checkSession()
                val visible = mutable.value as? EarningsState.Ready
                if (generation == current && visible != null) mutable.value = visible.copy(days = visible.days + read)
            } catch (_: LedgerMoved) {
                if (generation == current) refresh()
            } catch (error: AuthException) {
                currentCoroutineContext().ensureActive()
                if (generation == current) fail(error.failure)
            }
        }
    }

    private fun fail(failure: Failure) {
        val visible = mutable.value as? EarningsState.Ready
        mutable.value = if (visible == null || failure.deniedRead) EarningsState.Failed(failure)
        else visible.copy(loadingMore = false, pageFailure = null, refreshing = false).let {
            if (day != null && it.periodDays == null) it.copy(periodFailure = failure) else it.copy(refreshFailure = failure)
        }
    }

    /** Days stay valid while the all-time totals they were read with are unchanged. */
    private fun knownDays(totals: EarningsSummary, ready: EarningsState.Ready?): Map<LocalDate, EarningsSummary> {
        val scope = totals.sandbox?.takeIf { day != null } ?: return emptyMap()
        return (if (ready != null && sameLedger(ready.summary, totals)) ready.days else emptyMap()) + (scope.date to scope.day)
    }

    private fun sameLedger(a: EarningsSummary, b: EarningsSummary) = a.copy(sandbox = null) == b.copy(sandbox = null) &&
        a.sandbox?.reconciliationRequired == b.sandbox?.reconciliationRequired

    private fun missing(totals: EarningsSummary, days: Map<LocalDate, EarningsSummary>): List<LocalDate> =
        totals.sandbox?.takeIf { day != null }?.let { period.days(it.date) - days.keys }.orEmpty()

    private suspend fun readDays(totals: EarningsSummary, dates: List<LocalDate>): Map<LocalDate, EarningsSummary> = coroutineScope {
        val read = requireNotNull(day)
        val gate = Semaphore(4)
        dates.map { date ->
            async {
                val value = gate.withPermit { read(date) }
                if (!sameLedger(totals, value)) throw LedgerMoved()
                val scope = value.sandbox
                if (scope?.date != date) throw AuthException(Failure.PROTOCOL)
                date to scope.day
            }
        }.awaitAll().toMap()
    }

    fun more() {
        val visible = mutable.value as? EarningsState.Ready ?: return
        val ready = visible.copy(pageFailure = null, refreshFailure = null)
        if (ready.loadingMore || ready.refreshing || !ready.history.hasMore || ready.history.page >= 10000 ||
            work?.isActive == true) return
        val current = generation
        mutable.value = ready.copy(loadingMore = true)
        work = scope.launch {
            // The period may have changed meanwhile; only the history belongs to this read.
            fun publish(change: (EarningsState.Ready) -> EarningsState) {
                val shown = mutable.value as? EarningsState.Ready
                if (generation == current && shown != null) mutable.value = change(shown.copy(loadingMore = false))
            }
            try {
                checkSession()
                val next = history(ready.history.page + 1, ready.history.size)
                currentCoroutineContext().ensureActive()
                checkSession()
                val items = (ready.history.items + next.items).distinctBy { it.earningId }
                    .distinctBy { it.bookingId }.sortedWith(earningsOrder)
                publish { it.copy(history = next.copy(items = items)) }
            } catch (error: AuthException) {
                currentCoroutineContext().ensureActive()
                publish { if (error.failure.deniedRead) EarningsState.Failed(error.failure) else it.copy(pageFailure = error.failure) }
            }
        }
    }

    fun clear() {
        generation++
        work?.cancel()
        periodWork?.cancel()
        mutable.value = EarningsState.Initial
    }
}
