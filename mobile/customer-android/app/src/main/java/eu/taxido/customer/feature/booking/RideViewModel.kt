package eu.taxido.customer.feature.booking

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionState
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
    val overview: Boolean = false, val activeItems: List<BookingListItem> = emptyList(), val activeCursor: String? = null,
    val photo: Bitmap? = null, val ratingBusy: Boolean = false, val ratingFailure: Failure? = null) {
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
    private enum class MutationKind { CANCEL, RATE }
    private class Mutation(val kind: MutationKind, val account: UUID, val epoch: Long, val booking: UUID, val selection: Long) {
        lateinit var job: Job

        fun belongsTo(session: SessionState) = epoch == session.epoch &&
            (session.status.keepsOwner || session.status == SessionStatus.AUTHENTICATED && session.identity?.accountId == account)
    }
    private class RefreshRequest(val epoch: Long, val selection: Long)
    private var mutation: Mutation? = null
    private var selection = 0L
    @Volatile private var deferredRefresh: RefreshRequest? = null
    private var imageRead: Job? = null
    private var imageAttempt: UUID? = null
    private var generation = 0L
    private var pushReading = false
    private val cursors = mutableSetOf<String>()

    override fun onCleared() {
        mutation = null
        deferredRefresh = null
    }

    init { viewModelScope.launch { auth.state.collect { session ->
        invalidateMutation(session)
        tracking.sessionChanged(session)
        if (session.epoch != mutable.value.epoch || (session.status != SessionStatus.AUTHENTICATED && !session.status.keepsOwner)) {
            resetSelection()
            mutable.value = RideState(epoch = session.epoch)
        }
        if (session.status.keepsOwner) {
            generation++; read?.cancel(); clearImage()
            mutable.value = mutable.value.copy(fresh = false, loading = false, photo = null)
        }
        if (session.status == SessionStatus.AUTHENTICATED) refresh()
    } } }

    fun show(scope: BookingScope, id: UUID?, foreground: Boolean, overview: Boolean = false) {
        if (!foreground && (scope != mutable.value.scope || id != mutable.value.id || overview != mutable.value.overview)) return
        tracking.show(id, scope == BookingScope.ACTIVE, foreground)
        // A disposed old screen must never restore its selection into a new account epoch.
        if (!foreground) {
            visible = false; generation++; read?.cancel(); clearImage()
            mutable.value = mutable.value.copy(fresh = false, loading = false, photo = null)
            return
        }
        val session = auth.state.value
        invalidateMutation(session)
        val changed = session.epoch != mutable.value.epoch ||
            scope != mutable.value.scope || id != mutable.value.id || overview != mutable.value.overview
        if (changed) {
            resetSelection()
            mutable.value = RideState(epoch = session.epoch, scope = scope, id = id, overview = overview)
        }
        val resumed = foreground && !visible
        visible = foreground
        if (changed || resumed) refresh()
    }
    private fun resetSelection() {
        selection++
        deferredRefresh = null
        generation++; read?.cancel(); clearImage(); cursors.clear()
    }
    private fun invalidateMutation(session: SessionState) {
        val owner = mutation ?: return
        if (owner.belongsTo(session)) return
        mutation = null
        deferredRefresh = null
        owner.job.cancel()
    }
    private fun allowed(session: SessionState = auth.state.value) = viewModelScope.isActive && visible &&
        session.status == SessionStatus.AUTHENTICATED && session.epoch == mutable.value.epoch
    fun refresh() {
        val session = auth.state.value
        invalidateMutation(session)
        if (!viewModelScope.isActive || !visible || session.epoch != mutable.value.epoch) return
        if (mutation != null) {
            deferredRefresh = RefreshRequest(session.epoch, selection)
            return
        }
        if (!allowed(session) || pushReading) return
        deferredRefresh = null
        tracking.unavailable(TrackingStatus.WAITING)
        generation++; read?.cancel(); cursors.clear()
        if (mutable.value.photo == null) clearImage()
        if (mutable.value.id == null) mutable.value = mutable.value.copy(items = emptyList(), cursor = null, loaded = false)
        load(false)
    }
    fun refreshFromPush(booking: UUID) {
        if ((mutation != null || read?.isActive != true) && (mutable.value.id == null || mutable.value.id == booking)) refresh()
    }
    /** A tap owns one read on the same network/epoch boundary as the visible ride. */
    suspend fun verifyPushRide(id: UUID, epoch: Long): BookingView? {
        val session = auth.state.value
        invalidateMutation(session)
        if (!viewModelScope.isActive || session.epoch != epoch || pushReading || mutation != null) return null
        pushReading = true
        generation++
        return try {
            read?.cancelAndJoin()
            withTimeoutOrNull(15_000) { withContext(io) { commands.detail(id, epoch) } }
        } catch (_: AuthException) { null }
        finally {
            pushReading = false
            if (visible) refresh()
        }
    }
    fun more() {
        if (allowed() && mutation == null && !mutable.value.loading && mutable.value.id == null &&
            (mutable.value.cursor != null || mutable.value.activeCursor != null)) load(true)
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
                            val previousDriver = mutable.value.detail?.driver
                            val keepPhoto = detail.driver?.hasPhoto == true && detail.driver.id == previousDriver?.id
                            if (!keepPhoto) clearImage()
                            mutable.value = mutable.value.copy(detail = detail, assignment = null, loaded = true,
                                photo = mutable.value.photo.takeIf { keepPhoto },
                                loading = false, fresh = true, cancelUnknown = false, failure = null)
                            loadPhoto(detail, epoch)
                            if (!detail.status.assigned()) tracking.unavailable()
                            if (detail.status.assigned() && detail.vehicle == null) {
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
    private fun clearImage() {
        imageRead?.cancel()
        imageAttempt = null
    }
    private fun loadPhoto(detail: BookingView, epoch: Long) {
        val driver = detail.driver ?: return
        if (!driver.hasPhoto || imageAttempt == driver.id) return
        imageAttempt = driver.id
        imageRead = viewModelScope.launch {
            val image = try {
                withContext(io) {
                    val bytes = commands.photo(detail.id, epoch)
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    if (options.outMimeType == "image/png" && options.outWidth in 1..1024 && options.outHeight in 1..1024)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size) else null
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: AuthException) { null }
            if (allowed() && mutable.value.epoch == epoch && mutable.value.id == detail.id &&
                mutable.value.detail?.driver?.let { it.id == driver.id && it.hasPhoto } == true)
                mutable.value = mutable.value.copy(photo = image)
        }
    }
    fun rate(stars: Int) {
        val snapshot = mutable.value
        val id = snapshot.id ?: return
        if (stars !in 1..5 || !snapshot.fresh || snapshot.detail?.canRate() != true) return
        mutate(MutationKind.RATE, snapshot, id) {
            commands.rate(id, stars, snapshot.epoch)
        }
    }
    private fun failed(ticket: Long, failure: Failure) {
        if (ticket == generation && allowed()) {
            tracking.unavailable(if (failure == Failure.NETWORK) TrackingStatus.NETWORK else TrackingStatus.UNAVAILABLE)
            mutable.value = mutable.value.copy(loading = false, fresh = false, assignment = null, failure = failure)
        }
    }
    fun cancel() {
        val snapshot = mutable.value
        val id = snapshot.id ?: return
        if (!snapshot.fresh || snapshot.detail?.status != BookingStatus.SEARCHING) return
        mutate(MutationKind.CANCEL, snapshot, id) { beforeReconcile ->
            commands.cancel(id, snapshot.epoch, beforeReconcile)
        }
    }

    private fun mutate(kind: MutationKind, snapshot: RideState, id: UUID,
        command: suspend (() -> Unit) -> BookingResult) {
        val session = auth.state.value
        val account = session.identity?.accountId ?: return
        invalidateMutation(session)
        if (!allowed(session) || mutation != null) return
        val owner = Mutation(kind, account, session.epoch, id, selection)
        generation++
        val previousRead = read
        owner.job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var result: BookingResult? = null
            var refreshAfterError = false
            var coveredRefresh: RefreshRequest? = null
            try {
                previousRead?.join()
                val completed = withContext(io) {
                    // A snapshot can cover only refresh requests recorded before its GET.
                    withTimeout(60_000) { command { coveredRefresh = deferredRefresh } }
                }
                ensureActive()
                result = completed
            } catch (_: TimeoutCancellationException) {
                result = BookingResult(failure = Failure.NETWORK)
                refreshAfterError = kind == MutationKind.CANCEL
            } catch (error: AuthException) {
                result = BookingResult(failure = error.failure)
                refreshAfterError = kind == MutationKind.CANCEL
            } finally {
                finishMutation(owner, result, coveredRefresh, refreshAfterError)
            }
        }
        mutation = owner
        previousRead?.cancel()
        mutable.value = when (kind) {
            MutationKind.CANCEL -> snapshot.copy(cancelling = true, fresh = false, failure = null)
            MutationKind.RATE -> snapshot.copy(ratingBusy = true, ratingFailure = null)
        }
        owner.job.start()
    }

    private fun finishMutation(owner: Mutation, result: BookingResult?, coveredRefresh: RefreshRequest?, refreshAfterError: Boolean) {
        if (mutation !== owner) return
        mutation = null
        val session = auth.state.value
        val current = mutable.value
        if (!viewModelScope.isActive || !owner.belongsTo(session) || current.epoch != owner.epoch) {
            deferredRefresh = null
            return
        }
        val sameSelection = selection == owner.selection && current.id == owner.booking
        val authenticated = session.status == SessionStatus.AUTHENTICATED
        val detail = result?.booking?.takeIf { authenticated && it.id == owner.booking }
        val pending = deferredRefresh
        val covered = sameSelection && detail != null && pending != null && pending === coveredRefresh
        if (covered) deferredRefresh = null
        val refreshPending = !covered && pending?.epoch == owner.epoch && pending.selection == selection
        val ticket = generation
        if (sameSelection) {
            val failure = result?.failure.takeIf { authenticated }
            val fresh = detail != null && allowed(session)
            mutable.value = when (owner.kind) {
                MutationKind.CANCEL -> current.copy(detail = detail ?: current.detail, assignment = null, cancelling = false,
                    fresh = fresh, cancelUnknown = detail == null, failure = failure)
                MutationKind.RATE -> current.copy(detail = detail ?: current.detail, ratingBusy = false,
                    fresh = fresh, ratingFailure = failure)
            }
        }
        val resumePolling = owner.kind == MutationKind.CANCEL && detail?.status?.active() == true
        if (ticket == generation && (refreshPending || refreshAfterError || resumePolling)) {
            refresh()
        }
    }
}
