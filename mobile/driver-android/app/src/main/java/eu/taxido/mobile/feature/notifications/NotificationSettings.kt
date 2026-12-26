package eu.taxido.mobile.feature.notifications

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import eu.taxido.mobile.core.ui.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Android's permission covers only the location service notification; offers are announced by a sound. */
@Composable
fun NotificationSettings() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var allowed by remember { mutableStateOf(context.notificationsAllowed()) }
    var requested by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        requested = true; allowed = context.notificationsAllowed()
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) allowed = context.notificationsAllowed() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    DriverText("Novú ponuku oznámi krátky zvuk, kým ste online a aplikácia je spojená. V tichom režime a v režime Nerušiť sa neprehrá.",14,color=DriverStyle.muted)
    DriverText(if (allowed) "Oznámenie o zdieľaní polohy je povolené." else "Oznámenie o zdieľaní polohy je v Androide vypnuté.",14,color=DriverStyle.muted)
    if (!allowed) DriverButton(if (requested) "Nastavenia upozornení" else "Povoliť upozornenia", {
        if (Build.VERSION.SDK_INT >= 33 && !requested) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    },secondary=true)
}

private fun Context.notificationsAllowed() = getSystemService(NotificationManager::class.java).areNotificationsEnabled()
