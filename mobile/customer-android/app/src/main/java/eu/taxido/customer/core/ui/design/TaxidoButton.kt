package eu.taxido.customer.core.ui.design

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp

enum class TaxidoButtonVariant { PRIMARY, SECONDARY, TEXT, DESTRUCTIVE }

/** No API, session, command or service ownership. Busy blocks all activation. */
@Composable
fun TaxidoButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    variant: TaxidoButtonVariant = TaxidoButtonVariant.PRIMARY,
    enabled: Boolean = true, loading: Boolean = false) {
    val c = LocalTaxidoColors.current
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val pressed by interactions.collectIsPressedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val active = (pressed || hovered) && enabled && !loading
    val background = when (variant) {
        TaxidoButtonVariant.PRIMARY -> if (active) c.primaryPressed else c.primary
        TaxidoButtonVariant.SECONDARY -> if (active) c.surfaceRaised else c.surfaceAlt
        TaxidoButtonVariant.TEXT -> if (active) c.selected else Color.Transparent
        TaxidoButtonVariant.DESTRUCTIVE -> if (active) c.dangerBackground else c.danger
    }
    val foreground = when (variant) {
        TaxidoButtonVariant.PRIMARY -> c.onPrimary
        TaxidoButtonVariant.SECONDARY -> c.foreground
        TaxidoButtonVariant.TEXT -> if (active) c.onSelected else c.primary
        TaxidoButtonVariant.DESTRUCTIVE -> if (active) c.danger else c.onPrimary
    }
    val stroke = when {
        !enabled && !loading -> c.border
        variant == TaxidoButtonVariant.SECONDARY -> Color.Transparent
        variant == TaxidoButtonVariant.DESTRUCTIVE -> c.danger
        else -> Color.Transparent
    }
    // An opaque gap separates the focus ring from filled controls in both themes.
    Box(modifier.background(Color.Transparent, RoundedCornerShape(TaxidoDimensions.optionRadius + TaxidoDimensions.focusGap))
        .then(if (focused) Modifier.border(TaxidoDimensions.focusWidth, c.focus,
            RoundedCornerShape(TaxidoDimensions.optionRadius + TaxidoDimensions.focusGap)) else Modifier)
        .padding(TaxidoDimensions.focusGap), propagateMinConstraints = true) {
        Button(onClick = onClick, enabled = enabled && !loading, interactionSource = interactions,
            modifier = Modifier.defaultMinSize(minWidth = TaxidoDimensions.touchMin, minHeight = if (variant == TaxidoButtonVariant.TEXT) TaxidoDimensions.touchMin else 56.dp)
                .semantics { if (loading) stateDescription = "Načítava sa" },
            shape = RoundedCornerShape(TaxidoDimensions.optionRadius),
            border = BorderStroke(1.dp, stroke),
            contentPadding = PaddingValues(horizontal = TaxidoSpacing.base, vertical = TaxidoSpacing.md),
            colors = ButtonDefaults.buttonColors(containerColor = background, contentColor = foreground,
                disabledContainerColor = if (loading) background else c.disabled,
                disabledContentColor = if (loading) foreground else c.onDisabled)) {
            Text(if (loading) "$label · Načítava sa" else label, style = TaxidoType.button)
        }
    }
}
