package eu.taxido.mobile.feature.login

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.*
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

private const val INVALID_EMAIL = "Zadajte platný e-mail, napríklad vas@email.sk."

@Composable
fun LoginScreen(state: SessionState, onLogin: (String,String) -> Unit,
    modifier: Modifier = Modifier, initialRegistration: Boolean = false) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val passwordFocus = remember { FocusRequester() }
    var registration by remember { mutableStateOf(initialRegistration) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var emailError by remember { mutableStateOf<String?>(null) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    val emailFocus = remember { FocusRequester() }
    fun validEmail() = email.trim().let { it.length in 3..254 && Regex("[!-~]+@[!-~]+\\.[!-~]+").matches(it) }
    val submit = {
        if (!state.busy) {
            emailError = if (validEmail()) null else if (email.isBlank()) "Zadajte e-mail." else INVALID_EMAIL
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
    BackHandler(registration) { registration = false; password = "" }
    BoxWithConstraints(modifier.fillMaxSize().background(DriverStyle.background)) {
        if (registration) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
                DriverIconButton(DriverIcons.back, "Späť na prihlásenie", { registration=false;password="" })
                Spacer(Modifier.height(24.dp))
                DriverHeading("Registrácia vodiča",22,heavy=true)
                Spacer(Modifier.height(16.dp))
                DriverText("Registráciu vodiča zabezpečuje správca. Prijímanie jázd vyžaduje schválenie účtu.",15,color=DriverStyle.muted)
            }
            return@BoxWithConstraints
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
            .padding(start = 20.dp,end = 20.dp,top = 24.dp,bottom = 32.dp),verticalArrangement = Arrangement.SpaceBetween) {
            Column {
                Spacer(Modifier.height(20.dp)); DriverBrand(); Spacer(Modifier.height(40.dp))
                DriverHeading("Prihlásenie vodiča",22,heavy = true); Spacer(Modifier.height(24.dp))
                DriverTextField("E-mail", email, { email = it; emailError = null }, placeholder = "vas@email.sk", enabled = !state.busy,
                    keyboardType = KeyboardType.Email, imeAction = ImeAction.Next, keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }),
                    error = emailError ?: rejected, showError = emailError != null, focusRequester = emailFocus,
                    onBlur = { if (email.isNotBlank() && !validEmail()) emailError = INVALID_EMAIL })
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
                state.failure?.takeIf { it != Failure.UNAUTHORIZED }?.let { failure ->
                    Spacer(Modifier.height(20.dp))
                    DriverFeedback(if (failure == Failure.NETWORK) "connection" else "server", when (failure) {
                        Failure.NETWORK -> "Pripojenie zlyhalo. Skontrolujte sieť a skúste to znova."
                        Failure.UNAVAILABLE -> "Služba je dočasne nedostupná. Skúste to o chvíľu."
                        Failure.STORAGE -> "Prihlásenie sa nepodarilo bezpečne uložiť. Skúste to znova."
                        Failure.RATE_LIMITED -> "Príliš veľa pokusov. Skúste to neskôr."
                        else -> "Prihlásenie sa nepodarilo dokončiť. Skúste to znova."
                    })
                }
                Spacer(Modifier.height(28.dp))
                DriverButton(if(state.busy) "Overujeme účet…" else "Prihlásiť sa",submit,enabled = !state.busy,loading = state.busy)
                if(state.status != SessionStatus.SESSION_EXPIRED) { Spacer(Modifier.height(12.dp)); DriverTextButton("Zaregistrovať sa",{registration=true;password=""},Modifier.fillMaxWidth(),DriverStyle.accent) }
            }

        }
    }
}

@Composable
fun RegistrationResultScreen(back: () -> Unit) {
    Column(Modifier.fillMaxSize().background(DriverStyle.background).padding(start=20.dp,end=20.dp,top=24.dp,bottom=24.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) { DriverIconButton(DriverIcons.back,"Späť na prihlásenie",back); DriverText("TAXIDO Driver",15,color=DriverStyle.muted) }
        Spacer(Modifier.height(28.dp))
        Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
            Column(Modifier.fillMaxWidth().padding(top=48.dp,bottom=24.dp)) {
                Box(Modifier.size(48.dp).background(DriverStyle.palette.warningSurface,androidx.compose.foundation.shape.CircleShape),contentAlignment=Alignment.Center) { DriverIcon(DriverIcons.confirmed,28,DriverStyle.palette.warning) }
                Spacer(Modifier.height(20.dp)); DriverHeading("Účet čaká na schválenie",24,heavy=true)
                Spacer(Modifier.height(12.dp)); DriverText("Po schválení účtu budete môcť prijímať jazdy.",16,color=DriverStyle.muted,height=1.5f)
                Spacer(Modifier.height(28.dp)); DriverButton("Späť na prihlásenie",back)
            }
        }
    }
}
