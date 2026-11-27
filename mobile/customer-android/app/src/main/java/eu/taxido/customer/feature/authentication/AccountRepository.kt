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
    suspend fun correctEmail(email: String, password: String, replacement: String, epoch: Long) = api.correctEmail(email.trim(), password, replacement.trim(), epoch)
    suspend fun register(email: String, password: String, epoch: Long) = api.register(email.trim(), password, epoch)
    suspend fun verify(email: String, code: String, epoch: Long) = api.verify(email.trim(), code, epoch)
    suspend fun resend(email: String, epoch: Long) = api.resend(email.trim(), epoch)
    suspend fun requestReset(email: String, epoch: Long) = api.requestReset(email.trim(), epoch)
    suspend fun confirmReset(token: String, password: String, epoch: Long) = api.confirmReset(token, password, epoch)
}
