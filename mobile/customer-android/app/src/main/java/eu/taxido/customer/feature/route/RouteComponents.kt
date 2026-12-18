package eu.taxido.customer.feature.route

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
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
        val draft = state.editingDraft
        draft.entries().forEach { entry ->
            key(entry.id) {
                RouteSelectionRow(entry.title, entry.point?.label ?: "Vyberte miesto", entry.id == state.target, Role.Button, { target(entry.id) })
                val index = draft.stops.indexOfFirst { it.id == entry.id }
                if (index >= 0 && entry.id == state.target) {
                    val confirmed = state.pendingVia == null
                    TaxidoButton("Vyššie: zastávka ${index + 1}", { move(entry.id, -1) }, variant = TaxidoButtonVariant.TEXT, enabled = confirmed && index > 0)
                    TaxidoButton("Nižšie: zastávka ${index + 1}", { move(entry.id, 1) }, variant = TaxidoButtonVariant.TEXT, enabled = confirmed && index < draft.stops.lastIndex)
                    TaxidoButton("Odstrániť: zastávka ${index + 1}", { remove(entry.id) }, variant = TaxidoButtonVariant.TEXT)
                }
            }
        }
        TaxidoButton("Pridať zastávku (${draft.stops.size}/8)", add, variant = TaxidoButtonVariant.TEXT,
            enabled = state.pendingVia == null && draft.stops.size < 8)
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
    val focusManager = LocalFocusManager.current
    TaxidoTextField(state.query, query, "Adresa alebo miesto", Modifier.fillMaxWidth(), focus,
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }))
    if (state.query.trim().length < 3) Text("Zadajte aspoň 3 znaky.", style = MaterialTheme.typography.bodyMedium)
    if (state.busy) RouteStatusPanel("Overujeme miesto…")
    if (state.noResults) TaxidoIllustratedEmpty(eu.taxido.customer.R.drawable.empty_search, "Adresa sa nenašla", "Skúste iný názov alebo ulicu.")
    else state.message?.let { RouteStatusPanel(it, warning = true) }
    state.suggestions.forEach { suggestion ->
        TaxidoButton(suggestion.label, { select(suggestion) }, Modifier.fillMaxWidth(), variant = TaxidoButtonVariant.TEXT, enabled = !state.busy)
    }
    if (google && state.suggestions.isNotEmpty()) GoogleAttribution()
}

@Composable
internal fun VehicleCategorySelector(selected: VehicleCategory, change: (VehicleCategory) -> Unit) {
    val c = LocalTaxidoColors.current
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
        VehicleCategory.entries.forEach { category ->
            val active = category == selected
            val image = when (category) {
                VehicleCategory.ECONOMY -> eu.taxido.customer.R.drawable.vehicle_economy
                VehicleCategory.BUSINESS -> eu.taxido.customer.R.drawable.vehicle_business
                VehicleCategory.XX7 -> eu.taxido.customer.R.drawable.vehicle_xx7
                else -> null
            }
            Surface(color = if (active) c.selected else c.surface, contentColor = c.foreground,
                shape = RoundedCornerShape(TaxidoDimensions.optionRadius),
                border = BorderStroke(if (active) 2.dp else 1.dp, if (active) c.primary else c.divider)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 88.dp).selectable(active, role = Role.RadioButton) { change(category) }
                    .padding(TaxidoSpacing.base), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                    if (image != null) androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(image), null,
                        Modifier.size(80.dp, 48.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                    else TaxidoGlyph(eu.taxido.customer.R.drawable.ui_car)
                    Column(Modifier.weight(1f)) {
                        Text(category.displayName(), style = MaterialTheme.typography.titleMedium)
                        Text(category.description(), style = MaterialTheme.typography.bodySmall, color = c.mutedForeground)
                        if (active) Text("Vybrané", style = MaterialTheme.typography.bodySmall, color = c.primary)
                    }
                    RadioButton(active, onClick = null)
                }
            }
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
    Text("Kategória: ${state.draft.vehicleCategory.displayName()}")
    if (state.quote == null && state.knownQuoteId != null) TaxidoButton("Obnoviť známu ponuku", { recover(state.knownQuoteId) }, variant = TaxidoButtonVariant.SECONDARY, enabled = !state.busy)
    if (status == QuotePresentation.VALID) state.quote?.let { quote ->
        if (quote.road == null) Text("Cestná geometria nie je dostupná. Potvrdené zastávky zostávajú v prehľade.")
        Text(when (quote.availability) {
            eu.taxido.customer.feature.quote.QuoteAvailability.NO_NEARBY_DRIVER -> "Pri overení sa nenašiel vhodný vodič v okolí."
            eu.taxido.customer.feature.quote.QuoteAvailability.SERVICE_NOT_READY -> "Dostupnosť tejto kategórie sa teraz nedá overiť."
            eu.taxido.customer.feature.quote.QuoteAvailability.CANDIDATE_DETECTED -> "Pri overení bol v okolí vhodný vodič. Prijatie jazdy ešte nie je potvrdené."
            else -> "Aktuálnu dostupnosť vodiča nepoznáme."
        })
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
        quote.distanceMeters?.let { Text("Cestná vzdialenosť: ${it.movePointLeft(3).stripTrailingZeros().toPlainString()} km") }
        quote.durationSeconds?.let { Text("Čas jazdy: ${it.divide(60.toBigDecimal(), 1, RoundingMode.HALF_UP).toPlainString()} min") }
        if (quote.googleRoute) GoogleAttribution()
        Text("Bez DPH: ${quote.netTotal.toPlainString()} €")
        Text("DPH ${quote.vatPercent.toPlainString()} %: ${quote.vatTotal.toPlainString()} €")
        Text("Platí do: ${DateTimeFormatter.ofPattern("d. M. yyyy HH:mm:ss").withZone(ZoneId.systemDefault()).format(quote.expiresAt)}", style = MaterialTheme.typography.bodyMedium)
    }
}
