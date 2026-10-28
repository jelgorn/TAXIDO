package eu.taxido.mobile.feature.login

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import eu.taxido.mobile.core.auth.LogoutResult
import eu.taxido.mobile.core.auth.SessionState
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.network.Failure

@Composable
fun LoginScreen(state: SessionState, onLogin: (String, String) -> Unit) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") } // Never SavedStateHandle/rememberSaveable.
    var visible by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val submit = {
        invalid = email.trim().let { it.length !in 3..254 || !Regex("[!-~]+@[!-~]+\\.[!-~]+").matches(it) } || password.isBlank() || password.length > 128
        if (!invalid && !state.busy) {
            val submittedPassword = password
            password = ""
            focus.clearFocus()
            onLogin(email.trim(), submittedPassword)
        }
    }
    Text("Prihlásenie")
    if (state.status == SessionStatus.SESSION_EXPIRED) Text("Session sa nedá bezpečne obnoviť. Prihláste sa znova.")
    state.logoutResult?.let { result -> Text(when (result) {
        LogoutResult.CONFIRMED -> "Server potvrdil odhlásenie."
        LogoutResult.CREDENTIAL_REJECTED -> "Server prihlasovací údaj už neakceptuje. Lokálna session bola vymazaná."
        LogoutResult.LOCAL_ONLY -> "Lokálne prihlásenie bolo vymazané. Serverová revokácia nebola potvrdená."
    }) }
    OutlinedTextField(value = email, onValueChange = { email = it }, label = { Text("E-mail") },
        singleLine = true, enabled = !state.busy, modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.EmailAddress },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next))
    OutlinedTextField(value = password, onValueChange = { password = it }, label = { Text("Heslo") },
        singleLine = true, enabled = !state.busy, modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }))
    TextButton(onClick = { visible = !visible }) { Text(if (visible) "Skryť heslo" else "Zobraziť heslo") }
    if (invalid) Text("Zadajte platný e-mail a heslo (najviac 128 znakov).", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    state.failure?.let { failure -> Text(when (failure) {
        Failure.UNAUTHORIZED -> if (state.status == SessionStatus.SESSION_EXPIRED) "Platnosť session skončila." else "Nesprávny e-mail alebo heslo."
        Failure.RATE_LIMITED -> "Príliš veľa pokusov. Skúste to neskôr."
        Failure.UNAVAILABLE -> "Server je dočasne nedostupný."
        Failure.NETWORK -> "Pripojenie zlyhalo. Skontrolujte sieť a skúste to znova."
        Failure.FORBIDDEN -> "Prístup bol zamietnutý."
        Failure.STORAGE -> "Zabezpečené úložisko nie je dostupné. Prihláste sa znova."
        else -> "Požiadavku sa nepodarilo bezpečne dokončiť."
    }, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    Button(onClick = { submit() }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Prihlásiť sa") }
    if (state.busy) CircularProgressIndicator()
}
