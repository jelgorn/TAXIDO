package eu.taxido.mobile.tracking

import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.model.*
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.core.security.*
import eu.taxido.mobile.feature.driver.DriverRepository
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

/** Compiled into JVM/test APK only. No fixture or synthetic source in debug/release APKs. */
class TrackingHarness(storageDispatcher: CoroutineDispatcher = Dispatchers.IO) {
    val account = UUID.fromString("23e4567e-e89b-12d3-a456-426614174000")
    val driver = UUID.fromString("23e4567e-e89b-12d3-a456-426614174001")
    val vehicle = UUID.fromString("23e4567e-e89b-12d3-a456-426614174002")
    var booking = UUID.fromString("23e4567e-e89b-12d3-a456-426614174004")
    class Clock : LocationClock {
        var elapsed = 100_000_000_000L
        var time = Instant.parse("2026-10-31T12:00:00Z")
        override fun now() = time
        override fun elapsedNanos() = elapsed
    }
    val clock = Clock()
    private val routeExpiresAt = clock.now().plusSeconds(29 * 86_400L)
    val events = MutableSharedFlow<LocationEvent>(extraBufferCapacity = 10)
    var listeners = 0
    var maximumListeners = 0
    var starts = 0
    var stops = 0
    val source = object : ForegroundLocationSource {
        override fun events() = flow {
            listeners++; starts++; maximumListeners = maxOf(maximumListeners, listeners)
            try { emitAll(events) } finally { listeners--; stops++ }
        }
    }
    var failure: Failure? = null
    var active = true
    var readinessVehicle: String = "null"
    var status = "ASSIGNED"
    var onGrant: (suspend (String, JsonObject) -> String)? = null
    var lastUpload: JsonObject? = null
    var onPut: (suspend () -> Unit)? = null
    var onRefresh: (suspend () -> Unit)? = null
    var onGet: (suspend () -> Unit)? = null
    var refreshFailure: Failure? = null
    var expireMe = false
    var readinessFailure: Failure? = null
    var refreshes = 0
    var puts = 0
    var gets = 0
    var flights = 0
    var maximumFlights = 0
    var cancelled = 0
    val paths = mutableListOf<String>()
    var identity = Identity(account, "tracking@example.test", setOf(Role.DRIVER))
    private val api = object : AuthApi {
        fun tokens() = Tokens("a".repeat(43), Instant.now().plusSeconds(900), "r".repeat(43), Instant.now().plusSeconds(86400))
        override suspend fun login(email: String, password: String, epoch: Long) = tokens()
        override suspend fun refresh(token: String, epoch: Long): Tokens {
            refreshes++; onRefresh?.invoke(); refreshFailure?.let { throw AuthException(it) }; return tokens()
        }
        override suspend fun me(access: String, epoch: Long): Identity {
            if (expireMe) { expireMe = false; throw AuthException(Failure.UNAUTHORIZED) }
            return identity
        }
        override suspend fun logout(refresh: String, epoch: Long) {}
        override fun cancelBefore(epoch: Long) {}
        override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?): String {
            paths += path
            if (method == "GET") {
                gets++
                onGet?.invoke()
                val profile = """{"driverId":"$driver","accountId":"$account","approvalStatus":"APPROVED","online":true,"approvedAt":"${clock.now()}","createdAt":"${clock.now()}","updatedAt":"${clock.now()}"}"""
                val ride = """{"bookingId":"$booking","status":"$status","arrivedAt":${if (status == "ASSIGNED") "null" else "\"2026-10-31T12:00:01Z\""},"startedAt":${if (status == "IN_PROGRESS") "\"2026-10-31T12:00:02Z\"" else "null"},"driverId":"$driver","vehicleId":"$vehicle","stops":[{"position":0,"kind":"PICKUP","latitude":48,"longitude":17,"routeExpiresAt":"$routeExpiresAt"},{"position":1,"kind":"DROPOFF","latitude":48.2,"longitude":17.2,"routeExpiresAt":"$routeExpiresAt"}]}"""
                return when {
                    path.endsWith("/readiness") -> {
                        readinessFailure?.let { throw AuthException(it) }
                        if (expireMe) { expireMe = false; throw AuthException(Failure.UNAUTHORIZED) }
                        """{"profile":$profile,"activeVehicle":$readinessVehicle,"activeBooking":${if (active) ride else "null"}}"""
                    }
                    path.endsWith("/active-booking") -> if (active) ride else throw AuthException(Failure.NOT_FOUND)
                    else -> profile
                }
            }
            if (method == "POST" && path.contains("/tracking-grant")) {
                return requireNotNull(onGrant)(path.substringAfter("/tracking-grant"), Json.parseToJsonElement(body!!).jsonObject)
            }
            check(method == "PUT") // Any auto-replayed business command fails this harness.
            puts++; flights++; maximumFlights = maxOf(maximumFlights, flights)
            try {
                onPut?.invoke(); failure?.let { throw AuthException(it) }
                val upload = Json.parseToJsonElement(body!!).jsonObject
                lastUpload = upload
                val observed = Instant.parse(upload.getValue("observedAt").jsonPrimitive.content)
                val extra = if (path.contains("/bookings/")) "" else "\"driverId\":\"$driver\","
                return """{${extra}"observedAt":"$observed","receivedAt":"${clock.now()}","expiresAt":"${minOf(observed, clock.now()).plusSeconds(if (extra.isEmpty()) 45 else 30)}"}"""
            } catch (e: CancellationException) { cancelled++; throw e }
            finally { flights-- }
        }
    }
    val auth = AuthRepository(api, object : SessionStore {
        private var stored: StoredRefresh? = null
        override fun load() = stored
        override fun save(value: StoredRefresh) { stored = value }
        override fun clear() { stored = null }
    }, storageDispatcher)
    suspend fun repository(): DriverRepository {
        auth.login("tracking@example.test", "synthetic")
        return DriverRepository(auth, identity, auth.state.value.epoch)
    }
    fun advance(seconds: Long) { clock.elapsed += seconds * 1_000_000_000L; clock.time = clock.time.plusSeconds(seconds) }
    fun sample(latitude: Double = 48.0, accuracy: Double = 5.0) = LocationSample(latitude, 17.0, accuracy, clock.now(), clock.elapsedNanos())
    suspend fun emit(latitude: Double = 48.0, accuracy: Double = 5.0) {
        clock.elapsed += 1_000_000L; clock.time = clock.time.plusMillis(1)
        events.emit(LocationEvent.Sample(sample(latitude, accuracy)))
    }
}
