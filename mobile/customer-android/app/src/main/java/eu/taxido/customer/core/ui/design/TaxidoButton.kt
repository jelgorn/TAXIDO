package eu.taxido.customer.core.ui.design

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.Alignment
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp

/** Centred text in an odd pixel width is laid out one pixel wider than its box; an even width keeps it exact. */
private fun Modifier.evenWidth() = layout { measurable, constraints ->
    val width = measurable.maxIntrinsicWidth(constraints.maxHeight)
    val text = measurable.measure(constraints.copy(minWidth = (width + width % 2).coerceIn(constraints.minWidth, constraints.maxWidth)))
    layout(text.width, text.height) { text.place(0, 0) }
}

enum class TaxidoButtonVariant { PRIMARY, SECONDARY, TEXT, DESTRUCTIVE }

/**
 * No API, session, command or service ownership. Busy blocks all activation. While loading, [loadingLabel] ("Ukladáme profil…")
 * is the only text; both labels are measured from the start, so the button keeps its size.
 */
@Composable
fun TaxidoButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    variant: TaxidoButtonVariant = TaxidoButtonVariant.PRIMARY,
    enabled: Boolean = true, loading: Boolean = false, loadingLabel: String? = null) {
    val c = LocalTaxidoColors.current
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val active = (pressed || hovered) && enabled && !loading
    val background = when (variant) {
        TaxidoButtonVariant.PRIMARY -> if (active) c.primaryPressed else c.primary
        TaxidoButtonVariant.SECONDARY -> if (active) c.surfaceRaised else c.surfaceAlt
        TaxidoButtonVariant.TEXT -> if (active) c.selected else c.selected.copy(alpha = 0f)
        TaxidoButtonVariant.DESTRUCTIVE -> if (active) c.dangerBackground else c.danger
    }
    val foreground = when (variant) {
        TaxidoButtonVariant.PRIMARY -> c.onPrimary
        TaxidoButtonVariant.SECONDARY -> c.foreground
        TaxidoButtonVariant.TEXT -> if (active) c.onSelected else c.primary
        TaxidoButtonVariant.DESTRUCTIVE -> if (active) c.danger else c.onPrimary
    }
    val blocked = !enabled && !loading
    val stroke = when {
        blocked -> c.border
        variant == TaxidoButtonVariant.SECONDARY -> Color.Transparent
        variant == TaxidoButtonVariant.DESTRUCTIVE -> c.danger
        else -> Color.Transparent
    }
    val colorSpec = tween<Color>(if (active) TaxidoMotionTokens.pressInMs else TaxidoMotionTokens.standardMs, easing = TaxidoMotionTokens.standardEasing)
    val container by animateColorAsState(if (blocked) c.disabled else background, colorSpec, label = "buttonContainer")
    val content by animateColorAsState(if (blocked) c.onDisabled else foreground, colorSpec, label = "buttonContent")
    // An opaque gap separates the focus ring from filled controls in both themes.
    Box(modifier.taxidoFocusRing(interactions, RoundedCornerShape(TaxidoDimensions.optionRadius + TaxidoDimensions.focusGap))
        .padding(TaxidoDimensions.focusGap), propagateMinConstraints = true) {
        Button(onClick = onClick, enabled = enabled && !loading, interactionSource = interactions,
            modifier = Modifier.taxidoPressScale(interactions).defaultMinSize(minWidth = TaxidoDimensions.touchMin, minHeight = if (variant == TaxidoButtonVariant.TEXT) TaxidoDimensions.touchMin else 56.dp)
                .semantics { if (loading) stateDescription = "Načítava sa" },
            shape = RoundedCornerShape(TaxidoDimensions.optionRadius),
            border = BorderStroke(1.dp, stroke),
            contentPadding = PaddingValues(horizontal = TaxidoSpacing.base, vertical = TaxidoSpacing.md),
            colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = content,
                disabledContainerColor = container, disabledContentColor = content)) {
            Box(contentAlignment = Alignment.Center) {
                Text(label, (if (loading) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier).evenWidth(), style = TaxidoType.button, textAlign = TextAlign.Center)
                if (loading || loadingLabel != null) Row(if (loading) Modifier else Modifier.alpha(0f).clearAndSetSemantics {},
                    verticalAlignment = Alignment.CenterVertically) {
                    // Decorative; the label and the state description carry the meaning.
                    if (loading) CircularProgressIndicator(Modifier.size(18.dp).clearAndSetSemantics {}, color = content, strokeWidth = 2.dp)
                    else Spacer(Modifier.size(18.dp))
                    Text(loadingLabel ?: label, Modifier.padding(start = TaxidoSpacing.sm).weight(1f, fill = false).evenWidth(), style = TaxidoType.button,
                        textAlign = TextAlign.Center)
                }
            }
        }
    }
}
