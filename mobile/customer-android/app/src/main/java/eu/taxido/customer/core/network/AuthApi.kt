package eu.taxido.customer.core.network

import eu.taxido.customer.core.model.Identity
import eu.taxido.customer.core.model.Tokens

enum class Failure { BAD_REQUEST, UNAUTHORIZED, FORBIDDEN, NOT_FOUND, CONFLICT, UNPROCESSABLE, RATE_LIMITED, UNAVAILABLE, NETWORK, PROTOCOL, STORAGE, STALE }

class AuthException(val failure: Failure, val code: String? = null, val retryAfterMillis: Long = 0,
    /** True only when no byte of the request can have reached the server. */
    val unsent: Boolean = false) : Exception(failure.name)

interface AuthApi {
    suspend fun login(email: String, password: String, epoch: Long): Tokens
    /** [attempt] is the stored secret of this rotation. It lets this device repeat the call when the response is lost. */
    suspend fun refresh(token: String, attempt: String, epoch: Long): Tokens
    suspend fun me(access: String, epoch: Long): Identity
    suspend fun logout(refresh: String, epoch: Long)
    suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long): String
    suspend fun booking(request: BookingRequest, access: String, epoch: Long): String = throw AuthException(Failure.PROTOCOL)
    suspend fun bookingDriverImage(id: java.util.UUID, access: String, epoch: Long): ByteArray = throw AuthException(Failure.PROTOCOL)
    suspend fun payment(request: PaymentIntentRequest, access: String, epoch: Long): String = throw AuthException(Failure.PROTOCOL)
    suspend fun activeCustomerSnapshot(access: String, epoch: Long): String = throw AuthException(Failure.PROTOCOL)
    suspend fun activeCustomerChange(eventId: java.util.UUID, cursor: String, access: String, epoch: Long): String = throw AuthException(Failure.PROTOCOL)
    suspend fun customerStream(cursor: String, access: String, epoch: Long, trackingBooking: java.util.UUID? = null, opened: () -> Unit = {}, acceptFrame: (CustomerFrame) -> Unit): Unit =
        throw AuthException(Failure.PROTOCOL)
    fun cancelBefore(epoch: Long)
}

interface AccountApi {
    suspend fun correctEmail(email: String, password: String, newEmail: String, epoch: Long) { throw AuthException(Failure.PROTOCOL) }
    suspend fun register(email: String, password: String, epoch: Long)
    suspend fun verify(email: String, code: String, epoch: Long)
    suspend fun resend(email: String, epoch: Long)
    suspend fun requestReset(email: String, epoch: Long)
    suspend fun confirmReset(token: String, password: String, epoch: Long)
}
