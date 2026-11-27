package eu.taxido.customer.feature.profile

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.taxido.customer.core.push.AndroidPush
import eu.taxido.customer.core.push.PushPermission
import eu.taxido.customer.core.push.PushRegistration
import eu.taxido.customer.core.ui.design.*

@Composable
internal fun RideNotificationControls(push: AndroidPush) {
    val context = LocalContext.current
    val permission by push.permission.collectAsStateWithLifecycle()
    val registration by push.state.collectAsStateWithLifecycle()
    var requested by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        requested = true
        push.refresh()
    }
    Text("Upozornenia vás informujú o zmenách jazdy a potvrdenej platbe. Stav si môžete kedykoľvek overiť v Mojich jazdách.",
        color = LocalTaxidoColors.current.mutedForeground)
    if (registration == PushRegistration.OFF) {
        Text("Upozornenia zatiaľ nie sú dostupné.")
        return
    }
    when (permission) {
        PushPermission.PERMISSION_REQUIRED -> {
            Text(if (requested) "Povolenie je zamietnuté. Zmeniť ho môžete v nastaveniach Androidu."
                else "Android vyžaduje povolenie na zobrazenie upozornení.")
            if (!requested) TaxidoButton("Povoliť upozornenia", {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
        }
        PushPermission.CHANNEL_BLOCKED -> {
            Text("Kanál Aktualizácie jázd je vypnutý.")
            TaxidoButton("Nastavenia kanála", {
                context.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, AndroidPush.CHANNEL))
            }, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
        }
        PushPermission.APP_BLOCKED -> Text("Android blokuje upozornenia pre TAXIDO.")
        PushPermission.ALLOWED -> {
            Text(when (registration) {
                PushRegistration.REGISTERED -> "Upozornenia sú povolené."
                PushRegistration.SYNCING -> "Overujeme registráciu zariadenia…"
                else -> "Registrácia zariadenia zatiaľ nie je potvrdená."
            })
            if (registration == PushRegistration.UNAVAILABLE)
                TaxidoButton("Overiť registráciu", push::refresh, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
        }
    }
}
