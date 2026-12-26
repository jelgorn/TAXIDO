package eu.taxido.customer.feature.authentication

import eu.taxido.customer.core.network.AccountApi

object AccountValidation {
    fun email(value: String) = value.length <= 254 && Regex("[!-~]+@[!-~]+\\.[!-~]+").matches(value)
    // Jakarta @Size on Java String counts UTF-16 code units, as Kotlin String.length does.
    fun password(value: String, registration: Boolean) = value.any { !Character.isWhitespace(it) } && value.length in (if (registration) 12 else 1)..128
    fun code(value: String) = Regex("[0-9]{6}").matches(value)
    fun resetToken(value: String) = Regex("[A-Za-z0-9_-]{43}").matches(value)
}

class AccountRepository(private val api: AccountApi) {
    suspend fun startRegistration(email: String, epoch: Long) = api.startRegistration(email.trim(), epoch)
    suspend fun verify(registration: PendingRegistration, code: String, epoch: Long) = api.verify(registration.token, registration.email, code, epoch)
    suspend fun resend(registration: PendingRegistration, epoch: Long) = api.resend(registration.token, registration.email, epoch)
    suspend fun requestReset(email: String, epoch: Long) = api.requestReset(email.trim(), epoch)
    suspend fun confirmReset(token: String, password: String, epoch: Long) = api.confirmReset(token, password, epoch)
}
