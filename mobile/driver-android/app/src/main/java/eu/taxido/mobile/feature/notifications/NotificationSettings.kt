package eu.taxido.mobile.feature.notifications

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.login.*
import eu.taxido.mobile.feature.session.*
import eu.taxido.mobile.feature.settings.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.taxido.mobile.core.push.AndroidPush
import eu.taxido.mobile.core.push.RegistrationStatus

@Composable
fun NotificationSettings(push: AndroidPush) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val status by push.state.collectAsStateWithLifecycle()
    var allowed by remember { mutableStateOf(push.allowed()) }
    var requested by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        requested = true; allowed = push.allowed(); push.refresh()
    }
    DisposableEffect(push, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) { allowed = push.allowed(); push.refresh() } }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    DriverText(if (allowed) "Systémové upozornenia sú povolené." else "Systémové upozornenia sú blokované. ONLINE nezaručuje príjem ponúk na pozadí.",14,color=DriverStyle.muted)
    if (!push.configured && status != RegistrationStatus.NOT_CONFIGURED)
        DriverText("Firebase nie je nakonfigurovaný. Reálne push doručovanie nie je dostupné.",14,color=DriverStyle.muted)
    DriverText(when (status) {
        RegistrationStatus.NOT_CONFIGURED -> "Firebase nie je nakonfigurovaný. Reálne push doručovanie nie je dostupné."
        RegistrationStatus.REGISTERED -> "Registrácia zariadenia potvrdená. Doručenie konkrétnej správy nie je potvrdené."
        RegistrationStatus.PENDING -> "Overovanie registrácie zariadenia…"
        RegistrationStatus.FAILED -> "Registrácia nebola potvrdená. Obnovte ju po pripojení."
        RegistrationStatus.REVOCATION_UNCONFIRMED -> "Odvolanie registrácie nebolo potvrdené. Starý lokálny obsah je skrytý."
        RegistrationStatus.SIGNED_OUT -> "Push vyžaduje potvrdenú DRIVER session."
    },14,color=DriverStyle.muted)
    if (!allowed) {
        DriverText("Upozornenia slúžia na nové ponuky jázd. Každú ponuku po otvorení overí server; prijatie potvrdíte vy.",14,color=DriverStyle.muted)
        DriverButton(if (requested) "Nastavenia upozornení" else "Povoliť upozornenia", {
            if (Build.VERSION.SDK_INT >= 33 && !requested) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        },secondary=true)
    }
    if (status == RegistrationStatus.FAILED) DriverButton("Obnoviť registráciu",push::refresh,secondary=true)
}
