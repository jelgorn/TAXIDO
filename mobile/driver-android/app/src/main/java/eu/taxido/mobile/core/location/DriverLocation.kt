package eu.taxido.mobile.core.location

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.feature.driver.DriverRepository
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class LocationSample(val latitude: Double, val longitude: Double, val accuracyMeters: Double,
    val observedAt: Instant, val elapsedRealtimeNanos: Long, val heading: Double? = null) {
    override fun toString() = "LocationSample[redacted]"
}
data class LocationReceipt(val driverId: UUID, val observedAt: Instant, val receivedAt: Instant, val expiresAt: Instant)
enum class LocationStatus { OFF, WAITING_PERMISSION, DENIED, DISABLED, UNAVAILABLE, NOT_READY, SEARCHING, INACCURATE,
    STALE, INVALID, UPLOADING, CONFIRMED, REJECTED, NETWORK }
data class LocationState(val consent: Boolean = false, val status: LocationStatus = LocationStatus.OFF,
    val receipt: LocationReceipt? = null, val approximate: Boolean = false)
sealed interface LocationEvent {
    class Sample(val value: LocationSample) : LocationEvent
    class Status(val value: LocationStatus) : LocationEvent
}
interface ForegroundLocationSource {
    fun events(): Flow<LocationEvent>
}
interface LocationClock {
    fun now(): Instant
    fun elapsedNanos(): Long
}

/** AD01 defaults, conservatively reserving 10 seconds of the server's 30-second freshness. */
class LocationValidation {
    private var lastObserved: Instant? = null
    private var lastSampleNanos = Long.MIN_VALUE
    private var lastAttemptNanos: Long? = null
    fun validate(sample: LocationSample, now: Instant, elapsed: Long): LocationStatus? {
        if (!sample.latitude.isFinite() || sample.latitude !in -90.0..90.0 || !sample.longitude.isFinite() || sample.longitude !in -180.0..180.0 ||
            !sample.accuracyMeters.isFinite() || sample.accuracyMeters <= 0 || sample.elapsedRealtimeNanos <= 0) return LocationStatus.INVALID
        if (sample.accuracyMeters > 100) return LocationStatus.INACCURATE
        val age = elapsed - sample.elapsedRealtimeNanos
        if (age < 0 || age >= 20_000_000_000L) return LocationStatus.STALE
        val wallAge = Duration.between(sample.observedAt, now)
        if (kotlin.math.abs(wallAge.toMillis() - age / 1_000_000L) > 2000) return LocationStatus.INVALID
        if (lastObserved?.let { sample.observedAt <= it } == true || sample.elapsedRealtimeNanos <= lastSampleNanos) return LocationStatus.STALE
        return null
    }
    fun canAttempt(elapsed: Long) = lastAttemptNanos?.let { elapsed - it >= 5_000_000_000L } ?: true
    fun attempted(sample: LocationSample, elapsed: Long) {
        lastObserved = sample.observedAt; lastSampleNanos = sample.elapsedRealtimeNanos; lastAttemptNanos = elapsed
    }
}

