package eu.taxido.mobile

import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.model.*
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.core.security.*
import eu.taxido.mobile.feature.driver.DriverRepository
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.ride.AbortReason
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext

object DriverFixtures {
    val account = UUID.fromString("23e4567e-e89b-12d3-a456-426614174000")
    val driver = UUID.fromString("23e4567e-e89b-12d3-a456-426614174001")
    val vehicle = UUID.fromString("23e4567e-e89b-12d3-a456-426614174002")
    val offer = UUID.fromString("23e4567e-e89b-12d3-a456-426614174003")
    val booking = UUID.fromString("23e4567e-e89b-12d3-a456-426614174004")
    val time = Instant.parse("2026-10-27T12:00:00Z")
    val identity = Identity(account, "synthetic@example.test", setOf(Role.DRIVER))
    val profile = """{"driverId":"$driver","accountId":"$account","approvalStatus":"APPROVED","online":true,"approvedAt":"$time","createdAt":"$time","updatedAt":"$time"}"""
    val car = """{"vehicleId":"$vehicle","registrationNumber":"TEST21","brand":"Synthetic","model":"I21","passengerCapacity":4,"category":"ECONOMY","approvalStatus":"APPROVED","active":true,"createdAt":"$time","updatedAt":"$time"}"""
    val assignments = """[{"assignmentId":"$offer","vehicle":$car,"assignedAt":"$time","endedAt":null}]"""
    fun offer(status: String = "OFFERED", actionable: Boolean = status == "OFFERED", expires: Instant = time.plusSeconds(20),
        reasonCode: String? = when (status) { "ACCEPTED" -> "DRIVER_ACCEPTED"; "DECLINED" -> "DRIVER_DECLINED"; "EXPIRED" -> "OFFER_TTL_ELAPSED"; "REVOKED" -> "BOOKING_NOT_READY"; else -> null }) =
        """{"offerId":"$offer","bookingId":"$booking","vehicleId":"$vehicle","status":"$status","effectiveStatus":"$status","actionable":$actionable,"createdAt":"$time","expiresAt":"$expires","respondedAt":${if (status in setOf("ACCEPTED", "DECLINED")) "\"$time\"" else "null"},"reasonCode":${reasonCode?.let { "\"$it\"" } ?: "null"},"unavailabilityReason":null,"vehicleCategory":"ECONOMY","routePrecision":"APPROXIMATE_0_01_DEGREE","routePreview":[{"position":0,"kind":"PICKUP","latitude":48.12,"longitude":17.12},{"position":1,"kind":"DROPOFF","latitude":48.4,"longitude":17.4}]}"""
    fun page(page: Int = 0, size: Int = 20, status: String = "OFFERED") = """{"items":[${offer(status)}],"page":$page,"size":$size,"hasNext":true}"""
    val acceptance = """{"bookingId":"$booking","acceptedOfferId":"$offer","status":"ASSIGNED","driverId":"$driver","vehicleId":"$vehicle","confirmedAt":"$time"}"""
    val active = """{"bookingId":"$booking","status":"ASSIGNED","arrivedAt":null,"startedAt":null,"driverId":"$driver","vehicleId":"$vehicle","stops":[]}"""
    fun intent(operation: DriverOperation = DriverOperation.ACCEPT) = PendingCommand(account, driver, operation, time,
        if (operation == DriverOperation.ACCEPT || operation == DriverOperation.DECLINE) offer else null, if (operation == DriverOperation.PRESENCE) null else booking,
        if (operation == DriverOperation.PRESENCE) null else vehicle, if (operation == DriverOperation.PRESENCE) false else null,
        AbortReason.VEHICLE_BREAKDOWN.takeIf { operation == DriverOperation.ABORT })
    class Store : PendingCommandStore {
        var value: PendingCommand? = null
        var fail = false
        override fun load() = value
        override fun save(value: PendingCommand) { if (fail) throw AuthException(Failure.STORAGE); this.value = value }
        override fun clear() { if (fail) throw AuthException(Failure.STORAGE); value = null }
    }
    class RefreshStore : SessionStore {
        var value: StoredRefresh? = null
        override fun load() = value
        override fun save(value: StoredRefresh) { this.value = value }
        override fun clear() { value = null }
    }
    open class Api : AuthApi {
        data class Call(val method: String, val path: String, val body: String?, val query: OfferQuery?)
        val calls = java.util.concurrent.CopyOnWriteArrayList<Call>()
        var identity = DriverFixtures.identity
        var profile = DriverFixtures.profile
        var status = "OFFERED"
        var offerResponse: String? = null
        var hasActive = false
        var readinessVehicle: String = car
        var readinessProfileFailure: Failure? = null
        var readinessRetryAfterMillis = 0L
        var activeBody = RideFixtures.ride()
        var contactBody: String? = null
        var lifecycleBody = "{}"
        var historyBody: String? = null
        var failure: Failure? = null
        var mutateFailure: Failure? = null
        var onRequest: (suspend (Call) -> Unit)? = null
        var responseFor: (suspend (Call) -> String?)? = null
        var onMutation: (suspend () -> Unit)? = null
        var onRefresh: (suspend () -> Unit)? = null
        fun tokens() = Tokens("a".repeat(43), Instant.now().plusSeconds(900), "r".repeat(43), Instant.now().plusSeconds(86400))
        override suspend fun login(email: String, password: String, epoch: Long) = tokens()
        override suspend fun refresh(token: String, attempt: String, epoch: Long): Tokens { onRefresh?.invoke(); return tokens() }
        override suspend fun me(access: String, epoch: Long) = identity
        override suspend fun logout(refresh: String, epoch: Long) {}
        override fun cancelBefore(epoch: Long) {}
        override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?): String {
            val call = Call(method, path, body, query); calls += call; onRequest?.invoke(call)
            failure?.let { throw AuthException(it) }
            if (method != "GET") {
                onMutation?.invoke()
                when {
                    path.endsWith("/accept") -> { status = "ACCEPTED"; hasActive = true }
                    path.endsWith("/decline") -> status = "DECLINED"
                    path.endsWith("/presence") -> profile = profile.replace("\"online\":true", "\"online\":false")
                }
                mutateFailure?.let { throw AuthException(it) }
            }
            responseFor?.invoke(call)?.let { return it }
            return when {
                path.endsWith("/presence") || path.endsWith("/me") -> profile
                path.endsWith("/readiness") -> {
                    readinessProfileFailure?.let { throw AuthException(it, retryAfterMillis = readinessRetryAfterMillis) }
                    """{"profile":$profile,"activeVehicle":$readinessVehicle,"activeBooking":${if (hasActive) activeBody else "null"}}"""
                }
                path.endsWith("/vehicles") -> assignments
                path.endsWith("/active-vehicle") -> car
                path.endsWith("/active-booking") -> if (hasActive) activeBody
                    else throw AuthException(Failure.NOT_FOUND, activeBookingAbsent = true)
                path.endsWith("/customer-contact") -> contactBody ?: throw AuthException(Failure.NOT_FOUND)
                path.contains("/bookings/") && path.endsWith("/location") -> {
                    val observed = kotlinx.serialization.json.Json.parseToJsonElement(body!!).let {
                        (it as kotlinx.serialization.json.JsonObject).getValue("observedAt").toString().trim('"')
                    }
                    val stamp = Instant.parse(observed)
                    """{"observedAt":"$stamp","receivedAt":"$stamp","expiresAt":"${stamp.plusSeconds(45)}"}"""
                }
                // Like the server: history knows a booking only once it has ended.
                path.contains("/bookings/history/") -> historyBody ?: throw AuthException(Failure.NOT_FOUND)
                path.contains("/bookings/") -> lifecycleBody
                path.endsWith("/accept") -> acceptance
                path.endsWith("/decline") -> offer("DECLINED")
                path.endsWith("/offers") -> page(query!!.page, query.size, status)
                path.endsWith("/location") -> {
                    val observed = kotlinx.serialization.json.Json.parseToJsonElement(body!!).let {
                        (it as kotlinx.serialization.json.JsonObject).getValue("observedAt").toString().trim('"')
                    }
                    val stamp = Instant.parse(observed)
                    """{"driverId":"$driver","observedAt":"$stamp","receivedAt":"$stamp","expiresAt":"${stamp.plusSeconds(30)}"}"""
                }
                else -> offerResponse ?: offer(status)
            }
        }
    }
    suspend fun repository(api: Api = Api()): Pair<DriverRepository, Api> {
        val dispatcher = currentCoroutineContext()[ContinuationInterceptor] as CoroutineDispatcher
        val auth = AuthRepository(api, RefreshStore(), dispatcher)
        auth.login("synthetic@example.test", "synthetic")
        return DriverRepository(auth, api.identity, auth.state.value.epoch) to api
    }
}
