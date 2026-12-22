package eu.taxido.customer.feature.rideoptions

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.background
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.taxido.customer.R
import eu.taxido.customer.core.ui.design.LocalTaxidoColors
import eu.taxido.customer.core.ui.design.TaxidoButton
import eu.taxido.customer.core.ui.design.TaxidoButtonVariant
import eu.taxido.customer.core.ui.design.TaxidoDimensions
import eu.taxido.customer.core.ui.design.TaxidoGlyph
import eu.taxido.customer.core.ui.design.TaxidoSpacing
import eu.taxido.customer.core.ui.design.TaxidoType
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
        shared?.let { StatusMessage(it, ui.rows.first().tone == RowTone.WARNING) }
        // Inside an already scrolling screen the rows must not scroll a second time.
        if (ui.rows.isNotEmpty()) Column((if (scrollRows) Modifier.heightIn(max = maxRowsHeight).verticalScroll(rememberScrollState()) else Modifier)
            .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
            ui.rows.forEach { row -> VehicleOptionRow(row, shared == null, onSelect) }
        }
        // Placeholders keep the panel's size while the four estimates load; they never carry a price.
        if (ui.rows.isEmpty() && ui.stage == VehicleSelectionStage.LOADING) VehicleCategory.entries.forEach { VehicleSkeleton(it) }
        // Estimates are already on the cards; only a binding or changed price is repeated.
        if (ui.priceText != null && (ui.binding || ui.stage == VehicleSelectionStage.PRICE_CHANGED)) VehiclePriceBlock(ui)
        ui.message?.let { StatusMessage(it, ui.warning) }
        if (ui.stage == VehicleSelectionStage.PRICE_CHANGED || ui.stage == VehicleSelectionStage.OFFER_READY)
            TaxidoButton("Zmeniť kategóriu", onDeclinePriceChange, Modifier.fillMaxWidth(), variant = TaxidoButtonVariant.TEXT)
        if (showAction) VehicleSelectionAction(ui, onAction)
    }
}

/** The single contextual action; a screen with a fixed footer places it there. */
@Composable
fun VehicleSelectionAction(ui: VehicleSelectionUi, onAction: (VehicleAction) -> Unit, checking: Boolean = false) {
    // While the binding quote is being fetched the button shows it and cannot be tapped again.
    TaxidoButton(if (checking) "Overujeme cenu…" else ui.cta.label, { onAction(ui.cta.action) }, Modifier.fillMaxWidth(),
        enabled = !checking && ui.cta.enabled && ui.cta.action != VehicleAction.NONE, loading = checking || ui.cta.busy)
}

@Composable
private fun VehicleSkeleton(category: VehicleCategory) {
    val c = LocalTaxidoColors.current
    Surface(Modifier.fillMaxWidth().heightIn(min = 76.dp).clearAndSetSemantics {}, color = c.surfaceAlt,
        shape = RoundedCornerShape(TaxidoDimensions.optionRadius)) {
        Row(Modifier.padding(TaxidoSpacing.sm), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
            Image(painterResource(category.rideOptionImage()), null, Modifier.size(width = 92.dp, height = 56.dp),
                contentScale = ContentScale.Fit, alpha = 0.35f)
            Box(Modifier.weight(1f).height(14.dp).background(c.divider, RoundedCornerShape(7.dp)))
            Box(Modifier.size(56.dp, 14.dp).background(c.divider, RoundedCornerShape(7.dp)))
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
private fun StatusMessage(text: String, warning: Boolean) {
    val c = LocalTaxidoColors.current
    Surface(color = if (warning) c.warningBackground else c.surfaceAlt, contentColor = if (warning) c.warning else c.foreground,
        shape = RoundedCornerShape(TaxidoDimensions.inputRadius)) {
        Text(text, Modifier.fillMaxWidth().padding(TaxidoSpacing.md).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall)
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
                TaxidoGlyph(R.drawable.ui_check)
                Text("Vybrané", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    Surface(color = if (row.selected) fill else c.surface, contentColor = if (muted) c.mutedForeground else c.foreground,
        shape = RoundedCornerShape(TaxidoDimensions.optionRadius),
        border = if (row.selected) BorderStroke(2.dp, c.primary) else BorderStroke(1.dp, c.divider)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 76.dp)
            .selectable(row.selected, enabled = row.selectable, role = Role.RadioButton) { onSelect(row.category) }
            .semantics(mergeDescendants = true) { if (row.selected) stateDescription = "Vybrané" }
            .padding(TaxidoSpacing.sm), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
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
}
