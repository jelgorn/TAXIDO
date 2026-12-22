package eu.taxido.customer.core.ui.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer

/** Shared press feedback. Visual only: the click is never delayed and layout does not change. */
@Composable
fun Modifier.taxidoPressScale(interactions: InteractionSource): Modifier {
    val pressed by interactions.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) TaxidoMotionTokens.pressedScale else 1f,
        if (pressed) tween(TaxidoMotionTokens.pressInMs, easing = TaxidoMotionTokens.standardEasing) else TaxidoMotionTokens.pressSpring(),
        label = "pressScale")
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

/** Shared keyboard focus ring, drawn over the edge of the element it modifies. */
@Composable
fun Modifier.taxidoFocusRing(interactions: InteractionSource, shape: Shape): Modifier {
    val focused by interactions.collectIsFocusedAsState()
    return if (focused) border(TaxidoDimensions.focusWidth, LocalTaxidoColors.current.focus, shape) else this
}
