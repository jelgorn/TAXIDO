package eu.taxido.mobile.core.location

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.network.TrackingConflict
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.auth.authorizes
import eu.taxido.mobile.feature.driver.DriverRepository
import eu.taxido.mobile.feature.driver.retryableRead
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class TrackingPurpose { DISPATCH, ACTIVE_RIDE }
internal data class TrackingLease(val serverNow: Instant, val expiresAt: Instant, val renewAfter: Instant)
data class RideLocationReceipt(val observedAt: Instant, val receivedAt: Instant, val expiresAt: Instant)
data class RideTrackingState(val active: Boolean = false, val status: LocationStatus = LocationStatus.OFF,
    val receipt: RideLocationReceipt? = null)

/** In-memory aggregates only: no coordinates, identifiers, disk logging or provider calls. */
class TrackingCounters {
    var samples = 0L; internal set
    var acceptedUploads = 0L; internal set
    var stationary = 0L; internal set
    var throttled = 0L; internal set
    var invalid = 0L; internal set
    var rejectedUploads = 0L; internal set
    var networkFailures = 0L; internal set
    private var completedRequests = 0L
    private var requestCounter: (() -> Long)? = null
    private var requestBaseline = 0L
    val httpRequests get() = completedRequests + (requestCounter?.invoke()?.minus(requestBaseline) ?: 0L)
    internal fun beginHttp(counter: () -> Long) {
        if (requestCounter != null) return
        requestBaseline = counter(); requestCounter = counter
    }
    internal fun endHttp() { completedRequests = httpRequests; requestCounter = null }
    var activations = 0L; internal set
    var deactivations = 0L; internal set
    var activeNanos = 0L; internal set
    var backoffs = 0L; internal set
    fun requestsPerMinute() = if (activeNanos == 0L) 0.0 else httpRequests * 60_000_000_000.0 / activeNanos
}

/** Test defaults, not measured battery or freshness SLAs. Retains only the latest accepted point. */
class RideUploadPolicy {
    private val validation = LocationValidation()
    private var seenNanos = 0L
    private var seenAt: Instant? = null
    private var attemptedNanos: Long? = null
    private var accepted: LocationSample? = null
    fun select(sample: LocationSample, clock: LocationClock): LocationStatus? {
        validation.validate(sample, clock.now(), clock.elapsedNanos())?.let { return it }
        if (sample.elapsedRealtimeNanos <= seenNanos || seenAt?.let { sample.observedAt <= it } == true) return LocationStatus.STALE
        seenNanos = sample.elapsedRealtimeNanos; seenAt = sample.observedAt
        val since = attemptedNanos?.let { clock.elapsedNanos() - it } ?: Long.MAX_VALUE
        if (since < 10_000_000_000L) return LocationStatus.UPLOADING
        val previous = accepted ?: return null
        val moved = distance(previous, sample) >= max(25.0, previous.accuracyMeters + sample.accuracyMeters)
        return when {
            moved && since >= 15_000_000_000L -> null
            since >= 30_000_000_000L -> null
            moved -> LocationStatus.UPLOADING
            else -> LocationStatus.CONFIRMED
        }
    }
    fun attempted(elapsed: Long) { attemptedNanos = elapsed }
    fun accepted(sample: LocationSample) { accepted = sample }
    fun discardPoint() { accepted = null }
    private fun distance(a: LocationSample, b: LocationSample): Double {
        val lat = Math.toRadians(b.latitude - a.latitude); val lon = Math.toRadians(b.longitude - a.longitude)
        val h = sin(lat / 2).pow(2) + cos(Math.toRadians(a.latitude)) * cos(Math.toRadians(b.latitude)) * sin(lon / 2).pow(2)
        return 6_371_000.0 * 2 * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }
}

