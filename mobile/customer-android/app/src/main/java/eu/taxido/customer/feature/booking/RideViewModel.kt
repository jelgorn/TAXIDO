package eu.taxido.customer.feature.booking

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RideState(val epoch: Long = -1, val scope: BookingScope = BookingScope.ACTIVE,
    val items: List<BookingListItem> = emptyList(), val cursor: String? = null, val loaded: Boolean = false,
    val id: UUID? = null, val detail: BookingView? = null, val assignment: BookingAssignment? = null,
    val loading: Boolean = false, val cancelling: Boolean = false, val fresh: Boolean = false,
    val cancelUnknown: Boolean = false, val failure: Failure? = null,
    val overview: Boolean = false, val activeItems: List<BookingListItem> = emptyList(), val activeCursor: String? = null) {
    override fun toString() = "RideState[redacted]"
}

/** Memory-only server reads. The shell owns selection; this model owns one foreground read loop. */
class RideViewModel(private val auth: AuthRepository, private val commands: BookingCommands,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    trackingEnabled: Boolean = false,
    trackingElapsed: () -> Long = android.os.SystemClock::elapsedRealtime,
    trackingWall: () -> java.time.Instant = java.time.Instant::now) : ViewModel() {
    private val tracking = CustomerTrackingCore(auth, viewModelScope, trackingEnabled, trackingElapsed, trackingWall)
    val driverLocation = tracking.state
    private val mutable = MutableStateFlow(RideState())
    val state = mutable.asStateFlow()
    private var visible = false
    private var read: Job? = null
    private var mutation: Job? = null
    private var generation = 0L
    private val cursors = mutableSetOf<String>()

    init { viewModelScope.launch { auth.state.collect { session ->
        tracking.sessionChanged(session)
        if (session.epoch != mutable.value.epoch || session.status !in setOf(SessionStatus.AUTHENTICATED, SessionStatus.REFRESHING)) {
            generation++; read?.cancel(); mutation?.cancel(); cursors.clear()
            mutable.value = RideState(epoch = session.epoch)
        }
        if (session.status == SessionStatus.REFRESHING) { generation++; read?.cancel(); mutable.value = mutable.value.copy(fresh = false, loading = false) }
        if (session.status == SessionStatus.AUTHENTICATED && visible && mutation?.isActive != true) refresh()
    } } }

    fun show(scope: BookingScope, id: UUID?, foreground: Boolean, overview: Boolean = false) {
        if (!foreground && (scope != mutable.value.scope || id != mutable.value.id || overview != mutable.value.overview)) return
        tracking.show(id, scope == BookingScope.ACTIVE, foreground)
        // A disposed old screen must never restore its selection into a new account epoch.
        if (!foreground) {
            visible = false; generation++; read?.cancel()
            mutable.value = mutable.value.copy(fresh = false, loading = false)
            return
        }
        val changed = scope != mutable.value.scope || id != mutable.value.id || overview != mutable.value.overview
        if (changed) {
            generation++; read?.cancel(); cursors.clear()
            mutable.value = RideState(epoch = auth.state.value.epoch, scope = scope, id = id, overview = overview)
        }
        val resumed = foreground && !visible
        visible = foreground
        if (changed || resumed) refresh()
    }
    private fun allowed() = visible && auth.state.value.status == SessionStatus.AUTHENTICATED && auth.state.value.epoch == mutable.value.epoch
    fun refresh() {
        if (!allowed() || mutation?.isActive == true) return
        tracking.unavailable()
        generation++; read?.cancel(); cursors.clear()
        if (mutable.value.id == null) mutable.value = mutable.value.copy(items = emptyList(), cursor = null, loaded = false)
        load(false)
    }
    fun more() {
        if (allowed() && !mutable.value.loading && mutable.value.id == null && (mutable.value.cursor != null || mutable.value.activeCursor != null)) load(true)
    }
    private fun load(append: Boolean) {
        val ticket = generation; val snapshot = mutable.value; val epoch = snapshot.epoch
        mutable.value = snapshot.copy(loading = true, fresh = false, failure = null)
        read = viewModelScope.launch {
            var backoff = 5_000L
            do {
                try {
                    withTimeout(35_000) {
                        if (snapshot.id == null) {
                            val appendActive = snapshot.overview && append && snapshot.activeCursor != null
                            val cursor = if (appendActive) snapshot.activeCursor else if (append) snapshot.cursor else null
                            if (snapshot.overview && !append) {
                                val active = withContext(io) { commands.page(BookingScope.ACTIVE, null, epoch) }
                                if (ticket != generation || !allowed()) return@withTimeout
                                mutable.value = mutable.value.copy(activeItems = active.items, activeCursor = active.nextCursor)
                            }
                            val readScope = if (appendActive) BookingScope.ACTIVE else if (snapshot.overview) BookingScope.HISTORY else snapshot.scope
                            val page = withContext(io) { commands.page(readScope, cursor, epoch) }
                            if (ticket != generation || !allowed()) return@withTimeout
                            if (page.nextCursor != null && (page.nextCursor == cursor || "${readScope}:${page.nextCursor}" in cursors)) throw AuthException(Failure.PROTOCOL)
                            cursor?.let { cursors += "${readScope}:$it" }
                            if (appendActive) {
                                mutable.value = mutable.value.copy(activeItems = (snapshot.activeItems + page.items).distinctBy { it.id },
                                    activeCursor = page.nextCursor, loading = false, fresh = true, failure = null)
                                return@withTimeout
                            }
                            val items = (if (append) snapshot.items else emptyList()) + page.items
                            mutable.value = mutable.value.copy(items = items.distinctBy { it.id }, cursor = page.nextCursor, loaded = true,
                                activeItems = if (snapshot.overview) mutable.value.activeItems.filterNot { active -> items.any { it.id == active.id } } else mutable.value.activeItems,
                                loading = false, fresh = true, failure = null)
                        } else {
                            val detail = withContext(io) { commands.detail(snapshot.id, epoch) }
                            if (ticket != generation || !allowed()) return@withTimeout
                            mutable.value = mutable.value.copy(detail = detail, assignment = null, loaded = true,
                                loading = false, fresh = true, cancelUnknown = false, failure = null)
                            if (!detail.status.assigned()) tracking.unavailable()
                            if (detail.status.assigned()) {
                                val assignment = try { withContext(io) { commands.assignment(detail, epoch) } }
                                catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: AuthException) { null }
                                if (ticket == generation && allowed()) mutable.value = mutable.value.copy(assignment = assignment)
                            }
                            if (ticket == generation && allowed()) tracking.read(detail.id, detail.status, epoch)
                        }
                    }
                    backoff = 5_000L
                } catch (_: TimeoutCancellationException) { failed(ticket, Failure.NETWORK); backoff = (backoff * 2).coerceAtMost(30_000) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: AuthException) { failed(ticket, error.failure); backoff = (backoff * 2).coerceAtMost(30_000) }
                if (snapshot.id == null || ticket != generation || !allowed() || mutable.value.detail?.status?.active() == false) break
                delay(backoff)
            } while (ticket == generation && allowed())
        }
    }
    private fun failed(ticket: Long, failure: Failure) {
        if (ticket == generation && allowed()) {
            tracking.unavailable()
            mutable.value = mutable.value.copy(loading = false, fresh = false, assignment = null, failure = failure)
        }
    }
    fun cancel() {
        val snapshot = mutable.value
        if (!allowed() || snapshot.cancelling || !snapshot.fresh || snapshot.detail?.status != BookingStatus.SEARCHING || snapshot.id == null) return
        generation++; val ticket = generation; val previousRead = read; previousRead?.cancel()
        mutable.value = snapshot.copy(cancelling = true, fresh = false, failure = null)
        mutation = viewModelScope.launch {
            try {
                previousRead?.join()
                val result = withContext(io) { withTimeout(60_000) { commands.cancel(snapshot.id, snapshot.epoch) } }
                if (auth.state.value.epoch == snapshot.epoch && mutable.value.id == snapshot.id) mutable.value = mutable.value.copy(
                    detail = result.booking ?: snapshot.detail, assignment = null, cancelling = false,
                    fresh = result.booking != null && allowed(), cancelUnknown = result.booking == null, failure = result.failure)
            } catch (_: TimeoutCancellationException) { cancelFailed(ticket, Failure.NETWORK) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: AuthException) { cancelFailed(ticket, error.failure) }
            finally {
                if (auth.state.value.epoch == snapshot.epoch && mutable.value.cancelling) mutable.value = mutable.value.copy(cancelling = false, fresh = false, cancelUnknown = true)
                mutation = null
                if (auth.state.value.epoch == snapshot.epoch && mutable.value.id == snapshot.id && allowed() && mutable.value.fresh && mutable.value.detail?.status?.active() == true) load(false)
            }
        }
    }
    private fun cancelFailed(ticket: Long, failure: Failure) {
        if (ticket == generation) mutable.value = mutable.value.copy(cancelling = false, fresh = false, cancelUnknown = true, failure = failure)
    }
}
