package eu.taxido.customer.feature.route

import eu.taxido.customer.feature.rideoptions.formatEuro
import eu.taxido.customer.feature.rideoptions.formatDecimal
import eu.taxido.customer.feature.rideoptions.VehicleCard
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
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
internal fun RouteStatusPanel(message: String?, warning: Boolean = false) =
    TaxidoFormFeedback(message, if (warning) TaxidoFeedbackTone.WARNING else TaxidoFeedbackTone.INFO)

internal fun fieldLabel(entry: RouteEntry) = when (entry.id) { "pickup" -> "Nástup"; else -> "Cieľ" }

/** One connected card. Tapping an end opens search for that exact point; the active one is outlined. */
@Composable
internal fun RouteFields(state: RouteState, search: PlaceSearchState, open: (String) -> Unit, clear: (String) -> Unit,
    query: (String) -> Unit, swap: () -> Unit, queryFocus: FocusRequester = remember { FocusRequester() }) {
    val c = LocalTaxidoColors.current
    val draft = state.editingDraft
    val entries = draft.entries()
    Surface(Modifier.fillMaxWidth(), color = c.surface, contentColor = c.foreground, shape = RoundedCornerShape(TaxidoDimensions.optionRadius),
        border = BorderStroke(1.dp, c.border)) {
        Row(Modifier.padding(start = TaxidoSpacing.base, end = TaxidoSpacing.xs), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                entries.forEachIndexed { index, entry ->
                    key(entry.id) {
                        val active = entry.id == state.target
                        TaxidoRouteStopRow(if (entry.id == "pickup") RouteStop.PICKUP else RouteStop.DESTINATION, index == 0, index == entries.lastIndex) {
                            Box(Modifier.weight(1f).padding(vertical = TaxidoSpacing.xs)) {
                                if (state.searching && active) RouteQueryField(fieldLabel(entry), search.query, query, entry.id, queryFocus)
                                else RouteAddressField(entry, active, { open(entry.id) }, { clear(entry.id) })
                            }
                        }
                    }
                }
            }
            // While an address is typed, the row keeps its full width for the text.
            if (!state.searching) Box(Modifier.testTag("route-swap")) {
                TaxidoIconButton(TaxidoIcons.Swap, "Vymeniť miesta", enabled = draft.pickup != null || draft.dropoff != null, action = swap)
            }
        }
    }
}

@Composable
private fun RouteAddressField(entry: RouteEntry, active: Boolean, open: () -> Unit, clear: () -> Unit) {
    val c = LocalTaxidoColors.current
    val label = fieldLabel(entry)
    Surface(Modifier.fillMaxWidth(), color = c.surface, contentColor = c.foreground, shape = RoundedCornerShape(TaxidoDimensions.inputRadius),
        border = if (active) BorderStroke(2.dp, c.primary) else null) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).heightIn(min = 56.dp)
                .testTag("route-field-${entry.id}").clickable(role = Role.Button, onClick = open)
                .semantics { if (active) stateDescription = "Vybrané" }
                .padding(horizontal = TaxidoSpacing.md, vertical = TaxidoSpacing.sm), verticalArrangement = Arrangement.Center) {
                Text(label, style = MaterialTheme.typography.bodySmall, color = c.mutedForeground)
                Text(entry.point?.label ?: "Vyberte miesto", style = MaterialTheme.typography.bodyLarge,
                    color = if (entry.point == null) c.mutedForeground else c.foreground)
            }
            if (entry.point != null) TaxidoIconButton(TaxidoIcons.Close, "Vymazať: $label", action = clear)
        }
    }
}

@Composable
private fun RouteQueryField(label: String, value: String, change: (String) -> Unit, id: String, focus: FocusRequester) {
    LaunchedEffect(id) { focus.requestFocus() }
    val focusManager = LocalFocusManager.current
    TaxidoTextField(value, change, label, Modifier.fillMaxWidth().testTag("route-query"), focus,
        singleLine = true, keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        trailingIcon = if (value.isNotEmpty()) { { TaxidoIconButton(TaxidoIcons.Close, "Vymazať text: $label") { change("") } } } else null)
}

/** One list row for an action such as "Vybrať na mape"; always at least the touch minimum. */
@Composable
internal fun RouteActionRow(icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(vertical = TaxidoSpacing.sm), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
        TaxidoGlyph(icon)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            color = if (enabled) LocalTaxidoColors.current.foreground else LocalTaxidoColors.current.mutedForeground)
        TaxidoGlyph(TaxidoIcons.Forward)
    }
}

