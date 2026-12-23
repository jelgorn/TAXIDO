package eu.taxido.customer.core.ui.design

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.taxido.customer.R

/** Approved wordmark, matched to the active Taxido theme rather than the system setting. */
@Composable
fun TaxidoWordmark(modifier: Modifier = Modifier) {
    val logo = if (LocalTaxidoColors.current.background.luminance() < .5f) R.drawable.taxido_wordmark_dark
        else R.drawable.taxido_wordmark_light
    Image(painterResource(logo), "TAXIDO", modifier)
}

@Composable
fun TaxidoGlyph(@DrawableRes icon: Int, modifier: Modifier = Modifier, description: String? = null, size: Dp = 24.dp) {
    Icon(painterResource(icon), description, modifier.size(size))
}

@Composable
fun TaxidoIconButton(@DrawableRes icon: Int, label: String, enabled: Boolean = true, action: () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    IconButton(action, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).taxidoFocusRing(interactions, CircleShape)
        .taxidoPressScale(interactions), enabled = enabled, interactionSource = interactions) { TaxidoGlyph(icon, description = label) }
}

@Composable
fun TaxidoTopBar(title: String, back: (() -> Unit)? = null, end: @Composable () -> Unit = {}) {
    Surface(color = LocalTaxidoColors.current.background) {
        Row(Modifier.fillMaxWidth().padding(horizontal = TaxidoSpacing.base),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
            back?.let { TaxidoIconButton(TaxidoIcons.Back, "Späť", action = it) }
            Text(title, Modifier.weight(1f).padding(vertical = TaxidoSpacing.base).semantics { heading() }, style = TaxidoType.sectionHeading)
            end()
        }
    }
}

@Composable
fun TaxidoMenuRow(@DrawableRes icon: Int, title: String, supporting: String? = null, action: () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    // A full-width row keeps its ripple; scaling it would detach it from the list.
    Surface(onClick = action, modifier = Modifier.taxidoFocusRing(interactions, MaterialTheme.shapes.medium),
        color = LocalTaxidoColors.current.surface, shape = MaterialTheme.shapes.medium, interactionSource = interactions) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(TaxidoSpacing.base),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            TaxidoGlyph(icon)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelLarge)
                supporting?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = LocalTaxidoColors.current.mutedForeground) }
            }
            TaxidoGlyph(TaxidoIcons.Forward)
        }
    }
}

/**
 * The only skeleton of the app: one pulse for the whole [content], which is built from [TaxidoSkeletonBlock]s sized like
 * the real content. Static when system animations are off, idle when scrolled away, and never carries data.
 * It has no padding of its own, so the content takes its place without a jump. No spinner or loading text stands next to
 * it: [label] is spoken only. Pass null when a heading of the screen already announces the state.
 */
@Composable
fun TaxidoLoadingSkeleton(modifier: Modifier = Modifier, label: String? = "Načítava sa",
    content: @Composable ColumnScope.() -> Unit) {
    var onScreen by remember { mutableStateOf(false) }
    // Starts and ends at full opacity: no jump on start, and reduced motion rests on the plain geometry.
    val pulse = if (onScreen) rememberInfiniteTransition(label = "skeleton").animateFloat(1f, 1f, infiniteRepeatable(keyframes {
        durationMillis = TaxidoMotionTokens.skeletonMs
        1f at 0 using TaxidoMotionTokens.standardEasing
        .5f at durationMillis / 2 using TaxidoMotionTokens.standardEasing
    }), label = "skeletonAlpha") else null
    Column(modifier.fillMaxWidth().onVisibilityChanged(minFractionVisible = .01f) { onScreen = it }
        .graphicsLayer { alpha = pulse?.value ?: 1f }
        .clearAndSetSemantics { label?.let { contentDescription = it } },
        verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md), content = content)
}

/** One placeholder shape; the caller gives it the size of the content it stands for. */
@Composable
fun TaxidoSkeletonBlock(modifier: Modifier) {
    Box(modifier.background(LocalTaxidoColors.current.surfaceRaised, MaterialTheme.shapes.small))
}

/** One line of text: a blank text in the real [style] gives the height, because large fonts do not scale linearly. */
@Composable
fun TaxidoSkeletonLine(fraction: Float, style: TextStyle, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth()) {
        Text(" ", style = style)
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterStart) {
            TaxidoSkeletonBlock(Modifier.fillMaxWidth(fraction).fillMaxHeight(.7f))
        }
    }
}
