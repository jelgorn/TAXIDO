package eu.taxido.mobile.feature.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.push.RegistrationStatus
import eu.taxido.mobile.core.ui.design.*
import eu.taxido.mobile.feature.driver.*

@Composable
fun DriverAppShell(destination: DriverDestination, state: DriverState, onNavigate: (DriverDestination) -> Unit,
    onBack: () -> Unit, home: @Composable () -> Unit, profile: @Composable () -> Unit,
    operations: @Composable () -> Unit, legacy: @Composable () -> Unit,
    offers: @Composable () -> Unit = legacy, activeRide: @Composable () -> Unit = legacy,
    recovery: @Composable () -> Unit = legacy) {
    var menu by remember { mutableStateOf(false) }
    BackHandler(enabled = destination != DriverDestination.HOME && state.decision == null && state.rideDecision == null) {
        if (!state.busy) onBack()
    }
    Scaffold(containerColor = LocalTaxidoColors.current.background, topBar = {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = TaxidoSpacing.base),
            horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f).padding(vertical = TaxidoSpacing.md)) {
                Text("TAXIDO", style = TaxidoType.sectionHeading)
                Text("DRIVER · ${destination.title}", style = TaxidoType.supporting)
            }
            Box {
                TaxidoButton("Menu", { menu = true }, variant = TaxidoButtonVariant.TEXT)
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DriverDestination.entries.forEach { target ->
                        DropdownMenuItem(text = { Text(target.title) }, enabled = !state.busy,
                            onClick = { menu = false; onNavigate(target) })
                    }
                }
            }
        }
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).navigationBarsPadding().imePadding()) {
            if (destination != DriverDestination.HOME) TaxidoButton(
                if (destination == DriverDestination.OFFERS && state.selectedId != null) "Späť na ponuky" else "Späť na Domov", onBack,
                enabled = !state.busy, variant = TaxidoButtonVariant.TEXT)
            // Each destination owns its scroll viewport; the Activity has no scrolling container.
            key(destination) {
            if (destination in setOf(DriverDestination.OFFERS, DriverDestination.ACTIVE_RIDE, DriverDestination.RECOVERY)) {
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    when (destination) {
                        DriverDestination.OFFERS -> offers()
                        DriverDestination.ACTIVE_RIDE -> activeRide()
                        else -> recovery()
                    }
                }
            } else {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(TaxidoSpacing.base), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                when (destination) {
                    DriverDestination.HOME -> home()
                    DriverDestination.PROFILE, DriverDestination.VEHICLE -> profile()
                    DriverDestination.OPERATIONS -> operations()
                    else -> Unit
                }
            }
            }
            }
        }
    }
}