/** Place search state only; provider requests stay in PlaceSearchController, never in composition. */
@Composable
internal fun PlaceResults(state: PlaceSearchState, select: (PlaceSuggestion) -> Unit, google: Boolean, edit: () -> Unit) {
    if (state.query.trim().length < 3) Text("Zadajte aspoň 3 znaky.", style = MaterialTheme.typography.bodyMedium)
    if (state.busy) RouteStatusPanel("Overujeme miesto…")
    if (state.noResults) TaxidoEmptyState("Adresu sme nenašli", "Skúste iný názov alebo ulicu.",
        illustration = eu.taxido.customer.R.drawable.illustration_address_not_found) {
        TaxidoButton("Upraviť vyhľadávanie", edit, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
    }
    else state.message?.let { RouteStatusPanel(it, warning = true) }
    val muted = LocalTaxidoColors.current.mutedForeground
    state.suggestions.forEach { suggestion ->
        val split = suggestion.label.indexOf(", ")
        val text = buildAnnotatedString {
            if (split > 0) {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(suggestion.label.substring(0, split)) }
                withStyle(SpanStyle(color = muted)) { append(suggestion.label.substring(split)) }
            } else withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(suggestion.label) }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(enabled = !state.busy, role = Role.Button) { select(suggestion) }
            .padding(vertical = TaxidoSpacing.sm), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            TaxidoGlyph(TaxidoIcons.Place)
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            TaxidoGlyph(TaxidoIcons.Forward)
        }
    }
    if (google && state.suggestions.isNotEmpty()) GoogleAttribution()
}

@Composable
internal fun AddressPicker(state: PlaceSearchState, query: (String) -> Unit, select: (PlaceSuggestion) -> Unit, google: Boolean) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val focusManager = LocalFocusManager.current
    TaxidoTextField(state.query, query, "Adresa alebo miesto", Modifier.fillMaxWidth(), focus, leadingIcon = TaxidoIcons.Search,
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }))
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    PlaceResults(state, select, google) { focus.requestFocus(); keyboard?.show() }
}

/** The same four rows without estimates: a category can still be chosen and priced by its binding quote. */
@Composable
internal fun VehicleCategorySelector(selected: VehicleCategory, change: (VehicleCategory) -> Unit) {
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
        VehicleCategory.entries.forEach { category -> VehicleCard(category, category.displayName(), category == selected, { change(category) }) }
    }
}

/** Both ends with their visible labels, for the quote and the checkout. */
internal fun RouteDraft.stopLines() = entries().map { entry ->
    RouteStopLine(if (entry.id == "pickup") RouteStop.PICKUP else RouteStop.DESTINATION, entry.point?.label ?: "Vyberte miesto", label = entry.title)
}

@Composable
internal fun QuoteReview(state: RouteState, recover: (UUID) -> Unit, category: () -> Unit, edit: () -> Unit, bookingAvailable: Boolean = false) {
    val status = state.quotePresentation()
    if (status == QuotePresentation.VALID) state.quote?.let { PriceSummary(it) }
    else RouteStatusPanel(when (status) {
        QuotePresentation.LOADING -> "Overujeme trasu a cenu…"
        QuotePresentation.EXPIRED -> "Cenová ponuka už neplatí. Vyžiadajte novú cenu."
        QuotePresentation.REQUEST_UNKNOWN -> "Výsledok výpočtu nie je potvrdený. Požiadavku automaticky neopakujeme."
        QuotePresentation.UNAVAILABLE -> "Cenová ponuka nie je dostupná."
        QuotePresentation.PROTOCOL_ERROR -> "Ponuku nemožno bezpečne zobraziť."
        QuotePresentation.SESSION_CHANGED -> "Vaše prihlásenie sa zmenilo. Otvorte trasu znova."
        else -> "Cenu, cestnú vzdialenosť a čas vypočítame podľa platnej tarify. Výpočet spustíte potvrdením."
    }, warning = status !in listOf(QuotePresentation.LOADING, QuotePresentation.NOT_REQUESTED))
    Text("Vaša trasa", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    TaxidoRouteStops(state.draft.stopLines())
    Text("Kategória: ${state.draft.vehicleCategory.displayName()}")
    if (state.quote == null && state.knownQuoteId != null) TaxidoButton("Obnoviť známu ponuku", { recover(state.knownQuoteId) }, variant = TaxidoButtonVariant.SECONDARY, enabled = !state.busy)
    if (status == QuotePresentation.VALID) state.quote?.let { quote ->
        if (quote.road == null) Text("Trasu sa nepodarilo zobraziť na mape. Miesto nástupu a cieľ zostávajú v prehľade.")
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
        Text("Cena jazdy", style = MaterialTheme.typography.labelLarge)
        Text("${formatEuro(quote.grossTotal)} s DPH", style = TaxidoType.price,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Spacer(Modifier.height(TaxidoSpacing.base))
        quote.distanceMeters?.let { Text("Cestná vzdialenosť: ${formatDecimal(it.movePointLeft(3))} km") }
        quote.durationSeconds?.let { Text("Čas jazdy: ${formatDecimal(it.divide(60.toBigDecimal(), 1, RoundingMode.HALF_UP))} min") }
        if (quote.googleRoute) GoogleAttribution()
        Text("Bez DPH: ${formatEuro(quote.netTotal)}")
        Text("DPH ${formatDecimal(quote.vatPercent)} %: ${formatEuro(quote.vatTotal)}")
        Text("Platí do: ${DateTimeFormatter.ofPattern("d. M. yyyy HH:mm:ss").withZone(ZoneId.systemDefault()).format(quote.expiresAt)}", style = MaterialTheme.typography.bodyMedium)
    }
}
