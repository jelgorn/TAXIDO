package eu.taxido.customer.feature.authentication

import java.net.URI

object PasswordResetLink {
    fun token(value: String, host: String): String? = try {
        val uri = URI(value)
        if (uri.scheme != "https" || uri.host != host || uri.port != -1 || uri.rawUserInfo != null
            || uri.rawPath != "/nove-heslo" || uri.rawQuery != null) null
        else uri.rawFragment?.takeIf { it.startsWith("token=") }?.removePrefix("token=")?.takeIf(AccountValidation::resetToken)
    } catch (_: Exception) { null }
}
