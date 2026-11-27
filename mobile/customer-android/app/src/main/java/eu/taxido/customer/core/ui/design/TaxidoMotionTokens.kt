package eu.taxido.customer.core.ui.design

import androidx.compose.animation.core.*
import kotlin.math.abs

/** Navigation motion only; spatial thresholds are supplied in physical pixels by the host. */
object TaxidoMotionTokens {
    const val standardMs = 200
    const val pressInMs = 90
    const val pressedScale = .96f
    const val selectedIconScale = 1.08f
    const val spatialStiffness = 600f
    const val maxNavigationStretch = .06f
    val standardEasing = FastOutSlowInEasing

    fun spatialSpring(threshold: Float) = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy, stiffness = spatialStiffness, visibilityThreshold = threshold)
    fun effectsSpring() = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy, stiffness = spatialStiffness, visibilityThreshold = .001f)
    fun pressSpring() = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 900f, visibilityThreshold = .001f)

    fun navigationStretch(velocity: Float, cellWidth: Float): Float =
        maxNavigationStretch * (abs(velocity) / (cellWidth.coerceAtLeast(1f) * 12f)).coerceIn(0f,1f)
}
