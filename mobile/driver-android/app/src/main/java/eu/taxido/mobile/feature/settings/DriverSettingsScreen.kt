package eu.taxido.mobile.feature.settings

import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.feature.driver.canStartShift

/** Existing service controls, reached from Profile; no availability or consent is inferred here. */
@Composable
fun DriverSettingsScreen(state: DriverState, location: LocationState, service: ShiftState,
    permission: Boolean, approximate: Boolean, serviceAvailable: Boolean,
    onStart: () -> Unit, onStop: () -> Unit, onBack: () -> Unit, onRevalidate: () -> Unit,
    notifications: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxSize().background(DriverStyle.background).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            DriverIconButton("back","Späť",onBack); DriverHeading("Poloha a upozornenia",22,heavy=true)
        }
        DriverPanel {
            DriverHeading("Poloha počas služby",18)
            DriverText(locationLabel(location.status),14,color=DriverStyle.muted)
            service.reason?.let { DriverText(it,14,color=DriverStyle.muted) }
            if(approximate) DriverText("Povolená je iba približná poloha. Pre jazdy povoľte presnú polohu.",14,color=DriverStyle.muted)
            DriverText("ONLINE nezapína zdieľanie polohy. Službu spustíte až po samostatnom súhlase. Android zobrazí systémovú notifikáciu.",14,color=DriverStyle.muted)
            if(service.active) DriverButton("Ukončiť službu",onStop,secondary=true)
            else DriverButton(if(permission) "Začať službu a zdieľať polohu" else "Povoliť polohu",onStart,
                enabled=serviceAvailable && !state.busy && (!permission || state.canStartShift()))
            DriverText("Ukončenie služby zastaví lokálny zber. Posledná poloha môže platiť do expirácie. Dostupnosť zmeníte na mape tlačidlom Prejsť offline.",14,color=DriverStyle.muted)
        }
        DriverPanel { DriverHeading("Upozornenia na ponuky",18); notifications() }
        DriverTextButton("Overiť session",onRevalidate,Modifier.fillMaxWidth(),DriverStyle.accent)
    }
}
