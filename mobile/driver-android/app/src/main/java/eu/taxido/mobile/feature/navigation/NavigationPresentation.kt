package eu.taxido.mobile.feature.navigation

import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.feature.ride.RideStatus

data class NavigationPresentation(val title: String, val message: String, val loading: Boolean = false, val error: Boolean = false)

fun navigationPresentation(status: NavigationStatus): NavigationPresentation = when (status) {
    NavigationStatus.NOT_CONFIGURED -> NavigationPresentation("Navigácia nie je nakonfigurovaná", "Obráťte sa na správcu. Jazdu môžete ďalej ovládať v tomto paneli.")
    NavigationStatus.STOPPED -> NavigationPresentation("Navigácia je zastavená", "Pokyny spustite pri bezpečnom státí. Riaďte sa situáciou na ceste. Za mýto a ďalšie poplatky zodpovedá vodič.")
    NavigationStatus.INITIALIZING -> NavigationPresentation("Spúšťame navigáciu", "Počkajte na pripojenie k navigácii.", loading = true)
    NavigationStatus.TERMS_REQUIRED -> NavigationPresentation("Súhlas s podmienkami Google", "Pokračovanie vyžaduje súhlas v pôvodnom dialógu Google. Bez súhlasu sa pokyny nespustia.", loading = true)
    NavigationStatus.READY -> NavigationPresentation("Google navigácia je pripravená", "Pripravujeme načítanie trasy.", loading = true)
    NavigationStatus.ROUTE_LOADING -> NavigationPresentation("Načítavame trasu", "Hľadáme trasu podľa zastávok jazdy.", loading = true)
    NavigationStatus.ROUTE_READY -> NavigationPresentation("Trasa je pripravená", "Google pripravil trasu. Čakáme na spustenie pokynov.", loading = true)
    NavigationStatus.GUIDING -> NavigationPresentation("Navigácia prebieha", "Riaďte sa natívnymi pokynmi Google a aktuálnymi dopravnými podmienkami.")
    NavigationStatus.ARRIVED_AT_WAYPOINT -> NavigationPresentation("Navigačná zastávka dosiahnutá", "Navigačný príchod nemení serverový stav jazdy.")
    NavigationStatus.PAUSED -> NavigationPresentation("Navigácia je pozastavená", "Google podmienky neboli prijaté. Ďalší pokus vyžaduje vedomý štart.")
    NavigationStatus.LOCATION_UNAVAILABLE -> NavigationPresentation("Presná poloha nie je dostupná", "Skontrolujte nastavenia polohy. Jazdu môžete ovládať v tomto paneli.", error = true)
    NavigationStatus.NETWORK_UNAVAILABLE -> NavigationPresentation("Navigácia nemá pripojenie", "Keď sa spojenie obnoví, spustite navigáciu pri bezpečnom státí.", error = true)
    NavigationStatus.NO_ROUTE -> NavigationPresentation("Trasu sa nepodarilo nájsť", "Overte cieľ jazdy. Ďalší pokus spustite pri bezpečnom státí.", error = true)
    NavigationStatus.QUOTA_EXCEEDED -> NavigationPresentation("Navigácia je dočasne obmedzená", "Jazdu môžete ďalej ovládať v tomto paneli. Navigáciu skúste neskôr.", error = true)
    NavigationStatus.UNAVAILABLE -> NavigationPresentation("Google navigácia nie je dostupná", "Jazdu môžete ďalej ovládať v tomto paneli.", error = true)
    NavigationStatus.TIMEOUT -> NavigationPresentation("Vypršal čas na načítanie navigácie", "Skontrolujte pripojenie a skúste navigáciu spustiť znova.", error = true)
    NavigationStatus.FAILED -> NavigationPresentation("Navigácia sa nepodarila", "Skúste navigáciu spustiť znova pri bezpečnom státí.", error = true)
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
