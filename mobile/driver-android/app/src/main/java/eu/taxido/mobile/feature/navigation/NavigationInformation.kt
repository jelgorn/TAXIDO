package eu.taxido.mobile.feature.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.login.*
import eu.taxido.mobile.feature.session.*
import eu.taxido.mobile.feature.settings.*

@Composable
fun NavigationInformation() {
    var show by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    DriverTextButton("Podmienky a licencie navigácie",{show=true},color=DriverStyle.accent)
    if (show) {
        val notices = remember { listOf("NOTICE.txt", "LICENSE").flatMap { name ->
            context.assets.open("navigation/$name").bufferedReader().use { it.readText() }.chunked(4000)
        } }
        Dialog(onDismissRequest={show=false},properties=DialogProperties(usePlatformDefaultWidth=false)) {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                DriverDialog("Google Navigation SDK 8.0.0",
                    "Používajte vlastný úsudok, dodržujte dopravné pravidlá a ovládajte aplikáciu bezpečne pri státí. Používateľ zodpovedá za mýto a ďalšie náklady. Google podmienky pri štarte navigácie sa zobrazujú samostatne.",
                    "Zavrieť informácie",{show=false},{show=false},details={
                        // Megabytes of licence text: compose only what is visible, or the dialog blocks the main thread.
                        LazyColumn(Modifier.heightIn(max = 240.dp)) {
                            item {
                                DriverTextButton("Google navigačné podmienky",{uri.openUri("https://developers.google.com/maps/documentation/navigation/android-sdk/policies")},color=DriverStyle.accent)
                            }
                            items(notices) { DriverText(it,13,color=DriverStyle.muted) }
                        }
                    })
            }
        }
    }
}
