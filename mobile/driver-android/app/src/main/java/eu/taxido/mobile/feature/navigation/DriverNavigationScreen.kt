package eu.taxido.mobile.feature.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.core.ui.design.*
import eu.taxido.mobile.feature.ride.RideStatus
import eu.taxido.mobile.feature.ride.ridePhase

/** Presentation only. The original ViewModel preflight and MN01 owner authorize every start. */
@Composable
fun DriverNavigationScreen(state: NavigationState, status: RideStatus?, canStart: Boolean, onStart: () -> Unit,
    onStop: () -> Unit, onAdvance: () -> Unit, onMute: () -> Unit, viewport: @Composable (Modifier) -> Unit) {
    val presentation = navigationPresentation(state.status)
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().semantics { paneTitle = "Navigácia" }) {
        val showViewport = state.status in setOf(NavigationStatus.GUIDING, NavigationStatus.ARRIVED_AT_WAYPOINT)
        @Composable fun controls(modifier: Modifier) {
            Column(modifier.verticalScroll(rememberScrollState()).padding(TaxidoSpacing.base),
                verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                if (!showViewport) Text("NAVIGÁCIA · GOOGLE MAPS", style = TaxidoType.supporting)
                Text(presentation.title, Modifier.testTag("navigation-status").semantics {
                    heading(); liveRegion = LiveRegionMode.Polite; stateDescription = state.status.name
                }, style = TaxidoType.stepHeading, color = when {
                    presentation.error -> LocalTaxidoColors.current.danger
                    state.status == NavigationStatus.ARRIVED_AT_WAYPOINT -> LocalTaxidoColors.current.warning
                    else -> LocalTaxidoColors.current.foreground
                })
                if (presentation.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!showViewport) Text(presentation.message, style = TaxidoType.supporting)
                val phase = state.plan?.serverStatus ?: status
                if (!showViewport) Text(phase?.let { "Fáza jazdy: ${ridePhase(it)}" } ?: "Fáza jazdy čaká na aktuálne serverové overenie.",
                    style = TaxidoType.supporting)
                if (showViewport) Text("Cieľ: ${navigationTarget(state, phase)}", style = TaxidoType.supporting)
                else Surface(color = LocalTaxidoColors.current.selected, contentColor = LocalTaxidoColors.current.onSelected,
                    shape = MaterialTheme.shapes.large) {
                    Column(Modifier.fillMaxWidth().padding(TaxidoSpacing.base)) {
                        Text(navigationTarget(state, phase), style = TaxidoType.sectionHeading)
                        Text("Cieľ určuje aktuálna jazda zo servera.", style = TaxidoType.supporting)
                    }
                }
                if (state.status == NavigationStatus.ARRIVED_AT_WAYPOINT) {
                    Text(when (state.target?.kind) {
                        "DROPOFF" -> "Dorazili ste do cieľa. Dokončenie potvrďte osobitne v aktívnej jazde."
                        "PICKUP" -> "Dosiahli ste miesto vyzdvihnutia. Príchod potvrďte osobitne v aktívnej jazde."
                        else -> "Dosiahli ste medzizastávku. Pokračujte až po bezpečnom zastavení."
                    })
                    if (state.target?.kind == "VIA") TaxidoButton("Pokračovať na ďalšiu zastávku", onAdvance,
                        modifier = Modifier.fillMaxWidth())
                }
                if (phase == RideStatus.ARRIVED) Text("Čaká sa na začatie jazdy. Začiatok potvrďte v aktívnej jazde; navigácia zatiaľ nemá aktívny plán.")
                if (state.status == NavigationStatus.GUIDING && state.rerouting) Text("Google prepočítava trasu.",
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = TaxidoType.supporting)
                if (showViewport) TaxidoButton(if (state.muted) "Zapnúť hlasové pokyny" else "Stíšiť hlasové pokyny",
                    onMute, variant = TaxidoButtonVariant.SECONDARY, modifier = Modifier.fillMaxWidth())
                if (!showViewport) {
                    Text("Navigácia potrebuje presnú GPS polohu a zapnutú lokalizáciu. Dostupnosť overíme pri vedomom štarte.", style = TaxidoType.supporting)
                    Text("Ovládajte iba pri bezpečnom státí. Dodržujte dopravné pravidlá a používajte vlastný úsudok. Za mýto a ďalšie náklady zodpovedá používateľ.", style = TaxidoType.supporting)
                    Text("Pri skrytí aplikácie alebo zamknutí sa navigácia zastaví. Návrat trasu automaticky neobnoví.", style = TaxidoType.supporting)
                    TaxidoButton(if (phase == RideStatus.ASSIGNED) "Navigovať k zákazníkovi" else "Navigovať do cieľa", onStart,
                        enabled = canStart && state.canExplicitlyStart(phase), loading = presentation.loading,
                        modifier = Modifier.fillMaxWidth())
                    if (!canStart) Text("Štart čaká na čerstvé overenie jazdy a vyriešenie prípadného pôvodného príkazu.", style = TaxidoType.supporting)
                }
                TaxidoButton("Zastaviť navigáciu a späť", onStop,
                    variant = if (showViewport && state.target?.kind != "VIA") TaxidoButtonVariant.PRIMARY else TaxidoButtonVariant.SECONDARY,
                    modifier = Modifier.fillMaxWidth())
                if (showViewport) Text("Google navigačný odhad je oddelený od odhadu objednávky a nie je garantovaným príchodom.", style = TaxidoType.supporting)
                Text("Zastavenie navigácie nemení stav jazdy.", style = TaxidoType.supporting)
                NavigationInformation()
            }
        }
        // Sibling regions only: TAXIDO never overlays native turn/lane/safety/ETA cards or attribution.
        if (showViewport && maxWidth > maxHeight) Row(Modifier.fillMaxSize()) {
            controls(Modifier.weight(1f).fillMaxHeight())
            viewport(Modifier.weight(2f).fillMaxHeight().testTag("navigation-viewport"))
        } else Column(Modifier.fillMaxSize()) {
            if (showViewport) viewport(Modifier.weight(2f).fillMaxWidth().testTag("navigation-viewport"))
            controls(if (showViewport) Modifier.weight(1f).fillMaxWidth() else Modifier.fillMaxSize())
        }
    }
}
