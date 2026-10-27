package eu.taxido.mobile.feature.home

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import eu.taxido.mobile.core.model.Identity

@Composable
fun HomeScreen(identity: Identity, onLogout: () -> Unit, onRevalidate: () -> Unit) {
    Text(identity.email)
    Text("Serverové roly: ${identity.roles.joinToString { it.name }}")
    Text("Session: overená serverom")
    Text("Ďalšie funkcie vášho účtu budú dostupné v ďalšej verzii.")
    Button(onClick = onRevalidate) { Text("Overiť session") }
    Button(onClick = onLogout) { Text("Odhlásiť sa") }
}
