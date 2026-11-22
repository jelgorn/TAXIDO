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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics

/** Input events only; no provider ownership. Native focus/error semantics and wrapping address text. */
@Composable
fun TaxidoTextField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    enabled: Boolean = true, readOnly: Boolean = false, singleLine: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    supportingText: String? = null, error: String? = null) {
    val c = LocalTaxidoColors.current
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    Box(modifier.then(if (focused) Modifier.border(TaxidoDimensions.focusWidth, c.focus,
        RoundedCornerShape(TaxidoDimensions.inputRadius + TaxidoDimensions.focusGap)) else Modifier).padding(TaxidoDimensions.focusGap)) {
        OutlinedTextField(value, onChange, Modifier.fillMaxWidth().heightIn(min = TaxidoDimensions.touchMin)
            .semantics { error?.let { error(it) } }
            .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier),
            label = { Text(label) }, interactionSource = interactions, shape = RoundedCornerShape(TaxidoDimensions.inputRadius),
            enabled = enabled, readOnly = readOnly, singleLine = singleLine,
            keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
            visualTransformation = visualTransformation, isError = error != null,
            supportingText = (error ?: supportingText)?.let { help -> { Text(help) } },
            colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = c.surface, unfocusedContainerColor = c.surface,
                disabledContainerColor = c.disabled, disabledTextColor = c.onDisabled, disabledLabelColor = c.onDisabled,
                disabledBorderColor = c.border, errorContainerColor = c.surface, errorBorderColor = c.danger,
                errorTextColor = c.foreground, errorLabelColor = c.danger, errorSupportingTextColor = c.danger,
                focusedBorderColor = c.focus, unfocusedBorderColor = c.border,
                focusedTextColor = c.foreground, unfocusedTextColor = c.foreground,
                focusedLabelColor = c.primary, unfocusedLabelColor = c.mutedForeground))
    }
}
