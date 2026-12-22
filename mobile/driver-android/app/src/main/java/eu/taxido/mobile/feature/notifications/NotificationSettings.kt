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
    DriverText(if (allowed) "Systémové upozornenia sú povolené." else "Upozornenia sú v Androide vypnuté. Ponuku na pozadí nemusíte zachytiť.",14,color=DriverStyle.muted)
    if (!push.configured && status != RegistrationStatus.NOT_CONFIGURED)
        DriverText("Upozornenia na ponuky nie sú v tejto verzii dostupné. Ponuky nájdete v aplikácii.",14,color=DriverStyle.muted)
    DriverText(when (status) {
        RegistrationStatus.NOT_CONFIGURED -> "Upozornenia na ponuky nie sú v tejto verzii dostupné. Ponuky nájdete v aplikácii."
        RegistrationStatus.REGISTERED -> "Zariadenie je pripravené na upozornenia. Ich doručenie závisí od pripojenia."
        RegistrationStatus.PENDING -> "Pripravujeme upozornenia…"
        RegistrationStatus.FAILED -> "Upozornenia sa nepodarilo zapnúť. Skúste to po obnovení pripojenia."
        RegistrationStatus.REVOCATION_UNCONFIRMED -> "Vypnutie upozornení sa nepodarilo potvrdiť. Staré upozornenia sú skryté."
        RegistrationStatus.SIGNED_OUT -> "Upozornenia vyžadujú prihlásený účet vodiča."
    },14,color=DriverStyle.muted)
    if (!allowed) {
        DriverText("Upozorníme vás na nové ponuky jázd. Prijatie ponuky vždy potvrdíte vy.",14,color=DriverStyle.muted)
        DriverButton(if (requested) "Nastavenia upozornení" else "Povoliť upozornenia", {
            if (Build.VERSION.SDK_INT >= 33 && !requested) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        },secondary=true)
    }
    if (status == RegistrationStatus.FAILED) DriverButton("Skúsiť znova",push::refresh,secondary=true)
}
