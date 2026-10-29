package eu.taxido.customer.feature.authentication

import eu.taxido.customer.core.auth.SessionState
import eu.taxido.customer.core.auth.LogoutResult

fun AccountPage.title() = when (this) {
    AccountPage.LOGIN -> "Vitajte v TAXIDO"
    AccountPage.REGISTER -> "Vytvorte si účet"
    AccountPage.VERIFY -> "Overte svoj e-mail"
    AccountPage.RESET_REQUEST -> "Obnovte si heslo"
    AccountPage.RESET_CONFIRM -> "Nastavte nové heslo"
}
fun AccountPage.supporting() = when (this) {
    AccountPage.LOGIN -> "Prihláste sa a pripravte si cestu."
    AccountPage.REGISTER -> "Začnite e-mailom a heslom. Ďalším krokom je overenie e-mailu."
    AccountPage.VERIFY -> "Vložte šesťmiestny kód z doručenej správy."
    AccountPage.RESET_REQUEST -> "Ak je obnova účtu dostupná, pošleme vám jednorazový token e-mailom."
    AccountPage.RESET_CONFIRM -> "Vložte jednorazový token z e-mailu a zvoľte nové heslo."
}
fun AccountPage.action() = when (this) {
    AccountPage.LOGIN -> "Prihlásiť sa"
    AccountPage.REGISTER -> "Zaregistrovať sa"
    AccountPage.VERIFY -> "Overiť e-mail"
    AccountPage.RESET_REQUEST -> "Odoslať obnovu hesla"
    AccountPage.RESET_CONFIRM -> "Zmeniť heslo"
}
fun AccountForm.enabled(session: SessionState) = !busy && !session.busy
fun AccountForm.previousPage(): AccountPage? = if (!busy && page != AccountPage.LOGIN) AccountPage.LOGIN else null

/** Errors use the existing wire validation, including UTF-16 length. */
fun AccountForm.inputErrors(): Map<String, String> = buildMap {
    if (page != AccountPage.RESET_CONFIRM && !AccountValidation.email(email.trim())) put("email", "Zadajte platný e-mail.")
    if (page in setOf(AccountPage.LOGIN, AccountPage.REGISTER, AccountPage.RESET_CONFIRM) &&
        !AccountValidation.password(password, page != AccountPage.LOGIN)) put("password",
        if (page == AccountPage.LOGIN) "Zadajte heslo (najviac 128 znakov)." else "Heslo musí mať 12–128 znakov.")
    if (page == AccountPage.VERIFY && !AccountValidation.code(code)) put("code", "Vložte presne 6 číslic od 0 do 9.")
    if (page == AccountPage.RESET_CONFIRM && !AccountValidation.resetToken(token)) put("token", "Vložte celý 43-znakový token z e-mailu.")
}
fun LogoutResult.message() = when (this) {
    LogoutResult.CONFIRMED -> "Server potvrdil odhlásenie."
    LogoutResult.CREDENTIAL_REJECTED -> "Relácia už nie je platná."
    LogoutResult.LOCAL_ONLY -> "Lokálna relácia bola odstránená. Serverové odhlásenie nebolo potvrdené."
}
