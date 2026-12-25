package eu.taxido.mobile.feature.account

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import eu.taxido.mobile.BuildConfig
import eu.taxido.mobile.core.ui.*

/** Carries only the subject. No account, ride, token or location data is sent along. */
internal fun supportMailUri(address: String, encode: (String) -> String = Uri::encode): String =
    "mailto:${encode(address).replace("%40", "@")}?subject=${encode("TAXIDO – podpora vodiča")}"

/** Support is e-mail only. Nothing is offered unless the build was given a real address. */
@Composable
internal fun SupportContact(address: String = BuildConfig.SUPPORT_EMAIL) {
    if (address.isEmpty()) return
    val context = LocalContext.current
    var note by remember { mutableStateOf<String?>(null) }
    fun copy() {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("E-mail podpory", address))
        note = "Adresa je skopírovaná."
    }
    DriverPanel {
        DriverHeading("E-mail podpory", 18, bold = true)
        DriverText(address, 15)
        DriverButton("Kontaktovať podporu", {
            try { context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(supportMailUri(address)))) }
            catch (_: ActivityNotFoundException) {
                copy()
                note = "V telefóne nie je e-mailová aplikácia. Adresa je skopírovaná."
            }
        }, Modifier.fillMaxWidth(), secondary = true)
        DriverTextButton("Kopírovať adresu", ::copy)
        note?.let { DriverText(it, 13, color = DriverStyle.muted) }
    }
}
