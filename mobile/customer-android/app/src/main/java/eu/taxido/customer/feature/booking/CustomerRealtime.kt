package eu.taxido.customer.feature.booking

import android.os.SystemClock
import eu.taxido.customer.core.auth.authorizes
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.BookingRequest
import eu.taxido.customer.core.network.CustomerFrame
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.feature.profile.ProfileRepository
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

class CustomerRealtimeState(val epoch: Long, val healthy: Boolean, val historyGeneration: Long, val retryAt: Long = 0)

/** Application owner. Network input is rendezvous-only while the consumer awaits the active-v2 proof. */
class CustomerRealtime internal constructor(private val auth: AuthRepository, private val profiles: ProfileRepository,
    scope: CoroutineScope, private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    val trackingEnabled: Boolean = false, private val wall: () -> Instant = Instant::now) {
    private companion object {
        const val TRACKING_RECHECK_MILLIS = 2_000L
        const val SHOWN_RECHECK_MILLIS = 5_000L
    }
    private val readLock = Mutex()
    internal suspend fun <T> read(block: suspend () -> T): T = readLock.withLock { block() }

    private val foreground = MutableStateFlow<Long?>(null)
    private var visibilityGeneration = 0L
    private val owners = mutableSetOf<Any>()
    private val mutable = MutableStateFlow(CustomerRealtimeState(-1, false, 0))
    val state = mutable.asStateFlow()
    @Volatile private var projection: CustomerProjection? = null
    private var retryAt = 0L
    private var retryEpoch = -1L
    private var history = 0L
    private data class Binding(val booking: UUID, val driver: UUID, val vehicle: UUID)
    private data class Selection(val owner: Any, val booking: UUID, val epoch: Long)
    private class ResyncRequired : CancellationException()
    private var selection: Selection? = null
    private var suppressed: Binding? = null
    private var recheckSuppressed = false
    /** The last assignment the server showed a position for; only that one gets a tracking stream. */
    private var positioned: Binding? = null
    private val assignmentChanges = MutableStateFlow(0L)
    /** Positions are read over REST except while a tracking stream delivers or the account is being proven again. */
    private val readsPaused = MutableStateFlow(false)
    private var pointExpiry: Job? = null
    private var streamBinding: Binding? = null
    private var accountFirst = true
    private var streamJob: Job? = null
    private val point = MutableStateFlow(TrackingReading())
    val location = point.asStateFlow()
    internal fun ownsLocation(owner: Any, reading: TrackingReading) =
        selection?.owner === owner && point.value === reading && foreground.value != null

    init {
        scope.launch {
            combine(foreground, auth.state) { visibility, session ->
                if (visibility != null && session.status == SessionStatus.AUTHENTICATED)
                    Triple(session.epoch, session.revision, visibility) else null
            }.distinctUntilChanged().collectLatest { session ->
                mutable.value = CustomerRealtimeState(-1, false, ++history)
                if (session != null) consume(session.first, session.second, session.third)
            }
        }
    }

    // Activity lifecycle callbacks run on main. Overlapping activities share this owner.
    fun foreground(owner: Any, visible: Boolean) {
        if (visible) owners.add(owner) else owners.remove(owner)
        if (owners.isEmpty()) {
            foreground.value = null
            clearPoint()
        } else if (foreground.value == null) foreground.value = ++visibilityGeneration
    }

    fun track(owner: Any, booking: UUID?) {
        if (!trackingEnabled || booking == null && selection?.owner !== owner) return
        val next = booking?.let { Selection(owner, it, auth.state.value.epoch) }
        if (selection == next) return
        selection = next
        suppressed = null
        clearPoint()
        assignmentChanges.value++
        // Even a new screen showing the same booking needs its own publication generation.
        if (!accountFirst && (streamBinding != null || desiredBinding() != null)) streamJob?.cancel()
    }

    private fun clearPoint() { point.value = TrackingReading() }

    private fun assignedBinding(): Binding? {
        val selected = selection?.takeIf { it.epoch == auth.state.value.epoch } ?: return null
        return projection?.snapshot()?.active?.assignments?.get(selected.booking)?.let {
            Binding(it.bookingId, it.driverId, it.vehicleId)
        }
    }

    private fun desiredBinding() = assignedBinding()?.takeIf { it == positioned && it != suppressed }

    /**
     * An assignment arrives before the driver has confirmed the grant, and no event announces the confirmation.
     * A tracking stream can also be refused for tens of seconds after a resume, while the server still counts the
     * abandoned ones. So while no tracking stream is live, the position comes from the authorized read, under the
     * same ownership and freshness rules, and a stream is asked only once the server has a position to show.
     */
    private suspend fun CoroutineScope.readPositions(epoch: Long, revision: Long, visibility: Long) {
        combine(assignmentChanges, readsPaused) { _, paused -> assignedBinding() to paused }
            .distinctUntilChanged().collectLatest { (binding, paused) ->
                val shown = point.value
                if (shown.point != null && (binding == null || shown.driverId != binding.driver ||
                        shown.vehicleId != binding.vehicle)) clearPoint()
                if (paused || binding == null || binding == suppressed && !recheckSuppressed) return@collectLatest
                var wait = if (binding == suppressed) TRACKING_RECHECK_MILLIS else 0
                var failures = 0
                while (true) {
                    delay(wait)
                    wait = try {
                        val requestedAt = wall()
                        val body = auth.booking(BookingRequest.DriverLocation(binding.booking), epoch)
                        if (body.isEmpty()) {
                            clearPoint()
                            TRACKING_RECHECK_MILLIS
                        } else {
                            val now = maxOf(wall(), requestedAt)
                            val sample = DriverLocationJson.parse(body, now, requestedAt)
                            // Behind the read lock, so an account change being proven is never cut off.
                            read {
                                if (foreground.value != visibility || assignedBinding() != binding ||
                                    !auth.state.value.authorizes(epoch, revision)) return@read
                                positioned = binding
                                // Only a refusal that can pass is lifted; a refused capability stays refused.
                                if (suppressed == binding && recheckSuppressed) suppressed = null
                                val current = point.value.point
                                if (current == null || sample.observedAt > current.observedAt)
                                    this@readPositions.publish(sample, binding, epoch, revision, now)
                                if (!accountFirst && streamBinding == null && desiredBinding() != null) streamJob?.cancel()
                            }
                            SHOWN_RECHECK_MILLIS
                        }.also { failures = 0 }
                    } catch (error: AuthException) {
                        if (error.failure !in setOf(Failure.NETWORK, Failure.RATE_LIMITED, Failure.UNAVAILABLE)) clearPoint()
                        // Refused for good: only a new assignment or screen asks again.
                        if (error.failure in setOf(Failure.NOT_FOUND, Failure.FORBIDDEN, Failure.BAD_REQUEST)) break
                        // A failing backend is asked less and less often; a lost network is noticed again sooner.
                        val cap = if (error.failure == Failure.NETWORK) 8_000L else 30_000L
                        maxOf(minOf(TRACKING_RECHECK_MILLIS shl minOf(failures++, 4), cap), error.retryAfterMillis)
                    }
                }
            }
    }

    private fun CoroutineScope.publish(sample: DriverLocationSnapshot, binding: Binding, epoch: Long, revision: Long,
        now: Instant): Boolean {
        val ttl = minOf(45_000, Duration.between(now, sample.expiresAt).toMillis())
        if (ttl <= 0) return false
        pointExpiry?.cancel()
        val freshFor = Duration.between(now, sample.observedAt.plusSeconds(30)).toMillis().coerceIn(0, ttl)
        val status = if (freshFor > 0) TrackingStatus.CONFIRMED else TrackingStatus.STALE
        point.value = TrackingReading(status, sample, binding.booking, epoch, elapsed() + ttl, revision,
            binding.driver, binding.vehicle)
        pointExpiry = launch {
            if (freshFor in 1 until ttl) {
                delay(freshFor)
                if (point.value.point === sample) point.value = point.value.copy(status = TrackingStatus.STALE)
            }
            delay(ttl - if (freshFor in 1 until ttl) freshFor else 0)
            if (point.value.point === sample) clearPoint()
        }
        return true
    }

    private val restRevision = java.util.concurrent.atomic.AtomicLong()
    internal fun now() = elapsed()
    fun cooldown() = (state.value.retryAt - elapsed()).coerceAtLeast(0)

    fun observeRest() {
        restRevision.incrementAndGet()
        projection?.observeRest()
    }

    private suspend fun consume(epoch: Long, revision: Long, visibility: Long) {
        if (retryEpoch != epoch) { retryEpoch = epoch; retryAt = 0; suppressed = null }
        var switchDelay = 2000L
        var failures = 0
        var bootstrap = true
        var checkpointRest = -1L
        accountFirst = true
        readsPaused.value = false
        try {
            coroutineScope {
            val positions = if (trackingEnabled) launch { readPositions(epoch, revision, visibility) } else null
            while (true) {
                currentCoroutineContext().ensureActive()
                delay((retryAt - elapsed()).coerceAtLeast(0))
                var binding: Binding? = null
                var opened = false
                var switchAfter = 0L
                try {
                    val current = projection ?: CustomerProjection(read { profiles.load(epoch) }?.customerId ?: break).also { projection = it }
                    val bootstrapping = bootstrap || !mutable.value.healthy && restRevision.get() != checkpointRest
                    if (bootstrapping) {
                        checkpointRest = restRevision.get()
                        read { current.bootstrap { auth.activeCustomerSnapshot(epoch) } }
                        bootstrap = false
                        readsPaused.value = false
                        assignmentChanges.value++
                    }
                    val token = requireNotNull(current.snapshot()).appliedCursor
                    binding = if (accountFirst) null else desiredBinding()
                    streamBinding = binding
                    val startWall = wall()
                    val startElapsed = elapsed()
                    switchAfter = startElapsed + minOf(switchDelay, Long.MAX_VALUE - startElapsed)
                    coroutineScope {
                        val stream = async(start = CoroutineStart.LAZY) {
                            var observedAt = Instant.MIN
                            var published = false
                            try {
                                channelFlow<CustomerFrame?> {
                                    auth.customerStream(token, epoch, binding?.booking, opened = { trySendBlocking(null).getOrThrow() }) { frame ->
                                        trySendBlocking(frame).getOrThrow()
                                    }
                                }.buffer(0).collect { frame ->
                                    if (foreground.value != visibility || !auth.state.value.authorizes(epoch, revision)) throw AuthException(Failure.STALE)
                                    if (frame == null) {
                                        if (!mutable.value.healthy && restRevision.get() != checkpointRest) throw AuthException(Failure.STALE)
                                        opened = true
                                        if (binding != null) readsPaused.value = true
                                        val now = elapsed()
                                        switchAfter = now + minOf(switchDelay, Long.MAX_VALUE - now)
                                        if (!mutable.value.healthy || bootstrapping) mutable.value = CustomerRealtimeState(epoch, true, ++history)
                                        accountFirst = false
                                    } else if (frame.event == "location.latest") {
                                        val admitted = binding
                                        if (admitted == null || admitted != desiredBinding() || frame.cursor != null)
                                            throw AuthException(Failure.PROTOCOL)
                                        val time = elapsed()
                                        val now = maxOf(wall(), startWall.plusMillis((time - startElapsed).coerceAtLeast(0)))
                                        val sample = DriverLocationJson.parse(frame.data, now, streaming = true)
                                        if (sample.observedAt > observedAt && publish(sample, admitted, epoch, revision, now)) {
                                            observedAt = sample.observedAt
                                            published = true
                                        }
                                    } else {
                                        if (frame.event == "resync-required") throw ResyncRequired()
                                        val before = current.snapshot()
                                        read { current.apply(frame) { id, cursor -> auth.activeCustomerChange(id, cursor, epoch) } }
                                        assignmentChanges.value++
                                        if (foreground.value != visibility || !auth.state.value.authorizes(epoch, revision)) throw AuthException(Failure.STALE)
                                        if (before?.historyGeneration != current.snapshot()?.historyGeneration)
                                            mutable.value = CustomerRealtimeState(epoch, true, ++history)
                                        failures = 0
                                    }
                                    if (binding != desiredBinding()) throw CancellationException("Tracking binding changed")
                                }
                            } finally {
                                // Only what this stream delivered ends with it; a position read meanwhile stays.
                                if (published) clearPoint()
                                readsPaused.value = false
                            }
                        }
                        streamJob = stream
                        try { stream.await() } finally { streamJob = null; streamBinding = null }
                    }
                    throw AuthException(Failure.NETWORK)
                } catch (_: ResyncRequired) {
                    currentCoroutineContext().ensureActive()
                    readsPaused.value = true
                    clearPoint()
                    accountFirst = true
                    bootstrap = true
                    failures = (failures + 1).coerceAtMost(4)
                    val wait = if (failures == 1) 0 else (5000L shl (failures - 1)).coerceAtMost(30000)
                    retryAt = maxOf(retryAt, switchAfter, elapsed() + wait)
                    mutable.value = CustomerRealtimeState(epoch, false, ++history)
                } catch (cancelled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    retryAt = maxOf(retryAt, switchAfter)
                } catch (error: AuthException) {
                    if (error.failure !in setOf(Failure.NETWORK, Failure.RATE_LIMITED, Failure.UNAVAILABLE)) clearPoint()
                    // A rejected handshake never replaced the account stream already proven by recovery.
                    accountFirst = binding == null || opened || error.failure !in setOf(Failure.RATE_LIMITED, Failure.UNAVAILABLE)
                    if (binding != null && !opened && (error.failure == Failure.NOT_FOUND ||
                            error.failure == Failure.CONFLICT && error.code in setOf("RIDE_TRACKING_INACTIVE", "TRACKING_CAPABILITY_REQUIRED"))) {
                        suppressed = binding
                        recheckSuppressed = error.code == "RIDE_TRACKING_INACTIVE"
                        val now = elapsed()
                        retryAt = maxOf(retryAt, switchAfter, now + minOf(error.retryAfterMillis, Long.MAX_VALUE - now))
                        continue
                    }
                    // An untouched checkpoint can replay from its applied cursor after disconnect.
                    bootstrap = bootstrap || error.failure !in setOf(Failure.NETWORK, Failure.RATE_LIMITED, Failure.UNAVAILABLE)
                    if (error.failure in setOf(Failure.FORBIDDEN, Failure.UNAUTHORIZED) ||
                        !opened && error.failure == Failure.NOT_FOUND) break
                    // STALE is local ordering, not doubt about the account: the authorized read may go on during the backoff.
                    readsPaused.value = bootstrap && error.failure != Failure.STALE
                    failures = (failures + 1).coerceAtMost(4)
                    if (error.failure == Failure.RATE_LIMITED) switchDelay = maxOf(switchDelay, error.retryAfterMillis)
                    val wait = maxOf((5000L shl (failures - 1)).coerceAtMost(30000) + Random.nextLong(1500), error.retryAfterMillis)
                    val time = elapsed()
                    retryAt = time + minOf(wait, Long.MAX_VALUE - time)
                    mutable.value = CustomerRealtimeState(epoch, false, ++history,
                        time + minOf(error.retryAfterMillis, Long.MAX_VALUE - time))
                }
            }
            positions?.cancel()
            }
        } finally {
            clearPoint()
            projection?.observeRest()
            projection = null
            mutable.value = CustomerRealtimeState(epoch, false, ++history)
        }
    }
}
