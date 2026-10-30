package eu.taxido.mobile.feature.navigation

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp

@Composable
fun NavigationInformation() {
    var show by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    TextButton(onClick = { show = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Podmienky a licencie navigácie") }
    if (show) {
        val notices = remember { listOf("NOTICE.txt", "LICENSE").flatMap { name ->
            context.assets.open("navigation/$name").bufferedReader().use { it.readText() }.chunked(4000)
        } }
        AlertDialog(onDismissRequest = { show = false }, title = { Text("Google Navigation SDK 8.0.0") },
            text = { LazyColumn(Modifier.heightIn(max = 480.dp)) {
                item { Text("Používajte vlastný úsudok, dodržujte dopravné pravidlá a ovládajte aplikáciu bezpečne pri státí. Používateľ zodpovedá za mýto a ďalšie náklady. Google podmienky pri štarte navigácie sa zobrazujú samostatne.") }
                item { TextButton(onClick = { uri.openUri("https://developers.google.com/maps/documentation/navigation/android-sdk/policies") }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Google navigačné podmienky") } }
                items(notices) { Text(it) }
            } }, confirmButton = { TextButton(onClick = { show = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Zavrieť informácie") } })
    }
}
