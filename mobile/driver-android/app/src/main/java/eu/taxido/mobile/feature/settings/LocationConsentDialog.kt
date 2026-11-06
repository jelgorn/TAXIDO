package eu.taxido.mobile.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import eu.taxido.mobile.core.ui.DriverDialog

@Composable
fun LocationConsentDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            DriverDialog("Povoliť polohu", "Počas služby sa presná poloha zdieľa pre nové jazdy aj pri zamknutej obrazovke. Android zobrazí systémovú notifikáciu. Zber môžete zastaviť v notifikácii alebo po prechode offline. Po povolení polohy začnite službu znovu.",
                "Súhlasím a začať službu", onConfirm, onDismiss)
        }
    }
}
