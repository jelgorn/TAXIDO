package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class DriverHistoryState(
    val page: DriverHistoryPage? = null,
    val selected: UUID? = null,
    val detail: DriverHistoryDetail? = null,
    val loading: Boolean = false,
    val failure: Failure? = null,
)

/** One destination and one in-flight read. No history survives a session or destination change. */
class DriverHistoryOwner(
    private val scope: CoroutineScope,
    private val history: suspend (Int, Int) -> DriverHistoryPage,
    private val detail: suspend (UUID) -> DriverHistoryDetail,
    private val checkSession: () -> Unit,
    private val generation: () -> Long = { 0 },
) {
    private val mutable = MutableStateFlow(DriverHistoryState())
    val state = mutable.asStateFlow()
    private var work: Job? = null

    fun refresh() = load(DriverHistoryState()) { DriverHistoryState(page = history(0, 10)) }

    fun invalidate() {
        val selected = mutable.value.selected
        load(DriverHistoryState(selected = selected)) {
            coroutineScope {
                val page = async { history(0, 10) }
                val item = selected?.let { detail(it) }
                DriverHistoryState(page = page.await(), selected = selected, detail = item)
            }
        }
    }

    fun more() {
        val previous = mutable.value
        val page = previous.page ?: return
        if (previous.loading || previous.selected != null || !page.hasMore || page.page >= 10000) return
        load(previous) {
            val next = history(page.page + 1, page.size)
            previous.copy(page = next.copy(items = (page.items + next.items).distinctBy { it.bookingId }), failure = null)
        }
    }

    fun open(booking: UUID) {
        val previous = mutable.value
        if (previous.page?.items?.none { it.bookingId == booking } != false) return
        val selected = previous.copy(selected = booking, detail = null)
        load(selected) { selected.copy(detail = detail(booking), loading = false, failure = null) }
    }

    fun closeDetail() {
        work?.cancel()
        mutable.value = DriverHistoryState(page = mutable.value.page)
    }

    fun clear() {
        work?.cancel()
        mutable.value = DriverHistoryState()
    }

    private fun load(pending: DriverHistoryState, read: suspend () -> DriverHistoryState) {
        work?.cancel()
        mutable.value = pending.copy(loading = true, failure = null)
        val expected = generation()
        work = scope.launch {
            try {
                checkSession()
                val result = read()
                currentCoroutineContext().ensureActive()
                checkSession()
                if (generation() == expected) mutable.value = result
            } catch (error: AuthException) {
                currentCoroutineContext().ensureActive()
                if (generation() != expected) return@launch
                val visible = if (error.failure in setOf(Failure.STALE, Failure.UNAUTHORIZED, Failure.FORBIDDEN))
                    DriverHistoryState() else pending
                mutable.value = visible.copy(loading = false, failure = error.failure)
            }
        }
    }
}
