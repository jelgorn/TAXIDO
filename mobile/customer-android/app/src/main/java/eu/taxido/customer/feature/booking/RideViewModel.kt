package eu.taxido.customer.feature.booking

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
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
    val photo: Bitmap? = null, val ratingBusy: Boolean = false, val ratingFailure: Failure? = null) {
    override fun toString() = "RideState[redacted]"
}

/** Memory-only server reads. The shell owns selection; this model owns one foreground read loop. */
class RideViewModel(private val auth: AuthRepository, private val commands: BookingCommands,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    trackingEnabled: Boolean = false,
    private val trackingElapsed: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val trackingWall: () -> java.time.Instant = java.time.Instant::now, private val realtime: CustomerRealtime? = null) : ViewModel() {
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
        realtime?.track(this, null)
        super.onCleared()
    }
    private val mutable = MutableStateFlow(RideState())
    val state = mutable.asStateFlow()
    private var visible = false
    private var read: Job? = null
    private var pollingDelay: Job? = null
    private var mutation: Job? = null
    private var imageRead: Job? = null
    private var imageAttempt: UUID? = null
    private var generation = 0L
    private var pushReading = false
    private val cursors = mutableSetOf<String>()
    private var restRetryAt = 0L
    private var detailRevision = 0L
    private var pendingDetail = false

    init { viewModelScope.launch { auth.state.collect { session ->
        tracking.sessionChanged(session)
        if (session.epoch != mutable.value.epoch || (session.status != SessionStatus.AUTHENTICATED && !session.status.keepsOwner)) {
            restRetryAt = 0
            pendingDetail = false
            generation++; read?.cancel(); mutation?.cancel(); clearImage(); cursors.clear()
            mutable.value = RideState(epoch = session.epoch)
        }
        if (session.status.keepsOwner) {
            pendingDetail = false
            generation++; read?.cancel(); clearImage()
            mutable.value = mutable.value.copy(fresh = false, loading = false, photo = null)
        }
        if (session.status == SessionStatus.AUTHENTICATED && visible && mutation?.isActive != true) refresh()
    } } }

    init {
        viewModelScope.launch {
            state.map { it.detail }.distinctUntilChanged().collectLatest { detail ->
                val expires = detail?.stops?.firstOrNull()?.routeExpiresAt ?: return@collectLatest
                delay(java.time.Duration.between(trackingWall(), expires).toMillis().coerceAtLeast(0))
                mutable.update { current ->
                    if (current.detail != detail) current else current.copy(detail = detail.copy(stops =
                        detail.stops.map { BookingStop(it.position, it.kind, null) }))
                }
            }
        }
        realtime?.let { transport -> viewModelScope.launch {
            transport.state.collectLatest { event ->
                if (event.epoch == mutable.value.epoch && allowed()) {
                    if (event.healthy && mutable.value.id != null) {
                        detailRevision++
                        pendingDetail = true
                        mutable.value = mutable.value.copy(fresh = false)
                        pollingDelay?.cancel()
                        refresh()
                        return@collectLatest
                    }
                    val wait = transport.cooldown()
                    if (wait > 0) {
                        generation++
                        read?.cancel()
                        mutable.value = mutable.value.copy(fresh = false, loading = false)
                        delay(wait)
                    }
                    refresh()
                }
            }
        } }
    }

    fun show(scope: BookingScope, id: UUID?, foreground: Boolean, overview: Boolean = false) {
        if (!foreground && (scope != mutable.value.scope || id != mutable.value.id || overview != mutable.value.overview)) return
        realtime?.track(this, id.takeIf { foreground && scope == BookingScope.ACTIVE })
        tracking.show(id, scope == BookingScope.ACTIVE, foreground)
        // A disposed old screen must never restore its selection into a new account epoch.
        if (!foreground) {
            pendingDetail = false
            visible = false; generation++; read?.cancel(); clearImage()
            mutable.value = mutable.value.copy(fresh = false, loading = false, photo = null)
            return
        }
        val changed = scope != mutable.value.scope || id != mutable.value.id || overview != mutable.value.overview
        if (changed) {
            pendingDetail = false
            generation++; read?.cancel(); clearImage(); cursors.clear()
            mutable.value = RideState(epoch = auth.state.value.epoch, scope = scope, id = id, overview = overview)
        }
        val resumed = foreground && !visible
        visible = foreground
        if (changed || resumed) refresh()
    }
    private fun allowed() = visible && auth.state.value.status == SessionStatus.AUTHENTICATED && auth.state.value.epoch == mutable.value.epoch
    fun refresh() {
        if (!allowed() || mutation?.isActive == true || pushReading) return
        if (realtime != null) {
            if (mutable.value.id != null) {
                if (read?.isActive == true) return
            } else if (realtime.cooldown() > 0 || restRetryAt > realtime.now()) return
        }
        tracking.unavailable(TrackingStatus.WAITING)
        generation++; read?.cancel(); cursors.clear()
        if (mutable.value.photo == null) clearImage()
        if (mutable.value.id == null) mutable.value = mutable.value.copy(items = emptyList(), cursor = null, loaded = false)
        load(false)
    }
    fun refreshFromPush(booking: UUID) {
        if (read?.isActive != true && (mutable.value.id == null || mutable.value.id == booking)) refresh()
    }
    /** A tap owns one read on the same network/epoch boundary as the visible ride. */
    suspend fun verifyPushRide(id: UUID, epoch: Long): BookingView? {
        if (pushReading || mutation?.isActive == true) return null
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
        if (allowed() && !mutable.value.loading && mutable.value.id == null && (mutable.value.cursor != null || mutable.value.activeCursor != null)) load(true)
    }
    private suspend fun readWithinDeadline(block: suspend () -> Unit) = withTimeout(35_000) {
        if (realtime == null) block() else realtime.read(block)
    }

    private fun load(append: Boolean) {
        val ticket = generation; val snapshot = mutable.value; val epoch = snapshot.epoch
        val access = auth.state.value.revision
        fun current() = ticket == generation && allowed() &&
            (realtime == null || auth.state.value.authorizes(epoch, access))
        mutable.value = snapshot.copy(loading = true, fresh = false, failure = null)
        read = viewModelScope.launch {
            var backoff = 5_000L
            while (current()) {
                if (realtime != null && snapshot.id != null) {
                    delay(maxOf(realtime.cooldown(), restRetryAt - realtime.now(), 0))
                    if (!current()) break
                }
                var failedRead = false
                try {
                    readWithinDeadline {
                        if (snapshot.id == null) {
                            val appendActive = snapshot.overview && append && snapshot.activeCursor != null
                            val cursor = if (appendActive) snapshot.activeCursor else if (append) snapshot.cursor else null
                            if (snapshot.overview && !append) {
                                val active = withContext(io) { commands.page(BookingScope.ACTIVE, null, epoch) }
                                if (ticket != generation || !allowed()) return@readWithinDeadline
                                realtime?.observeRest()
                                mutable.value = mutable.value.copy(activeItems = active.items, activeCursor = active.nextCursor)
                            }
                            val readScope = if (appendActive) BookingScope.ACTIVE else if (snapshot.overview) BookingScope.HISTORY else snapshot.scope
                            val page = withContext(io) { commands.page(readScope, cursor, epoch) }
                            if (ticket != generation || !allowed()) return@readWithinDeadline
                            realtime?.observeRest()
                            if (page.nextCursor != null && (page.nextCursor == cursor || "${readScope}:${page.nextCursor}" in cursors)) throw AuthException(Failure.PROTOCOL)
                            cursor?.let { cursors += "${readScope}:$it" }
                            if (appendActive) {
                                mutable.value = mutable.value.copy(activeItems = (snapshot.activeItems + page.items).distinctBy { it.id },
                                    activeCursor = page.nextCursor, loading = false, fresh = true, failure = null)
                                return@readWithinDeadline
                            }
                            val items = (if (append) snapshot.items else emptyList()) + page.items
                            mutable.value = mutable.value.copy(items = items.distinctBy { it.id }, cursor = page.nextCursor, loaded = true,
                                activeItems = if (snapshot.overview) mutable.value.activeItems.filterNot { active -> items.any { it.id == active.id } } else mutable.value.activeItems,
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
                            if (!detail.status.active()) realtime?.track(this@RideViewModel, null)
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
                    if (realtime != null) {
                        if (error.failure in setOf(Failure.FORBIDDEN, Failure.NOT_FOUND, Failure.UNAUTHORIZED)) {
                            pendingDetail = false
                            break
                        }
                        val now = realtime.now()
                        restRetryAt = now + minOf(error.retryAfterMillis, Long.MAX_VALUE - now)
                    }
                }
                if (snapshot.id == null || !current()) break
                if (pendingDetail && !failedRead) continue
                if (!pendingDetail && (realtime?.state?.value?.healthy == true || mutable.value.detail?.status?.active() == false)) break
                val wait = if (realtime != null && failedRead) backoff + kotlin.random.Random.nextLong(1500) else backoff
                val job = currentCoroutineContext().job
                if (!pendingDetail) pollingDelay = job
                try { delay(wait) } finally { if (pollingDelay === job) pollingDelay = null }
            }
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
        if (!allowed() || stars !in 1..5 || !snapshot.fresh || snapshot.detail?.canRate() != true || mutation?.isActive == true) return
        generation++
        val previousRead = read
        previousRead?.cancel()
        mutable.value = snapshot.copy(ratingBusy = true, ratingFailure = null)
        mutation = viewModelScope.launch {
            fun sameRide() = mutable.value.epoch == snapshot.epoch && mutable.value.id == id
            try {
                previousRead?.join()
                val result = withContext(io) { withTimeout(60_000) { commands.rate(id, stars, snapshot.epoch) } }
                if (sameRide()) mutable.value = mutable.value.copy(detail = result.booking ?: snapshot.detail,
                    fresh = result.booking != null && allowed(), ratingFailure = result.failure)
            } catch (_: TimeoutCancellationException) {
                if (sameRide()) mutable.value = mutable.value.copy(fresh = false, ratingFailure = Failure.NETWORK)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: AuthException) {
                if (sameRide()) mutable.value = mutable.value.copy(fresh = false, ratingFailure = error.failure)
            } finally {
                if (sameRide()) mutable.value = mutable.value.copy(ratingBusy = false)
                mutation = null
                if ((!sameRide() || pendingDetail) && allowed()) refresh()
            }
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
                if (auth.state.value.epoch == snapshot.epoch && mutable.value.id == snapshot.id && allowed()) {
                    if (pendingDetail) refresh()
                    else if (mutable.value.fresh && mutable.value.detail?.status?.active() == true) load(false)
                }
            }
        }
    }
    private fun cancelFailed(ticket: Long, failure: Failure) {
        if (ticket == generation) mutable.value = mutable.value.copy(cancelling = false, fresh = false, cancelUnknown = true, failure = failure)
    }
}
