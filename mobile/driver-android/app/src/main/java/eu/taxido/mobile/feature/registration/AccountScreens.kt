package eu.taxido.mobile.feature.registration

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.*
import kotlinx.coroutines.launch

/** The e-mail comes first; its owner proves it with the code before a password can be set. */
@Composable
fun CreateAccountScreen(account: RegistrationAccount, back: () -> Unit, modifier: Modifier = Modifier) {
    var email by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler(onBack = back)
    fun submit() {
        if (busy) return
        error = if (validEmail(email)) null else "Zadajte platný e-mail, napríklad vas@email.sk."
        failure = null
        if (error != null) return
        busy = true
        scope.launch {
            try { account.start(email) }
            catch (failed: AuthException) { failure = accountError(failed) }
            finally { busy = false }
        }
    }
    StepScreen("Vytvorenie účtu", "Poslať overovací kód", ::submit, modifier, back = back, step = 1, loading = busy) {
        Field("E-mail", email, { email = it }, error, KeyboardType.Email, last = true, enabled = !busy)
        (failure ?: account.notice)?.let { DriverFeedback("server", it) }
    }
}

@Composable
fun VerifyEmailScreen(email: String, account: RegistrationAccount, back: () -> Unit, modifier: Modifier = Modifier) {
    var code by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var sent by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler(onBack = back)
    fun send(verify: Boolean) {
        if (busy) return
        if (verify && !code.matches(Regex("[0-9]{6}"))) { error = "Zadajte 6-miestny kód z e-mailu."; return }
        busy = true; error = null; sent = null
        scope.launch {
            try {
                if (verify) account.verify(code)
                else { account.resend(); sent = "Ak je overenie možné, poslali sme nový kód." }
            } catch (failed: AuthException) {
                error = if (failed.failure == Failure.BAD_REQUEST) "Kód nie je správny alebo už neplatí." else accountError(failed)
            } finally { busy = false }
        }
    }
    StepScreen("Overte svoj e-mail", "Overiť", { send(true) }, modifier, back = back, step = 1, loading = busy) {
        DriverText("Na adresu $email sme poslali 6-miestny kód, alebo správu, že účet s ňou už existuje.",
            15, color = DriverStyle.muted)
        Field("Overovací kód", code, { code = it.filter(Char::isDigit).take(6) }, error, KeyboardType.NumberPassword, last = true, enabled = !busy)
        DriverTextButton("Poslať nový kód", { send(false) }, color = DriverStyle.accent, enabled = !busy)
        sent?.let { DriverText(it, 14, color = DriverStyle.muted) } ?: account.notice?.let { DriverFeedback("server", it) }
    }
}

/** The last step creates the account and signs in. Name, phone and terms follow in the driver registration. */
@Composable
fun SetPasswordScreen(email: String, busy: Boolean, failure: String?, onPassword: (String) -> Unit, back: () -> Unit,
    modifier: Modifier = Modifier) {
    var password by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    var errors by remember { mutableStateOf(emptyMap<String, String>()) }
    BackHandler(onBack = { if (!busy) back() })
    StepScreen("Nastavte si heslo", "Vytvoriť účet", {
        errors = buildMap {
            if (password.length !in 12..128 || password.isBlank()) put("password", "Heslo musí mať aspoň 12 znakov.")
            if (repeated != password) put("repeated", "Heslá sa nezhodujú.")
        }
        if (errors.isEmpty() && !busy) onPassword(password)
    }, modifier, back = back.takeIf { !busy }, step = 1, loading = busy) {
        DriverText("Adresa $email je overená.", 15, color = DriverStyle.muted)
        Field("Heslo", password, { password = it }, errors["password"], KeyboardType.Password, password = true, enabled = !busy)
        Field("Potvrdenie hesla", repeated, { repeated = it }, errors["repeated"], KeyboardType.Password, last = true,
            password = true, enabled = !busy)
        failure?.let { DriverFeedback("server", it) }
    }
}

private fun accountError(error: AuthException) =
    if (error.failure == Failure.RATE_LIMITED) rateLimitedText(error.retryAfterMillis) else registrationError(error.failure)

/** The existing password reset: the e-mail carries a link that sets the new password. */
@Composable
fun RecoverPasswordScreen(initialEmail: String, post: AnonymousPost, back: () -> Unit, modifier: Modifier = Modifier) {
    var email by rememberSaveable { mutableStateOf(initialEmail) }
    var error by remember { mutableStateOf<String?>(null) }
    var sent by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler(onBack = back)
    StepScreen("Obnova hesla", if (sent) "Späť na prihlásenie" else "Poslať odkaz", {
        if (sent) back()
        else if (!validEmail(email)) error = "Zadajte platný e-mail."
        else if (!busy) {
            busy = true; error = null
            scope.launch {
                try { post("/api/v1/auth/password-reset/request", emailBody(email)); sent = true }
                catch (failed: AuthException) { error = registrationError(failed.failure) }
                finally { busy = false }
            }
        }
    }, modifier, back = back, loading = busy) {
        if (sent) DriverText("Ak k adrese existuje účet, poslali sme odkaz na nastavenie nového hesla.", 15)
        else Field("E-mail", email, { email = it }, error, KeyboardType.Email, last = true, enabled = !busy)
    }
}