/** One session-bound upload pipeline shared by UI/FGS. No persisted consent or sample history. */
class DriverLocationOwner(private val source: ForegroundLocationSource, private val clock: LocationClock,
    private val repository: DriverRepository, private val scope: CoroutineScope, private val canUpload: () -> Boolean = { true },
    private val pipeline: Mutex = Mutex(), private val mapPreviewEnabled: Boolean = false,
    private val trace: ((String) -> Unit)? = null, private val refreshRecoveryAllowed: () -> Boolean = { false },
    private val invalidateReadiness: () -> Unit = {}, trackingGrantEnabled: Boolean = false,
    private val recoverGrant: (() -> Unit)? = null) {
    var purpose: TrackingPurpose? = null
        private set
    val counters = TrackingCounters()
    private val mapFix = MutableStateFlow<LocationSample?>(null)
    val mapPosition = mapFix.asStateFlow()
    private fun showFix(sample: LocationSample?) {
        if (mapPreviewEnabled && (sample == null ||
                LocationValidation().validate(sample, clock.now(), clock.elapsedNanos()) == null)) mapFix.value = sample
    }
    private val ride = RideTrackingCore(repository, clock, counters, ::close, ::pauseRide, ::showFix, trackingGrantEnabled) { booking, ticket, revision ->
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            pipeline.withLock {
                try { repository.revokeTracking(booking, ticket, revision) } catch (_: AuthException) {
                    // A failed revoke leaves only the bounded server lease.
                }
            }
        }
    }
    val rideState = ride.state
    internal fun activateRide(driver: UUID, booking: UUID, allowed: () -> Boolean) {
        close()
        purpose = TrackingPurpose.ACTIVE_RIDE
        resumeRide(driver, booking, allowed)
    }
    internal fun pauseRide() {
        if (purpose != TrackingPurpose.ACTIVE_RIDE) return
        job?.cancel(); job = null; ride.pause()
        showFix(null)
    }
    internal fun resumeRide(driver: UUID, booking: UUID, allowed: () -> Boolean) {
        check(purpose == TrackingPurpose.ACTIVE_RIDE)
        job?.cancel()
        ride.prepare(driver, booking)
        job = scope.launch(start = CoroutineStart.LAZY) { pipeline.withLock {
            counters.activations++
            try { ride.run(source, allowed, canUpload, invalidateReadiness, recoverGrant ?: ::pauseRide) }
            finally { counters.deactivations++ }
        } }
        job?.start()
    }
    private val mutable = MutableStateFlow(LocationState())
    val state = mutable.asStateFlow()
    private val validation = LocationValidation() // Throttle survives foreground/configuration transitions.
    private var job: Job? = null
    private var foreground = false
    private var readyDriver: UUID? = null
    private var permission = false
    private var confirmedUntil = 0L
    internal fun hasFreshDispatchFix() = purpose == TrackingPurpose.DISPATCH &&
        state.value.receipt != null && clock.elapsedNanos() < confirmedUntil
    private var failures = 0
    private var retryAfter = 0L
    fun configure(visible: Boolean, driver: UUID?, granted: Boolean, approximate: Boolean) {
        if (purpose == TrackingPurpose.ACTIVE_RIDE) { if (!granted) close(); return }
        val changed = foreground != visible || readyDriver != driver || permission != granted || mutable.value.approximate != approximate
        foreground = visible; readyDriver = driver; permission = granted && !approximate
        mutable.value = mutable.value.copy(approximate = approximate)
        if ((!granted || approximate) && mutable.value.consent) {
            job?.cancel(); job = null
            mutable.value = mutable.value.copy(status = LocationStatus.DENIED, receipt = null)
        } else if (changed) restart()
    }
    fun consent(enabled: Boolean) {
        if (purpose == TrackingPurpose.ACTIVE_RIDE) { if (!enabled) close(); return }
        if (mutable.value.consent == enabled) return
        mutable.value = mutable.value.copy(consent = enabled, receipt = null,
            status = if (enabled && !permission) LocationStatus.WAITING_PERMISSION else LocationStatus.OFF)
        restart()
    }
    fun stopConsent() { consent(false) }
    internal fun pauseConfirmation() {
        confirmedUntil = 0; showFix(null)
        mutable.value = mutable.value.copy(status = LocationStatus.NOT_READY, receipt = null)
    }
    private fun restart() {
        job?.cancel(); job = null; confirmedUntil = 0
        showFix(null)
        val driver = readyDriver
        val current = mutable.value
        val status = when {
            !current.consent -> LocationStatus.OFF
            !permission -> if (current.status == LocationStatus.WAITING_PERMISSION) LocationStatus.WAITING_PERMISSION else LocationStatus.DENIED
            !foreground || driver == null -> LocationStatus.NOT_READY
            else -> LocationStatus.SEARCHING
        }
        mutable.value = current.copy(status = status, receipt = null)
        purpose = TrackingPurpose.DISPATCH.takeIf { current.consent }
        if (status != LocationStatus.SEARCHING || driver == null) return
        job = scope.launch {
          pipeline.withLock {
            counters.activations++
            try {
            coroutineScope {
                var upload: Job? = null
                launch {
                    while (isActive) {
                        delay(1000)
                        if (mutable.value.status == LocationStatus.CONFIRMED && clock.elapsedNanos() >= confirmedUntil)
                            mutable.value = mutable.value.copy(status = LocationStatus.STALE, receipt = null)
                    }
                }
                source.events().conflate().collect { event ->
                    ensureActive()
                    when (event) {
                        is LocationEvent.Status -> {
                            showFix(null)
                            upload?.cancelAndJoin()
                            mutable.value = mutable.value.copy(status = event.value, receipt = null)
                            if (event.value == LocationStatus.DENIED) { permission = false; throw CancellationException() }
                        }
                        is LocationEvent.Sample -> {
                            val sample = event.value
                            trace?.invoke("event=COLLECT fixNs=${sample.elapsedRealtimeNanos} atNs=${clock.elapsedNanos()}")
                            if (!canUpload()) {
                                trace?.invoke("event=DROP fixNs=${sample.elapsedRealtimeNanos} reason=NOT_READY")
                                showFix(null)
                                mutable.value = mutable.value.copy(status = LocationStatus.NOT_READY, receipt = null)
                                return@collect
                            }
                            val elapsed = clock.elapsedNanos()
                            showFix(sample)
                            if (upload?.isActive == true) {
                                trace?.invoke("event=DROP fixNs=${sample.elapsedRealtimeNanos} reason=IN_FLIGHT")
                                return@collect
                            }
                            val invalid = validation.validate(sample, clock.now(), elapsed)
                            if (invalid != null) {
                                trace?.invoke("event=DROP fixNs=${sample.elapsedRealtimeNanos} reason=$invalid")
                                mutable.value = mutable.value.copy(status = invalid, receipt = null); return@collect
                            }
                            if (!validation.canAttempt(elapsed) || elapsed < retryAfter) {
                                trace?.invoke("event=DROP fixNs=${sample.elapsedRealtimeNanos} reason=THROTTLED")
                                return@collect
                            }
                            validation.attempted(sample, elapsed)
                            mutable.value = mutable.value.copy(status = LocationStatus.UPLOADING, receipt = null)
                            upload = launch {
                              val credentialRevision = repository.auth.state.value.revision
                              try {
                                if (!canUpload()) return@launch
                                trace?.invoke("event=PUT_START fixNs=${sample.elapsedRealtimeNanos} atNs=${clock.elapsedNanos()}")
                                val receipt = repository.location(driver, sample) {
                                    if (!canUpload()) throw CancellationException("Readiness lease unavailable")
                                }
                                trace?.invoke("event=PUT_OK fixNs=${sample.elapsedRealtimeNanos} atNs=${clock.elapsedNanos()} observedAt=${receipt.observedAt} receivedAt=${receipt.receivedAt} expiresAt=${receipt.expiresAt}")
                                ensureActive()
                                if (!canUpload()) {
                                    mutable.value = mutable.value.copy(status = LocationStatus.NOT_READY, receipt = null)
                                    return@launch
                                }
                                failures = 0; retryAfter = 0
                                // Server timestamps avoid trusting wall-clock skew for confirmed freshness.
                                val remaining = minOf(Duration.between(receipt.receivedAt, receipt.expiresAt).toNanos(), 30_000_000_000L)
                                confirmedUntil = elapsed + remaining
                                mutable.value = mutable.value.copy(status = if (clock.elapsedNanos() < confirmedUntil) LocationStatus.CONFIRMED else LocationStatus.STALE,
                                    receipt = receipt.takeIf { clock.elapsedNanos() < confirmedUntil })
                              } catch (error: AuthException) {
                                trace?.invoke("event=PUT_ERROR fixNs=${sample.elapsedRealtimeNanos} atNs=${clock.elapsedNanos()} reason=${error.failure}")
                                ensureActive()
                                val session = repository.auth.state.value
                                if (error.failure == Failure.UNAUTHORIZED && session.status == SessionStatus.AUTHENTICATED &&
                                    session.epoch == repository.epoch && session.identity == repository.identity &&
                                    session.revision != credentialRevision && refreshRecoveryAllowed()) {
                                    pauseConfirmation() // The failed PUT is never replayed; only a new fix after fresh reads may upload.
                                    return@launch
                                }
                                failures++
                                retryAfter = clock.elapsedNanos() + minOf(60_000L, 5_000L * (1L shl failures.coerceAtMost(4))) * 1_000_000L
                                mutable.value = mutable.value.copy(status = if (error.failure in setOf(Failure.NETWORK, Failure.UNAVAILABLE)) LocationStatus.NETWORK else LocationStatus.REJECTED, receipt = null)
                                if (error.failure in setOf(Failure.STALE, Failure.UNAUTHORIZED, Failure.FORBIDDEN, Failure.CONFLICT)) {
                                    mutable.value = mutable.value.copy(consent = false)
                                    job?.cancel(); job = null
                                }
                              }
                            }
                        }
                    }
                }
            }
            } finally { showFix(null); counters.deactivations++ }
          }
        }
    }
    fun close() { job?.cancel(); job = null; purpose = null; ride.clear(); showFix(null); mutable.value = LocationState() }
}
