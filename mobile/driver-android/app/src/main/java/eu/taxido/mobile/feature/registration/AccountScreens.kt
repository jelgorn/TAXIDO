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

/** Sends a registration or recovery request that needs no session. */
typealias AnonymousPost = suspend (path: String, body: String) -> Unit

/** Step 1 without a session: the account together with the first registration data. */
@Composable
fun CreateAccountScreen(post: AnonymousPost, onCreated: (email: String, password: String) -> Unit,
    back: () -> Unit, modifier: Modifier = Modifier) {
    var firstName by rememberSaveable { mutableStateOf("") }
    var lastName by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var prefix by rememberSaveable { mutableStateOf("+421") }
    var number by rememberSaveable { mutableStateOf("") }
    var accepted by rememberSaveable { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    var errors by remember { mutableStateOf(emptyMap<String, String>()) }
    var failure by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val open = rememberWebPage()
    BackHandler(onBack = back)
    fun submit() {
        if (busy) return
        val phone = fullPhone(prefix, number)
        errors = buildMap {
            if (firstName.isBlank() || firstName.trim().length > 50) put("firstName", "Zadajte meno.")
            if (lastName.isBlank() || lastName.trim().length > 49) put("lastName", "Zadajte priezvisko.")
            if (!validEmail(email)) put("email", "Zadajte platný e-mail, napríklad vas@email.sk.")
            if (phone == null) put("phone", "Zadajte platné telefónne číslo.")
            if (password.length !in 12..128) put("password", "Heslo musí mať aspoň 12 znakov.")
            if (repeated != password) put("repeated", "Heslá sa nezhodujú.")
            if (!accepted) put("terms", "Bez súhlasu s podmienkami účet nevytvoríme.")
        }
        failure = null
        if (errors.isNotEmpty() || phone == null) return
        busy = true
        scope.launch {
            try {
                post("/api/v1/driver-registration/account", accountBody(email, password, firstName, lastName, phone))
                onCreated(email.trim(), password)
            } catch (error: AuthException) { failure = registrationError(error.failure) }
            finally { busy = false }
        }
    }
    StepScreen("Vytvorenie účtu", "Vytvoriť účet", ::submit, modifier, back = back, step = 1, loading = busy) {
        Field("Meno", firstName, { firstName = it }, errors["firstName"], enabled = !busy)
        Field("Priezvisko", lastName, { lastName = it }, errors["lastName"], enabled = !busy)
        Field("E-mail", email, { email = it }, errors["email"], KeyboardType.Email, enabled = !busy)
        PhoneFields(prefix, number, { prefix = it }, { number = it }, errors["phone"], !busy)
        Field("Heslo", password, { password = it }, errors["password"], KeyboardType.Password, password = true, enabled = !busy)
        Field("Potvrdenie hesla", repeated, { repeated = it }, errors["repeated"], KeyboardType.Password, last = true,
            password = true, enabled = !busy)
        TermsAcceptance(accepted, { accepted = it }, errors["terms"], open, !busy)
        failure?.let { DriverFeedback("server", it) }
    }
}

/** The existing e-mail verification by code. */
@Composable
fun VerifyEmailScreen(email: String, post: AnonymousPost, onVerified: () -> Unit, back: () -> Unit, modifier: Modifier = Modifier) {
    var code by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BackHandler(onBack = back)
    fun send(verify: Boolean) {
        if (busy) return
        if (verify && !code.matches(Regex("[0-9]{6}"))) { error = "Zadajte 6-miestny kód z e-mailu."; return }
        busy = true; error = null; notice = null
        scope.launch {
            try {
                if (verify) {
                    post("/api/v1/auth/verify-email", codeBody(email, code))
                    onVerified()
                } else {
                    post("/api/v1/auth/verification/resend", emailBody(email))
                    notice = "Ak je overenie možné, poslali sme nový kód."
                }
            } catch (failed: AuthException) {
                error = if (failed.failure == Failure.BAD_REQUEST) "Kód nie je správny alebo už neplatí." else registrationError(failed.failure)
            } finally { busy = false }
        }
    }
    StepScreen("Overte svoj e-mail", "Overiť", { send(true) }, modifier, back = back, step = 1, loading = busy) {
        DriverText("Na adresu $email sme poslali 6-miestny kód. Ak už účet existuje, prihláste sa alebo si obnovte heslo.",
            15, color = DriverStyle.muted)
        Field("Overovací kód", code, { code = it.filter(Char::isDigit).take(6) }, error, KeyboardType.NumberPassword, last = true, enabled = !busy)
        DriverTextButton("Poslať nový kód", { send(false) }, color = DriverStyle.accent, enabled = !busy)
        notice?.let { DriverText(it, 14, color = DriverStyle.muted) }
    }
}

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
