package eu.taxido.customer.core.ui.design

import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions

/** Input events only; no provider ownership. Native focus/error semantics and wrapping address text. */
@Composable
fun TaxidoTextField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null) {
    val c = LocalTaxidoColors.current
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    Box(modifier.then(if (focused) Modifier.border(TaxidoDimensions.focusWidth, c.focus,
        RoundedCornerShape(TaxidoDimensions.inputRadius + TaxidoDimensions.focusGap)) else Modifier).padding(TaxidoDimensions.focusGap)) {
        OutlinedTextField(value, onChange, Modifier.fillMaxWidth().heightIn(min = TaxidoDimensions.touchMin)
            .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier),
            label = { Text(label) }, interactionSource = interactions, shape = RoundedCornerShape(TaxidoDimensions.inputRadius),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = c.surface, unfocusedContainerColor = c.surface,
                focusedBorderColor = c.focus, unfocusedBorderColor = c.border,
                focusedTextColor = c.foreground, unfocusedTextColor = c.foreground,
                focusedLabelColor = c.primary, unfocusedLabelColor = c.mutedForeground))
    }
}
