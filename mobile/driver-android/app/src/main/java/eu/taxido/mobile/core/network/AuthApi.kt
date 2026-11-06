package eu.taxido.mobile.core.network

import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.model.Tokens

enum class Failure { BAD_REQUEST, UNAUTHORIZED, FORBIDDEN, NOT_FOUND, CONFLICT, UNPROCESSABLE, RATE_LIMITED, UNAVAILABLE, NETWORK, PROTOCOL, STORAGE, STALE }

/** No arbitrary query names or encoded URL fragments cross the mobile boundary. */
data class OfferQuery(val page: Int, val size: Int = 20) {
    init { require(page in 0..10000 && size in 1..100) }
    fun validate(method: String, path: String) {
        require(method == "GET" && (path == "/api/v1/drivers/me/offers" || path == "/api/v1/drivers/me/earnings"))
    }
}

class AuthException(val failure: Failure) : Exception(failure.name)

interface AuthApi {
    suspend fun login(email: String, password: String, epoch: Long): Tokens
    suspend fun refresh(token: String, epoch: Long): Tokens
    suspend fun me(access: String, epoch: Long): Identity
    suspend fun logout(refresh: String, epoch: Long)
    suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery? = null): String
    fun cancelBefore(epoch: Long)
}
