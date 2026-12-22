package eu.taxido.customer.feature.rideoptions

import eu.taxido.customer.core.ui.design.TaxidoIcons
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
import eu.taxido.customer.R
import eu.taxido.customer.core.ui.design.LocalTaxidoColors
import eu.taxido.customer.core.ui.design.TaxidoButton
import eu.taxido.customer.core.ui.design.TaxidoButtonVariant
import eu.taxido.customer.core.ui.design.TaxidoDimensions
import eu.taxido.customer.core.ui.design.TaxidoFeedbackTone
import eu.taxido.customer.core.ui.design.TaxidoFormFeedback
import eu.taxido.customer.core.ui.design.TaxidoGlyph
import eu.taxido.customer.core.ui.design.TaxidoIllustration
import eu.taxido.customer.core.ui.design.TaxidoLoadingSkeleton
import eu.taxido.customer.core.ui.design.TaxidoMotionTokens
import eu.taxido.customer.core.ui.design.TaxidoSkeletonBlock
import eu.taxido.customer.core.ui.design.TaxidoSpacing
import eu.taxido.customer.core.ui.design.TaxidoType
import eu.taxido.customer.core.ui.design.taxidoFocusRing
import eu.taxido.customer.core.ui.design.taxidoPressScale
import eu.taxido.customer.feature.route.VehicleCategory
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Approved WebP vehicle photos (same set as the web picker). */
@DrawableRes
fun VehicleCategory.rideOptionImage(): Int = when (this) {
    VehicleCategory.ECONOMY -> R.drawable.vehicle_comfort_v2
    VehicleCategory.BUSINESS -> R.drawable.vehicle_business_v2
    VehicleCategory.FIRST_CLASS -> R.drawable.vehicle_first_class_v2
    VehicleCategory.XX7 -> R.drawable.vehicle_xxl_v2
}

private val validityFormat = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

/**
 * Compact vehicle-selection content for a bottom panel: category rows, prominent price, state message and one contextual
 * CTA. Typed state and callbacks only; it performs no API calls and holds no state. The host supplies the sheet/container
 * and calls [onSelect], [onAction] and [onDeclinePriceChange] ("Zmeniť kategóriu" while an offer is held) on the (future) route ViewModel.
 */
@Composable
fun VehicleSelectionPanel(ui: VehicleSelectionUi, onSelect: (VehicleCategory) -> Unit, onAction: (VehicleAction) -> Unit,
    onDeclinePriceChange: () -> Unit, modifier: Modifier = Modifier, maxRowsHeight: Dp = 360.dp, showAction: Boolean = true,
    scrollRows: Boolean = true) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
        // One shared availability note is said once; differing categories keep their own.
        val shared = ui.rows.map { it.note }.distinct().singleOrNull()?.takeIf { ui.rows.size > 1 }
        StatusMessage(shared, ui.rows.firstOrNull()?.tone == RowTone.WARNING)
        // Inside an already scrolling screen the rows must not scroll a second time.
        if (ui.rows.isNotEmpty()) Column((if (scrollRows) Modifier.heightIn(max = maxRowsHeight).verticalScroll(rememberScrollState()) else Modifier)
            .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
            ui.rows.forEach { row -> VehicleOptionRow(row, shared == null, onSelect) }
        }
        // Below the list, so all four categories keep their place; the shared note above carries the meaning.
        if (ui.noDrivers) TaxidoIllustration(R.drawable.illustration_no_drivers, Modifier.align(Alignment.CenterHorizontally), 160.dp)
        // Placeholders keep the panel's size while the four estimates load; they never carry a price.
        // The message below already announces the loading.
        if (ui.rows.isEmpty() && ui.stage == VehicleSelectionStage.LOADING) TaxidoLoadingSkeleton(label = null) {
            Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) { VehicleCategory.entries.forEach { VehicleSkeleton(it) } }
        }
        // Estimates are already on the cards; only a binding or changed price is repeated.
        if (ui.priceText != null && (ui.binding || ui.stage == VehicleSelectionStage.PRICE_CHANGED)) VehiclePriceBlock(ui)
        StatusMessage(ui.message, ui.warning)
        if (ui.stage == VehicleSelectionStage.PRICE_CHANGED || ui.stage == VehicleSelectionStage.OFFER_READY)
            TaxidoButton("Zmeniť kategóriu", onDeclinePriceChange, Modifier.fillMaxWidth(), variant = TaxidoButtonVariant.TEXT)
        if (showAction) VehicleSelectionAction(ui, onAction)
    }
}

/** The single contextual action; a screen with a fixed footer places it there. */
@Composable
fun VehicleSelectionAction(ui: VehicleSelectionUi, onAction: (VehicleAction) -> Unit, checking: Boolean = false) {
    // While the binding quote is being fetched the button shows it and cannot be tapped again.
    val label = if (checking) "Overujeme cenu…" else ui.cta.label
    TaxidoButton(label, { onAction(ui.cta.action) }, Modifier.fillMaxWidth(),
        enabled = !checking && ui.cta.enabled && ui.cta.action != VehicleAction.NONE, loading = checking || ui.cta.busy, loadingLabel = label)
}

