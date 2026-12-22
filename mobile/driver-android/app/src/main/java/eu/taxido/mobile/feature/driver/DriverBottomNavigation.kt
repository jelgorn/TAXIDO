package eu.taxido.mobile.feature.driver

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.taxido.mobile.core.ui.*

/**
 * Owns the single pill of the app. [section] comes from [navigationSection]; null hides the pill at once, so it never
 * covers a ride action. [content] receives the height the pill covers inside the safe area, 0 while it is hidden.
 */
@Composable
internal fun DriverNavigationHost(section: DriverDestination?, enabled: Boolean, navigate: (DriverDestination) -> Unit,
    modifier: Modifier = Modifier, content: @Composable (Dp) -> Unit) {
    val density = LocalDensity.current
    var covered by remember { mutableStateOf(80.dp) }
    val shown = remember { arrayOf(DriverDestination.HOME) }
    if (section != null) shown[0] = section
    Box(modifier.fillMaxSize()) {
        content(if (section != null) covered else 0.dp)
        AnimatedVisibility(section != null, Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(DriverMotion.state()), exit = ExitTransition.None) {
            Box(Modifier.safeDrawingPadding().onSizeChanged { covered = with(density) { it.height.toDp() } }
                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                DriverBottomNavigation(shown[0], enabled, navigate)
            }
        }
    }
}

@Composable
internal fun driverKeyboardOpen(): Boolean {
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val open by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    return open
}

/** Translucent tint only: no blur, no map copy and no extra window. */
@Composable
private fun DriverBottomNavigation(selected: DriverDestination, enabled: Boolean, navigate: (DriverDestination) -> Unit) {
    val colors = DriverStyle.palette.scheme
    val shape = RoundedCornerShape(50)
    val view = LocalView.current
    val highlight = Color.White.copy(alpha = if (colors.surface.luminance() > .5f) .65f else .18f)
    BoxWithConstraints(Modifier.widthIn(max = 520.dp).fillMaxWidth()
        .shadow(8.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = .10f), spotColor = Color.Black.copy(alpha = .12f))
        .clip(shape)
        .background(Brush.verticalGradient(listOf(colors.surface.copy(alpha = .94f), colors.surfaceVariant.copy(alpha = .92f))))
        .border(1.dp, Brush.verticalGradient(listOf(highlight, colors.outlineVariant)), shape)
        .padding(6.dp).selectableGroup().testTag("driver-navigation")) {
        val cell = maxWidth / driverSections.size
        val position by animateDpAsState(cell * driverSections.indexOf(selected),
            DriverMotion.spatial(Dp.VisibilityThreshold), label = "navigationIndicator")
        // Large text grows until the longest label fills its cell, so no label breaks inside a word.
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val labelSize = remember(measurer, density, cell) {
            val widest = driverSections.maxOf { measurer.measure(it.sectionLabel, DriverStyle.style(12, true)).size.width }
            12.sp * (with(density) { (cell - 8.dp).toPx() } / widest).coerceIn(.1f, 1f)
        }
        Box(Modifier.matchParentSize()) {
            Box(Modifier.offset { IntOffset(position.roundToPx(), 0) }.testTag("driver-navigation-indicator")
                .width(cell).fillMaxHeight().background(colors.onSurface.copy(alpha = .09f), shape))
        }
        Row(Modifier.fillMaxWidth()) {
            for (section in driverSections) {
                val active = section == selected
                val interactions = remember { MutableInteractionSource() }
                val focused by interactions.collectIsFocusedAsState()
                val tint by animateColorAsState(if (active) colors.primary else colors.onSurfaceVariant,
                    DriverMotion.state(), label = "navigationTint")
                Column(Modifier.weight(1f).heightIn(min = 56.dp).clip(shape)
                    .selectable(active, interactionSource = interactions, indication = null, enabled = enabled, role = Role.Tab) {
                        if (!active) DriverHaptics.select(view)
                        navigate(section)
                    }
                    .border(if (focused) 2.dp else 0.dp, if (focused) DriverStyle.palette.focus else Color.Transparent, shape)
                    .driverPress(rememberDriverPress(interactions)).padding(horizontal = 4.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    DriverIcon(section.sectionIcon(active), 28, tint)
                    Spacer(Modifier.height(3.dp))
                    Text(section.sectionLabel, Modifier.fillMaxWidth(), color = tint, textAlign = TextAlign.Center,
                        maxLines = 1, softWrap = false, style = DriverStyle.style(12, active).copy(fontSize = labelSize, lineHeight = labelSize * 1.4f))
                }
            }
        }
    }
}

private val DriverDestination.sectionLabel: String get() = when (this) {
    DriverDestination.HISTORY -> "História"
    DriverDestination.PROFILE -> "Účet"
    else -> title
}

private fun DriverDestination.sectionIcon(selected: Boolean): Int = when (this) {
    DriverDestination.HISTORY -> if (selected) DriverIcons.historySelected else DriverIcons.history
    DriverDestination.EARNINGS -> if (selected) DriverIcons.earningsSelected else DriverIcons.earnings
    DriverDestination.PROFILE -> if (selected) DriverIcons.accountSelected else DriverIcons.account
    else -> if (selected) DriverIcons.driveSelected else DriverIcons.drive
}
