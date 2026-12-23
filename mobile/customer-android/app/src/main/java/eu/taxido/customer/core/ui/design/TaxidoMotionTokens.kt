package eu.taxido.customer.core.ui.design

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import kotlin.math.abs

/**
 * The only motion rules of the app; raw values come from design-tokens.implementation.json. Every spec is interruptible
 * and follows the system animator scale (0 = static). Spatial thresholds are supplied in physical pixels by the host.
 */
object TaxidoMotionTokens {
    const val pressInMs = TaxidoMotionValues.pressInMs
    const val standardMs = TaxidoMotionValues.standardMs
    const val screenMs = TaxidoMotionValues.screenMs
    const val skeletonMs = TaxidoMotionValues.skeletonMs
    const val pressedScale = TaxidoMotionValues.pressedScale
    const val selectedIconScale = TaxidoMotionValues.selectedIconScale
    const val spatialStiffness = TaxidoMotionValues.spatialStiffness
    const val maxNavigationStretch = TaxidoMotionValues.maxNavigationStretch
    val standardEasing = FastOutSlowInEasing

    fun spatialSpring(threshold: Float) = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy, stiffness = spatialStiffness, visibilityThreshold = threshold)
    fun effectsSpring() = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy, stiffness = spatialStiffness, visibilityThreshold = .001f)
    fun pressSpring() = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy, stiffness = TaxidoMotionValues.pressStiffness, visibilityThreshold = .001f)
    /** Sheets, in the unit the host animates (Dp, IntSize, IntOffset); never bounces. */
    fun <T> sheetSpring(threshold: T? = null) = spring(
        dampingRatio = Spring.DampingRatioNoBouncy, stiffness = spatialStiffness, visibilityThreshold = threshold)
    /** Colour, alpha or size change of one component. */
    fun <T> standardTween() = tween<T>(standardMs, easing = standardEasing)
    fun <T> screenTween() = tween<T>(screenMs, easing = standardEasing)

    /** Between main sections: fade only. */
    fun sectionTransition(): ContentTransform = fadeIn(screenTween()) togetherWith fadeOut(screenTween())
    /** Nested screens: slide forward, the exact reverse on back. */
    fun nestedTransition(forward: Boolean): ContentTransform {
        val direction = if (forward) 1 else -1
        return slideInHorizontally(screenTween()) { direction * it / 4 } + fadeIn(screenTween()) togetherWith
            slideOutHorizontally(screenTween()) { -direction * it / 4 } + fadeOut(screenTween())
    }

    fun navigationStretch(velocity: Float, cellWidth: Float): Float =
        maxNavigationStretch * (abs(velocity) / (cellWidth.coerceAtLeast(1f) * 12f)).coerceIn(0f,1f)
}