/** Runs only inside DriverLocationOwner's exclusive pipeline. No service, queue or polling owner. */
internal class RideTrackingCore(private val repository: DriverRepository, private val clock: LocationClock,
    val counters: TrackingCounters, private val stop: () -> Unit, private val pauseSource: () -> Unit,
    private val mapFix: (LocationSample?) -> Unit = {}, private val grantEnabled: Boolean = false,
    private val revoke: (UUID, UUID, Long) -> Unit = { _, _, _ -> }) {
    private val mutable = MutableStateFlow(RideTrackingState())
    val state = mutable.asStateFlow()
    private var driver: UUID? = null
    private var booking: UUID? = null
    private var revision = 0L
    private var generation = 0L
    private var receiptUntil = 0L
    private var freshAfter = 0L
    private var policy = RideUploadPolicy()
    private var retryAfter = 0L
    private var failures = 0
    private var grantFailures = 0
    private var grantRetryAt = 0L
    private var grant: Grant = Grant.Stopped
    // Server time of the confirmed grant; the server refuses any fix observed before it.
    private var grantedAt = Instant.MIN
    // A replacement may wait for GPS once. Further replacement needs evidence that the source works.
    private var canReplaceWithoutFix = true

    private sealed interface Grant {
        val ticket: UUID? get() = null
        data object Stopped : Grant
        data object Empty : Grant
        data class Preparing(val attempt: UUID) : Grant
        data class Confirming(override val ticket: UUID) : Grant
        data class Leased(override val ticket: UUID, val serverExpiry: Instant, val until: Long, val renewAt: Long) : Grant
        data class Retiring(override val ticket: UUID, val waitForFix: Boolean) : Grant
        data object WaitingForFix : Grant
    }

    fun prepare(driverId: UUID, bookingId: UUID) {
        generation++; receiptUntil = 0
        if (driver != driverId || booking != bookingId) {
            policy = RideUploadPolicy()
            retryAfter = 0L
            failures = 0
        }
        val nextRevision = repository.auth.state.value.revision
        if (revision != nextRevision) discardCredentialGrant()
        driver = driverId; booking = bookingId; revision = nextRevision
        if (grantEnabled && grant == Grant.Stopped) grant = Grant.Empty
        counters.beginHttp { repository.auth.httpRequests }
        freshAfter = clock.elapsedNanos() + 1
        mutable.value = RideTrackingState(true, LocationStatus.SEARCHING)
    }
    fun clear() {
        val oldBooking = booking
        val oldTicket = grant.ticket
        val oldRevision = revision
        generation++; driver = null; booking = null; receiptUntil = 0
        grant = Grant.Stopped
        canReplaceWithoutFix = true
        grantFailures = 0; grantRetryAt = 0
        counters.endHttp()
        mutable.value = RideTrackingState()
        if (oldBooking != null && oldTicket != null) revoke(oldBooking, oldTicket, oldRevision)
    }
    fun pause() {
        if (!state.value.active) return
        generation++; receiptUntil = 0
        if (grantEnabled) policy.discardPoint()
        if (!repository.auth.state.value.authorizes(repository.epoch, revision)) discardCredentialGrant()
        mutable.value = RideTrackingState(true, LocationStatus.NOT_READY)
    }
    private fun discardCredentialGrant() {
        // The server binds the old ticket and attempt to the old access session.
        grant = Grant.Stopped
        canReplaceWithoutFix = true
        grantFailures = 0; grantRetryAt = 0
    }

    private fun current(expected: Long) {
        if (generation != expected || !state.value.active) throw CancellationException()
        val session = repository.auth.state.value
        if (session.epoch == repository.epoch && (session.status == SessionStatus.REFRESHING ||
            (session.status == SessionStatus.AUTHENTICATED && session.identity == repository.identity && session.revision != revision))) {
            pauseSource()
            throw CancellationException()
        }
        try { repository.checkSession() } catch (_: AuthException) { stop(); throw CancellationException() }
        if (repository.auth.state.value.revision != revision) { stop(); throw CancellationException() }
    }
    private fun receivedLease(next: TrackingLease, sentAt: Long, ticket: UUID): Grant.Leased {
        val ttl = Duration.between(next.serverNow, next.expiresAt)
        val renewal = Duration.between(next.serverNow, next.renewAfter)
        if (ttl <= Duration.ZERO || ttl > Duration.ofMinutes(2) || next.renewAfter >= next.expiresAt)
            throw AuthException(Failure.PROTOCOL)
        return Grant.Leased(ticket, next.expiresAt, sentAt + ttl.toNanos(),
            clock.elapsedNanos() + maxOf(0L, renewal.toNanos()))
    }

    private fun backoffUntil(now: Long, millis: Long) =
        now + millis.coerceAtMost((Long.MAX_VALUE - now) / 1_000_000) * 1_000_000

    suspend fun run(source: ForegroundLocationSource, allowed: () -> Boolean,
        canUpload: () -> Boolean, invalidateReadiness: () -> Unit, recoverGrant: () -> Unit) = coroutineScope {
        val expected = generation
        val bookingId = requireNotNull(booking)
        val validation = LocationValidation()
        var upload: Job? = null
        var usableFixUntil = 0L
        val started = clock.elapsedNanos()
        fun admit() {
            if (generation != expected || !allowed() || !canUpload() ||
                repository.auth.state.value.revision != revision) throw CancellationException("Tracking authority unavailable")
        }
        fun expire(ticket: UUID) {
            grant = Grant.Retiring(ticket, waitForFix = !canReplaceWithoutFix)
            canReplaceWithoutFix = false
            recoverGrant()
        }
        fun applyLease(received: Grant.Leased) {
            if (clock.elapsedNanos() >= received.until) {
                expire(received.ticket)
                return
            }
            grant = received
            grantFailures = 0; grantRetryAt = 0
        }
        fun grantFailed(error: AuthException) {
            current(expected)
            val known = grant
            if (error.trackingConflict == TrackingConflict.EXPIRED && (known is Grant.Confirming || known is Grant.Leased)) {
                expire(requireNotNull(known.ticket))
                return
            }
            if (!error.failure.retryableRead) {
                stop()
                return
            }
            val now = clock.elapsedNanos()
            val backoff = minOf(30_000L, 1_000L shl grantFailures.coerceAtMost(5))
            grantFailures = (grantFailures + 1).coerceAtMost(5)
            grantRetryAt = backoffUntil(now, maxOf(backoff, error.retryAfterMillis))
            recoverGrant()
        }
        if (grantEnabled) {
            val wait = grantRetryAt - clock.elapsedNanos()
            if (wait > 0) delay((wait - 1) / 1_000_000 + 1)
            current(expected)
            if (!allowed()) { stop(); return@coroutineScope }
            if (!canUpload()) { recoverGrant(); return@coroutineScope }
            try {
                val held = grant
                if (held is Grant.Leased && clock.elapsedNanos() >= held.until) {
                    expire(held.ticket)
                    return@coroutineScope
                }
                if (held is Grant.Retiring) {
                    // A lost renewal reply can leave the old ticket live on the server.
                    repository.revokeTracking(bookingId, held.ticket, revision, ::admit)
                    ensureActive(); current(expected)
                    grant = if (held.waitForFix) Grant.WaitingForFix else Grant.Empty
                    policy = RideUploadPolicy()
                }
                if (grant == Grant.Empty) grant = Grant.Preparing(UUID.randomUUID())
                val pending = grant
                if (pending is Grant.Preparing) {
                    val prepared = repository.prepareTracking(bookingId, pending.attempt, ::admit)
                    ensureActive(); current(expected)
                    grant = Grant.Confirming(prepared)
                }
                val issued = grant
                if (issued is Grant.Confirming) {
                    // Replay confirm against the known ticket so a denial cannot allocate a replacement.
                    val sentAt = clock.elapsedNanos()
                    val confirmed = repository.confirmTracking(bookingId, issued.ticket, ::admit)
                    ensureActive(); current(expected)
                    applyLease(receivedLease(confirmed, sentAt, issued.ticket))
                    grantedAt = confirmed.serverNow
                    ensureActive()
                }
            } catch (error: AuthException) {
                currentCoroutineContext().ensureActive()
                grantFailed(error)
                return@coroutineScope
            } catch (withdrawn: CancellationException) {
                currentCoroutineContext().ensureActive()
                // A newer readiness read can withdraw admission between two grant calls, before anything is sent.
                // Recover like the check above does, or the grant stays unconfirmed for the whole ride.
                if (generation == expected) { if (allowed()) recoverGrant() else stop() }
                return@coroutineScope
            }
            freshAfter = clock.elapsedNanos() + 1
        }
        launch {
            while (isActive) {
                val deadline = (grant as? Grant.Leased)?.until
                val wait = deadline?.minus(clock.elapsedNanos()) ?: 1_000_000_000L
                delay(((wait - 1) / 1_000_000 + 1).coerceIn(1, 1000))
                current(expected)
                if (!allowed()) { stop(); return@launch }
                val live = grant as? Grant.Leased
                if (live != null) {
                    val now = clock.elapsedNanos()
                    if (now >= live.until) {
                        expire(live.ticket)
                        return@launch
                    }
                    if (now in live.renewAt until usableFixUntil && upload?.isActive != true && canUpload()) {
                        upload = launch {
                            try {
                                current(expected); admit()
                                val sentAt = clock.elapsedNanos()
                                val renewed = repository.renewTracking(bookingId, live.ticket, live.serverExpiry) {
                                    admit()
                                    if (clock.elapsedNanos() >= minOf(live.until, usableFixUntil))
                                        throw CancellationException("Tracking lease or device fix expired")
                                }
                                ensureActive(); current(expected)
                                if (clock.elapsedNanos() >= live.until) { expire(live.ticket); return@launch }
                                applyLease(receivedLease(renewed, sentAt, live.ticket))
                            } catch (error: AuthException) {
                                ensureActive()
                                grantFailed(error)
                            }
                        }
                    }
                }
                if (clock.elapsedNanos() >= receiptUntil && mutable.value.receipt != null)
                    mutable.value = mutable.value.copy(status = LocationStatus.STALE, receipt = null)
            }
        }
        try {
            source.events().onEach { if (it is LocationEvent.Sample) counters.samples++ }.conflate().collect { event ->
                currentCoroutineContext().ensureActive(); current(expected)
                if (!allowed()) { stop(); return@collect }
                when (event) {
                    is LocationEvent.Status -> {
                        usableFixUntil = 0L
                        mapFix(null)
                        upload?.cancelAndJoin()
                        mutable.value = mutable.value.copy(status = event.value, receipt = null)
                        if (event.value in setOf(LocationStatus.DENIED, LocationStatus.DISABLED, LocationStatus.UNAVAILABLE)) stop()
                    }
                    is LocationEvent.Sample -> {
                        if (!canUpload()) { mapFix(null); return@collect }
                        val sample = event.value
                        if (sample.elapsedRealtimeNanos < freshAfter) { counters.invalid++; return@collect }
                        if (grant == Grant.WaitingForFix) {
                            if (validation.validate(sample, clock.now(), clock.elapsedNanos()) == null) {
                                canReplaceWithoutFix = true
                                grant = Grant.Empty
                                recoverGrant()
                            } else counters.invalid++
                            return@collect
                        }
                        val live = grant as? Grant.Leased
                        if (grantEnabled) {
                            if (live == null) return@collect
                            if (clock.elapsedNanos() >= live.until) { expire(live.ticket); return@collect }
                            if (sample.elapsedRealtimeNanos >= live.until) return@collect
                        }
                        mapFix(sample)
                        // A phone clock behind the server stamps early fixes before the grant. Sending one is a final denial that ends sharing.
                        if (live != null && sample.observedAt < grantedAt) { counters.invalid++; return@collect }
                        if (upload?.isActive == true || clock.elapsedNanos() < retryAfter) { counters.throttled++; return@collect }
                        val skip = policy.select(sample, clock)
                        if (skip == null || skip == LocationStatus.CONFIRMED || skip == LocationStatus.UPLOADING) {
                            canReplaceWithoutFix = true
                            usableFixUntil = sample.elapsedRealtimeNanos + 20_000_000_000L
                        }
                        if (skip != null) {
                            when (skip) {
                                LocationStatus.CONFIRMED -> counters.stationary++
                                LocationStatus.UPLOADING -> counters.throttled++
                                else -> counters.invalid++
                            }
                            return@collect
                        }
                        upload = launch {
                            var writing = false
                            try {
                                current(expected)
                                if (!canUpload()) return@launch
                                val attempt = clock.elapsedNanos()
                                policy.attempted(attempt)
                                mutable.value = mutable.value.copy(status = LocationStatus.UPLOADING, receipt = null)
                                writing = true
                                val receipt = repository.rideLocation(bookingId, sample, live?.ticket) {
                                    if (!allowed() || !canUpload() || live != null &&
                                        (generation != expected || grant !== live || clock.elapsedNanos() >= live.until ||
                                            validation.validate(sample, clock.now(), clock.elapsedNanos()) != null))
                                        throw CancellationException("Readiness or tracking lease unavailable")
                                }
                                ensureActive(); current(expected)
                                if (!allowed()) { stop(); return@launch }
                                if (live != null && clock.elapsedNanos() >= live.until) {
                                    expire(live.ticket); return@launch
                                }
                                counters.acceptedUploads++; failures = 0
                                // receivedAt is server-side: reserve the minimum interval after response too.
                                retryAfter = clock.elapsedNanos() + 10_000_000_000L
                                policy.accepted(sample)
                                if (!canUpload()) return@launch
                                receiptUntil = minOf(live?.until ?: Long.MAX_VALUE,
                                    attempt + minOf(45_000_000_000L, Duration.between(receipt.receivedAt, receipt.expiresAt).toNanos()))
                                mutable.value = RideTrackingState(true, if (clock.elapsedNanos() < receiptUntil) LocationStatus.CONFIRMED else LocationStatus.STALE,
                                    receipt.takeIf { clock.elapsedNanos() < receiptUntil })
                            } catch (error: AuthException) {
                                ensureActive()
                                if (error.failure in setOf(Failure.NETWORK, Failure.UNAVAILABLE)) counters.networkFailures++
                                else if (writing) counters.rejectedUploads++
                                current(expected) // Also handles a refresh too fast for REFRESHING to reach collectors.
                                if (live != null && error.trackingConflict == TrackingConflict.EXPIRED) {
                                    expire(live.ticket); return@launch
                                }
                                if (live != null && !error.failure.retryableRead &&
                                    error.trackingConflict != TrackingConflict.OUT_OF_ORDER) {
                                    stop(); return@launch
                                }
                                mutable.value = mutable.value.copy(status = if (error.failure in setOf(Failure.NETWORK, Failure.UNAVAILABLE)) LocationStatus.NETWORK else LocationStatus.REJECTED, receipt = null)
                                policy.discardPoint(); freshAfter = clock.elapsedNanos() + 1; usableFixUntil = 0L
                                failures++
                                if (failures >= 5 || error.failure !in setOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.RATE_LIMITED, Failure.CONFLICT, Failure.NOT_FOUND)) {
                                    stop(); return@launch
                                }
                                val retryMillis = minOf(60L, 5L * (1L shl failures.coerceAtMost(4))) * 1_000
                                val wait = if (live != null) maxOf(retryMillis, error.retryAfterMillis) else retryMillis
                                retryAfter = backoffUntil(clock.elapsedNanos(), wait)
                                counters.backoffs++
                                if (error.failure != Failure.RATE_LIMITED) invalidateReadiness()
                            }
                        }
                    }
                }
            }
        } finally { mapFix(null); counters.activeNanos += (clock.elapsedNanos() - started).coerceAtLeast(0) }
    }
}
