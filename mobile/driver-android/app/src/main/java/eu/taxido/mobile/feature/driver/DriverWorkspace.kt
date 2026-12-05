package eu.taxido.mobile.feature.driver

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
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
import eu.taxido.mobile.feature.ride.hasVerifiedRide
import eu.taxido.mobile.feature.ride.scope
import eu.taxido.mobile.feature.ride.canPrepareRide
import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.core.navigation.google.*
import eu.taxido.mobile.feature.navigation.DriverNavigationScreen
import eu.taxido.mobile.feature.recovery.DriverRecoveryScreen
import eu.taxido.mobile.BuildConfig
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.login.*
import eu.taxido.mobile.feature.session.*
import eu.taxido.mobile.feature.settings.*
import eu.taxido.mobile.feature.earnings.EarningsRoute
import eu.taxido.mobile.feature.earnings.SandboxBookingEarning
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import java.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
fun DriverWorkspace(auth: AuthRepository, identity: Identity, epoch: Long, commands: DriverCommands,
    navigationEngine: DriverNavigationEngine? = null, onLogout: () -> Unit = {}, onRevalidate: () -> Unit = {},
    push: eu.taxido.mobile.core.push.AndroidPush? =
        (LocalContext.current.applicationContext as? eu.taxido.mobile.app.TaxidoApplication)?.push,
    navigationViewport: (@Composable (Modifier) -> Unit)? = null) {
    val activityContext = LocalContext.current
    val activity = generateSequence(activityContext) { (it as? android.content.ContextWrapper)?.baseContext }
        .filterIsInstance<eu.taxido.mobile.app.MainActivity>().firstOrNull()
    val context = activityContext.applicationContext
    val demoMap = BuildConfig.DEBUG && context.resources.getBoolean(eu.taxido.mobile.R.bool.driver_demo_map) && navigationViewport == null
    val navigationScope = rememberCoroutineScope()
    val navigation = remember(activity, epoch, demoMap) { activity?.takeUnless { demoMap }?.let { host ->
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
    var rideBookingId by remember(epoch) { mutableStateOf<java.util.UUID?>(null) }
    // This store belongs to key(epoch), not the Activity's unkeyed global ViewModelStore.
    val store = remember { ViewModelStore() }
    val offerClock = remember { AndroidLocationClock() }
    val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = store } }
    val model: DriverViewModel = viewModel(viewModelStoreOwner = owner, factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            val repository = DriverRepository(auth, identity, epoch, offerClock::elapsedNanos)
            return DriverViewModel(repository, commands, AndroidLocationSource(context), offerClock,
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
    val rideAvailable = BuildConfig.DEBUG && BuildConfig.RIDE_TRACKING_ENABLED
    val protectedSharing = rideAvailable && BuildConfig.TRACKING_GRANT_ENABLED
    val disclosure = remember(identity.accountId, rideAvailable) { LocationDisclosure(
        eu.taxido.mobile.core.security.AndroidAtomicBlob(java.io.File(context.noBackupFilesDir, "location-disclosure-${identity.accountId}.json")),
        identity.accountId, rideAvailable) }
    var pendingStart by remember(epoch) { mutableStateOf(false) }
    var awaitingSetupResult by remember(epoch) { mutableStateOf(false) }
    var setupError by remember(epoch) { mutableStateOf("") }
    var consentOpen by remember(epoch) { mutableStateOf(false) }
    fun permissionReturned() {
        if (!awaitingSetupResult) return
        awaitingSetupResult = false
        permissionState = permissions()
        val (granted, approximate) = permissionState; model.permission(granted, approximate)
        pendingStart = granted && !approximate && DriverLocationService.problem(context) == null
        if (!pendingStart) setupError = "Pre službu potrebujete presnú polohu a zapnuté GPS. Výber v Androide rešpektujeme; môžete ho zmeniť v nastaveniach."
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissionReturned() }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { permissionReturned() }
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
    val ownProfileId = state.profile?.takeIf {
        destination == DriverDestination.PROFILE && lifecycleState.isAtLeast(Lifecycle.State.RESUMED) &&
            state.fresh && it.accountId == identity.accountId
    }?.driverId
    var driverProfile by remember(epoch, ownProfileId) { mutableStateOf<DriverView?>(null) }
    var profilePhoto by remember(epoch, ownProfileId) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(auth, epoch, ownProfileId) {
        if (ownProfileId == null) return@LaunchedEffect
        try {
            val profile = DriverJson.driver(auth.request("GET", "/api/v1/drivers/me/profile", expectedEpoch = epoch), identity.accountId)
            if (profile.driverId != ownProfileId) return@LaunchedEffect
            driverProfile = profile
            if (!profile.hasPhoto) return@LaunchedEffect
            profilePhoto = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val bytes = auth.profileImage(epoch)
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outMimeType == "image/png" && bounds.outWidth in 1..1024 && bounds.outHeight in 1..1024)
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) else null
            }
        } catch (_: eu.taxido.mobile.core.network.AuthException) { profilePhoto = null }
    }
    if (push != null) {
        val tap by push.tap.collectAsStateWithLifecycle()
        LaunchedEffect(tap, lifecycleState, epoch) {
            val target = tap ?: return@LaunchedEffect
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
            if (target.epoch != epoch || !target.belongsTo(auth.state.value)) {
                push.consumed(target)
                return@LaunchedEffect
            }
            // Poll changes release the wait without replacing this request's verification job.
            suspend fun awaitRead() = model.state.first {
                it.active != null || it.pending != null || !it.busy && !it.refreshing && (it.fresh || it.failure != null)
            }
            if (awaitRead().canOpenOfferFromPush(auth.state.value, identity, epoch) && push.tap.value == target &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                val verified = auth.revalidate()
                currentCoroutineContext().ensureActive()
                if (verified && target.belongsTo(auth.state.value) && push.tap.value == target) {
                    val current = awaitRead()
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && push.isCurrent(target) &&
                        current.canOpenOfferFromPush(auth.state.value, identity, epoch)) {
                        val offer = model.verifyPushOffer(target.signal.offerId)
                        if (offer != null && push.isCurrent(target) && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                            awaitRead().canOpenOfferFromPush(auth.state.value, identity, epoch) && push.isCurrent(target)) {
                            destination = DriverDestination.OFFERS
                            model.showPushOffer(offer)
                        }
                    }
                }
            }
            push.consumed(target)
        }
        LaunchedEffect(push, epoch) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                push.foregroundCorrections.collect(model::applyPushCorrection)
            }
        }
    }
    val location by model.location.state.collectAsStateWithLifecycle()
    val mapRide = state.ride?.takeIf { it.scope == state.active?.scope }
    val routeScope = mapRide?.scope
    var roadLine by remember(epoch, routeScope) { mutableStateOf<String?>(null) }
    var roadUnavailable by remember(epoch, routeScope) { mutableStateOf(false) }
    LaunchedEffect(demoMap, epoch, routeScope) {
        if (demoMap && routeScope != null) {
            model.state.first { it.ride?.scope == routeScope && it.hasVerifiedRide() }
            try { roadLine = DriverRepository(auth, identity, epoch).demoMapRoute(routeScope.bookingId) }
            catch (_: eu.taxido.mobile.core.network.AuthException) { roadUnavailable = true }
        }
    }
    val mapSample = if (demoMap) model.location.mapPosition.collectAsStateWithLifecycle().value else null
    var currentFix by remember(mapSample) { mutableStateOf(mapSample?.takeIf {
        android.os.SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos in 0 until 20_000_000_000L
    }) }
    LaunchedEffect(mapSample) {
        if (mapSample != null) {
            delay((20_000L - (android.os.SystemClock.elapsedRealtimeNanos() - mapSample.elapsedRealtimeNanos) / 1_000_000L).coerceAtLeast(0))
            currentFix = null
        }
    }
    val service = model.shift?.state?.collectAsStateWithLifecycle()?.value ?: ShiftState()
    val rideTracking = model.shift?.location?.rideState?.collectAsStateWithLifecycle()?.value ?: RideTrackingState()
    var vehicleOrigin by remember(epoch) { mutableStateOf(DriverDestination.HOME) }
    fun navigate(target: DriverDestination) {
        if (model.state.value.busy || target == destination) return
        if (target == DriverDestination.ACTIVE_RIDE) rideBookingId = model.state.value.active?.bookingId ?: rideBookingId
        if (target == DriverDestination.VEHICLE) vehicleOrigin = if (destination == DriverDestination.PROFILE) DriverDestination.PROFILE else DriverDestination.HOME
        destination = target
        model.section(target.section)
    }
    val incomingId = state.incomingOfferId(destination, offerClock.now(), offerClock.elapsedNanos()).takeIf { state.newOffer }
    LaunchedEffect(incomingId) {
        if (incomingId != null && model.state.value.incomingOfferId(destination, offerClock.now(), offerClock.elapsedNanos()) == incomingId) {
            destination = DriverDestination.OFFERS
            model.selectOffer(incomingId)
        }
    }
    LaunchedEffect(destination, state.active?.bookingId, state.busy, state.pending) {
        state.active?.bookingId?.let { rideBookingId = it }
        if(state.shouldOpenActiveRide(destination)) navigate(DriverDestination.ACTIVE_RIDE)
    }
    LaunchedEffect(state.aborted?.bookingId) {
        val receipt = state.aborted ?: return@LaunchedEffect
        if (state.active == null && destination == DriverDestination.HOME) {
            rideBookingId = receipt.bookingId
            navigate(DriverDestination.ACTIVE_RIDE)
        }
    }
    val missingOffer = state.fresh && state.selectedId == null && state.failure == Failure.NOT_FOUND
    LaunchedEffect(destination, state.detail, state.fresh, state.busy, state.pending, missingOffer) {
        if (destination == DriverDestination.OFFERS && state.active == null && !state.busy && state.pending == null &&
            (missingOffer || state.hasFinishedSelectedOffer())) {
            if (!missingOffer) model.selectOffer(null)
            navigate(DriverDestination.OFFER_LIST)
        }
    }
    fun continueSetup() {
      try {
        setupError = ""
        val permission = permissions()
        if (!permission.first || permission.second) {
            val rationale = activity?.let { androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.ACCESS_FINE_LOCATION) } == true
            if (permissionRecovery(false, disclosure.permissionRequested(), rationale) == PermissionRecovery.SETTINGS) {
                pendingStart = false
                awaitingSetupResult = true
                settingsLauncher.launch(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + context.packageName)))
            } else {
                disclosure.requested()
                awaitingSetupResult = true
                launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
        } else if (DriverLocationService.problem(context) != null) {
            pendingStart = false
            setupError = "Zapnite polohu zariadenia a potom službu vedome spustite znovu."
            awaitingSetupResult = true
            settingsLauncher.launch(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        } else pendingStart = true
      } catch (_: Exception) {
        pendingStart = false; awaitingSetupResult = false; setupError = "Nastavenie polohy sa nepodarilo dokončiť. Skúste znova."
      }
    }
    fun beginSetup() {
        if (protectedSharing || disclosure.choice() == null) consentOpen = true else continueSetup()
    }
    LaunchedEffect(pendingStart, state.fresh, state.busy, state.pending, state.profile?.online, permissionState, lifecycleState) {
        if (pendingStart && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && state.fresh && !state.busy && state.pending == null) {
            val permission = permissions()
            if (!permission.first || permission.second || DriverLocationService.problem(context) != null) {
                pendingStart = false; setupError = "Presná poloha nie je dostupná. Overte povolenie a zapnuté GPS."
            } else if (state.profile?.online == false && state.canChangePresence()) model.presence(true)
            else if (state.canStartShift() && activity != null && model.shift != null) {
                pendingStart = false
                DriverLocationService.start(activity, model.shift, disclosure.choice() == true)
            } else if (state.profile?.approvalStatus != Approval.APPROVED || !state.vehicleReady()) {
                pendingStart = false; setupError = "Služba potrebuje schválený profil a aktívne priradené vozidlo."
            }
        }
    }
    var tickNanos by remember { mutableLongStateOf(offerClock.elapsedNanos()) }
    val elapsedNanos = maxOf(tickNanos, offerClock.elapsedNanos())
    val now = offerClock.now()
    var recenterToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(destination, state.detail?.offerId) {
        while (destination == DriverDestination.OFFERS || destination == DriverDestination.OFFER_LIST) {
            tickNanos = offerClock.elapsedNanos()
            delay(200)
        }
    }
    val expiredOfferId = state.detail?.takeIf {
        destination == DriverDestination.OFFERS && !state.busy && state.pending == null &&
            it.actionable && !it.canRespond(now, elapsedNanos)
    }?.offerId
    LaunchedEffect(expiredOfferId) { if (expiredOfferId != null) model.refresh() }
    if (state.profile == null && !state.fresh && state.failure == null) {
        SessionStatusScreen("Overujeme stav jazdy…", "", loading = true)
    } else if (destination == DriverDestination.OFFER_LIST) {
        BackHandler { navigate(DriverDestination.HOME) }
        DriverOfferList(state, now, elapsedNanos, { navigate(DriverDestination.HOME) },
            { if (model.state.value.pending != null) navigate(DriverDestination.RECOVERY) else model.refresh() },
            model::page) { id ->
            val current = model.state.value
            if (current.fresh && !current.busy && current.pending == null && current.active == null &&
                current.offers?.items?.any { it.offerId == id && it.canRespond(offerClock.now(), offerClock.elapsedNanos()) } == true) {
                model.selectOffer(id)
                destination = DriverDestination.OFFERS
            }
        }
    } else if (destination == DriverDestination.SETTINGS) {
        BackHandler { navigate(DriverDestination.PROFILE) }
        DriverSettingsScreen(state,if (rideTracking.active) location.copy(status = rideTracking.status, consent = true) else location,service,permissionState.first,permissionState.second,
            model.shift != null && activity != null,{ beginSetup() },{ pendingStart = false; model.shift?.stop() },
            { navigate(DriverDestination.PROFILE) },onRevalidate,
            onDisclosure = { pendingStart = false; model.shift?.stop(); consentOpen = true },
            onOffline = { pendingStart = false; model.presence(false) }, tracking = rideTracking) {
            if(push!=null) eu.taxido.mobile.feature.notifications.NotificationSettings(push)
        }
    } else if (destination == DriverDestination.RECOVERY) {
        BackHandler { navigate(DriverDestination.HOME) }
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            DriverTextButton("Späť", { navigate(DriverDestination.HOME) })
            DriverRecoveryScreen(state, identity.accountId, model::reconcile,
                { original -> if (model.state.value.pending == original) model.retryPending() }, { navigate(DriverDestination.ACTIVE_RIDE) })
        }
    } else {
        val profileState = driverProfile?.takeIf { it.driverId == ownProfileId && it.accountId == identity.accountId }?.let { details ->
            state.copy(profile = state.profile?.copy(displayName = details.displayName, hasPhoto = details.hasPhoto,
                ratingAverage = details.ratingAverage, ratingCount = details.ratingCount))
        } ?: state
        val presentation = profileState.toDriverUiState(destination, identity, now, rideBookingId, elapsedNanos).let { ui ->
            if (ui.page in setOf(DriverPage.OFFLINE, DriverPage.ONLINE) && (!permissionState.first || permissionState.second ||
                (ui.page == DriverPage.ONLINE && !service.active)) && ui.inlineError.isEmpty()) ui.copy(inlineError = setupError.ifEmpty { if (permissionState.second) "Povolená je iba približná poloha" else service.reason ?: "Presná poloha nie je aktívna" }) else if (setupError.isNotEmpty()) ui.copy(inlineError = setupError) else ui
        }
        val visiblePresentation = if (presentation.page in setOf(DriverPage.PICKUP, DriverPage.ARRIVED, DriverPage.ACTIVE)) {
            presentation.copy(locationWarning = when {
                !permissionState.first || permissionState.second -> "Presná poloha nie je dostupná. Jazdu môžete naďalej manuálne ovládať."
                !service.active -> service.reason ?: "GPS služba je zastavená. Jazdu môžete naďalej manuálne ovládať."
                service.status == ShiftStatus.NETWORK -> "GPS upload čaká na serverové overenie. Manuálne ovládanie jazdy zostáva dostupné."
                else -> service.reason.orEmpty()
            }, locationRecovery = !permissionState.first || permissionState.second || !service.active)
        } else if (presentation.page == DriverPage.ONLINE && service.active) {
            presentation.copy(locationWarning = when {
                service.status == ShiftStatus.NETWORK -> "GPS upload čaká na serverové overenie."
                location.status == LocationStatus.CONFIRMED -> ""
                else -> locationLabel(location.status)
            })
        } else presentation
        val shareBooking = state.active?.bookingId?.takeIf {
            protectedSharing && !rideTracking.active && permissionState.first && !permissionState.second &&
                state.fresh && state.pending == null && !state.busy &&
                presentation.page in setOf(DriverPage.PICKUP, DriverPage.ARRIVED, DriverPage.ACTIVE) && it == rideBookingId
        }
        val hasMap = demoMap || navigationViewport != null || activity != null && BuildConfig.NAVIGATION_API_KEY.isNotBlank()
        DriverScreen(visiblePresentation.copy(routePreview = demoMap, profilePhoto = profilePhoto), DriverActions(
            navigate = { page -> navigate(when(page) {
                DriverPage.PROFILE -> DriverDestination.PROFILE; DriverPage.VEHICLE -> DriverDestination.VEHICLE
                DriverPage.EARNINGS -> DriverDestination.EARNINGS
                DriverPage.HISTORY -> DriverDestination.HISTORY; else -> DriverDestination.HOME
            }) }, back = { navigate(if (destination == DriverDestination.VEHICLE) vehicleOrigin else DriverDestination.HOME) }, logout = onLogout,
            presence = { if (state.profile?.online == true) { pendingStart = false; model.presence(false) } else beginSetup() },
            accept = { model.prepare(DriverOperation.ACCEPT) }, decline = { model.prepare(DriverOperation.DECLINE) },
            arrive = { model.prepareRide(DriverOperation.ARRIVE) }, start = { model.prepareRide(DriverOperation.START) },
            complete = { model.prepareRide(DriverOperation.COMPLETE) },
            abort = { model.prepareRide(DriverOperation.ABORT) }, confirmAbort = { model.confirmRide(it) },
            confirm = { if(model.state.value.rideDecision != null) model.confirmRide() else model.confirm() },
            cancel = { model.cancelDecision(); model.cancelRideDecision() },
            call = {
                routeScope?.let(model::visibleContact)?.let { contact ->
                    activityContext.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL,
                        android.net.Uri.fromParts("tel", contact.phoneNumber, null)))
                }
            }, gps = { beginSetup() }, navigation = { if(!demoMap && model.state.value.canPrepareRide()) navigationOpen = true },
            recenter = if (hasMap) ({ recenterToken++ }) else null,
            retry = { if(model.state.value.pending != null) navigate(DriverDestination.RECOVERY) else model.refresh() },
            shareRideLocation = if (shareBooking != null && activity != null && model.shift != null) ({
                navigationScope.launch {
                    if (!DriverLocationService.startRide(activity, model.shift, shareBooking)) {
                        setupError = "Zdieľanie polohy sa nepodarilo spustiť. Overte jazdu, povolenia a GPS."
                    }
                }
            }) else null,
            settings = { navigate(DriverDestination.SETTINGS) },
            offers = { navigate(DriverDestination.OFFER_LIST) }
        ), Modifier.fillMaxSize().safeDrawingPadding(), map = { modifier, bottom, right ->
            if (!navigationOpen && hasMap) {
                if (demoMap) {
                    val data = DriverMapState(currentFix.takeIf { permissionState.first && !permissionState.second },
                        mapRide?.stops.orEmpty(), roadLine, roadUnavailable, recenterToken)
                    with(LocalDensity.current) { DriverDemoMap(data, modifier.padding(bottom = bottom.toDp(), end = right.toDp())) }
                } else if (navigationViewport != null) navigationViewport(modifier)
                else GoogleNavigationViewport(requireNotNull(activity), modifier, browsing = true,
                    ride = mapRide,
                    contentBottom = bottom, contentRight = right, recenterToken = recenterToken, locationAllowed = permissionState.first)
            } else androidx.compose.foundation.layout.Box(modifier.background(DriverStyle.background))
        }, earnings = { back ->
            val repository = remember(auth, identity, epoch) { DriverRepository(auth, identity, epoch) }
            EarningsRoute(repository, back)
        }, history = { back ->
            val repository = remember(auth, identity, epoch) { DriverRepository(auth, identity, epoch) }
            DriverHistoryRoute(repository, model.readState, back)
        }, completionEarning = {
            val repository = remember(auth, identity, epoch) { DriverRepository(auth, identity, epoch) }
            state.completion?.bookingId?.let { SandboxBookingEarning(repository, it, compact = true) }
        })
    }
    if (consentOpen) LocationConsentDialog({ customer ->
        consentOpen = false
        try { disclosure.acknowledge(customer); continueSetup() }
        catch (_: Exception) { pendingStart = false; setupError = "Nastavenie sa nepodarilo bezpečne uložiť. Skúste znova." }
    }, { consentOpen = false; pendingStart = false }, rideAvailable)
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
