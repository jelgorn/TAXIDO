package eu.taxido.customer.feature.registration

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.input.KeyboardType
import eu.taxido.customer.core.ui.FormField

@Composable
fun VerificationScreen(code: String, enabled: Boolean, change: (String) -> Unit, resend: () -> Unit) {
    FormField("Overovací kód", code, enabled, KeyboardType.NumberPassword, change)
    TextButton(resend, enabled = enabled) { Text("Poslať kód znova") }
}