@Composable
fun DriverHomeScreen(state: DriverState, location: LocationState, shift: ShiftState, permission: Boolean,
    approximate: Boolean, mapConfigured: Boolean, pushStatus: RegistrationStatus?,
    onPresence: (Boolean) -> Unit, onNavigate: (DriverDestination) -> Unit, onRefresh: () -> Unit,
    onStartShift: () -> Unit, onStopShift: () -> Unit, shiftAvailable: Boolean = true) {
    DriverMapViewport(mapConfigured)
    TaxidoSurface(Modifier.fillMaxWidth().semantics { paneTitle = "Stav vodiča" }) {
        val priority = state.homePriority()
        val title = when (priority) {
            DriverHomePriority.BLOCKED -> "Vyžaduje sa bezpečné overenie"
            DriverHomePriority.PENDING -> "Výsledok príkazu nie je potvrdený"
            DriverHomePriority.ACTIVE_RIDE -> "Máte aktívnu jazdu"
            DriverHomePriority.OFFER -> "Nová ponuka"
            DriverHomePriority.ONLINE -> "Ste ONLINE"
            DriverHomePriority.OFFLINE -> "Ste OFFLINE"
            DriverHomePriority.NOT_READY -> if (state.fresh) "Vodičský profil nie je pripravený" else "Overujeme pripravenosť"
        }
        Text(title, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = TaxidoType.stepHeading)
        if (!state.fresh) Text("Posledný stav · čakáme na aktuálne serverové overenie.")
        if (state.refreshing) Text("Obnovovanie…", style = TaxidoType.supporting)
        state.failure?.let { Text(driverFailure(it), color = LocalTaxidoColors.current.warning) }
        when (priority) {
            DriverHomePriority.PENDING -> {
                Text("Nové príkazy sú zablokované. Najprv overte pôvodný výsledok.")
                if (state.pending?.operation == eu.taxido.mobile.feature.offers.DriverOperation.COMPLETE)
                    Text("Výsledok dokončenia nie je potvrdený. Chýbajúca aktívna jazda nie je dôkaz dokončenia.")
                TaxidoButton("Overiť pôvodný príkaz", { onNavigate(DriverDestination.RECOVERY) }, enabled = !state.busy)
            }
            DriverHomePriority.ACTIVE_RIDE -> TaxidoButton("Pokračovať v jazde", { onNavigate(DriverDestination.ACTIVE_RIDE) }, enabled = !state.busy)
            DriverHomePriority.OFFER -> {
                Text("Platnosť a prijatie ponuky vždy potvrdí server.")
                TaxidoButton("Otvoriť ponuky", { onNavigate(DriverDestination.OFFERS) }, enabled = !state.busy)
            }
            DriverHomePriority.BLOCKED -> TaxidoButton("Otvoriť prevádzkové detaily", { onNavigate(DriverDestination.OPERATIONS) })
            else -> Unit
        }
        // An unresolved command or security error must never hide an existing ride.
        if (state.pending != null && priority != DriverHomePriority.PENDING)
            TaxidoButton("Overiť pôvodný príkaz", { onNavigate(DriverDestination.RECOVERY) },
                variant = TaxidoButtonVariant.SECONDARY, enabled = !state.busy)
        if (state.active != null && priority != DriverHomePriority.ACTIVE_RIDE)
            TaxidoButton("Pokračovať v jazde", { onNavigate(DriverDestination.ACTIVE_RIDE) }, variant = TaxidoButtonVariant.SECONDARY, enabled = !state.busy)
        DriverPresenceControl(state, onPresence, primary = priority in setOf(DriverHomePriority.ONLINE, DriverHomePriority.OFFLINE))
    }
    DriverReadinessPanel(state) { onNavigate(DriverDestination.PROFILE) }
    DriverShiftPanel(state, location, shift, permission, approximate, shiftAvailable, onStartShift, onStopShift)
    if (state.newOffer && state.offers?.items?.none { it.actionable } != false)
        Text("Upozornenie na ponuku · čaká na serverové overenie.", style = TaxidoType.supporting)
    pushStatus?.let { Text(pushRegistrationLabel(it), style = TaxidoType.supporting) }
    TaxidoButton("Ponuky jázd", { onNavigate(DriverDestination.OFFERS) }, variant = TaxidoButtonVariant.SECONDARY, enabled = !state.busy)
    TaxidoButton("Obnoviť údaje", onRefresh, variant = TaxidoButtonVariant.TEXT, enabled = !state.busy && !state.refreshing)
}

@Composable
fun DriverMapViewport(configured: Boolean) {
    Surface(color = LocalTaxidoColors.current.surfaceAlt, shape = MaterialTheme.shapes.extraLarge) {
        Column(Modifier.fillMaxWidth().padding(TaxidoSpacing.lg)) {
            Text("Mapa a pracovný kontext", style = TaxidoType.supporting)
            Text(if (configured) "Mapa momentálne nie je dostupná" else "Mapa nie je nakonfigurovaná", style = TaxidoType.sectionHeading)
            Text(if (configured) "MAP_UNAVAILABLE · mapový režim čaká na overenie."
                else "MAP_NOT_CONFIGURED · ovládanie vodiča je dostupné bez mapy.", style = TaxidoType.supporting)
        }
    }
}

@Composable
fun DriverPresenceControl(state: DriverState, onPresence: (Boolean) -> Unit, primary: Boolean = true) {
    val online = state.profile?.online
    Text("Serverová dostupnosť: ${online?.let { if (it) "ONLINE" else "OFFLINE" } ?: "neoverená"}",
        Modifier.semantics { stateDescription = if (!state.fresh) "Neaktuálny stav" else "Overené serverom" },
        color = if (online == true) LocalTaxidoColors.current.success else LocalTaxidoColors.current.foreground)
    Text("ONLINE nezaručuje pridelenie jazdy. Rozhoduje aj vozidlo, flotila a čerstvá poloha.", style = TaxidoType.supporting)
    TaxidoButton(if (online == true) "Prejsť OFFLINE" else "Prejsť ONLINE", { onPresence(online != true) },
        modifier = Modifier.fillMaxWidth(), enabled = state.canChangePresence(), loading = state.busy,
        variant = if (primary) TaxidoButtonVariant.PRIMARY else TaxidoButtonVariant.SECONDARY)
    if (state.pending != null) Text("Dostupnosť nemožno meniť počas neistého príkazu.", style = TaxidoType.supporting)
    if (state.profile?.approvalStatus != Approval.APPROVED) Text("Pre ONLINE potrebujete schválený vodičský profil.")
}

