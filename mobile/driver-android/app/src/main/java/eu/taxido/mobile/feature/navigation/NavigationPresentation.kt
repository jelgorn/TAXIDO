package eu.taxido.mobile.feature.navigation

import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.feature.ride.RideStatus

data class NavigationPresentation(val title: String, val message: String, val loading: Boolean = false, val error: Boolean = false)

fun navigationPresentation(status: NavigationStatus): NavigationPresentation = when (status) {
    NavigationStatus.NOT_CONFIGURED -> NavigationPresentation("Navigácia nie je nakonfigurovaná", "Google navigácia nie je nakonfigurovaná. Potvrdenia jazdy zostávajú dostupné.")
    NavigationStatus.STOPPED -> NavigationPresentation("Pripravené na vedomý štart", "Navigácia je zastavená. Otvorenie panela samo neobjedná trasu.")
    NavigationStatus.INITIALIZING -> NavigationPresentation("Spúšťame navigáciu", "Pripájame Google Navigation SDK. Počkajte alebo navigáciu zastavte.", loading = true)
    NavigationStatus.TERMS_REQUIRED -> NavigationPresentation("Súhlas s podmienkami Google", "Pokračovanie vyžaduje súhlas v pôvodnom dialógu Google. Bez súhlasu sa pokyny nespustia.", loading = true)
    NavigationStatus.READY -> NavigationPresentation("Google navigácia je pripravená", "SDK je pripravené. Po vedomom štarte nasleduje načítanie trasy.", loading = true)
    NavigationStatus.ROUTE_LOADING -> NavigationPresentation("Načítavame trasu", "Google hľadá cestnú trasu k serverovým cieľom. Trasu automaticky neopakujeme.", loading = true)
    NavigationStatus.ROUTE_READY -> NavigationPresentation("Trasa je pripravená", "Google pripravil trasu. Čakáme na spustenie pokynov.", loading = true)
    NavigationStatus.GUIDING -> NavigationPresentation("Navigácia prebieha", "Riaďte sa natívnymi pokynmi Google a aktuálnymi dopravnými podmienkami.")
    NavigationStatus.ARRIVED_AT_WAYPOINT -> NavigationPresentation("Navigačná zastávka dosiahnutá", "Navigačný príchod nemení serverový stav jazdy.")
    NavigationStatus.PAUSED -> NavigationPresentation("Navigácia je pozastavená", "Google podmienky neboli prijaté. Ďalší pokus vyžaduje vedomý štart.")
    NavigationStatus.LOCATION_UNAVAILABLE -> NavigationPresentation("Presná poloha nie je dostupná", "Povoľte presnú polohu a zapnite GPS. Potom môžete navigáciu vedome spustiť znova.", error = true)
    NavigationStatus.NETWORK_UNAVAILABLE -> NavigationPresentation("Navigácia čaká na pripojenie", "Sieť alebo Google služba nie je dostupná. Obnovte pripojenie a skúste vedomý štart.", error = true)
    NavigationStatus.NO_ROUTE -> NavigationPresentation("Trasu sa nepodarilo nájsť", "Google nenašiel cestnú trasu k zadaným cieľom. Stav jazdy sa nezmenil.", error = true)
    NavigationStatus.QUOTA_EXCEEDED -> NavigationPresentation("Navigácia je obmedzená", "Google kvótu sa nepodarilo potvrdiť. Automatické opakovanie je vypnuté.", error = true)
    NavigationStatus.UNAVAILABLE -> NavigationPresentation("Google navigácia nie je dostupná", "Overte dostupnosť Google Play services a konfiguráciu projektu. Jazdu ovládajte v aktívnej jazde.", error = true)
    NavigationStatus.FAILED -> NavigationPresentation("Navigácia sa nepodarila", "Navigácia zlyhala alebo vypršal čas. Serverový stav jazdy sa nezmenil.", error = true)
}

fun NavigationState.canExplicitlyStart(phase: RideStatus?): Boolean = plan == null &&
    phase in setOf(RideStatus.ASSIGNED, RideStatus.IN_PROGRESS) && !navigationPresentation(status).loading &&
    status !in setOf(NavigationStatus.NOT_CONFIGURED, NavigationStatus.GUIDING, NavigationStatus.ARRIVED_AT_WAYPOINT)

fun navigationTarget(state: NavigationState, phase: RideStatus?): String = state.target?.let {
    when (it.kind) { "PICKUP" -> "Miesto vyzdvihnutia"; "VIA" -> "Medzizastávka ${it.position}"; else -> "Cieľ jazdy" }
} ?: when (phase) {
    RideStatus.ASSIGNED -> "Smerovanie k zákazníkovi"
    RideStatus.IN_PROGRESS -> "Cez zastávky do cieľa"
    RideStatus.ARRIVED -> "Čakáme na nastúpenie"
    null -> "Cieľ čaká na overenie"
}
