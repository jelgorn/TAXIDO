package eu.taxido.mobile.core.ui

import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Motion values of the Driver app, aligned with the Customer app. Compose applies the system animator scale,
 * so disabled animations are static without a separate switch. Motion never delays a business action.
 */
object DriverMotion {
    const val pressMs = 90
    const val stateMs = 200
    const val screenMs = 240
    const val pressedScale = .96f

    fun <T> press(): FiniteAnimationSpec<T> = tween(pressMs, easing = FastOutSlowInEasing)
    fun <T> state(): FiniteAnimationSpec<T> = tween(stateMs, easing = FastOutSlowInEasing)
    fun <T> screen(): FiniteAnimationSpec<T> = tween(screenMs, easing = FastOutSlowInEasing)
    fun <T> spatial(threshold: T? = null): FiniteAnimationSpec<T> =
        spring(Spring.DampingRatioNoBouncy, stiffness = 600f, visibilityThreshold = threshold)
}

/** Feedback for the user's own gesture only; it never reports a server result. Follows the system haptic setting. */
object DriverHaptics {
    /** Section switch or option selection. */
    fun select(view: View) { ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.SEGMENT_TICK) }
    /** Tap that accepts an offer, cancels a ride or changes the availability. */
    fun confirm(view: View) { ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.CONFIRM) }
    /** The pull is long enough and the reload starts. */
    fun refresh(view: View) { ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.GESTURE_THRESHOLD_ACTIVATE) }
    /** A completed slide gesture. */
    fun slideEnd(view: View) { ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.GESTURE_END) }
}

/** 0 = released, 1 = pressed. A quick tap still finishes the press-in, so it stays visible. */
@Composable
internal fun rememberDriverPress(source: InteractionSource): State<Float> {
    val amount = remember(source) { Animatable(0f) }
    LaunchedEffect(source) {
        var press: Job? = null
        var release: Job? = null
        source.interactions.collect { interaction ->
            if (interaction is PressInteraction.Press) {
                release?.cancel()
                press = launch { amount.animateTo(1f, DriverMotion.press()) }
            } else if (interaction is PressInteraction.Release || interaction is PressInteraction.Cancel) {
                val pressing = press
                release = launch {
                    pressing?.join()
                    amount.animateTo(0f, DriverMotion.press())
                }
            }
        }
    }
    return amount.asState()
}

internal fun Modifier.driverPress(amount: State<Float>): Modifier = graphicsLayer {
    val scale = 1f - (1f - DriverMotion.pressedScale) * amount.value
    scaleX = scale
    scaleY = scale
}

/**
 * Click with press scale and a ripple clipped to [shape]. Put background, border and padding after it.
 * The scale is applied inside the click target, so the touch area never shrinks under the finger.
 */
@Composable
internal fun Modifier.driverClickable(shape: Shape, enabled: Boolean = true, role: Role? = Role.Button, label: String? = null,
    interactions: MutableInteractionSource = remember { MutableInteractionSource() }, onClick: () -> Unit): Modifier =
    this.clickable(interactionSource = interactions, indication = null, enabled = enabled, onClickLabel = label,
        role = role, onClick = onClick)
        .driverPress(rememberDriverPress(interactions))
        .clip(shape)
        .indication(interactions, ripple())
