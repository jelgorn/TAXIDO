package eu.taxido.mobile.core.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val LocalSkeletonAlpha = staticCompositionLocalOf<State<Float>?> { null }

/**
 * Placeholder for loading content: one pulse for the whole group and one spoken [label].
 * It runs only while composed, and with system animations off it stays static at full strength.
 * Not for the map, an active ride or navigation.
 */
@Composable
internal fun DriverSkeleton(modifier: Modifier = Modifier, label: String = "Načítava sa", spacing: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit) {
    val alpha = rememberInfiniteTransition(label = "skeleton").animateFloat(.5f, 1f,
        infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "skeletonAlpha")
    CompositionLocalProvider(LocalSkeletonAlpha provides alpha) {
        Column(modifier.fillMaxWidth().clearAndSetSemantics {
            contentDescription = label
            liveRegion = LiveRegionMode.Polite
        }, verticalArrangement = Arrangement.spacedBy(spacing), content = content)
    }
}

/** Size it with [modifier] to match the content it stands for. */
@Composable
internal fun DriverSkeletonBlock(modifier: Modifier, corner: Dp = 8.dp) {
    val alpha = LocalSkeletonAlpha.current
    val color = DriverStyle.border
    Box(modifier.clip(RoundedCornerShape(corner)).drawBehind { drawRect(color, alpha = alpha?.value ?: 1f) })
}

/** One line of [DriverText] of the same [size]; follows the system font scale. */
@Composable
internal fun DriverSkeletonLine(size: Int = 16, widthFraction: Float = 1f, modifier: Modifier = Modifier) {
    val height = with(LocalDensity.current) { (size * 1.4f).sp.toDp() }
    DriverSkeletonBlock(modifier.fillMaxWidth(widthFraction).height(height), 6.dp)
}
