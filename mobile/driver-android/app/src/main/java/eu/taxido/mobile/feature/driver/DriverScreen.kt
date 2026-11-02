package eu.taxido.mobile.feature.driver

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.ride.ActiveRideScreen
import eu.taxido.mobile.feature.ride.RideSharingPanel
import eu.taxido.mobile.feature.ride.canPrepareRide
import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.core.navigation.google.*
import eu.taxido.mobile.feature.navigation.DriverNavigationScreen
import eu.taxido.mobile.feature.recovery.DriverRecoveryScreen
import eu.taxido.mobile.BuildConfig
import eu.taxido.mobile.feature.home.*
import eu.taxido.mobile.core.ui.design.*
import androidx.compose.foundation.layout.*
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun DriverWorkspace(auth: AuthRepository, identity: Identity, epoch: Long, commands: DriverCommands,
    navigationEngine: DriverNavigationEngine? = null, onLogout: () -> Unit = {}, onRevalidate: () -> Unit = {},
    navigationViewport: (@Composable (Modifier) -> Unit)? = null) {
    val activityContext = LocalContext.current
    val activity = generateSequence(activityContext) { (it as? android.content.ContextWrapper)?.baseContext }
        .filterIsInstance<eu.taxido.mobile.app.MainActivity>().firstOrNull()
    val context = activityContext.applicationContext
    val push = (context as? eu.taxido.mobile.app.TaxidoApplication)?.push
    val navigationScope = rememberCoroutineScope()
    val navigation = remember(activity, epoch) { activity?.let { host ->
        DriverNavigationOwner(navigationEngine ?: GoogleDriverNavigationEngine(host, BuildConfig.NAVIGATION_API_KEY.isNotBlank()), navigationScope,
            { plan -> plan.accountId == identity.accountId && plan.epoch == epoch && auth.state.value.let {
                it.epoch == epoch && it.identity == identity && it.status == eu.taxido.mobile.core.auth.SessionStatus.AUTHENTICATED } },
            { android.os.SystemClock.elapsedRealtime() }, {
                when {
                    context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED -> NavigationStatus.LOCATION_UNAVAILABLE
                    (context.getSystemService(android.location.LocationManager::class.java)).isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) != true -> NavigationStatus.LOCATION_UNAVAILABLE
                    else -> null
                }
            })
    } }
    DisposableEffect(navigation) { onDispose { navigation?.stop() } }
    var navigationOpen by remember(epoch) { mutableStateOf(false) }
    var destination by remember(epoch) { mutableStateOf(DriverDestination.HOME) }
    // This store belongs to key(epoch), not the Activity's unkeyed global ViewModelStore.
    val store = remember { ViewModelStore() }
    val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = store } }
    val model: DriverViewModel = viewModel(viewModelStoreOwner = owner, factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            val repository = DriverRepository(auth, identity, epoch)
            return DriverViewModel(repository, commands, AndroidLocationSource(context), AndroidLocationClock(),
                shift = (context as? eu.taxido.mobile.app.TaxidoApplication)?.driverShift(repository), navigation = navigation) as T
        }
    })
    DisposableEffect(store) { onDispose { store.clear() } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    fun permissions(): Pair<Boolean, Boolean> {
        val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return (fine || coarse) to (coarse && !fine)
    }
    var permissionState by remember { mutableStateOf(permissions()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionState = permissions()
        val (granted, approximate) = permissionState; model.permission(granted, approximate)
    }
    DisposableEffect(model, lifecycle) {
        fun update(visible: Boolean) { permissionState = permissions(); val (granted, approximate) = permissionState; model.foreground(visible, granted, approximate) }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) update(true)
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) update(false)
        }
        lifecycle.addObserver(observer)
        update(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        onDispose { lifecycle.removeObserver(observer); update(false) }
    }
    val state by model.state.collectAsStateWithLifecycle()
    if (push != null) {
        val tap by push.tap.collectAsStateWithLifecycle()
        val signal by push.foregroundSignal.collectAsStateWithLifecycle()
        LaunchedEffect(tap, lifecycleState, state.busy, state.pending) {
            val target = tap
            if (target != null && !state.busy && state.pending == null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                auth.revalidate()
                if (auth.state.value.epoch == epoch && auth.state.value.identity == identity &&
                    auth.state.value.status == eu.taxido.mobile.core.auth.SessionStatus.AUTHENTICATED) {
                    // Revalidation suspends; recovery may have surfaced a pending command in the meantime.
                    val current = model.state.value
                    if (!current.busy && current.pending == null) {
                        destination = DriverDestination.OFFERS
                        model.section(DriverSection.OFFERS)
                        model.selectOffer(target.offerId)
                        push.consumed(target)
                    }
                } else push.consumed(target)
            }
        }
        LaunchedEffect(signal) {
            if (signal != null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) { auth.revalidate(); model.refresh() }
        }
    }
    val location by model.location.state.collectAsStateWithLifecycle()
    val service = model.shift?.state?.collectAsStateWithLifecycle()?.value ?: ShiftState()
    val rideTracking = model.shift?.location?.rideState?.collectAsStateWithLifecycle()?.value ?: RideTrackingState()
    var rideStarting by remember(epoch) { mutableStateOf(false) }
    val pushStatus = push?.state?.collectAsStateWithLifecycle()?.value
    fun navigate(target: DriverDestination) {
        if (model.state.value.busy) return
        destination = target
        model.section(target.section)
    }
    fun back() {
        val current = model.state.value
        if (current.busy) return
        val target = destination.back(current.selectedId != null) ?: return
        if (target == DriverDestination.OFFERS) model.selectOffer(null) else navigate(target)
    }
    val requestPermission = {
        launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    val startShift = {
        if (!permissions().first) requestPermission()
        else if (activity != null) model.shift?.let { DriverLocationService.start(activity, it) }
        Unit
    }
    @Composable fun legacy() {
        DriverScreen(state, location, { section -> navigate(when (section) {
            DriverSection.ACTIVE -> DriverDestination.ACTIVE_RIDE
            DriverSection.OFFERS -> DriverDestination.OFFERS
            DriverSection.VEHICLE -> DriverDestination.VEHICLE
            DriverSection.LOCATION, DriverSection.PRESENCE -> DriverDestination.OPERATIONS
            else -> DriverDestination.PROFILE
        }) }, model::refresh, model::presence, { enabled ->
            model.shareLocation(enabled)
            if (enabled && !permissions().first) requestPermission()
        }, model::selectOffer, model::page, model::prepare, model::confirm, model::cancelDecision,
            model::prepareRide, model::confirmRide, model::cancelRideDecision, { navigationOpen = true }, showNavigation = false, onRecovery = { navigate(DriverDestination.RECOVERY) })
    }
    DriverAppShell(destination, state, ::navigate, ::back, home = {
        DriverHomeScreen(state, location, service, permissionState.first, permissionState.second,
            BuildConfig.NAVIGATION_API_KEY.isNotBlank(), pushStatus, model::presence, ::navigate, model::refresh,
            startShift, { model.shift?.stop() }, model.shift != null && activity != null)
    }, profile = {
        DriverReadinessPanel(state) { navigate(DriverDestination.VEHICLE) }
        TaxidoButton("Vozidlo", { navigate(DriverDestination.VEHICLE) }, variant = TaxidoButtonVariant.SECONDARY)
        if (destination == DriverDestination.VEHICLE) {
            state.vehicle?.let { Text("Kategória: ${it.category} · Miest: ${it.passengerCapacity}") }
            if (state.vehicle == null) Text("Nemáte potvrdené aktívne vozidlo.")
        }
        Text("Session overená serverom. Podrobnosti sú dostupné v prevádzkovom detaile.")
        TaxidoButton("Overiť session", onRevalidate, variant = TaxidoButtonVariant.SECONDARY)
        TaxidoButton("Prevádzkové detaily", { navigate(DriverDestination.OPERATIONS) }, variant = TaxidoButtonVariant.TEXT)
        TaxidoButton("Odhlásiť sa", onLogout, variant = TaxidoButtonVariant.TEXT)
    }, operations = {
        DriverPresenceControl(state, model::presence)
        DriverShiftPanel(state, location, service, permissionState.first, permissionState.second,
            model.shift != null && activity != null, startShift, { model.shift?.stop() })
        if (push != null) eu.taxido.mobile.feature.notifications.NotificationSettings(push)
        var diagnostics by remember { mutableStateOf(false) }
        TaxidoButton(if (diagnostics) "Skryť diagnostiku" else "Rozšírená diagnostika", { diagnostics = !diagnostics }, variant = TaxidoButtonVariant.TEXT)
        if (diagnostics) legacy()
    }, legacy = { legacy() }, offers = {
        DriverOffersScreen(state, model::refresh, model::selectOffer, model::page, model::prepare,
            model::confirm, model::cancelDecision, { navigate(DriverDestination.RECOVERY) },
            { navigate(DriverDestination.ACTIVE_RIDE) })
    }, activeRide = {
        ActiveRideScreen(state, model::prepareRide, model::confirmRide, model::cancelRideDecision,
            { navigationOpen = true }, model::refresh, { navigate(DriverDestination.RECOVERY) }, sharingContent = {
                if (BuildConfig.DEBUG && BuildConfig.RIDE_TRACKING_ENABLED && activity != null && model.shift != null) {
                    RideSharingPanel(state, service, rideTracking, rideStarting, permissionState.first, {
                        val booking = model.state.value.ride?.bookingId
                        if (!permissions().first) requestPermission()
                        else if (!rideStarting && booking != null && model.state.value.canPrepareRide()) {
                            rideStarting = true
                            navigationScope.launch {
                                try { DriverLocationService.startRide(activity, requireNotNull(model.shift), booking) }
                                finally { rideStarting = false }
                            }
                        }
                    }, { model.shift.stop() })
                }
            })
    }, recovery = {
        DriverRecoveryScreen(state, identity.accountId, model::reconcile, { original ->
            if (model.state.value.pending == original) model.retryPending()
        },
            { navigate(DriverDestination.ACTIVE_RIDE) })
    })
    if (navigationOpen && navigation != null && activity != null) {
        val navState by navigation.state.collectAsStateWithLifecycle()
        fun closeNavigation() { navigation.stop(); navigationOpen = false }
        androidx.compose.ui.window.Dialog(onDismissRequest = ::closeNavigation,
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                DriverNavigationScreen(navState, state.ride?.status, state.fresh && state.rideFresh && !state.busy && state.pending == null,
                    model::navigate, ::closeNavigation, navigation::advanceWaypoint, navigation::mute) { modifier ->
                    if (navigationViewport == null) GoogleNavigationViewport(activity, modifier) { navigation.stop(NavigationStatus.LOCATION_UNAVAILABLE) }
                    else navigationViewport(modifier)
                }
            }
        }
    }
}

