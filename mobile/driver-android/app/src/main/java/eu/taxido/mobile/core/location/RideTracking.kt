package eu.taxido.mobile.core.location

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.feature.driver.DriverRepository
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class TrackingPurpose { DISPATCH, ACTIVE_RIDE }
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
    private val mapFix: (LocationSample?) -> Unit = {}) {
    private val mutable = MutableStateFlow(RideTrackingState())
    val state = mutable.asStateFlow()
    private var driver: UUID? = null
    private var booking: UUID? = null
    private var revision = 0L
    private var generation = 0L
    private var verifiedUntil = 0L
    private var receiptUntil = 0L
    private var freshAfter = 0L

    fun prepare(driverId: UUID, bookingId: UUID) {
        generation++; receiptUntil = 0
        driver = driverId; booking = bookingId; revision = repository.auth.state.value.revision
        counters.beginHttp { repository.auth.httpRequests }
        verifiedUntil = clock.elapsedNanos() + 45_000_000_000L
        freshAfter = clock.elapsedNanos() + 1
        mutable.value = RideTrackingState(true, LocationStatus.SEARCHING)
    }
    fun reconcile(driverId: UUID?, bookingId: UUID?, approved: Boolean) {
        if (!state.value.active) return
        if (!approved || driverId != driver || bookingId != booking) stop()
        else verifiedUntil = clock.elapsedNanos() + 45_000_000_000L
    }
    fun clear() {
        generation++; driver = null; booking = null; verifiedUntil = 0; receiptUntil = 0
        counters.endHttp()
        mutable.value = RideTrackingState()
    }
    fun pause() {
        if (!state.value.active) return
        generation++; verifiedUntil = 0; receiptUntil = 0
        mutable.value = RideTrackingState(true, LocationStatus.NOT_READY)
    }
    private fun current(expected: Long) {
        if (generation != expected || !state.value.active) throw CancellationException()
        val session = repository.auth.state.value
        if (session.epoch == repository.epoch && (session.status == SessionStatus.REFRESHING ||
            (session.status == SessionStatus.AUTHENTICATED && session.identity == repository.identity && session.revision != revision))) {
            pauseSource(); throw CancellationException()
        }
        try { repository.checkSession() } catch (_: AuthException) { stop(); throw CancellationException() }
        if (repository.auth.state.value.revision != revision) { stop(); throw CancellationException() }
    }
    suspend fun run(source: ForegroundLocationSource, allowed: () -> Boolean) = coroutineScope {
        val expected = generation
        val driverId = requireNotNull(driver); val bookingId = requireNotNull(booking)
        val policy = RideUploadPolicy()
        var upload: Job? = null
        var retryAfter = 0L
        var failures = 0
        val started = clock.elapsedNanos()
        launch {
            while (isActive) {
                delay(1000)
                current(expected)
                if (!allowed()) { stop(); return@launch }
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
                        mapFix(null)
                        upload?.cancelAndJoin()
                        mutable.value = mutable.value.copy(status = event.value, receipt = null)
                        if (event.value in setOf(LocationStatus.DENIED, LocationStatus.DISABLED, LocationStatus.UNAVAILABLE)) stop()
                    }
                    is LocationEvent.Sample -> {
                        val sample = event.value
                        if (sample.elapsedRealtimeNanos < freshAfter) { counters.invalid++; return@collect }
                        mapFix(sample)
                        if (upload?.isActive == true || clock.elapsedNanos() < retryAfter) { counters.throttled++; return@collect }
                        val skip = policy.select(sample, clock)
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
                                if (clock.elapsedNanos() >= verifiedUntil) {
                                    val active = repository.trackingActive(driverId)
                                    ensureActive(); current(expected)
                                    if (active?.bookingId != bookingId) { stop(); return@launch }
                                    verifiedUntil = clock.elapsedNanos() + 45_000_000_000L
                                    freshAfter = clock.elapsedNanos() + 1 // A new measurement after recovery, never replay this sample.
                                    return@launch
                                }
                                val attempt = clock.elapsedNanos()
                                policy.attempted(attempt)
                                mutable.value = mutable.value.copy(status = LocationStatus.UPLOADING, receipt = null)
                                writing = true
                                val receipt = repository.rideLocation(bookingId, sample)
                                ensureActive(); current(expected)
                                if (!allowed()) { stop(); return@launch }
                                counters.acceptedUploads++; failures = 0
                                // receivedAt is server-side: reserve the minimum interval after response too.
                                retryAfter = clock.elapsedNanos() + 10_000_000_000L
                                policy.accepted(sample)
                                verifiedUntil = attempt + 45_000_000_000L // Authorized PUT is itself a live server check.
                                receiptUntil = attempt + minOf(45_000_000_000L, Duration.between(receipt.receivedAt, receipt.expiresAt).toNanos())
                                mutable.value = RideTrackingState(true, if (clock.elapsedNanos() < receiptUntil) LocationStatus.CONFIRMED else LocationStatus.STALE,
                                    receipt.takeIf { clock.elapsedNanos() < receiptUntil })
                            } catch (error: AuthException) {
                                ensureActive()
                                if (error.failure in setOf(Failure.NETWORK, Failure.UNAVAILABLE)) counters.networkFailures++
                                else if (writing) counters.rejectedUploads++
                                current(expected) // Also handles a refresh too fast for REFRESHING to reach collectors.
                                mutable.value = mutable.value.copy(status = if (error.failure in setOf(Failure.NETWORK, Failure.UNAVAILABLE)) LocationStatus.NETWORK else LocationStatus.REJECTED, receipt = null)
                                policy.discardPoint(); freshAfter = clock.elapsedNanos() + 1
                                failures++
                                if (failures >= 5 || error.failure !in setOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.RATE_LIMITED, Failure.CONFLICT, Failure.NOT_FOUND)) {
                                    stop(); return@launch
                                }
                                retryAfter = clock.elapsedNanos() + minOf(60L, 5L * (1L shl failures.coerceAtMost(4))) * 1_000_000_000L
                                counters.backoffs++
                                if (error.failure != Failure.RATE_LIMITED) verifiedUntil = 0
                                if (error.failure in setOf(Failure.CONFLICT, Failure.NOT_FOUND)) {
                                    val active = try { repository.trackingActive(driverId) } catch (_: AuthException) { stop(); return@launch }
                                    ensureActive(); current(expected)
                                    if (active?.bookingId != bookingId) stop()
                                    else verifiedUntil = clock.elapsedNanos() + 45_000_000_000L
                                }
                            }
                        }
                    }
                }
            }
        } finally { mapFix(null); counters.activeNanos += (clock.elapsedNanos() - started).coerceAtLeast(0) }
    }
}
