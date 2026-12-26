package eu.taxido.mobile.core.network

import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.model.Tokens

enum class Failure { BAD_REQUEST, UNAUTHORIZED, FORBIDDEN, NOT_FOUND, CONFLICT, UNPROCESSABLE, RATE_LIMITED, UNAVAILABLE, NETWORK, PROTOCOL, STORAGE, STALE }

/** No arbitrary query names or encoded URL fragments cross the mobile boundary. */
data class OfferQuery(val page: Int, val size: Int = 20, val date: java.time.LocalDate? = null, val from: java.time.LocalDate? = null) {
    init { require(page in 0..10000 && size in 1..100 && (date == null || page == 0 && date.year in 2000..9999) &&
        (from == null || date != null && !from.isAfter(date) && from.year in 2000..9999)) }
    /** A [date] selects one accounting day of the earnings summary, [from] the days before it; never combined with paging. */
    fun validate(method: String, path: String) {
        if (date != null) return require(method == "GET" && path == "/api/v1/drivers/me/earnings/sandbox/summary")
        require(method == "GET" && path in setOf("/api/v1/drivers/me/offers", "/api/v1/drivers/me/earnings",
            "/api/v1/drivers/me/bookings/history", "/api/v1/drivers/me/earnings/sandbox"))
    }
}

enum class TrackingConflict { EXPIRED, OUT_OF_ORDER }

class AuthException(val failure: Failure, internal val activeBookingAbsent: Boolean = false, val retryAfterMillis: Long = 0,
    internal val trackingConflict: TrackingConflict? = null, internal val dispatchLocationStale: Boolean = false,
    internal val arrivalRejectionCode: String? = null,
    /** True only when not a single byte of the request left the device. */
    val unsent: Boolean = false) : Exception(failure.name)

sealed class DriverRealtimeRequest(val path: String, val cursor: String?) {
    object Snapshot : DriverRealtimeRequest("active-v2/snapshot", null)
    class Proof(id: java.util.UUID, cursor: String) : DriverRealtimeRequest("active-v2/events/$id", cursor)
    class Receipt(offer: java.util.UUID, event: java.util.UUID, cursor: String) :
        DriverRealtimeRequest("offers/$offer/receipts/$event", cursor)
}

interface AuthApi {
    suspend fun login(email: String, password: String, epoch: Long): Tokens
    /** Creates the account of a proven address and signs in. */
    suspend fun completeRegistration(token: String, completionToken: String, email: String, password: String, epoch: Long): Tokens =
        throw AuthException(Failure.PROTOCOL)
    /** [attempt] is the stored secret of this rotation. It lets this device repeat the call when the response is lost. */
    suspend fun refresh(token: String, attempt: String, epoch: Long): Tokens
    suspend fun me(access: String, epoch: Long): Identity
    suspend fun logout(refresh: String, epoch: Long)
    suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery? = null): String
    suspend fun requestChecked(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?,
        admit: () -> Unit): String {
        admit()
        return request(method, path, body, access, epoch, query)
    }
    suspend fun profileImage(access: String, epoch: Long): ByteArray = throw AuthException(Failure.PROTOCOL)
    /** Registration and recovery calls that need no session; the path is allow-listed by the transport. Returns the JSON, if there is any. */
    suspend fun anonymous(path: String, body: String, epoch: Long): String = throw AuthException(Failure.PROTOCOL)
    /** A prepared JPEG of the signed-in account's own driver registration; [progress] is 0..1. */
    suspend fun upload(path: String, jpeg: ByteArray, access: String, epoch: Long, progress: (Float) -> Unit): String =
        throw AuthException(Failure.PROTOCOL)
    suspend fun registrationImage(path: String, access: String, epoch: Long): ByteArray = throw AuthException(Failure.PROTOCOL)
    suspend fun realtime(request: DriverRealtimeRequest, access: String, epoch: Long): String =
        throw AuthException(Failure.PROTOCOL)
    suspend fun stream(cursor: String, access: String, epoch: Long, opened: () -> Unit, heartbeat: () -> Unit, frame: (DriverFrame) -> Unit): Unit =
        throw AuthException(Failure.PROTOCOL)
    fun cancelBefore(epoch: Long)
}
