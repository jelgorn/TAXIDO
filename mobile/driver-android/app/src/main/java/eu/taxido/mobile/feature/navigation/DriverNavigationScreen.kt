package eu.taxido.mobile.feature.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.navigation.NavigationState
import eu.taxido.mobile.core.navigation.NavigationStatus
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.ride.RideStatus

/** Controls for the single navigation owner. The workspace sizes the native view separately. */
@Composable
internal fun DriverNavigationControls(state: NavigationState, phase: RideStatus?, canStart: Boolean,
    onStart: () -> Unit, onStop: () -> Unit, onAdvance: () -> Unit, onMute: () -> Unit, onLocationSettings: (() -> Unit)?) {
    val presentation = navigationPresentation(state.status)
    val guiding = state.status == NavigationStatus.GUIDING || state.status == NavigationStatus.ARRIVED_AT_WAYPOINT
    val hasPlan = state.plan != null
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DriverText(presentation.title, 15, bold = true, color = if (presentation.error) DriverStyle.palette.scheme.error else DriverStyle.text,
            modifier = Modifier.testTag("navigation-status").semantics {
                heading(); liveRegion = LiveRegionMode.Polite
            })
        if (presentation.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = DriverStyle.accent)
        if (!guiding) DriverText(presentation.message, 14, color = DriverStyle.muted)
        if (guiding && state.target?.kind == "VIA") {
            DriverText(navigationTarget(state, phase), 14, color = DriverStyle.muted)
        }
        if (guiding && state.rerouting) DriverText("Google prepočítava trasu.", 14, color = DriverStyle.muted)
        if (state.status == NavigationStatus.ARRIVED_AT_WAYPOINT) {
            DriverText(when (state.target?.kind) {
                "DROPOFF" -> "Dorazili ste do cieľa. Dokončenie potvrďte v paneli jazdy."
                "PICKUP" -> "Dosiahli ste miesto vyzdvihnutia. Príchod potvrďte v paneli jazdy."
                else -> "Dosiahli ste medzizastávku. Pokračujte až po bezpečnom zastavení."
            }, 14)
            if (state.target?.kind == "VIA") {
                DriverButton("Pokračovať na ďalšiu zastávku", onAdvance, secondary = true)
            }
        }
        if (hasPlan) {
            DriverTextButton("Zastaviť navigáciu", onStop, Modifier.fillMaxWidth().heightIn(min = 48.dp))
            if (guiding) {
                DriverTextButton(if (state.muted) "Zapnúť hlasové pokyny" else "Stíšiť hlasové pokyny",
                    onMute, Modifier.fillMaxWidth().heightIn(min = 48.dp))
            }
        } else {
            if (state.status == NavigationStatus.LOCATION_UNAVAILABLE && onLocationSettings != null) {
                DriverTextButton("Nastavenia polohy", onLocationSettings, Modifier.fillMaxWidth().heightIn(min = 48.dp))
            }
            if (phase == RideStatus.ASSIGNED || phase == RideStatus.IN_PROGRESS) {
                DriverButton(if (phase == RideStatus.ASSIGNED) "Navigovať k zákazníkovi" else "Navigovať do cieľa",
                    onStart, secondary = true, enabled = canStart && state.canExplicitlyStart(phase), loading = presentation.loading)
            }
            if (!presentation.loading) NavigationInformation()
        }
    }
}
