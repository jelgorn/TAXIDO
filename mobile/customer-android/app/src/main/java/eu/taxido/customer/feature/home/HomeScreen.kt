package eu.taxido.customer.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.model.Identity
import eu.taxido.customer.core.ui.Title
import eu.taxido.customer.feature.profile.ProfileState

@Composable
fun HomeScreen(identity: Identity, profile: ProfileState, openProfile: () -> Unit, openRoute: () -> Unit = {}) {
    Title("Vaše cestovanie")
    Text("Prihlásený účet", style = MaterialTheme.typography.labelLarge)
    Text(identity.email, style = MaterialTheme.typography.bodyLarge)
    Text("Váš zákaznícky účet je overený.")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Váš profil", style = MaterialTheme.typography.titleLarge)
            Text(if (profile.profile != null) "Kontaktné údaje sú uložené vo vašom účte." else "Pripravte si kontaktné údaje pre budúce jazdy.")
            Button(openProfile) { Text(if (profile.profile == null) "Doplniť profil" else "Môj profil") }
        }
    }
    Button(openRoute, Modifier.fillMaxWidth()) { Text("Kam cestujete?") }
    Text("Pripravte trasu a získajte cenovú ponuku. Ponuka jazdu neobjedná; objednávanie zatiaľ nie je dostupné.")
}
