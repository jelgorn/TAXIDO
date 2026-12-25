package eu.taxido.customer.feature.booking

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionState
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.auth.authorizes
import eu.taxido.customer.core.network.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

data class RideState(val epoch: Long = -1, val scope: BookingScope = BookingScope.ACTIVE,
    val items: List<BookingListItem> = emptyList(), val cursor: String? = null, val loaded: Boolean = false,
    val id: UUID? = null, val detail: BookingView? = null, val assignment: BookingAssignment? = null,
    val loading: Boolean = false, val cancelling: Boolean = false, val fresh: Boolean = false,
    val cancelUnknown: Boolean = false, val failure: Failure? = null,
    val overview: Boolean = false, val activeItems: List<BookingListItem> = emptyList(), val activeCursor: String? = null,
    val photo: Bitmap? = null, val ratingBusy: Boolean = false, val ratingFailure: Failure? = null,
    val loadingMore: Boolean = false) {
    /** The first page (or detail) is being read again while its previous content stays on screen. */
    val refreshing get() = loading && loaded && !loadingMore
    override fun toString() = "RideState[redacted]"
}

/** Memory-only server reads. The shell owns selection; this model owns one foreground read loop. */
class RideViewModel(private val auth: AuthRepository, private val commands: BookingCommands,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    trackingEnabled: Boolean = false,
    private val trackingElapsed: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val trackingWall: () -> java.time.Instant = java.time.Instant::now, private val realtime: CustomerRealtime? = null,
    /** Spreads repeated reads of many devices after a shared outage. */
    private val retryJitter: () -> Long = { 0 }) : ViewModel() {
    private val tracking = CustomerTrackingCore(auth, viewModelScope, trackingEnabled, trackingElapsed, trackingWall)
    val driverLocation = realtime?.takeIf { it.trackingEnabled }?.location ?: tracking.state
    internal fun currentLocation(reading: TrackingReading): Boolean {
        val revision = reading.revision ?: return true
        val screen = mutable.value
        val driver = screen.assignment?.driverId ?: screen.detail?.driver?.id
        val vehicle = screen.assignment?.vehicleId ?: screen.detail?.vehicle?.id
        return realtime?.ownsLocation(this, reading) == true && auth.state.value.authorizes(reading.epoch, revision) &&
            driver == reading.driverId && vehicle == reading.vehicleId &&
            trackingElapsed() < reading.expiresElapsed && reading.point?.expiresAt?.isAfter(trackingWall()) == true
    }

    override fun onCleared() {
        mutation = null
        deferredRefresh = null
        realtime?.track(this, null)
        super.onCleared()
    }
    private val mutable = MutableStateFlow(RideState())
    val state = mutable.asStateFlow()
    private var visible = false
    private var read: Job? = null
    private var pollingDelay: Job? = null
    private enum class MutationKind { CANCEL, RATE }
    private class Mutation(val kind: MutationKind, val account: UUID, val epoch: Long, val booking: UUID, val selection: Long) {
        lateinit var job: Job

        fun belongsTo(session: SessionState) = epoch == session.epoch && (session.status.keepsOwner ||
            session.identity?.accountId == account && session.authorizes(epoch, session.revision))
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
    private var restRetryAt = 0L
    private var detailRevision = 0L
    private var pendingDetail = false

    init { viewModelScope.launch { auth.state.collect { session ->
        invalidateMutation(session)
        tracking.sessionChanged(session)
        if (session.epoch != mutable.value.epoch || (session.status != SessionStatus.AUTHENTICATED && !session.status.keepsOwner)) {
            restRetryAt = 0
            resetSelection()
            realtime?.track(this@RideViewModel, null)
            mutable.value = RideState(epoch = session.epoch)
        }
        if (session.status.keepsOwner) {
            pendingDetail = false
            generation++; read?.cancel(); clearImage()
            mutable.value = mutable.value.copy(fresh = false, loading = false, photo = null)
        }
        if (session.status == SessionStatus.AUTHENTICATED) reload()
    } } }

    init {
        realtime?.let { transport -> viewModelScope.launch {
            transport.state.collectLatest { event ->
                if (event.epoch == mutable.value.epoch && allowed()) {
                    if (event.healthy && mutable.value.id != null) {
                        detailRevision++
                        pendingDetail = true
                        mutable.value = mutable.value.copy(fresh = false)
                        pollingDelay?.cancel()
                        reload()
                        return@collectLatest
                    }
                    if (mutation != null) {
                        reload()
                        return@collectLatest
                    }
                    val wait = transport.cooldown()
                    if (wait > 0) {
                        generation++
                        read?.cancel()
                        mutable.value = mutable.value.copy(fresh = false, loading = false)
                        delay(wait)
                    }
                    reload()
                }
            }
        } }
    }

    fun show(scope: BookingScope, id: UUID?, foreground: Boolean, overview: Boolean = false) {
        if (!foreground && (scope != mutable.value.scope || id != mutable.value.id || overview != mutable.value.overview)) return
        // A disposed old screen must never restore its selection into a new account epoch.
        if (!foreground) {
            pendingDetail = false
            deferredRefresh = null
            visible = false; generation++; read?.cancel(); clearImage()
            stopTracking()
            mutable.value = mutable.value.copy(fresh = false, loading = false, photo = null)
            return
        }
        val session = auth.state.value
        invalidateMutation(session)
        val changed = session.epoch != mutable.value.epoch || scope != mutable.value.scope ||
            id != mutable.value.id || overview != mutable.value.overview
        if (changed) {
            resetSelection()
            mutable.value = RideState(epoch = session.epoch, scope = scope, id = id, overview = overview)
        }
        val track = scope == BookingScope.ACTIVE && mutable.value.detail?.status?.active() != false
        realtime?.track(this, id.takeIf { track })
        tracking.show(id, track, true)
        val resumed = !visible
        visible = true
        if (changed || resumed) reload()
    }

    private fun stopTracking() {
        realtime?.track(this, null)
        tracking.show(null, activeScope = false, resumed = false)
    }
    private fun resetSelection() {
        selection++
        deferredRefresh = null
        pendingDetail = false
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
        session.authorizes(mutable.value.epoch, session.revision)
    /** User refresh: joins an identical read in flight. Session and server signals use [reload], which supersedes it. */
    fun refresh() {
        if (read?.isActive == true && mutable.value.loading && !mutable.value.loadingMore) return
        reload()
    }
    private fun reload() {
        val session = auth.state.value
        invalidateMutation(session)
        if (!viewModelScope.isActive || !visible || session.epoch != mutable.value.epoch) return
        if (mutation != null) {
            deferredRefresh = RefreshRequest(session.epoch, selection)
            return
        }
        if (!allowed(session) || pushReading) return
        if (realtime != null && mutable.value.id != null && read?.isActive == true) return
        deferredRefresh = null
        tracking.unavailable(TrackingStatus.WAITING)
        generation++; read?.cancel()
        if (mutable.value.photo == null) clearImage()
        load(false)
    }
    fun refreshFromPush(booking: UUID) {
        // A read loop that only waits for its next turn does not count as a read in flight.
        if ((mutation != null || read?.isActive != true || mutable.value.id == null && !mutable.value.loading) &&
            (mutable.value.id == null || mutable.value.id == booking)) reload()
    }
    /** A tap owns one read on the same network/epoch boundary as the visible ride. */
    suspend fun verifyPushRide(id: UUID, epoch: Long): BookingView? {
        val session = auth.state.value
        invalidateMutation(session)
        if (!viewModelScope.isActive || !session.authorizes(epoch, session.revision) || pushReading || mutation != null) return null
        pushReading = true
        generation++
        return try {
            read?.cancelAndJoin()
            withTimeoutOrNull(15_000) { withContext(io) { commands.detail(id, epoch) } }
        } catch (_: AuthException) { null }
        finally {
            pushReading = false
            if (visible) reload()
        }
    }
    fun more() {
        if (allowed() && mutation == null && !mutable.value.loading && mutable.value.id == null &&
            (mutable.value.cursor != null || mutable.value.activeCursor != null)) load(true)
    }
    private suspend fun <T> readWithinDeadline(block: suspend () -> T): T = withTimeout(35_000) {
        if (realtime == null) block() else realtime.read(block)
    }

    private fun load(append: Boolean) {
        val ticket = generation; val snapshot = mutable.value; val epoch = snapshot.epoch
        val access = auth.state.value.revision
        fun current() = ticket == generation && allowed() &&
            (realtime == null || auth.state.value.authorizes(epoch, access))
        mutable.value = snapshot.copy(loading = true, loadingMore = append, fresh = false, failure = null)
        read?.cancel()
        read = viewModelScope.launch {
            var backoff = 5_000L
            while (current()) {
                if (realtime != null) {
                    delay(maxOf(realtime.cooldown(), restRetryAt - realtime.now(), 0))
                    if (!current()) break
                }
                var failedRead = false
                var rejected = false
                var retryAfter = 0L
                try {
                    readWithinDeadline {
                        if (snapshot.id == null) {
                            val appendActive = snapshot.overview && append && snapshot.activeCursor != null
                            val cursor = if (appendActive) snapshot.activeCursor else if (append) snapshot.cursor else null
                            val active = if (snapshot.overview && !append) withContext(io) { commands.page(BookingScope.ACTIVE, null, epoch) } else null
                            if (active != null) {
                                if (!current()) return@readWithinDeadline
                                realtime?.observeRest()
                                // A refresh replaces both sections together, so a ride moving to history never drops out of both.
                                if (!snapshot.loaded) {
                                    cursors.clear()
                                    mutable.value = mutable.value.copy(activeItems = active.items, activeCursor = active.nextCursor)
                                }
                            }
                            val readScope = if (appendActive) BookingScope.ACTIVE else if (snapshot.overview) BookingScope.HISTORY else snapshot.scope
                            val page = withContext(io) { commands.page(readScope, cursor, epoch) }
                            if (!current()) return@readWithinDeadline
                            realtime?.observeRest()
                            if (!append) cursors.clear()
                            if (page.nextCursor != null && (page.nextCursor == cursor || "${readScope}:${page.nextCursor}" in cursors)) throw AuthException(Failure.PROTOCOL)
                            cursor?.let { cursors += "${readScope}:$it" }
                            if (appendActive) {
                                mutable.value = mutable.value.copy(activeItems = (snapshot.activeItems + page.items).distinctBy { it.id },
                                    activeCursor = page.nextCursor, loading = false, fresh = true, failure = null)
                                return@readWithinDeadline
                            }
                            val items = (if (append) snapshot.items else emptyList()) + page.items
                            val activeItems = active?.items ?: mutable.value.activeItems
                            mutable.value = mutable.value.copy(items = items.distinctBy { it.id }, cursor = page.nextCursor, loaded = true,
                                activeItems = if (snapshot.overview) activeItems.filterNot { ride -> items.any { it.id == ride.id } } else activeItems,
                                activeCursor = if (active != null) active.nextCursor else mutable.value.activeCursor,
                                loading = false, fresh = true, failure = null)
                        } else {
                            val target = detailRevision
                            val detail = withContext(io) { commands.detail(snapshot.id, epoch) }
                            if (!current() || target != detailRevision) return@readWithinDeadline
                            realtime?.observeRest()
                            val previous = mutable.value.detail
                            if (realtime != null && previous?.id == detail.id && !previous.status.active() &&
                                previous.status !in setOf(BookingStatus.UNKNOWN, BookingStatus.WAITING_PAYMENT) && previous.status != detail.status)
                                throw AuthException(Failure.PROTOCOL)
                            val previousDriver = previous?.driver
                            val keepPhoto = detail.driver?.hasPhoto == true && detail.driver.id == previousDriver?.id
                            if (!keepPhoto) clearImage()
                            if (snapshot.scope == BookingScope.ACTIVE && detail.status.active()) {
                                realtime?.track(this@RideViewModel, detail.id)
                                tracking.show(detail.id, activeScope = true, resumed = true)
                            } else stopTracking()
                            pendingDetail = false
                            mutable.value = mutable.value.copy(detail = detail, assignment = null, loaded = true,
                                photo = mutable.value.photo.takeIf { keepPhoto },
                                loading = false, fresh = true, cancelUnknown = false, failure = null)
                            loadPhoto(detail, epoch)
                            if (!detail.status.assigned()) tracking.unavailable()
                            if (detail.status.assigned() && detail.vehicle == null) {
                                val assignment = try { withContext(io) { commands.assignment(detail, epoch) } }
                                catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: AuthException) { null }
                                if (current() && target == detailRevision) mutable.value = mutable.value.copy(assignment = assignment)
                            }
                            if (current() && target == detailRevision && realtime?.trackingEnabled != true)
                                tracking.read(detail.id, detail.status, epoch)
                        }
                    }
                    backoff = 5_000L
                } catch (_: TimeoutCancellationException) {
                    if (!current()) break
                    failedRead = true
                    failed(ticket, Failure.NETWORK)
                    backoff = (backoff * 2).coerceAtMost(30_000)
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: AuthException) {
                    if (!current()) break
                    failedRead = true
                    failed(ticket, error.failure)
                    backoff = (backoff * 2).coerceAtMost(30_000)
                    retryAfter = error.retryAfterMillis.coerceAtMost(3_600_000)
                    // Asking again cannot change these answers.
                    rejected = error.failure in setOf(Failure.FORBIDDEN, Failure.NOT_FOUND, Failure.UNAUTHORIZED,
                        Failure.BAD_REQUEST, Failure.UNPROCESSABLE)
                    if (rejected) pendingDetail = false
                    if (realtime != null) {
                        val now = realtime.now()
                        restRetryAt = now + minOf(error.retryAfterMillis, Long.MAX_VALUE - now)
                    }
                }
                if (!current() || rejected) break
                // A list is read again after a failure, and while it shows a live ride that no stream is following.
                if (snapshot.id == null && (append || !failedRead && (realtime?.state?.value?.healthy == true || !followsRide()))) break
                if (pendingDetail && !failedRead) continue
                // A completed ride whose card capture is not final keeps the one existing read loop alive (no second poller).
                val awaitingCapture = mutable.value.detail?.awaitsPaymentOutcome() == true
                if (snapshot.id != null && !pendingDetail && !awaitingCapture && (realtime?.state?.value?.healthy == true || mutable.value.detail?.status?.active() == false)) break
                val wait = if (failedRead) maxOf(backoff, retryAfter) + if (realtime != null) kotlin.random.Random.nextLong(1500) else retryJitter()
                    else if (awaitingCapture) maxOf(backoff, 8_000L) else backoff
                val job = currentCoroutineContext().job
                if (!pendingDetail) pollingDelay = job
                try { delay(wait) } finally { if (pollingDelay === job) pollingDelay = null }
            }
        }
    }
    /** Home's ride card, or the overview's active section while only its first history page is shown. */
    private fun followsRide() = mutable.value.let {
        if (it.overview) it.activeItems.isNotEmpty() && it.items.size <= 20
        else it.scope == BookingScope.ACTIVE && it.items.isNotEmpty()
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
        if (stars !in 1..5 || !snapshot.fresh || snapshot.detail?.canRate() != true) return
        mutate(MutationKind.RATE, snapshot) { id, _ ->
            commands.rate(id, stars, snapshot.epoch)
        }
    }
    private fun failed(ticket: Long, failure: Failure) {
        if (ticket == generation && allowed()) {
            tracking.unavailable(if (failure == Failure.NETWORK) TrackingStatus.NETWORK else TrackingStatus.UNAVAILABLE)
            val current = mutable.value.copy(loading = false, fresh = false, assignment = null, failure = failure)
            // Lost access must not leave the previously read list on screen; any other failure keeps it.
            mutable.value = if (current.id == null && failure in setOf(Failure.UNAUTHORIZED, Failure.FORBIDDEN, Failure.STALE))
                current.copy(items = emptyList(), cursor = null, loaded = false, activeItems = emptyList(), activeCursor = null) else current
        }
    }
    fun cancel() {
        val snapshot = mutable.value
        if (!snapshot.fresh || snapshot.detail?.status != BookingStatus.SEARCHING) return
        mutate(MutationKind.CANCEL, snapshot) { id, reconcile ->
            commands.cancel(id, snapshot.epoch, reconcile)
        }
    }

    private fun mutate(kind: MutationKind, snapshot: RideState,
        command: suspend (UUID, suspend (suspend () -> BookingView) -> BookingView) -> BookingResult) {
        val id = snapshot.id ?: return
        val session = auth.state.value
        val account = session.identity?.accountId ?: return
        invalidateMutation(session)
        if (!allowed(session) || mutation != null) return
        val owner = Mutation(kind, account, session.epoch, id, selection)
        generation++
        val previousRead = read
        owner.job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var result: BookingResult? = null
            var access = session.revision
            var coveredRefresh: RefreshRequest? = null
            var refreshAfterError = false
            var retryAfter = 0L
            try {
                previousRead?.join()
                val readRetryAt = restRetryAt
                val completed = withContext(io) { withTimeout(60_000) {
                    command(id) { detail ->
                        if (realtime != null) delay(maxOf(realtime.cooldown(), readRetryAt - realtime.now(), 0))
                        readWithinDeadline {
                            // Only requests recorded before this GET can share its snapshot.
                            coveredRefresh = deferredRefresh
                            access = auth.state.value.revision
                            try { detail() } catch (error: AuthException) {
                                retryAfter = error.retryAfterMillis
                                throw error
                            }
                        }
                    }
                } }
                ensureActive()
                result = completed
            } catch (_: TimeoutCancellationException) {
                result = BookingResult(failure = Failure.NETWORK)
                refreshAfterError = kind == MutationKind.CANCEL
            } catch (error: AuthException) {
                result = BookingResult(failure = error.failure)
                refreshAfterError = kind == MutationKind.CANCEL
            } finally {
                finishMutation(owner, result, access, coveredRefresh, refreshAfterError, retryAfter)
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

    private fun finishMutation(owner: Mutation, result: BookingResult?, access: Long,
        coveredRefresh: RefreshRequest?, refreshAfterError: Boolean, retryAfter: Long) {
        if (mutation !== owner) return
        mutation = null
        val session = auth.state.value
        val current = mutable.value
        if (!viewModelScope.isActive || !owner.belongsTo(session) || current.epoch != owner.epoch) {
            deferredRefresh = null
            return
        }
        val sameSelection = selection == owner.selection && current.id == owner.booking
        val authoritative = session.authorizes(owner.epoch, access)
        val pending = deferredRefresh?.takeIf { it.epoch == owner.epoch && it.selection == selection }
        val cancel = owner.kind == MutationKind.CANCEL
        val refreshPending = pending != null && !(sameSelection && authoritative && result?.booking != null && pending === coveredRefresh)
        deferredRefresh = null
        val detail = result?.booking?.takeIf { sameSelection && authoritative && !refreshPending && it.id == owner.booking }
        val ticket = generation
        if (cancel && authoritative && realtime != null && retryAfter > 0) {
            val now = realtime.now()
            restRetryAt = maxOf(restRetryAt, now + minOf(retryAfter, Long.MAX_VALUE - now))
        }
        if (sameSelection) {
            val failure = result?.failure.takeIf { authoritative && (!cancel || detail?.status != BookingStatus.CANCELLED) }
            val fresh = detail != null && allowed(session)
            if (cancel && detail != null) {
                realtime?.observeRest()
                pendingDetail = false
                if (!detail.status.active()) stopTracking()
            }
            mutable.value = when (owner.kind) {
                MutationKind.CANCEL -> current.copy(detail = detail ?: current.detail, assignment = null, cancelling = false,
                    fresh = fresh, cancelUnknown = detail == null, failure = failure)
                MutationKind.RATE -> current.copy(detail = detail ?: current.detail, ratingBusy = false,
                    fresh = fresh, ratingFailure = failure)
            }
        }
        if (ticket == generation && allowed()) {
            when {
                refreshPending || refreshAfterError || !authoritative || pendingDetail -> reload()
                cancel && detail?.status?.active() == true &&
                    (realtime?.state?.value?.healthy != true || detail.status.assigned()) -> {
                    // A denial can leave an active ride that still needs its usual read loop.
                    load(false)
                }
            }
        }
    }
}
