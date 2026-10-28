package eu.taxido.customer.feature.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.ui.FormField
import eu.taxido.customer.core.ui.Notice
import eu.taxido.customer.core.ui.Title

@Composable
fun ProfileScreen(state: ProfileState, model: ProfileViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Title(if (state.loaded && state.profile == null) "Doplňte svoj profil" else if (state.editing) "Úprava profilu" else "Môj profil")
        if (state.busy) CircularProgressIndicator()
        state.message?.let { Notice(it) }
        if (state.loaded && state.editing) {
            Text("Kontaktné údaje pomôžu pri budúcich jazdách. Všetky údaje potvrdzuje služba TAXIDO.")
            val form = state.form
            FormField("Meno", form.firstName, !state.busy) { model.change(form.copy(firstName = it)) }
            FormField("Priezvisko", form.lastName, !state.busy) { model.change(form.copy(lastName = it)) }
            FormField("Telefón", form.phoneNumber, !state.busy, KeyboardType.Phone) { model.change(form.copy(phoneNumber = it)) }
            Text("Telefón v medzinárodnom formáte, napríklad +421900000000.")
            FormField("Jazyk (sk alebo en)", form.preferredLanguage, !state.busy) { model.change(form.copy(preferredLanguage = it)) }
            Button(model::save, Modifier.fillMaxWidth(), enabled = !state.busy) { Text("Uložiť profil") }
            if (state.profile != null) TextButton(model::cancel, enabled = !state.busy) { Text("Zrušiť úpravu") }
        } else if (state.loaded && state.profile != null) {
            val profile = state.profile
            Text("${profile.firstName} ${profile.lastName}")
            Text("Telefón: ${profile.phoneNumber}")
            Text("Jazyk: ${if (profile.preferredLanguage == "sk") "Slovenčina" else "English"}")
            Text("Vytvorené: ${profile.createdAt}")
            Text("Aktualizované: ${profile.updatedAt}")
            Button(model::edit, Modifier.fillMaxWidth(), enabled = !state.busy) { Text("Upraviť profil") }
        }
        TextButton(model::reload, enabled = !state.busy) { Text("Načítať profil znova") }
    }
}