@Composable
fun DriverShiftControls(service: ShiftState, canStart: Boolean, onStart: () -> Unit, onStop: () -> Unit) {
    Text("Služba vodiča: ${service.status}", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    service.reason?.let { Text(it) }
    Text("Začatím služby súhlasíte so zdieľaním polohy pre nové jazdy aj pri zamknutej obrazovke. Android zobrazí systémovú notifikáciu. Po prijatí jazdy sa služba skončí.")
    Text("Bez povolených notifikácií môže Android zobrazovať službu iba v zozname aktívnych aplikácií. Ponukové upozornenia majú samostatné nastavenie.")
    Button(onClick = onStart, enabled = !service.active && canStart) { Text("Začať službu a zdieľať polohu") }
    Text("Po prvom povolení polohy počkajte na serverové overenie a zvoľte začatie služby znovu.")
    if (service.active) Button(onClick = onStop) { Text("Ukončiť službu") }
    Text("Ukončenie služby zastaví lokálny zber. Posledná prijatá poloha môže platiť do serverovej expirácie. Pre ukončenie dostupnosti použite aj Prejsť OFFLINE; výsledok musí potvrdiť server.")
}

@Composable
private fun Heading(text: String) { Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge) }

@Composable
fun DriverScreen(s: DriverState, location: LocationState, onSection: (DriverSection) -> Unit, onRefresh: () -> Unit,
    onPresence: (Boolean) -> Unit, onShare: (Boolean) -> Unit, onSelect: (java.util.UUID?) -> Unit, onPage: (Int) -> Unit,
    onPrepare: (DriverOperation) -> Unit, onConfirm: () -> Unit, onCancel: () -> Unit,
    onPrepareRide: (DriverOperation) -> Unit = {}, onConfirmRide: () -> Unit = {}, onCancelRide: () -> Unit = {},
    onNavigation: () -> Unit = {}, showNavigation: Boolean = true, onRecovery: () -> Unit = {}) {
    if (showNavigation) Heading("Vodič")
    if (showNavigation) DriverSection.entries.forEach { section -> TextButton(onClick = { onSection(section) }, enabled = !s.busy,
        modifier = Modifier.semantics { selected = section == s.section }) { Text(section.title) } }
    if (s.refreshing) { CircularProgressIndicator(); Text("Obnovovanie…", Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    if (!s.fresh) Text("Údaje čakajú na aktuálne serverové overenie.")
    s.failure?.let { Text(driverFailure(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    Button(onClick = onRefresh, enabled = !s.busy && !s.refreshing) { Text("Obnoviť údaje") }
    if (s.newOffer) Text("Nová ponuka v Ponukách jázd.", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (s.pending != null) {
        Heading("Výsledok príkazu nie je potvrdený")
        Text("Pôvodný zámer zostáva uložený. Overenie a explicitné opakovanie sú dostupné v bezpečnej obnove.")
        TaxidoButton("Overiť pôvodný príkaz", onRecovery, enabled = !s.busy)
    }
    s.accepted?.let { receipt ->
        Heading("Server potvrdil ASSIGNED")
        Text("Ponuka: ${receipt.acceptedOfferId}\nJazda: ${receipt.bookingId}\nPotvrdené: ${receipt.confirmedAt}")
        Text("Potvrdenie opisuje prijatie v uvedenom čase. Aktuálny stav overte v aktívnej jazde.")
        Button(onClick = { onSection(DriverSection.ACTIVE) }, enabled = !s.busy) { Text("Zobraziť aktívnu jazdu") }
    }
    s.declined?.let { Text("Server potvrdil DECLINED pre ponuku ${it.offerId} (${it.respondedAt}).") }
    Heading(s.section.title)
    when (s.section) {
        DriverSection.PROFILE -> {
            val d = s.profile
            if (d == null) Text("Vodičský profil nie je dostupný alebo ešte nebol vytvorený.") else {
                Text("Vodič: ${d.driverId}\nSchválenie vodiča: ${d.approvalStatus}\nSchválený: ${d.approvedAt ?: "zatiaľ nie"}\nVytvorený: ${d.createdAt}\nZmenený: ${d.updatedAt}")
                if (d.approvalStatus != Approval.APPROVED) Text("Profil nie je schválený na prijímanie jázd.")
            }
        }
        DriverSection.VEHICLE -> {
            val v = s.vehicle
            if (v == null) Text("Nemáte potvrdené aktívne vozidlo.") else {
                Text("${v.brand} ${v.model} • ${v.registrationNumber}\nKategória: ${v.category}\nMiest: ${v.passengerCapacity}\nSchválenie vozidla: ${v.approvalStatus}\nAktivované: ${v.active}")
                Text("Aktuálny assignment: ${s.assignments.any { it.endedAt == null && it.vehicle.vehicleId == v.vehicleId }}")
            }
            s.assignments.forEach { Text("Priradenie ${it.assignmentId}: ${it.vehicle.registrationNumber}\nOd ${it.assignedAt}; do ${it.endedAt ?: "trvá"}") }
        }
        DriverSection.PRESENCE -> {
            val d = s.profile
            Text("Serverová dostupnosť: ${d?.let { if (it.online) "ONLINE" else "OFFLINE" } ?: "neoverená"}")
            Text("ONLINE samo nepotvrdzuje spôsobilosť na párovanie. Server overuje aj vozidlo, Fleet, kapacitu a čerstvú polohu. OFFLINE neukončí prijatú jazdu.")
            Button(onClick = { onPresence(true) }, enabled = s.fresh && !s.busy && s.pending == null && d?.online == false && d.approvalStatus == Approval.APPROVED) { Text("Prejsť ONLINE") }
            Button(onClick = { onPresence(false) }, enabled = s.fresh && !s.busy && s.pending == null && d?.online == true) { Text("Prejsť OFFLINE") }
        }
        DriverSection.LOCATION -> {
            Text("Samostatné zdieľanie nižšie funguje počas viditeľného používania aplikácie. Služba vodiča umožňuje pokračovať aj pri zamknutí obrazovky. Súhlas sa po ukončení procesu neobnoví. GPS história sa v aplikácii neukladá.")
            Text(locationLabel(location.status), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (location.approximate) Text("Android povolil iba približnú polohu. Vzorka nad 100 m sa neodošle.")
            location.receipt?.let { Text("Serverový sample: ${it.observedAt}\nPrijatý: ${it.receivedAt}\nPlatný najviac do: ${it.expiresAt}") }
            Button(onClick = { onShare(!location.consent) }, enabled = location.consent || (s.fresh && s.active == null && s.pending == null && s.profile?.approvalStatus == Approval.APPROVED && s.profile.online)) {
                Text(if (location.consent) "Vypnúť zdieľanie polohy" else "Zdieľať polohu počas používania aplikácie")
            }
            Text("Lokálny fix ani potvrdený upload negarantujú ponuku. Pri zhasnutej obrazovke sa doručovanie negarantuje.")
        }
        DriverSection.OFFERS -> {
            Text("Ponuky sa obnovujú vo foreground. Približná trasa nie je presný pickup, navigácia ani cestný ETA.")
            if (s.offers?.items?.isEmpty() == true) Text("Zatiaľ nemáte ponuky jázd.")
            s.offers?.items?.forEach { offer -> Button(onClick = { onSelect(offer.offerId) }, enabled = !s.busy && s.pending == null) {
                Text("Ponuka ${offer.offerId}\n${offer.effectiveStatus} • ${offer.vehicleCategory}")
            } }
            Text("Strana ${s.page + 1}")
            TextButton(onClick = { onPage(s.page - 1) }, enabled = !s.busy && s.pending == null && s.page > 0) { Text("Predchádzajúca strana") }
            TextButton(onClick = { onPage(s.page + 1) }, enabled = !s.busy && s.pending == null && s.page < 10000 && s.offers?.hasNext == true) { Text("Ďalšia strana") }
            s.selectedId?.let { id ->
                Heading("Detail ponuky $id")
                val offer = s.detail
                if (offer == null) Text("Detail čaká na serverové overenie.") else {
                    Text("Jazda: ${offer.bookingId}\nVozidlo: ${offer.vehicleId}\nStav: ${offer.status}; účinný stav: ${offer.effectiveStatus}\nAkčná: ${offer.actionable}\nVytvorená: ${offer.createdAt}\nExpiruje: ${offer.expiresAt}\nOdpoveď: ${offer.respondedAt ?: "žiadna"}\nDôvod: ${offer.reasonCode ?: "žiadny"}\nNedostupnosť: ${offer.unavailabilityReason ?: "žiadna"}")
                    OfferCountdown(offer.expiresAt)
                    Text("Približná trasa (0,01°)")
                    offer.routePreview.forEach { Text("${it.position + 1}. ${it.kind}: ${it.latitude}, ${it.longitude}") }
                    Button(onClick = { onPrepare(DriverOperation.ACCEPT) }, enabled = s.fresh && !s.busy && s.pending == null && offer.actionable) { Text("Prijať túto ponuku") }
                    Button(onClick = { onPrepare(DriverOperation.DECLINE) }, enabled = s.fresh && !s.busy && s.pending == null && offer.actionable) { Text("Odmietnuť túto ponuku") }
                }
            }
        }
        DriverSection.ACTIVE -> ActiveRideScreen(s, onPrepareRide, onConfirmRide, onCancelRide, onNavigation)
    }
    s.decision?.let { decision ->
        AlertDialog(onDismissRequest = onCancel, title = { Text(if (decision.operation == DriverOperation.ACCEPT) "Potvrdiť prijatie" else "Potvrdiť odmietnutie") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text("Ponuka: ${decision.offer.offerId}"); Text("Jazda: ${decision.offer.bookingId}"); Text("Rozhodnutie znovu overí server.") } },
            confirmButton = { TextButton(onClick = onConfirm, enabled = !s.busy) { Text("Potvrdiť ${decision.operation}") } },
            dismissButton = { TextButton(onClick = onCancel) { Text("Späť") } })
    }
}

@Composable
private fun OfferCountdown(expires: Instant) {
    var now by remember(expires) { mutableStateOf(Instant.now()) }
    LaunchedEffect(expires) { while (true) { delay(1000); now = Instant.now() } }
    Text("Do expirácie približne ${Duration.between(now, expires).seconds.coerceAtLeast(0)} s. Odpočet nepovoľuje príkaz.")
}

fun locationLabel(status: LocationStatus): String = when (status) {
    LocationStatus.OFF -> "Zdieľanie vypnuté"
    LocationStatus.WAITING_PERMISSION -> "Čaká sa na povolenie"
    LocationStatus.DENIED -> "Prístup odmietnutý"
    LocationStatus.DISABLED -> "Lokalizácia zariadenia vypnutá"
    LocationStatus.UNAVAILABLE -> "Lokalizačný provider nie je dostupný"
    LocationStatus.NOT_READY -> "Zdieľanie pozastavené; vyžaduje foreground, ONLINE a pripravený profil a vozidlo"
    LocationStatus.SEARCHING -> "Hľadá sa poloha"
    LocationStatus.INACCURATE -> "Poloha nepresná"
    LocationStatus.STALE -> "Poloha zastaraná"
    LocationStatus.INVALID -> "Poloha alebo čas zariadenia nie sú platné"
    LocationStatus.UPLOADING -> "Odosielanie"
    LocationStatus.CONFIRMED -> "Server potvrdil aktuálny sample"
    LocationStatus.REJECTED -> "Upload zamietnutý"
    LocationStatus.NETWORK -> "Sieť nedostupná"
}
fun driverFailure(failure: Failure) = when (failure) {
    Failure.NETWORK -> "Sieť je nedostupná. Výsledok príkazu sa nepredpokladá."
    Failure.STORAGE -> "Pending úložisko nie je dostupné. Nový príkaz sa neodošle."
    Failure.UNAVAILABLE -> "Server je dočasne nedostupný."
    Failure.CONFLICT -> "Serverový stav sa zmenil. Obnovte údaje."
    Failure.FORBIDDEN -> "Vodičské oprávnenie bolo odmietnuté."
    Failure.RATE_LIMITED -> "Príliš veľa požiadaviek. Počkajte na obnovenie."
    Failure.NOT_FOUND -> "Požadovaný záznam nie je dostupný."
    else -> "Údaje alebo výsledok sa nepodarilo bezpečne overiť."
}
