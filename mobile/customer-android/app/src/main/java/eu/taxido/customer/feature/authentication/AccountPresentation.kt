package eu.taxido.customer.feature.authentication

import eu.taxido.customer.R
import eu.taxido.customer.core.auth.SessionState
import eu.taxido.customer.core.auth.LogoutResult

fun AccountPage.title() = when (this) {
    AccountPage.LOGIN -> R.string.auth_login
    AccountPage.REGISTER -> R.string.auth_register_title
    AccountPage.VERIFY -> R.string.auth_verify_title
    AccountPage.FINISH -> R.string.auth_verified_title
    AccountPage.RESET_REQUEST -> R.string.auth_reset_title
    AccountPage.RESET_SENT -> R.string.auth_reset_sent_title
    AccountPage.RESET_CONFIRM -> R.string.auth_new_password_title
    AccountPage.RESET_SUCCESS -> R.string.auth_reset_success_title
}
fun AccountPage.supporting() = when (this) {
    AccountPage.LOGIN, AccountPage.REGISTER -> R.string.auth_empty
    AccountPage.VERIFY -> R.string.auth_verify_description
    AccountPage.FINISH -> R.string.auth_verified_description
    AccountPage.RESET_REQUEST -> R.string.auth_reset_description
    AccountPage.RESET_SENT -> R.string.auth_reset_sent_description
    AccountPage.RESET_CONFIRM -> R.string.auth_new_password_description
    AccountPage.RESET_SUCCESS -> R.string.auth_reset_success_description
}
fun AccountPage.action() = when (this) {
    AccountPage.LOGIN, AccountPage.RESET_SUCCESS -> R.string.auth_sign_in
    AccountPage.REGISTER -> R.string.auth_register
    AccountPage.VERIFY -> R.string.auth_verify
    AccountPage.FINISH -> R.string.auth_create_account
    AccountPage.RESET_REQUEST -> R.string.auth_send_link
    AccountPage.RESET_SENT -> R.string.auth_open_mail
    AccountPage.RESET_CONFIRM -> R.string.auth_save_password
}
/** The one text of the action while it runs; null where the action does not wait. */
fun AccountPage.progress(): Int? = when (this) {
    AccountPage.LOGIN -> R.string.auth_progress_sign_in
    AccountPage.REGISTER -> R.string.auth_progress_code
    AccountPage.VERIFY -> R.string.auth_progress_verify
    AccountPage.FINISH -> R.string.auth_progress_register
    AccountPage.RESET_REQUEST -> R.string.auth_progress_link
    AccountPage.RESET_CONFIRM -> R.string.auth_progress_password
    AccountPage.RESET_SENT, AccountPage.RESET_SUCCESS -> null
}
fun AccountForm.enabled(session: SessionState) = !busy && !session.busy
fun AccountForm.previousPage(): AccountPage? = if (busy || page == AccountPage.LOGIN) null else AccountPage.LOGIN
fun AccountForm.inputErrors(): Map<String, Int> = buildMap {
    if (page in setOf(AccountPage.LOGIN, AccountPage.REGISTER, AccountPage.VERIFY, AccountPage.RESET_REQUEST)
        && !AccountValidation.email(email.trim())) put("email", R.string.auth_email_error)
    if (page in setOf(AccountPage.LOGIN, AccountPage.FINISH, AccountPage.RESET_CONFIRM) &&
        !AccountValidation.password(password, page != AccountPage.LOGIN)) put("password",
        if (page == AccountPage.LOGIN) R.string.auth_current_password_error else R.string.auth_password_error)
    if (page == AccountPage.VERIFY && !AccountValidation.code(code)) put("code", R.string.auth_code_error)
    if (page == AccountPage.RESET_CONFIRM) {
        if (!AccountValidation.resetToken(token)) put("token", R.string.auth_invalid_link)
        if (confirmation != password || confirmation.isEmpty()) put("confirmation", R.string.auth_confirmation_error)
    }
}
/** Field errors to show: those of the last submit plus filled fields in [left], which the user has finished editing. */
fun AccountForm.visibleErrors(left: Set<String>): Map<String, Int> = inputErrors().filterKeys { it in left && when (it) {
    "email" -> email; "password" -> password; "confirmation" -> confirmation; "code" -> code; else -> ""
}.isNotEmpty() } + errors
fun LogoutResult.message() = when (this) {
    LogoutResult.CONFIRMED -> "Odhlásenie je potvrdené."
    LogoutResult.CREDENTIAL_REJECTED -> "Prihlásenie už nie je platné."
    LogoutResult.LOCAL_ONLY -> "V tomto zariadení ste odhlásení. Úplné odhlásenie zo služby nebolo potvrdené."
}
