package eu.taxido.customer.feature.booking

import android.os.SystemClock
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionState
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.model.Role
import eu.taxido.customer.core.network.*
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.*

data class DriverLocationSnapshot(val latitude: Double, val longitude: Double, val accuracyMeters: Double,
    val observedAt: Instant, val expiresAt: Instant) {
    override fun toString() = "DriverLocationSnapshot[redacted]"
}

/** Separate schema: Booking DTOs and their parser never carry GPS. */
object DriverLocationJson {
    fun parse(body: String, now: Instant): DriverLocationSnapshot = try {
        val root = Json.parseToJsonElement(body).jsonObject
        require(root.keys == setOf("latitude", "longitude", "accuracyMeters", "observedAt", "expiresAt"))
        // JsonObject keeps the last duplicate key. Count JSON member names as well, so a
        // duplicate cannot silently override an otherwise strict five-primitive schema.
        require(Regex("\"(?:\\\\.|[^\"\\\\])*\"\\s*:").findAll(body).count() == 5)
        fun number(key: String): Double {
            val value = root.getValue(key) as JsonPrimitive
            require(!value.isString && value.content.length <= 40)
            return value.double.also { require(it.isFinite()) }
        }
        val lat = number("latitude"); val lon = number("longitude"); val accuracy = number("accuracyMeters")
        require(lat in -90.0..90.0 && lon in -180.0..180.0 && accuracy > 0 && accuracy <= 100)
        val observed = Instant.parse(root.text("observedAt")); val expires = Instant.parse(root.text("expiresAt"))
        require(!observed.isAfter(now.plusSeconds(2)) && observed.isAfter(now.minusSeconds(45)))
        require(expires.isAfter(now) && expires.isAfter(observed) && !expires.isAfter(observed.plusSeconds(45)))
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
    private val mutable = MutableStateFlow<DriverLocationSnapshot?>(null)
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

    private fun clear() { expiry?.cancel(); expiry = null; mutable.value = null }
    fun show(id: UUID?, activeScope: Boolean, resumed: Boolean) {
        val next = id.takeIf { activeScope && resumed && enabled }
        if (next != selected || selectedEpoch != auth.state.value.epoch) {
            generation++; clear(); stopped = false; failures = 0
            selected = next; selectedEpoch = auth.state.value.epoch
        }
    }
    fun sessionChanged(session: SessionState) {
        if (session.status != SessionStatus.AUTHENTICATED || session.revision != sessionRevision) {
            generation++; clear(); sessionRevision = session.revision
        }
        if (session.epoch != selectedEpoch) { selected = null; stopped = false }
    }
    fun unavailable() { generation++; clear() }
    private fun authorized(id: UUID, epoch: Long, revision: Long): Boolean {
        val session = auth.state.value
        return enabled && !stopped && selected == id && selectedEpoch == epoch &&
            session.epoch == epoch && session.revision == revision && session.status == SessionStatus.AUTHENTICATED &&
            session.identity?.roles?.contains(Role.CUSTOMER) == true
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
            clear()
            failures = 0
            if (body.isEmpty()) return // Transport returns empty only for a validated HTTP 204.
            val received = elapsed(); val now = conservativeNow(received)
            val point = DriverLocationJson.parse(body, now)
            // Charge response latency against both the server expiry and a 45 s monotonic cap.
            val ttl = minOf(45_000L - (received - start), Duration.between(startedAt, point.expiresAt).toMillis() - (received - start),
                Duration.between(now, point.expiresAt).toMillis())
            if (ttl <= 0) return
            mutable.value = point
            expiry = scope.launch { delay(ttl); if (ticket == generation) clear() }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: AuthException) {
            if (ticket != generation || !authorized(id, epoch, revision)) return
            clear()
            if (error.failure in setOf(Failure.NETWORK, Failure.RATE_LIMITED, Failure.UNAVAILABLE)) {
                failures = (failures + 1).coerceAtMost(3)
                nextAttempt = elapsed() + (15_000L shl (failures - 1))
            } else if (error.failure != Failure.STALE) stopped = true
        } finally { flight.unlock() }
    }
}
