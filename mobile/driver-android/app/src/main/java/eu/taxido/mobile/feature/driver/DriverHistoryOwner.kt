package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** `loading` and `failure` cover a first, next-page or detail read; the `refresh*` pair a reload of the visible list. */
data class DriverHistoryState(
    val page: DriverHistoryPage? = null,
    val selected: UUID? = null,
    val detail: DriverHistoryDetail? = null,
    val loading: Boolean = false,
    val failure: Failure? = null,
    val refreshing: Boolean = false,
    val refreshFailure: Failure? = null,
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
    private var recovery: Job? = null
    private var invalidated = false
    private var publishedGeneration: Long? = null
    private var readGeneration: Long? = null

    /** Joins a list read already in flight; otherwise reloads page 0 and keeps the visible list until it succeeds. */
    fun refresh() {
        val previous = mutable.value
        val reading = previous.selected == null && (previous.refreshing || previous.loading && previous.page == null)
        if (reading && readGeneration == generation()) return
        val page = previous.page.takeIf { publishedGeneration == generation() }
        load(DriverHistoryState(page = page, refreshing = page != null)) { DriverHistoryState(page = history(0, 10)) }
    }

    fun invalidate() {
        mutable.value = DriverHistoryState(selected = mutable.value.selected, loading = true)
        invalidated = true
        if (recovery?.isActive == true) return
        work?.cancel()
        recovery = scope.launch {
            while (invalidated) {
                invalidated = false
                val pending = mutable.value
                val expected = generation()
                readGeneration = expected
                read(pending, expected) {
                    coroutineScope {
                        val page = async { history(0, 10) }
                        val item = pending.selected?.let { detail(it) }
                        DriverHistoryState(page = page.await(), selected = pending.selected, detail = item)
                    }
                }
                // Allow a leading refresh and coalesce later generations without waiting for a quiet period.
                delay(500)
            }
        }
    }

    fun more() {
        val previous = mutable.value
        val page = previous.page ?: return
        if (publishedGeneration != generation() || previous.loading || previous.refreshing || previous.selected != null || !page.hasMore || page.page >= 10000) return
        load(previous) {
            val next = history(page.page + 1, page.size)
            previous.copy(page = next.copy(items = (page.items + next.items).distinctBy { it.bookingId }), failure = null, refreshFailure = null)
        }
    }

    fun open(booking: UUID) {
        val previous = mutable.value
        if (previous.selected == booking && previous.page == null && previous.failure != null) {
            invalidate()
            return
        }
        if (publishedGeneration != generation() || previous.page?.items?.none { it.bookingId == booking } != false) return
        if (previous.selected == booking && previous.loading) return
        val selected = DriverHistoryState(page = previous.page, selected = booking)
        load(selected) { selected.copy(detail = detail(booking)) }
    }

    fun closeDetail() {
        work?.cancel()
        mutable.value = DriverHistoryState(page = mutable.value.page)
        if (mutable.value.page == null) refresh()
    }

    fun clear() {
        work?.cancel()
        cancelRecovery()
        publishedGeneration = null
        mutable.value = DriverHistoryState()
    }

    private fun load(pending: DriverHistoryState, read: suspend () -> DriverHistoryState) {
        work?.cancel()
        cancelRecovery()
        mutable.value = pending.copy(loading = !pending.refreshing, failure = null, refreshFailure = null)
        val expected = generation()
        readGeneration = expected
        work = scope.launch { read(pending, expected, read) }
    }

    private fun cancelRecovery() {
        recovery?.cancel()
        invalidated = false
    }

    private suspend fun read(pending: DriverHistoryState, expected: Long, request: suspend () -> DriverHistoryState) {
        fun current() = generation() == expected && pending.selected == mutable.value.selected
        try {
            if (!current()) return
            checkSession()
            val result = request()
            currentCoroutineContext().ensureActive()
            checkSession()
            if (current()) {
                publishedGeneration = expected
                mutable.value = result
            }
        } catch (error: AuthException) {
            currentCoroutineContext().ensureActive()
            if (!current()) return
            mutable.value = when {
                error.failure.deniedRead -> DriverHistoryState(failure = error.failure)
                pending.refreshing -> pending.copy(refreshing = false, refreshFailure = error.failure)
                else -> pending.copy(loading = false, failure = error.failure, refreshFailure = null)
            }
        }
    }
}
