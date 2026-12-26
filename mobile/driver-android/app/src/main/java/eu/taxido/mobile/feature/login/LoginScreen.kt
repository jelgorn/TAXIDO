package eu.taxido.mobile.feature.login

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.auth.*
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.registration.*

private const val INVALID_EMAIL = "Zadajte platný e-mail, napríklad vas@email.sk."

@Composable
fun LoginScreen(state: SessionState, onLogin: (String,String) -> Unit,
    modifier: Modifier = Modifier, initialRegistration: Boolean = false,
    post: AnonymousPost = { _, _ -> }, pendingEmail: String? = null, pendingPassword: String? = null,
    onRegistered: (String, String) -> Unit = { _, _ -> }, onVerificationClosed: () -> Unit = {}) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val passwordFocus = remember { FocusRequester() }
    // A login refused only because the e-mail is not verified continues with the code.
    val unverified = state.failure == Failure.FORBIDDEN && pendingEmail != null && !state.busy
    var registration by rememberSaveable { mutableStateOf(initialRegistration) }
    var verifying by rememberSaveable { mutableStateOf(false) }
    var recovering by rememberSaveable { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var emailError by remember { mutableStateOf<String?>(null) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    val emailFocus = remember { FocusRequester() }
    val submit = {
        if (!state.busy) {
            emailError = if (validEmail(email)) null else if (email.isBlank()) "Zadajte e-mail." else INVALID_EMAIL
            passwordError = if (password.isBlank()) "Zadajte heslo." else if (password.length > 128) "Heslo je príliš dlhé." else null
            when {
                emailError != null -> emailFocus.requestFocus()
                passwordError != null -> passwordFocus.requestFocus()
                else -> { val submitted = password; password = ""; focus.clearFocus(); onLogin(email.trim(), submitted) }
            }
        }
    }
    // The server never says which of the two is wrong, so both fields are marked and the text is shown once.
    val rejected = "Nesprávny e-mail alebo heslo.".takeIf { state.failure == Failure.UNAUTHORIZED && !state.busy }
    if ((unverified || verifying) && pendingEmail != null) {
        VerifyEmailScreen(pendingEmail, post, onVerified = {
            verifying = false
            if (pendingPassword != null) onLogin(pendingEmail, pendingPassword) else onVerificationClosed()
        }, back = { verifying = false; onVerificationClosed() }, modifier = modifier)
        return
    }
    if (registration) {
        CreateAccountScreen(post, onCreated = { address, secret -> registration = false; verifying = true; onRegistered(address, secret) },
            back = { registration = false; password = "" }, modifier = modifier)
        return
    }
    if (recovering) {
        RecoverPasswordScreen(email, post, back = { recovering = false }, modifier = modifier)
        return
    }
    BoxWithConstraints(modifier.fillMaxSize().background(DriverStyle.background)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
            .padding(start = 20.dp,end = 20.dp,top = 24.dp,bottom = 32.dp),verticalArrangement = Arrangement.SpaceBetween) {
            Column {
                Spacer(Modifier.height(20.dp)); DriverBrand(); Spacer(Modifier.height(40.dp))
                DriverHeading("Prihlásenie vodiča",22,heavy = true); Spacer(Modifier.height(24.dp))
                DriverTextField("E-mail", email, { email = it; emailError = null }, placeholder = "vas@email.sk", enabled = !state.busy,
                    keyboardType = KeyboardType.Email, imeAction = ImeAction.Next, keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }),
                    error = emailError ?: rejected, showError = emailError != null, focusRequester = emailFocus,
                    onBlur = { if (email.isNotBlank() && !validEmail(email)) emailError = INVALID_EMAIL })
                Spacer(Modifier.height(20.dp))
                DriverTextField("Heslo", password, { password = it; passwordError = null }, placeholder = "Zadajte heslo", password = true, enabled = !state.busy,
                    keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, keyboardActions = KeyboardActions(onDone = { submit() }),
                    error = passwordError ?: rejected, showError = true, focusRequester = passwordFocus)
                state.logoutResult?.let { result ->
                    Spacer(Modifier.height(20.dp))
                    DriverText(when (result) {
                        LogoutResult.CONFIRMED -> "Odhlásenie prebehlo úspešne."
                        LogoutResult.CREDENTIAL_REJECTED -> "Prihlásenie už neplatí. Účet bol z tohto zariadenia odhlásený."
                        LogoutResult.LOCAL_ONLY -> "Toto zariadenie je odhlásené. Odhlásenie účtu sa nepodarilo potvrdiť."
                    }, 14, color = DriverStyle.muted)
                }
                state.failure?.takeIf { it != Failure.UNAUTHORIZED && !unverified }?.let { failure ->
                    Spacer(Modifier.height(20.dp))
                    DriverFeedback(if (failure == Failure.NETWORK) "connection" else "server", when (failure) {
                        Failure.NETWORK -> "Pripojenie zlyhalo. Skontrolujte sieť a skúste to znova."
                        Failure.UNAVAILABLE -> "Služba je dočasne nedostupná. Skúste to o chvíľu."
                        Failure.STORAGE -> "Prihlásenie sa nepodarilo bezpečne uložiť. Skúste to znova."
                        Failure.RATE_LIMITED -> rateLimitedText(state.retryAfterMillis) + " Ak ste heslo zabudli, obnovte si ho."
                        else -> "Prihlásenie sa nepodarilo dokončiť. Skúste to znova."
                    })
                }
                Spacer(Modifier.height(28.dp))
                DriverButton(if(state.busy) "Overujeme účet…" else "Prihlásiť sa",submit,enabled = !state.busy,loading = state.busy)
                if(state.status != SessionStatus.SESSION_EXPIRED) {
                    Spacer(Modifier.height(12.dp)); DriverTextButton("Zabudli ste heslo?",{recovering=true;password=""},Modifier.fillMaxWidth(),enabled=!state.busy)
                    DriverTextButton("Zaregistrovať sa",{registration=true;password=""},Modifier.fillMaxWidth(),DriverStyle.accent, enabled=!state.busy)
                }
                Spacer(Modifier.height(24.dp)); SupportContact()
            }

        }
    }
}

