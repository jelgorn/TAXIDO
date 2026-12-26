package eu.taxido.mobile.core.ui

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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import eu.taxido.mobile.BuildConfig

/** Nothing but the subject is prefilled: no account, ride, token or location data. */
internal fun supportMailUri(address: String, encode: (String) -> String = Uri::encode): String =
    "mailto:${encode(address).replace("%40", "@")}?subject=${encode("TAXIDO – podpora vodiča")}"

/** Support is e-mail only. Nothing is offered unless the build was given a real address. */
@Composable
fun SupportContact(address: String = BuildConfig.SUPPORT_EMAIL) {
    if (address.isEmpty()) return
    val context = LocalContext.current
    var note by remember { mutableStateOf<String?>(null) }
    fun copy() {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("E-mail podpory", address))
        note = "Adresa je skopírovaná."
    }
    DriverButton("Kontaktovať podporu", {
        try { context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(supportMailUri(address)))) }
        catch (_: ActivityNotFoundException) {
            copy()
            note = "V telefóne nie je e-mailová aplikácia. Adresa je skopírovaná."
        }
    }, Modifier.fillMaxWidth(), secondary = true)
    DriverText(address, 14, color = DriverStyle.muted)
    DriverTextButton("Kopírovať adresu", ::copy, Modifier.fillMaxWidth())
    note?.let { DriverText(it, 14, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
}
