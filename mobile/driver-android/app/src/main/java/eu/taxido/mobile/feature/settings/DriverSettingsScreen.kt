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
    onDisclosure: (() -> Unit)? = null, onOffline: (() -> Unit)? = null, tracking: RideTrackingState = RideTrackingState(),
    onLocationSettings: (() -> Unit)? = null, notifications: @Composable () -> Unit = {}) {
    val automaticRideTracking = onLocationSettings != null
    Column(Modifier.fillMaxSize().background(DriverStyle.background).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            DriverIconButton("back","Späť",onBack); DriverHeading("Poloha a upozornenia",22,heavy=true)
        }
        DriverPanel {
            DriverHeading("Poloha počas služby",18)
            DriverText(locationLabel(location.status),14,color=DriverStyle.muted)
            service.reason?.let { DriverText(it,14,color=DriverStyle.muted) }
            tracking.receipt?.let {
                val format = java.time.format.DateTimeFormatter.ofPattern("d. M. yyyy · HH:mm:ss z").withZone(java.time.ZoneId.systemDefault())
                DriverText("Server prijal polohu: ${format.format(it.receivedAt)} · platnosť do ${format.format(it.expiresAt)}",14,color=DriverStyle.muted)
            }
            if(approximate) DriverText("Povolená je iba približná poloha. Pre jazdy povoľte presnú polohu.",14,color=DriverStyle.muted)
            if (automaticRideTracking) {
                DriverText("Počas potvrdenej jazdy sa poloha sprístupní pridelenému zákazníkovi. Dostupnosť môžete zmeniť po ukončení aktívnej jazdy.",14,color=DriverStyle.muted)
            } else DriverText("Vedome aktivovaná ONLINE služba používa presnú polohu. Povolenie Androidu a vaše nastavenie zdieľania platia aj pre ďalšie jazdy; prihlásenie službu nespustí.",14,color=DriverStyle.muted)
            if (service.active) {
                if (!automaticRideTracking || state.active == null)
                    DriverButton(if (automaticRideTracking) "Zastaviť GPS službu" else "Zastaviť zdieľanie",onStop,secondary=true)
            } else DriverButton(if(permission && !approximate) "Začať ONLINE službu" else "Nastaviť presnú polohu",onStart,
                enabled=serviceAvailable && !state.busy && (!permission || approximate || state.canChangePresence() || state.canStartShift()))
            DriverText(if (automaticRideTracking) "Prístup k polohe ovládate v Androide. Android umožňuje zastaviť aj celú aplikáciu."
                else "Stop zastaví lokálny zber aj rozpracované uploady. Posledná poloha môže platiť do expirácie. OFFLINE zastaví aj dostupnosť pre nové ponuky.",14,color=DriverStyle.muted)
            onLocationSettings?.let { DriverTextButton("Povolenia aplikácie v Androide", it) }
            onDisclosure?.let { DriverTextButton("Upraviť nastavenie zdieľania", it) }
            if (state.profile?.online == true && state.canChangePresence()) onOffline?.let { DriverTextButton("Prejsť OFFLINE", it) }
        }
        DriverPanel { DriverHeading("Upozornenia na ponuky",18); notifications() }
        DriverTextButton("Overiť session",onRevalidate,Modifier.fillMaxWidth(),DriverStyle.accent)
    }
}
