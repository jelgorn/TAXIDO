package eu.taxido.customer.core.ui.design

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics

/** The only text input. The host passes [error] after blur or submit, never on the first keystroke; it replaces [supportingText].
 * Input events only; no provider ownership. Native focus/error semantics and wrapping address text. */
@Composable
fun TaxidoTextField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    enabled: Boolean = true, readOnly: Boolean = false, singleLine: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    supportingText: String? = null, error: String? = null, @DrawableRes leadingIcon: Int? = null, trailingIcon: (@Composable () -> Unit)? = null) {
    val c = LocalTaxidoColors.current
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val bringIntoView = remember { BringIntoViewRequester() }
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    val help = error ?: supportingText
    // A changed message fades in at its final size, so relocation below still measures the finished layout.
    val initialHelp = remember { help }
    val helpAlpha = remember(help) { Animatable(if (help == initialHelp) 1f else 0f) }
    LaunchedEffect(helpAlpha) { helpAlpha.animateTo(1f, TaxidoMotionTokens.standardTween()) }
    // Relocate the label and supporting/error text together, including after IME resize.
    LaunchedEffect(focused, imeBottom, error, supportingText) {
        if (focused) bringIntoView.bringIntoView()
    }
    Box(modifier.bringIntoViewRequester(bringIntoView).padding(TaxidoDimensions.focusGap)) {
        OutlinedTextField(value, onChange, Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .semantics { error?.let { error(it) } }
            .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier),
            label = { Text(label) }, interactionSource = interactions, shape = RoundedCornerShape(TaxidoDimensions.inputRadius),
            enabled = enabled, readOnly = readOnly, singleLine = singleLine,
            keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
            leadingIcon = leadingIcon?.let { { TaxidoGlyph(it, size = 20.dp) } }, trailingIcon = trailingIcon, visualTransformation = visualTransformation, isError = error != null,
            supportingText = help?.let { { Text(it, Modifier.graphicsLayer { alpha = helpAlpha.value }) } },
            colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = c.background, unfocusedContainerColor = c.background,
                disabledContainerColor = c.disabled, disabledTextColor = c.onDisabled, disabledLabelColor = c.onDisabled,
                disabledBorderColor = c.border.copy(alpha = .5f), disabledSupportingTextColor = c.mutedForeground, disabledLeadingIconColor = c.onDisabled,
                focusedLeadingIconColor = c.foreground, unfocusedLeadingIconColor = c.mutedForeground, errorLeadingIconColor = c.danger, errorContainerColor = c.background, errorBorderColor = c.danger,
                errorTextColor = c.foreground, errorLabelColor = c.danger, errorSupportingTextColor = c.danger,
                focusedBorderColor = c.primary, unfocusedBorderColor = c.border,
                focusedTextColor = c.foreground, unfocusedTextColor = c.foreground,
                focusedLabelColor = c.primary, unfocusedLabelColor = c.mutedForeground))
    }
}
