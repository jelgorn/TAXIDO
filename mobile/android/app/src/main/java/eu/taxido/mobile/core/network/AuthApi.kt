package eu.taxido.mobile.core.network

import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.model.Tokens

enum class Failure { BAD_REQUEST, UNAUTHORIZED, FORBIDDEN, CONFLICT, RATE_LIMITED, UNAVAILABLE, NETWORK, PROTOCOL, STORAGE, STALE }

class AuthException(val failure: Failure) : Exception(failure.name)

interface AuthApi {
    suspend fun login(email: String, password: String, epoch: Long): Tokens
    suspend fun refresh(token: String, epoch: Long): Tokens
    suspend fun me(access: String, epoch: Long): Identity
    suspend fun logout(refresh: String, epoch: Long)
    suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long): String
    fun cancelBefore(epoch: Long)
}
