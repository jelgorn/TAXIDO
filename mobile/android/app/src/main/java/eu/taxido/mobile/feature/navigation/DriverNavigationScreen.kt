package eu.taxido.mobile.feature.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.feature.ride.RideStatus

@Composable
fun DriverNavigationScreen(state: NavigationState, status: RideStatus?, canStart: Boolean, onStart: () -> Unit,
    onStop: () -> Unit, onAdvance: () -> Unit, onMute: () -> Unit, viewport: @Composable (Modifier) -> Unit) {
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text("Navigácia — Google Maps", style = MaterialTheme.typography.titleLarge)
            Text("Navigačný stav: ${state.status}", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Text(navigationMessage(state.status))
            state.target?.let { Text("Cieľ: ${it.kind} ${it.position + 1}") }
            Text("Google Navigation SDK ETA: ${state.seconds?.let { "$it s" } ?: "nedostupné"}; vzdialenosť: ${state.meters?.let { "$it m" } ?: "nedostupná"}.")
            Text("Navigačný odhad nie je backend quote ETA ani garantovaný príchod.")
            if (state.rerouting) Text("Google prepočítava trasu.")
            if (state.status == NavigationStatus.ARRIVED_AT_WAYPOINT) {
                Text(if (state.target?.kind == "DROPOFF") "Dorazili ste do cieľa. Dokončenie potvrďte v aktívnej jazde."
                    else "Dosiahnutá navigačná zastávka. Serverový stav sa nezmenil.")
                if (state.target?.kind == "VIA") Button(onClick = onAdvance) { Text("Pokračovať na ďalšiu zastávku") }
            }
            if (status == RideStatus.ARRIVED) Text("Čaká sa na začatie jazdy. START potvrďte v aktívnej jazde.")
            if (state.plan == null && status != RideStatus.ARRIVED) {
                Text("Navigácia používa presnú polohu a serverové ciele so službou Google. Za jazdu a aktuálne dopravné podmienky zodpovedá vodič; poplatky a mýto znáša používateľ. Ovládajte iba bezpečne pri státí.")
                Text("Pri skrytí aplikácie alebo zamknutí sa navigácia zastaví. Pokračovanie vyžaduje nové overenie a vedomý štart.")
                Button(onClick = onStart, enabled = canStart && state.status != NavigationStatus.NOT_CONFIGURED) {
                    Text(if (status == RideStatus.ASSIGNED) "Navigovať k zákazníkovi" else "Navigovať do cieľa")
                }
            }
            if (state.plan == null) NavigationInformation()
            if (state.status in setOf(NavigationStatus.GUIDING, NavigationStatus.ARRIVED_AT_WAYPOINT))
                TextButton(onClick = onMute) { Text(if (state.muted) "Zapnúť hlasové pokyny" else "Stíšiť hlasové pokyny") }
            Button(onClick = onStop) { Text("Zastaviť navigáciu a späť") }
        }
        if (state.status in setOf(NavigationStatus.GUIDING, NavigationStatus.ARRIVED_AT_WAYPOINT)) {
            // Native turn/lane/ETA cards and attribution have their own unobscured viewport.
            viewport(Modifier.weight(2f).fillMaxWidth())
        }
    }
}

fun navigationMessage(status: NavigationStatus) = when (status) {
    NavigationStatus.NOT_CONFIGURED -> "Google navigácia nie je nakonfigurovaná. Jazdné potvrdenia zostávajú dostupné."
    NavigationStatus.LOCATION_UNAVAILABLE -> "GPS nie je dostupné. Povoľte presnú polohu a zapnite lokalizáciu."
    NavigationStatus.NETWORK_UNAVAILABLE -> "Sieť alebo Google služba nie je dostupná. Skúste neskôr vedomý štart."
    NavigationStatus.QUOTA_EXCEEDED -> "Google kvóta sa nedala potvrdiť. Automatické opakovanie je vypnuté."
    NavigationStatus.TERMS_REQUIRED -> "Vyžaduje sa súhlas s Google Navigation podmienkami. Bez súhlasu sa guidance nespustí."
    NavigationStatus.PAUSED -> "Google podmienky neboli prijaté. Navigácia je zastavená."
    NavigationStatus.NO_ROUTE -> "Google nenašiel cestnú trasu."
    NavigationStatus.UNAVAILABLE -> "Google navigácia nie je dostupná. Overte Play services a konfiguráciu projektu."
    NavigationStatus.FAILED -> "Navigácia zlyhala alebo vypršal čas. Serverový stav jazdy sa nezmenil."
    NavigationStatus.GUIDING -> "GPS a pokyny poskytuje Google Navigation SDK."
    else -> "Navigácia nepotvrdzuje príchod, začatie ani dokončenie jazdy."
}