@Composable
private fun VehicleSkeleton(category: VehicleCategory) {
    val c = LocalTaxidoColors.current
    Surface(Modifier.fillMaxWidth().heightIn(min = 76.dp), color = c.surfaceAlt,
        shape = RoundedCornerShape(TaxidoDimensions.optionRadius)) {
        Row(Modifier.padding(TaxidoSpacing.sm), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
            Image(painterResource(category.rideOptionImage()), null, Modifier.size(width = 92.dp, height = 56.dp),
                contentScale = ContentScale.Fit, alpha = 0.35f)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                TaxidoSkeletonBlock(Modifier.fillMaxWidth(.6f).height(20.dp))
                TaxidoSkeletonBlock(Modifier.fillMaxWidth(.9f).height(14.dp))
            }
            TaxidoSkeletonBlock(Modifier.size(56.dp, 20.dp))
        }
    }
}

@Composable
private fun VehiclePriceBlock(ui: VehicleSelectionUi) {
    val c = LocalTaxidoColors.current
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        ui.priceCaption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.mutedForeground) }
        Text(ui.priceText.orEmpty(), style = TaxidoType.price)
        val until = ui.validUntil
        if (until != null) Text(
            (if (ui.binding || ui.stage == VehicleSelectionStage.PRICE_CHANGED) "Platí do " else "Odhad platí do ") + validityFormat.format(until),
            style = MaterialTheme.typography.bodySmall, color = c.mutedForeground)
    }
}

@Composable
private fun StatusMessage(text: String?, warning: Boolean) = ProvideTextStyle(MaterialTheme.typography.bodySmall) {
    // Small text keeps all four categories in view.
    TaxidoFormFeedback(text, if (warning) TaxidoFeedbackTone.WARNING else TaxidoFeedbackTone.INFO)
}

/** One selectable category card of either list. Only colour and outline move on selection, so its size stays. */
@Composable
internal fun VehicleCard(selected: Boolean, onSelect: () -> Unit, selectedFill: Color, content: Color, modifier: Modifier, padding: Dp,
    enabled: Boolean = true, row: @Composable RowScope.() -> Unit) {
    val c = LocalTaxidoColors.current
    val view = LocalView.current
    val interactions = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(TaxidoDimensions.optionRadius)
    val fill by animateColorAsState(if (selected) selectedFill else c.surface, TaxidoMotionTokens.standardTween(), label = "vehicleFill")
    val outline by animateColorAsState(if (selected) c.primary else c.divider, TaxidoMotionTokens.standardTween(), label = "vehicleOutline")
    val stroke by animateDpAsState(if (selected) 2.dp else 1.dp, TaxidoMotionTokens.standardTween(), label = "vehicleStroke")
    Surface(Modifier.taxidoPressScale(interactions).taxidoFocusRing(interactions, shape), color = fill, contentColor = content, shape = shape,
        border = BorderStroke(stroke, outline)) {
        Row(Modifier.fillMaxWidth().then(modifier)
            .selectable(selected, interactions, LocalIndication.current, enabled = enabled, role = Role.RadioButton) {
                // Confirms the changed choice only, never a price or an availability.
                if (!selected) ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.SEGMENT_TICK)
                onSelect()
            }
            .semantics(mergeDescendants = true) { if (selected) stateDescription = "Vybrané" }
            .padding(padding), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md), content = row)
    }
}

@Composable
private fun VehicleOptionRow(row: VehicleRowUi, showNote: Boolean, onSelect: (VehicleCategory) -> Unit) {
    val c = LocalTaxidoColors.current
    val muted = row.tone == RowTone.MUTED || !row.selectable && !row.selected
    // Light: neutral fill inside a dark frame. Dark: tinted fill inside a yellow frame.
    val fill = if (c.surface.luminance() < 0.5f) c.selected else c.surfaceAlt
    // With large text the price moves under the description, so names are not broken mid-word.
    val large = LocalDensity.current.fontScale > 1.3f
    val price: @Composable () -> Unit = {
        Column(horizontalAlignment = if (large) Alignment.Start else Alignment.End) {
            Text(row.priceText ?: "—", style = MaterialTheme.typography.titleLarge)
            if (row.selected) Row(verticalAlignment = Alignment.CenterVertically) {
                TaxidoGlyph(TaxidoIcons.Success)
                Text("Vybrané", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    VehicleCard(row.selected, { onSelect(row.category) }, fill, if (muted) c.mutedForeground else c.foreground,
        Modifier.heightIn(min = 76.dp), TaxidoSpacing.sm, enabled = row.selectable) {
        Image(painterResource(row.category.rideOptionImage()), null, if (large) Modifier.size(width = 56.dp, height = 40.dp) else Modifier.size(width = 92.dp, height = 56.dp),
            contentScale = ContentScale.Fit)
        Column(Modifier.weight(1f)) {
            Text(row.name, style = MaterialTheme.typography.titleMedium)
            Text(row.description, style = MaterialTheme.typography.bodySmall, color = c.mutedForeground)
            row.note?.takeIf { showNote }?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                color = if (row.tone == RowTone.WARNING) c.warning else c.mutedForeground) }
            if (large) price()
        }
        if (!large) price()
    }
}
