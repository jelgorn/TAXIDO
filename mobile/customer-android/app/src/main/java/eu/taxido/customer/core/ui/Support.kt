package eu.taxido.customer.core.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import eu.taxido.customer.BuildConfig
import eu.taxido.customer.core.ui.design.*
import java.util.UUID

/** The only thing sent along: the ride identifier, if the customer came from a ride. No account, token or location data. */
internal fun supportMailUri(address: String, ride: UUID?, encode: (String) -> String = Uri::encode): String =
    "mailto:${encode(address).replace("%40", "@")}?subject=${encode("TAXIDO – podpora")}" +
        ride?.let { "&body=${encode("ID jazdy: $it\n\n")}" }.orEmpty()

/** Support is e-mail only. Nothing is offered unless the build was given a real address. */
@Composable
fun SupportContact(ride: UUID? = null, address: String = BuildConfig.SUPPORT_EMAIL) {
    if (address.isEmpty()) return
    val context = LocalContext.current
    var note by remember { mutableStateOf<String?>(null) }
    fun copy() {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("E-mail podpory", address))
        note = "Adresa je skopírovaná."
    }
    TaxidoButton("Kontaktovať podporu", {
        try { context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(supportMailUri(address, ride)))) }
        catch (_: ActivityNotFoundException) {
            copy()
            note = "V telefóne nie je e-mailová aplikácia. Adresa je skopírovaná."
        }
    }, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
    Text(address)
    TaxidoButton("Kopírovať adresu", ::copy, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT)
    note?.let { TaxidoFormFeedback(it, TaxidoFeedbackTone.INFO) }
}
