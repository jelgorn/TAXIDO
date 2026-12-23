package eu.taxido.customer.core.maps

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.ui.design.*
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Lower part of the map that an expanded sheet covers; the map lifts the Google logo above it. */
internal val LocalMapCovered = compositionLocalOf { 0.dp }

/** Where the vehicle is heading now. The camera frames these two instead of the whole route. */
internal val LocalMapFocus = compositionLocalOf<eu.taxido.customer.feature.route.Coordinates?> { null }

/** A clear fling wins, then the direction of the whole drag; a touch that barely moved changes nothing. Down is positive. */
internal fun sheetExpands(expanded: Boolean, travelled: Float, velocity: Float, minTravel: Float, minVelocity: Float): Boolean = when {
    velocity <= -minVelocity -> true
    velocity >= minVelocity -> false
    travelled <= -minTravel -> true
    travelled >= minTravel -> false
    else -> expanded
}

/**
 * The one sheet over a map (Home and route). It is as tall as its content up to a limit, follows the finger on the handle
 * and springs to every new height. The footer stays on the sheet's lower edge and only the content between scrolls; in a
 * short window (landscape, keyboard, large text) the whole panel scrolls instead.
 *
 * The native map keeps one size while the sheet moves: it ends at the collapsed sheet, so a drag never resizes it or
 * moves its camera. [overlay] holds the map controls and follows the sheet's edge. The host owns the insets.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomerMapSheet(name: String, expanded: Boolean, changeExpanded: (Boolean) -> Unit,
    /** Content height shown when collapsed, and the strip of map each state must leave free. */
    collapsedContent: Dp, collapsedMap: Dp, expandedMap: Dp,
    background: Color, map: @Composable (Modifier) -> Unit, sheetModifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(), overlay: @Composable BoxScope.() -> Unit = {},
    header: @Composable () -> Unit = {}, footer: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = background) {
        BoxWithConstraints {
            val density = LocalDensity.current
            val scope = rememberCoroutineScope()
            val viewport = constraints.maxHeight
            val touch = with(density) { TaxidoDimensions.touchMin.toPx() }
            var headerHeight by remember { mutableIntStateOf(-1) }
            var bodyHeight by remember { mutableIntStateOf(-1) }
            var footerHeight by remember { mutableIntStateOf(-1) }
            val measured = headerHeight >= 0 && bodyHeight >= 0 && footerHeight >= 0
            // Close estimates for the very first frame only.
            val chrome = (if (headerHeight >= 0) headerHeight.toFloat() else touch * 2) + (if (footerHeight >= 0) footerHeight.toFloat() else touch * 2)
            val collapsedLimit = with(density) { minOf(chrome + collapsedContent.toPx(), maxOf(viewport - collapsedMap.toPx(), touch)) }.roundToInt()
            val expandedLimit = with(density) { maxOf(viewport - expandedMap.toPx(), touch) }.roundToInt()
            val natural = if (measured) headerHeight + bodyHeight + footerHeight else Int.MAX_VALUE
            val collapsed = minOf(natural, collapsedLimit)
            val target = if (expanded) minOf(natural, expandedLimit) else collapsed

            val height = remember { Animatable(0f) }
            // False until the first measured height is in place: the sheet opens at its size, without an animation.
            var settled by remember { mutableStateOf(false) }
            var dragging by remember { mutableStateOf(false) }
            var covered by remember { mutableIntStateOf(-1) }
            var overlap by remember { mutableIntStateOf(0) }
            LaunchedEffect(measured, collapsed, target, dragging) {
                if (!measured || dragging) return@LaunchedEffect
                // Launched outside this effect, so a new target takes over the running spring with its velocity.
                scope.launch {
                    // Lifted before the sheet grows and lowered once it is down, so the logo is not under it on the way.
                    overlap = maxOf(overlap, target - collapsed)
                    if (settled) {
                        // A growing sheet first slides over the map; the map gives up the space once it is covered.
                        covered = minOf(collapsed, height.value.roundToInt())
                        height.animateTo(target.toFloat(), TaxidoMotionTokens.sheetSpring(1f))
                    } else {
                        height.snapTo(target.toFloat())
                        settled = true
                    }
                    covered = collapsed
                    overlap = target - collapsed
                }
            }

            val mapHeight = (viewport - if (covered >= 0) covered else collapsed).coerceIn(0, viewport)
            CompositionLocalProvider(LocalMapCovered provides with(density) { overlap.toDp() }) {
                map(Modifier.fillMaxWidth().height(with(density) { mapHeight.toDp() }))
            }
            Box(Modifier.fillMaxWidth().layout { measurable, limits ->
                val edge = if (settled) minOf(height.value.roundToInt(), collapsed) else collapsed
                val free = (viewport - edge).coerceIn(0, viewport)
                val placeable = measurable.measure(limits.copy(minHeight = free, maxHeight = free))
                layout(placeable.width, free) { placeable.place(0, 0) }
            }, content = overlay)

            val short = (if (expanded) expandedLimit else collapsedLimit) < chrome + touch
            var travelled by remember { mutableFloatStateOf(0f) }
            val drag = rememberDraggableState { delta ->
                travelled += delta
                scope.launch { height.snapTo((height.value - delta).coerceIn(collapsed.toFloat(), maxOf(collapsed, minOf(natural, expandedLimit)).toFloat())) }
            }
            Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth().layout { measurable, limits ->
                // The live window limit applies at once, so the keyboard never pushes the footer out of view.
                val size = minOf(height.value.roundToInt(), expandedLimit, limits.maxHeight)
                val placeable = measurable.measure(if (settled) limits.copy(minHeight = size, maxHeight = size)
                    else limits.copy(minHeight = 0, maxHeight = minOf(if (expanded) expandedLimit else collapsedLimit, limits.maxHeight)))
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }, shape = BottomSheetDefaults.ExpandedShape, color = LocalTaxidoColors.current.surface, shadowElevation = BottomSheetDefaults.Elevation) {
                Column(sheetModifier.fillMaxWidth().then(if (short) Modifier.verticalScroll(scroll) else Modifier)) {
                    Column(Modifier.fillMaxWidth().onSizeChanged { headerHeight = it.height }) {
                        Box(Modifier.semantics { stateDescription = if (expanded) "Rozbalený" else "Zbalený" }
                            .draggable(drag, Orientation.Vertical, onDragStarted = { travelled = 0f; dragging = true }, onDragStopped = { velocity ->
                                dragging = false
                                val next = with(density) { sheetExpands(expanded, travelled, velocity, TaxidoSpacing.sm.toPx(), 125.dp.toPx()) }
                                if (next != expanded) changeExpanded(next)
                            })) {
                            TaxidoSheetHandle(if (expanded) "Zbaliť $name" else "Rozbaliť $name") { changeExpanded(!expanded) }
                        }
                        header()
                    }
                    Box(Modifier.fillMaxWidth().then(if (short) Modifier else Modifier.weight(1f, fill = settled))) {
                        Box(Modifier.fillMaxWidth().then(if (short) Modifier else Modifier.verticalScroll(scroll))
                            .onSizeChanged { bodyHeight = it.height }) { content() }
                    }
                    Box(Modifier.fillMaxWidth().onSizeChanged { footerHeight = it.height }) { footer() }
                }
            }
        }
    }
}
