package eu.taxido.customer.feature.booking

import android.os.SystemClock
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionState
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.auth.authorizes
import eu.taxido.customer.core.network.*
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double

data class DriverLocationSnapshot(val latitude: Double, val longitude: Double, val accuracyMeters: Double,
    val observedAt: Instant, val expiresAt: Instant) {
    override fun toString() = "DriverLocationSnapshot[redacted]"
}

enum class TrackingStatus { WAITING, CONFIRMED, STALE, EXPIRED, UNAVAILABLE, NETWORK }

data class TrackingReading(val status: TrackingStatus = TrackingStatus.UNAVAILABLE,
    val point: DriverLocationSnapshot? = null, val bookingId: UUID? = null, val epoch: Long = -1,
    val expiresElapsed: Long = Long.MAX_VALUE, val revision: Long? = null,
    val driverId: UUID? = null, val vehicleId: UUID? = null) {
    override fun toString() = "TrackingReading[$status]"
}

/** Separate schema: Booking DTOs and their parser never carry GPS. */
object DriverLocationJson {
    fun parse(body: String, now: Instant, requestedAt: Instant = now, streaming: Boolean = false): DriverLocationSnapshot = try {
        val root = parseContractObject(body)
        if (!streaming) require(root.keys == setOf("latitude", "longitude", "accuracyMeters", "observedAt", "expiresAt"))
        fun number(key: String): Double {
            val value = root.getValue(key) as JsonPrimitive
            require(!value.isString && value.content.length <= 40)
            return value.double.also { require(it.isFinite()) }
        }
        val lat = number("latitude"); val lon = number("longitude"); val accuracy = number("accuracyMeters")
        require(lat in -90.0..90.0 && lon in -180.0..180.0 && accuracy > 0 && accuracy <= 100)
        val observed = Instant.parse(root.text("observedAt")); val expires = Instant.parse(root.text("expiresAt"))
        require(!observed.isAfter(now.plusSeconds(2)) && (streaming || observed.isAfter(requestedAt.minusSeconds(45))))
        require((streaming || expires.isAfter(requestedAt)) && expires.isAfter(observed) && !expires.isAfter(observed.plusSeconds(45)))
        DriverLocationSnapshot(lat, lon, accuracy, observed, expires)
    } catch (_: Exception) { throw AuthException(Failure.PROTOCOL) }
}

/** Called only by RideViewModel's existing read loop. No independent polling or persistence.
 * All control/state operations run on the owning ViewModel dispatcher; the mutex also covers
 * cancelled, non-cooperative HTTP calls, preventing overlapping replacement flights.
 */
