package eu.taxido.mobile.feature.ride

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.login.*
import eu.taxido.mobile.feature.session.*
import eu.taxido.mobile.feature.settings.*
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.feature.offers.DriverOperation
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun RideSharingPanel(s: DriverState, service: ShiftState, tracking: RideTrackingState, pending: Boolean,
    permission: Boolean, onStart: () -> Unit, onStop: () -> Unit) {
    DriverPanel(Modifier.fillMaxWidth().testTag("ride-sharing")) {
        DriverHeading("Zdieľanie polohy počas jazdy",18)
        DriverText("Po zapnutí zdieľate polohu so zákazníkom tejto jazdy. ONLINE ani prijatie ponuky zdieľanie nezapína.", color = DriverStyle.muted)
        val running = tracking.active || service.active
        DriverText(when {
            pending || service.status == ShiftStatus.STARTING -> "Overujeme jazdu a spúšťame zdieľanie."
            !permission -> "Chýba oprávnenie na polohu. Povoľte ho a potom znovu stlačte Zdieľať."
            service.status == ShiftStatus.NETWORK || tracking.status == LocationStatus.NETWORK -> "Zdieľanie je prerušené pripojením alebo obnovou session."
            tracking.status in setOf(LocationStatus.DISABLED, LocationStatus.UNAVAILABLE, LocationStatus.DENIED) -> "GPS nie je dostupné; poloha sa nezdieľa."
            !running -> service.reason ?: "Zdieľanie je vypnuté."
            tracking.receipt == null -> "Poloha zatiaľ nie je potvrdená serverom. Čakáme na použiteľnú GPS vzorku."
            else -> "Zdieľanie je zapnuté."
        }, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = DriverStyle.muted)
        tracking.receipt?.let {
            DriverText("Server prijal polohu: ${rideTime(it.receivedAt)} · platnosť do ${rideTime(it.expiresAt)}", color = DriverStyle.muted)
        }
        if (running || pending) DriverButton("Zastaviť zdieľanie", onStop,
            secondary = true, modifier = Modifier.fillMaxWidth().testTag("ride-sharing-stop"))
        else DriverButton("Zdieľať polohu počas jazdy", onStart, enabled = s.canPrepareRide(),
            modifier = Modifier.fillMaxWidth().testTag("ride-sharing-start"))
        DriverText("Po zastavení môže posledná poloha zostať dostupná do pôvodnej expirácie. Dokončenie jazdy zdieľanie ukončí.", color = DriverStyle.muted)
    }
}


private fun rideTime(time: Instant): String = DateTimeFormatter.ofPattern("d. M. yyyy · HH:mm:ss z")
    .withZone(ZoneId.systemDefault()).format(time)
