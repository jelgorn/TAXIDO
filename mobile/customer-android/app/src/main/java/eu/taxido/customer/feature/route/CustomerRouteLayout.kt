package eu.taxido.customer.feature.route

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.maps.CustomerMapSheet
import eu.taxido.customer.core.ui.design.*

/** A route-only sheet owner, mounted instead of Home's scaffold, never inside it. */
@Composable
internal fun CustomerRouteLayout(state: RouteState, imeVisible: Boolean, mapAvailable: Boolean = true, formOnly: Boolean = false,
    mapContent: @Composable (Modifier) -> Unit, back: () -> Unit,
    primary: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalTaxidoColors.current
    if (!mapAvailable) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val short = maxHeight < 500.dp || LocalDensity.current.fontScale > 1.3f || imeVisible
            val scroll = rememberScrollState()
            Column(Modifier.fillMaxSize()) {
            // The only way back stays in reach while the rest scrolls or the keyboard is open.
            TaxidoTopBar(if (formOnly) state.stepTitle() else "Vaša cesta", back)
            Column(Modifier.weight(1f).then(if (short) Modifier.verticalScroll(scroll) else Modifier)) {
                if (!formOnly && !state.searching) mapContent(Modifier.fillMaxWidth().height(96.dp))
                Column(Modifier.fillMaxWidth().then(if (short) Modifier else Modifier.weight(1f).verticalScroll(scroll))
                    .padding(TaxidoSpacing.lg), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
                    if (!formOnly) {
                        if (state.step != 2) Text("Krok ${state.step} z 3", style = MaterialTheme.typography.bodySmall, color = colors.mutedForeground)
                        Text(state.stepTitle(), style = TaxidoType.stepHeading, modifier = Modifier.semantics { heading() })
                    }
                    content()
                }
                if (!state.searching) Box(Modifier.fillMaxWidth().padding(TaxidoSpacing.base)) { primary() }
            }
            }
        }
        return
    }
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(state.searching, imeVisible) { if (state.searching || imeVisible) expanded = true }
    Column(Modifier.fillMaxSize()) {
        TaxidoTopBar("Vaša cesta", back)
        val vehicles = state.step == 2
        val scroll = rememberScrollState()
        LaunchedEffect(state.step, state.searching) { scroll.scrollTo(0) }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val viewport = maxHeight
            CustomerMapSheet("panel trasy", expanded, { expanded = it },
                // The category step is as tall as its content but leaves almost half of the window to the map.
                // Every step leaves room for the map controls and, above them, the Google logo.
                collapsedContent = if (vehicles) Dp.Infinity else 112.dp,
                collapsedMap = if (vehicles) viewport * .45f else TaxidoDimensions.touchMin * 2, expandedMap = TaxidoDimensions.touchMin,
                background = colors.surfaceAlt, map = mapContent, sheetModifier = Modifier.semantics { paneTitle = state.stepTitle() }, scroll = scroll,
                header = {
                    Column(Modifier.padding(horizontal = TaxidoSpacing.lg).padding(bottom = TaxidoSpacing.base)) {
                        if (!vehicles) Text("Krok ${state.step} z 3 · Návrh jazdy", style = MaterialTheme.typography.bodyMedium,
                            color = colors.mutedForeground, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        Text(state.stepTitle(), style = TaxidoType.stepHeading, modifier = Modifier.semantics { heading() })
                    }
                },
                footer = { Box(Modifier.fillMaxWidth().padding(TaxidoSpacing.base)) { primary() } }) {
                Column(Modifier.fillMaxWidth().padding(horizontal = TaxidoSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(if (vehicles) TaxidoSpacing.sm else TaxidoSpacing.base), content = content)
            }
        }
    }
}