class CustomerTrackingCore(private val auth: AuthRepository, private val scope: CoroutineScope,
    private val enabled: Boolean = false, private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val wall: () -> Instant = Instant::now) {
    private val mutable = MutableStateFlow(TrackingReading())
    val state = mutable.asStateFlow()
    private val flight = Mutex()
    private var expiry: Job? = null
    private var selected: UUID? = null
    private var selectedEpoch = -1L
    private var sessionRevision = -1L
    private var generation = 0L
    private var stopped = false
    private var nextAttempt = Long.MIN_VALUE
    private var failures = 0
    private var anchorElapsed: Long? = null
    private var anchorWall: Instant? = null

    private fun clear(status: TrackingStatus = TrackingStatus.UNAVAILABLE) {
        expiry?.cancel()
        expiry = null
        mutable.value = TrackingReading(status, bookingId = selected, epoch = selectedEpoch)
    }
    fun show(id: UUID?, activeScope: Boolean, resumed: Boolean) {
        val next = id.takeIf { activeScope && resumed && enabled }
        if (next != selected || selectedEpoch != auth.state.value.epoch) {
            generation++; stopped = false; failures = 0
            selected = next; selectedEpoch = auth.state.value.epoch
            clear(if (next == null) TrackingStatus.UNAVAILABLE else TrackingStatus.WAITING)
        }
    }
    fun sessionChanged(session: SessionState) {
        val changedAccount = session.epoch != selectedEpoch
        if (changedAccount) { selected = null; stopped = false }
        if (changedAccount || session.status != SessionStatus.AUTHENTICATED || session.revision != sessionRevision) {
            generation++; clear(); sessionRevision = session.revision
        }
    }
    fun unavailable(status: TrackingStatus = TrackingStatus.UNAVAILABLE) {
        generation++
        if (status == TrackingStatus.NETWORK) keepAsStale(status) else clear(status)
    }
    /** A temporary outage is not a revocation: the last point stays, marked old, only until the server's own expiry. */
    private fun keepAsStale(otherwise: TrackingStatus) {
        val kept = mutable.value
        val point = kept.point ?: return clear(otherwise)
        val time = elapsed()
        val left = minOf(kept.expiresElapsed - time, Duration.between(conservativeNow(time), point.expiresAt).toMillis())
        if (left <= 0) { clear(otherwise); return }
        expiry?.cancel()
        mutable.value = kept.copy(status = TrackingStatus.STALE)
        val ticket = generation
        expiry = scope.launch { delay(left); if (ticket == generation) clear(TrackingStatus.EXPIRED) }
    }
    private fun authorized(id: UUID, epoch: Long, revision: Long): Boolean {
        val session = auth.state.value
        return enabled && !stopped && selected == id && selectedEpoch == epoch &&
            session.authorizes(epoch, revision)
    }
    // A wall-clock rollback cannot give a repeated server point a new lifetime.
    private fun conservativeNow(time: Long): Instant {
        val actual = wall()
        val projected = anchorWall?.plusMillis((time - requireNotNull(anchorElapsed)).coerceAtLeast(0))
        val now = if (projected != null && projected.isAfter(actual)) projected else actual
        anchorElapsed = time; anchorWall = now
        return now
    }

    suspend fun read(id: UUID, status: BookingStatus, epoch: Long) {
        if (!status.assigned()) { unavailable(); return }
        val revision = auth.state.value.revision
        if (!authorized(id, epoch, revision) || elapsed() < nextAttempt || !flight.tryLock()) return
        val ticket = generation
        val start = elapsed(); val startedAt = conservativeNow(start)
        nextAttempt = start + 15_000
        try {
            val body = auth.booking(BookingRequest.DriverLocation(id), epoch)
            currentCoroutineContext().ensureActive()
            if (ticket != generation || !authorized(id, epoch, revision)) return
            failures = 0
            if (body.isEmpty()) {
                val previous = mutable.value
                val expired = previous.status == TrackingStatus.EXPIRED ||
                    previous.point?.expiresAt?.let { !it.isAfter(conservativeNow(elapsed())) } == true
                if (expired) clear(TrackingStatus.EXPIRED)
                // A server 204 can arrive just before the local monotonic deadline.
                else mutable.value = previous.copy(status = TrackingStatus.UNAVAILABLE, point = null)
                return
            }
            val received = elapsed(); val now = conservativeNow(received)
            // A point that expires in flight is valid protocol data, but cannot be rendered.
            val point = DriverLocationJson.parse(body, now, startedAt)
            // Charge response latency against both the server expiry and a 45 s monotonic cap.
            val ttl = minOf(45_000L - (received - start), Duration.between(startedAt, point.expiresAt).toMillis() - (received - start),
                Duration.between(now, point.expiresAt).toMillis())
            if (ttl <= 0) { clear(TrackingStatus.EXPIRED); return }
            expiry?.cancel()
            // The existing Driver stationary heartbeat is 30 s. Past that age, label the
            // still-authorized point as old until the original server expiry removes it.
            val freshFor = Duration.between(now, point.observedAt.plusSeconds(30)).toMillis().coerceIn(0, ttl)
            val reading = TrackingReading(
                if (freshFor > 0) TrackingStatus.CONFIRMED else TrackingStatus.STALE, point, id, epoch, received + ttl)
            mutable.value = reading
            expiry = scope.launch {
                if (freshFor in 1 until ttl) {
                    delay(freshFor)
                    if (ticket == generation && mutable.value.point != null) mutable.value = reading.copy(status = TrackingStatus.STALE)
                    delay(ttl - freshFor)
                } else delay(ttl)
                if (ticket == generation) clear(TrackingStatus.EXPIRED)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: AuthException) {
            if (ticket != generation || !authorized(id, epoch, revision)) return
            val temporary = error.failure in setOf(Failure.NETWORK, Failure.RATE_LIMITED, Failure.UNAVAILABLE)
            val status = if (error.failure == Failure.NETWORK) TrackingStatus.NETWORK else TrackingStatus.UNAVAILABLE
            if (temporary) keepAsStale(status) else clear(status)
            if (temporary) {
                failures = (failures + 1).coerceAtMost(3)
                nextAttempt = elapsed() + (15_000L shl (failures - 1))
            } else if (error.failure != Failure.STALE) stopped = true
        } finally { flight.unlock() }
    }
}
