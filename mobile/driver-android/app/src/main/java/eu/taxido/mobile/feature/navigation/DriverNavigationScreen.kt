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
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.login.*
import eu.taxido.mobile.feature.session.*
import eu.taxido.mobile.feature.settings.*
import androidx.compose.foundation.background
import eu.taxido.mobile.feature.ride.RideStatus
import eu.taxido.mobile.feature.ride.ridePhase

/** Presentation only. The original ViewModel preflight and MN01 owner authorize every start. */
@Composable
fun DriverNavigationScreen(state: NavigationState, status: RideStatus?, canStart: Boolean, onStart: () -> Unit,
    onStop: () -> Unit, onAdvance: () -> Unit, onMute: () -> Unit, viewport: @Composable (Modifier) -> Unit) {
    val presentation = navigationPresentation(state.status)
    BoxWithConstraints(Modifier.fillMaxSize().background(DriverStyle.background).safeDrawingPadding().semantics { paneTitle = "Navigácia" }) {
        val showViewport = state.status in setOf(NavigationStatus.GUIDING, NavigationStatus.ARRIVED_AT_WAYPOINT)
        @Composable fun controls(modifier: Modifier) {
            Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!showViewport) DriverText("NAVIGÁCIA · GOOGLE MAPS", color = DriverStyle.muted)
                DriverText(presentation.title, modifier = Modifier.testTag("navigation-status").semantics {
                    heading(); liveRegion = LiveRegionMode.Polite; stateDescription = state.status.name
                }, size = 22, bold = true, color = when {
                    presentation.error -> androidx.compose.ui.graphics.Color(0xFFF2B7B1)
                    state.status == NavigationStatus.ARRIVED_AT_WAYPOINT -> DriverStyle.accent
                    else -> DriverStyle.text
                })
                if (presentation.loading) LinearProgressIndicator(Modifier.fillMaxWidth(),color=DriverStyle.accent)
                if (!showViewport) DriverText(presentation.message, color = DriverStyle.muted)
                val phase = state.plan?.serverStatus ?: status
                if (!showViewport) DriverText(phase?.let { "Fáza jazdy: ${ridePhase(it)}" } ?: "Fáza jazdy čaká na aktuálne serverové overenie.",
                    color = DriverStyle.muted)
                if (showViewport) DriverText("Cieľ: ${navigationTarget(state, phase)}", color = DriverStyle.muted)
                else DriverPanel {
                    DriverHeading(navigationTarget(state, phase),18)
                    DriverText("Cieľ určuje aktuálna jazda zo servera.",14,color=DriverStyle.muted)
                }
                state.target?.let { DriverText(it.address(), color = DriverStyle.muted) }
                if (state.status == NavigationStatus.ARRIVED_AT_WAYPOINT) {
                    DriverText(when (state.target?.kind) {
                        "DROPOFF" -> "Dorazili ste do cieľa. Dokončenie potvrďte osobitne v aktívnej jazde."
                        "PICKUP" -> "Dosiahli ste miesto vyzdvihnutia. Príchod potvrďte osobitne v aktívnej jazde."
                        else -> "Dosiahli ste medzizastávku. Pokračujte až po bezpečnom zastavení."
                    })
                    if (state.target?.kind == "VIA") DriverButton("Pokračovať na ďalšiu zastávku", onAdvance,
                        modifier = Modifier.fillMaxWidth())
                }
                if (phase == RideStatus.ARRIVED) DriverText("Čaká sa na začatie jazdy. Začiatok potvrďte v aktívnej jazde; navigácia zatiaľ nemá aktívny plán.")
                if (state.status == NavigationStatus.GUIDING && state.rerouting) DriverText("Google prepočítava trasu.",
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = DriverStyle.muted)
                if (showViewport) DriverButton(if (state.muted) "Zapnúť hlasové pokyny" else "Stíšiť hlasové pokyny",
                    onMute, secondary = true, modifier = Modifier.fillMaxWidth())
                if (!showViewport) {
                    DriverText("Navigácia potrebuje presnú GPS polohu a zapnutú lokalizáciu. Dostupnosť overíme pri vedomom štarte.", color = DriverStyle.muted)
                    DriverText("Ovládajte iba pri bezpečnom státí. Dodržujte dopravné pravidlá a používajte vlastný úsudok. Za mýto a ďalšie náklady zodpovedá používateľ.", color = DriverStyle.muted)
                    DriverText("Pri skrytí aplikácie alebo zamknutí sa navigácia zastaví. Návrat trasu automaticky neobnoví.", color = DriverStyle.muted)
                    DriverButton(if (phase == RideStatus.ASSIGNED) "Navigovať k zákazníkovi" else "Navigovať do cieľa", onStart,
                        enabled = canStart && state.canExplicitlyStart(phase), loading = presentation.loading,
                        modifier = Modifier.fillMaxWidth())
                    if (!canStart) DriverText("Štart čaká na čerstvé overenie jazdy a vyriešenie prípadného pôvodného príkazu.", color = DriverStyle.muted)
                }
                DriverButton("Zastaviť navigáciu a späť", onStop,
                    secondary = !showViewport || state.target?.kind == "VIA",
                    modifier = Modifier.fillMaxWidth())
                if (showViewport) DriverText("Google navigačný odhad je oddelený od odhadu objednávky a nie je garantovaným príchodom.", color = DriverStyle.muted)
                DriverText("Zastavenie navigácie nemení stav jazdy.", color = DriverStyle.muted)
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
