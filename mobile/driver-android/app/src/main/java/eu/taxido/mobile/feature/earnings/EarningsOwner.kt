package eu.taxido.mobile.feature.earnings

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.deniedRead
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface EarningsState {
    data object Initial : EarningsState
    data object Loading : EarningsState
    /** Retry after [Failed], when there is no content to keep. A reload over content is [Ready.refreshing]. */
    data object Refreshing : EarningsState
    data class Failed(val failure: Failure) : EarningsState
    data class Ready(val summary: EarningsSummary, val history: EarningsPage, val loadingMore: Boolean = false,
        val pageFailure: Failure? = null, val refreshing: Boolean = false,
        val refreshFailure: Failure? = null) : EarningsState
}

/** Called on the UI scope. Disposing the destination invalidates its request generation and its private data. */
class EarningsOwner(
    private val scope: CoroutineScope,
    private val summary: suspend () -> EarningsSummary,
    private val history: suspend (Int, Int) -> EarningsPage,
    private val checkSession: () -> Unit,
) {
    private val mutable = MutableStateFlow<EarningsState>(EarningsState.Initial)
    val state = mutable.asStateFlow()
    private var generation = 0L
    private var work: Job? = null

    /** Joins a refresh already in flight; otherwise reloads and keeps the visible content until it succeeds. */
    fun refresh() {
        val previous = mutable.value
        val ready = previous as? EarningsState.Ready
        if (previous == EarningsState.Loading || previous == EarningsState.Refreshing || ready?.refreshing == true) return
        val current = ++generation
        work?.cancel()
        mutable.value = ready?.copy(loadingMore = false, pageFailure = null, refreshing = true, refreshFailure = null)
            ?: if (previous == EarningsState.Initial) EarningsState.Loading else EarningsState.Refreshing
        work = scope.launch {
            try {
                checkSession()
                val totals = summary()
                val first = history(0, 20)
                currentCoroutineContext().ensureActive()
                checkSession()
                if (generation == current) mutable.value = EarningsState.Ready(totals, first)
            } catch (error: AuthException) {
                currentCoroutineContext().ensureActive()
                if (generation == current) mutable.value =
                    if (ready == null || error.failure.deniedRead) EarningsState.Failed(error.failure)
                    else ready.copy(loadingMore = false, pageFailure = null, refreshing = false, refreshFailure = error.failure)
            }
        }
    }

    fun more() {
        val visible = mutable.value as? EarningsState.Ready ?: return
        val ready = visible.copy(pageFailure = null, refreshFailure = null)
        if (ready.loadingMore || ready.refreshing || !ready.history.hasMore || ready.history.page >= 10000) return
        val current = generation
        mutable.value = ready.copy(loadingMore = true)
        work = scope.launch {
            try {
                checkSession()
                val next = history(ready.history.page + 1, ready.history.size)
                currentCoroutineContext().ensureActive()
                checkSession()
                if (generation == current) {
                    val items = (ready.history.items + next.items).distinctBy { it.earningId }
                        .distinctBy { it.bookingId }.sortedWith(earningsOrder)
                    mutable.value = ready.copy(history = next.copy(items = items))
                }
            } catch (error: AuthException) {
                currentCoroutineContext().ensureActive()
                if (generation == current) mutable.value =
                    if (error.failure.deniedRead) EarningsState.Failed(error.failure)
                    else ready.copy(pageFailure = error.failure)
            }
        }
    }

    fun clear() {
        generation++
        work?.cancel()
        mutable.value = EarningsState.Initial
    }
}