@Composable
fun DriverReadinessPanel(state: DriverState, onProfile: () -> Unit) {
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Text("Pripravenosť na jazdenie", Modifier.semantics { heading() }, style = TaxidoType.sectionHeading)
        Text("Vodič: ${state.profile?.approvalStatus?.let(::approvalLabel) ?: "profil nepotvrdený"}")
        val car = state.vehicle
        Text(if (car == null) "Vozidlo: chýba aktívne vozidlo" else "${car.brand} ${car.model} · ${car.registrationNumber}")
        if (car != null) Text("Vozidlo: ${approvalLabel(car.approvalStatus)} · ${if (car.active) "aktívne" else "neaktívne"} · ${if (state.vehicleReady()) "priradené" else "priradenie nepotvrdené"}")
        TaxidoButton("Profil a vozidlo", onProfile, variant = TaxidoButtonVariant.TEXT, enabled = !state.busy)
    }
}

@Composable
fun DriverShiftPanel(state: DriverState, location: LocationState, shift: ShiftState, permission: Boolean,
    approximate: Boolean, available: Boolean, onStart: () -> Unit, onStop: () -> Unit) {
    var explanation by remember { mutableStateOf(false) }
    TaxidoSurface(Modifier.fillMaxWidth()) {
        Text("Poloha a služba", Modifier.semantics { heading() }, style = TaxidoType.sectionHeading)
        Text("Súhlas so zdieľaním: ${if (location.consent) "zapnutý" else "vypnutý"}")
        Text("Android povolenie: ${if (!permission) "nepovolené" else if (approximate) "iba približná poloha" else "presná poloha"}")
        Text("Služba vodiča: ${shiftLabel(shift.status)}")
        Text(locationLabel(location.status), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        shift.reason?.let { Text(it, style = TaxidoType.supporting) }
        if (shift.active) TaxidoButton("Ukončiť službu", onStop, variant = TaxidoButtonVariant.SECONDARY)
        else TaxidoButton("Začať službu a zdieľať polohu", { explanation = true },
            variant = TaxidoButtonVariant.SECONDARY, enabled = available && state.canStartShift())
        Text("Zastavenie GPS nepotvrdzuje OFFLINE. OFFLINE neukončuje prijatú jazdu.", style = TaxidoType.supporting)
    }
    if (explanation) AlertDialog(onDismissRequest = { explanation = false }, title = { Text("Zdieľanie presnej polohy") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Počas služby sa presná poloha zdieľa pre nové jazdy aj pri zamknutej obrazovke. Android zobrazí systémovú notifikáciu. Bez povolených notifikácií môže službu ukázať iba v aktívnych aplikáciách.")
            Text("Zber môžete zastaviť tu alebo v notifikácii. Skončí aj po prijatí jazdy, OFFLINE alebo strate oprávnenia. Po ukončení procesu sa sám neobnoví. GPS história sa neukladá.")
            Text("Ak Android vyžiada povolenie, po návrate začnite službu znovu. Ovládajte iba pri bezpečnom státí.")
        } }, confirmButton = { TextButton(onClick = { explanation = false; onStart() }) { Text("Súhlasím a začať službu") } },
        dismissButton = { TextButton(onClick = { explanation = false }) { Text("Späť") } })
}

fun approvalLabel(value: Approval): String = when (value) {
    Approval.APPROVED -> "schválený"
    Approval.PENDING -> "čaká na schválenie"
    Approval.REJECTED -> "neschválený"
    Approval.SUSPENDED -> "pozastavený"
}

fun shiftLabel(value: ShiftStatus): String = when (value) {
    ShiftStatus.STOPPED -> "zastavená"
    ShiftStatus.STARTING -> "spúšťa sa"
    ShiftStatus.RUNNING -> "beží"
    ShiftStatus.NETWORK -> "čaká na sieťové overenie"
    ShiftStatus.SERVICE_INTERRUPTED -> "prerušená"
    ShiftStatus.ACTIVE_RIDE -> "zastavená po prijatí jazdy"
    ShiftStatus.SESSION_INVALID -> "zastavená, session neplatná"
}

fun pushRegistrationLabel(value: RegistrationStatus): String = when (value) {
    RegistrationStatus.NOT_CONFIGURED -> "Push nie je nakonfigurovaný; sledujte ponuky v aplikácii."
    RegistrationStatus.REGISTERED -> "Registrácia upozornení potvrdená; doručenie ponuky nie je zaručené."
    RegistrationStatus.PENDING -> "Overujeme registráciu upozornení."
    RegistrationStatus.FAILED -> "Registrácia upozornení zlyhala. Obnovte ju v prevádzkových detailoch."
    RegistrationStatus.REVOCATION_UNCONFIRMED -> "Odvolanie registrácie upozornení nebolo potvrdené."
    RegistrationStatus.SIGNED_OUT -> "Upozornenia vyžadujú vodičskú session."
}
