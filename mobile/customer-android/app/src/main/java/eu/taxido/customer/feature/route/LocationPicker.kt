package eu.taxido.customer.feature.route

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import eu.taxido.customer.core.maps.CustomerMapAdapter
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.places.PlaceSearchState

/** One picker for both ends of the ride. It edits a candidate only; the draft changes on confirmation. */
@Composable
internal fun LocationPicker(state: RouteState, search: PlaceSearchState, model: RouteViewModel, map: CustomerMapAdapter,
    locate: () -> Unit, back: () -> Unit) {
    val pickup = state.target == "pickup"
    val candidate = state.pendingMapPoint
    Column(Modifier.fillMaxSize()) {
        TaxidoTopBar(if (pickup) "Miesto nástupu" else "Cieľ jazdy", back)
        if (state.searching) Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(TaxidoSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            AddressPicker(search, model::queryAddress, model::suggestion, model.search.googleAttribution)
            TaxidoButton("Zrušiť vyhľadávanie", model::cancelEdit, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY)
        } else {
            TaxidoDestinationSearch("Vyhľadať adresu", Modifier.fillMaxWidth().padding(horizontal = TaxidoSpacing.base, vertical = TaxidoSpacing.sm), model::openSearch)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val other = if (pickup) state.draft.dropoff else state.draft.pickup
                map.PickerViewport(state.target, candidate?.coordinates ?: other?.coordinates, state.cameraRequest,
                    { model.previewMapPoint(RoutePoint(it, "", source = "MAP")) }, Modifier.fillMaxSize())
                Surface(Modifier.align(Alignment.BottomEnd).padding(TaxidoSpacing.base), shape = MaterialTheme.shapes.medium,
                    shadowElevation = TaxidoDimensions.sheetElevation) {
                    TaxidoIconButton(eu.taxido.customer.R.drawable.ui_target, "Vycentrovať na moju polohu", locate)
                }
            }
            Column(Modifier.fillMaxWidth().padding(TaxidoSpacing.base), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                Text(candidate?.label ?: "Posuňte mapu pod špendlík alebo vyhľadajte adresu.", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (state.locating) Text("Získavame jednu aktuálnu polohu…", style = MaterialTheme.typography.bodyMedium)
                state.message?.let { RouteStatusPanel(it, warning = true) }
                if (candidate?.googlePlace == true) GoogleAttribution()
                TaxidoButton(if (pickup) "Potvrdiť nástup" else "Potvrdiť cieľ", model::confirmMapPoint, Modifier.fillMaxWidth(),
                    enabled = candidate != null && !state.locating)
            }
        }
    }
}
