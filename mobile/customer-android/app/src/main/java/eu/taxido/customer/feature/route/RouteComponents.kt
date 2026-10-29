package eu.taxido.customer.feature.route

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.*
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.places.*
import eu.taxido.customer.feature.quote.QuoteView
import java.math.RoundingMode
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

@Composable
internal fun RouteStatusPanel(message: String, warning: Boolean = false) {
    val c = LocalTaxidoColors.current
    Surface(color = if (warning) c.warningBackground else c.surfaceAlt,
        contentColor = if (warning) c.warning else c.foreground, shape = RoundedCornerShape(TaxidoDimensions.inputRadius)) {
        Text(message, Modifier.fillMaxWidth().padding(TaxidoSpacing.base).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun RoutePointsEditor(state: RouteState, target: (String) -> Unit, add: () -> Unit,
    remove: (String) -> Unit, move: (String, Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
        state.draft.entries().forEach { entry ->
            key(entry.id) {
                RouteSelectionRow(entry.title, entry.point?.label ?: "Vyberte miesto", entry.id == state.target, Role.Button, { target(entry.id) })
                val index = state.draft.stops.indexOfFirst { it.id == entry.id }
                if (index >= 0 && entry.id == state.target) {
                    TaxidoButton("Vyššie: VIA ${index + 1}", { move(entry.id, -1) }, variant = TaxidoButtonVariant.TEXT, enabled = index > 0)
                    TaxidoButton("Nižšie: VIA ${index + 1}", { move(entry.id, 1) }, variant = TaxidoButtonVariant.TEXT, enabled = index < state.draft.stops.lastIndex)
                    TaxidoButton("Odstrániť: VIA ${index + 1}", { remove(entry.id) }, variant = TaxidoButtonVariant.TEXT)
                }
            }
        }
        TaxidoButton("Pridať zastávku (${state.draft.stops.size}/8)", add, variant = TaxidoButtonVariant.TEXT, enabled = state.draft.stops.size < 8)
    }
}

@Composable
private fun RouteSelectionRow(title: String, description: String?, selected: Boolean, role: Role, onClick: () -> Unit) {
    val c = LocalTaxidoColors.current
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    Surface(Modifier.fillMaxWidth().padding(TaxidoDimensions.focusGap),
        color = if (selected) c.selected else c.surface, contentColor = if (selected) c.onSelected else c.foreground,
        border = BorderStroke(if (focused) TaxidoDimensions.focusWidth else TaxidoDimensions.focusWidth / 3,
            if (focused) c.focus else if (selected) c.primary else c.border), shape = RoundedCornerShape(TaxidoDimensions.optionRadius)) {
        Column(Modifier.fillMaxWidth().heightIn(min = TaxidoDimensions.touchMin)
            .selectable(selected, interactionSource = interactions, indication = null, role = role, onClick = onClick)
            .semantics { if (selected) stateDescription = "Vybrané" }.padding(TaxidoSpacing.base)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (description != null) {
                Spacer(Modifier.height(TaxidoSpacing.xs))
                Text(description, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
internal fun AddressPicker(state: PlaceSearchState, query: (String) -> Unit, select: (PlaceSuggestion) -> Unit, google: Boolean) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TaxidoTextField(state.query, query, "Adresa alebo miesto", Modifier.fillMaxWidth(), focus)
    Text("Zadajte aspoň 3 znaky. Miesto sa potvrdí až po overení súradníc.", style = MaterialTheme.typography.bodyMedium)
    if (state.busy) RouteStatusPanel("Overujeme miesto…")
    state.message?.let { RouteStatusPanel(it, warning = true) }
    state.suggestions.forEach { suggestion ->
        TaxidoButton(suggestion.label, { select(suggestion) }, Modifier.fillMaxWidth(), variant = TaxidoButtonVariant.TEXT, enabled = !state.busy)
    }
    if (google && state.suggestions.isNotEmpty()) GoogleAttribution()
}

@Composable
internal fun VehicleCategorySelector(selected: VehicleCategory, change: (VehicleCategory) -> Unit) {
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
        VehicleCategory.entries.forEach { category ->
            RouteSelectionRow(category.name, if (category == selected) "Vybrané" else null,
                selected == category, Role.RadioButton, { change(category) })
        }
    }
}

@Composable
internal fun QuoteReview(state: RouteState, recover: (UUID) -> Unit, category: () -> Unit, edit: () -> Unit, bookingAvailable: Boolean = false) {
    val status = state.quotePresentation()
    if (status == QuotePresentation.VALID) state.quote?.let { PriceSummary(it) }
    else RouteStatusPanel(when (status) {
        QuotePresentation.LOADING -> "Server overuje trasu a cenu…"
        QuotePresentation.EXPIRED -> "Cenová ponuka už neplatí. Vyžiadajte novú cenu."
        QuotePresentation.REQUEST_UNKNOWN -> "Výsledok výpočtu nie je potvrdený. Požiadavku automaticky neopakujeme."
        QuotePresentation.UNAVAILABLE -> "Cenová ponuka nie je dostupná."
        QuotePresentation.PROTOCOL_ERROR -> "Ponuku nemožno bezpečne zobraziť."
        QuotePresentation.SESSION_CHANGED -> "Relácia sa zmenila. Overte zákaznícky účet."
        else -> "Cenu, cestnú vzdialenosť a čas vypočíta server podľa platnej tarify. Výpočet spustíte potvrdením."
    }, warning = status !in listOf(QuotePresentation.LOADING, QuotePresentation.NOT_REQUESTED))
    Text("Vaša trasa", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    state.draft.entries().forEach { entry ->
        Column {
            Text(entry.title, style = MaterialTheme.typography.labelLarge, color = LocalTaxidoColors.current.mutedForeground)
            Text(entry.point?.label ?: "Vyberte miesto")
        }
    }
    Text("Kategória: ${state.draft.vehicleCategory.name}")
    if (state.quote == null && state.knownQuoteId != null) TaxidoButton("Obnoviť známu ponuku", { recover(state.knownQuoteId) }, variant = TaxidoButtonVariant.SECONDARY, enabled = !state.busy)
    if (status == QuotePresentation.VALID) state.quote?.let { quote ->
        TaxidoButton("Overiť existujúcu ponuku", { recover(quote.quoteId) }, variant = TaxidoButtonVariant.TEXT, enabled = !state.busy)
    }
    RouteStatusPanel(if (bookingAvailable) "Čas jazdy nie je čas príjazdu vodiča. Jazdu objednáte až samostatným potvrdením."
        else "Čas jazdy nie je čas príjazdu vodiča. Jazda ešte nie je objednaná. Objednávanie zatiaľ nie je dostupné.")
    TaxidoButton("Zmeniť kategóriu", category, variant = TaxidoButtonVariant.TEXT)
    TaxidoButton("Upraviť body trasy", edit, variant = TaxidoButtonVariant.TEXT)
}

@Composable
private fun PriceSummary(quote: QuoteView) {
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Text("Cena zo servera", style = MaterialTheme.typography.labelLarge)
        Text("${quote.grossTotal.setScale(2).toPlainString()} € s DPH", style = TaxidoType.price,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Spacer(Modifier.height(TaxidoSpacing.base))
        Text("Cestná vzdialenosť: ${quote.distanceMeters.movePointLeft(3).stripTrailingZeros().toPlainString()} km")
        Text("Čas jazdy: ${quote.durationSeconds.divide(60.toBigDecimal(), 1, RoundingMode.HALF_UP).toPlainString()} min")
        Text("Bez DPH: ${quote.netTotal.toPlainString()} €")
        Text("DPH ${quote.vatPercent.toPlainString()} %: ${quote.vatTotal.toPlainString()} €")
        Text("Platí do: ${DateTimeFormatter.ofPattern("d. M. yyyy HH:mm:ss").withZone(ZoneId.systemDefault()).format(quote.expiresAt)}", style = MaterialTheme.typography.bodyMedium)
    }
}
