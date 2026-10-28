package eu.taxido.customer.feature.authentication

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.auth.SessionState
import eu.taxido.customer.core.ui.FormField
import eu.taxido.customer.core.ui.Notice
import eu.taxido.customer.core.ui.PasswordField
import eu.taxido.customer.core.ui.Title
import eu.taxido.customer.core.ui.message
import eu.taxido.customer.feature.registration.VerificationScreen

@Composable
fun AccountScreen(form: AccountForm, session: SessionState, model: AccountViewModel) {
    val enabled = !form.busy && !session.busy
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Title(when (form.page) {
            AccountPage.LOGIN -> "Vitajte v TAXIDO"
            AccountPage.REGISTER -> "Vytvorte si účet"
            AccountPage.VERIFY -> "Overte svoj e-mail"
            AccountPage.RESET_REQUEST -> "Obnovte si heslo"
            AccountPage.RESET_CONFIRM -> "Nastavte nové heslo"
        })
        Text(when (form.page) {
            AccountPage.LOGIN -> "Váš účet a profil pre pohodlné cestovanie."
            AccountPage.REGISTER -> "Po registrácii potvrďte e-mail kódom z doručenej správy."
            AccountPage.VERIFY -> "Kód má 6 číslic a platí 10 minút od vydania."
            AccountPage.RESET_REQUEST -> "Pošleme vám e-mail s jednorazovým tokenom."
            AccountPage.RESET_CONFIRM -> "Skopírujte token z doručeného e-mailu. Nikomu ho neposielajte."
        })
        if (form.page != AccountPage.RESET_CONFIRM) FormField("E-mail", form.email, enabled, KeyboardType.Email, model::email)
        when (form.page) {
            AccountPage.LOGIN, AccountPage.REGISTER -> PasswordField("Heslo", form.password, enabled, model::password)
            AccountPage.VERIFY -> VerificationScreen(form.code, enabled, model::code, model::resend)
            AccountPage.RESET_CONFIRM -> {
                PasswordField("Token z e-mailu", form.token, enabled, model::token)
                PasswordField("Nové heslo", form.password, enabled, model::password)
            }
            else -> Unit
        }
        if (form.page in setOf(AccountPage.REGISTER, AccountPage.RESET_CONFIRM)) Text("Heslo: 12–128 znakov podľa pravidiel služby.")
        form.message?.let { Notice(it) }
        session.failure?.let { Notice(it.message()) }
        if (form.busy || session.busy) CircularProgressIndicator()
        Button(model::submit, Modifier.fillMaxWidth(), enabled = enabled) {
            Text(when (form.page) {
                AccountPage.LOGIN -> "Prihlásiť sa"
                AccountPage.REGISTER -> "Zaregistrovať sa"
                AccountPage.VERIFY -> "Overiť e-mail"
                AccountPage.RESET_REQUEST -> "Odoslať obnovu hesla"
                AccountPage.RESET_CONFIRM -> "Zmeniť heslo"
            })
        }
        if (form.page == AccountPage.LOGIN) {
            TextButton({ model.open(AccountPage.REGISTER) }, enabled = enabled) { Text("Vytvoriť účet") }
            TextButton({ model.open(AccountPage.VERIFY) }, enabled = enabled) { Text("Mám overovací kód") }
            TextButton({ model.open(AccountPage.RESET_REQUEST) }, enabled = enabled) { Text("Zabudli ste heslo?") }
        } else TextButton({ model.open(AccountPage.LOGIN) }, enabled = enabled) { Text("Späť na prihlásenie") }
    }
}
