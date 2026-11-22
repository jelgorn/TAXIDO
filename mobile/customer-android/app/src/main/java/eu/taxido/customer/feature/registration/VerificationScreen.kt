package eu.taxido.customer.feature.registration

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import eu.taxido.customer.core.ui.design.*

/** One native field for full-code paste and one accessible focus target. */
@Composable
fun VerificationScreen(code: String, enabled: Boolean, change: (String) -> Unit, resend: () -> Unit,
    error: String? = null, submit: () -> Unit = {}) {
    TaxidoTextField(code, change, "Overovací kód",
        enabled = enabled, singleLine = true, error = error, supportingText = "6 číslic od 0 do 9. Môžete vložiť celý kód.",
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }))
    TaxidoButton("Poslať kód znova", resend, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT, enabled)
}
