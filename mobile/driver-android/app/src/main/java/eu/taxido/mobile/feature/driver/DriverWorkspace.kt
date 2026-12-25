package eu.taxido.mobile.feature.driver

import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Lifecycle
import androidx.compose.runtime.saveable.rememberSaveable
import eu.taxido.mobile.feature.navigation.canExplicitlyStart
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.ReportDrawnAfter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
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
import eu.taxido.mobile.feature.ride.arrivalOutcome
import eu.taxido.mobile.feature.ride.ArrivalOutcome
import eu.taxido.mobile.feature.ride.RideStatus
import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.core.navigation.google.*
import eu.taxido.mobile.feature.navigation.DriverNavigationControls
import eu.taxido.mobile.feature.recovery.DriverRecoveryScreen
import eu.taxido.mobile.BuildConfig
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.login.*
import eu.taxido.mobile.feature.session.*
import eu.taxido.mobile.feature.settings.*
import eu.taxido.mobile.feature.earnings.EarningsRoute
import eu.taxido.mobile.feature.earnings.CompletionFinancialPanel
import eu.taxido.mobile.feature.earnings.formatEarnings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun DriverWorkspace(auth: AuthRepository, identity: Identity, epoch: Long, commands: DriverCommands,
    navigationEngine: DriverNavigationEngine? = null, onLogout: () -> Unit = {}, onRevalidate: () -> Unit = {},
    push: eu.taxido.mobile.core.push.AndroidPush? =
        (LocalContext.current.applicationContext as? eu.taxido.mobile.app.TaxidoApplication)?.push,
    navigationViewport: (@Composable (Modifier) -> Unit)? = null) {
    val activityContext = LocalContext.current
    val activity = generateSequence(activityContext) { (it as? android.content.ContextWrapper)?.baseContext }
        .filterIsInstance<androidx.activity.ComponentActivity>().firstOrNull()
    val context = activityContext.applicationContext
    val demoMap = BuildConfig.DEBUG && context.resources.getBoolean(eu.taxido.mobile.R.bool.driver_demo_map) && navigationViewport == null
    val navigationScope = rememberCoroutineScope()
    val navigation = remember(activity, epoch, demoMap) { activity?.takeUnless { demoMap }?.let { host ->
        DriverNavigationOwner(navigationEngine ?: GoogleDriverNavigationEngine(host, BuildConfig.NAVIGATION_API_KEY.isNotBlank()), navigationScope,
            { plan -> plan.accountId == identity.accountId && plan.epoch == epoch && auth.state.value.let {
                // While the token rotates there is no identity yet; a failed rotation or another account raises the epoch.
                it.epoch == epoch && (it.status == eu.taxido.mobile.core.auth.SessionStatus.REFRESHING ||
                    it.identity == identity && it.status == eu.taxido.mobile.core.auth.SessionStatus.AUTHENTICATED) } },
            { android.os.SystemClock.elapsedRealtime() }, {
                when {
                    context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED -> NavigationStatus.LOCATION_UNAVAILABLE
                    (context.getSystemService(android.location.LocationManager::class.java)).isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) != true -> NavigationStatus.LOCATION_UNAVAILABLE
                    else -> null
                }
            })
    } }
    DisposableEffect(navigation) { onDispose { navigation?.stop() } }
    var destination by remember(epoch) { mutableStateOf(DriverDestination.HOME) }
    var rideBookingId by remember(epoch) { mutableStateOf<java.util.UUID?>(null) }
    // This store belongs to key(epoch), not the Activity's unkeyed global ViewModelStore.
    val store = remember { ViewModelStore() }
    val offerClock = remember { AndroidLocationClock() }
    val repository = remember(auth, identity, epoch) { DriverRepository(auth, identity, epoch, offerClock::elapsedNanos) }
    val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = store } }
    val model: DriverViewModel = viewModel(viewModelStoreOwner = owner, factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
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
    val rideAvailable = BuildConfig.RIDE_TRACKING_ENABLED
    val automaticRideTracking = rideAvailable && BuildConfig.TRACKING_GRANT_ENABLED
    val disclosure = remember(identity.accountId, rideAvailable, automaticRideTracking) { LocationDisclosure(
        eu.taxido.mobile.core.security.AndroidAtomicBlob(java.io.File(context.noBackupFilesDir, "location-disclosure-${identity.accountId}.json")),
        identity.accountId, rideAvailable, automaticRideTracking) }
    var pendingStart by remember(epoch) { mutableStateOf(false) }
    var startAfterSetup by remember(epoch) { mutableStateOf(true) }
    var onlineRequestSubmitted by remember(epoch) { mutableStateOf(false) }
    var awaitingSetupResult by remember(epoch) { mutableStateOf(false) }
    var setupError by remember(epoch) { mutableStateOf("") }
    var consentOpen by remember(epoch) { mutableStateOf(false) }
    fun permissionReturned() {
        if (!awaitingSetupResult) return
        awaitingSetupResult = false
        permissionState = permissions()
        val (granted, approximate) = permissionState; model.permission(granted, approximate)
        val locationReady = granted && !approximate && DriverLocationService.problem(context) == null
        pendingStart = locationReady && startAfterSetup
        setupError = if (locationReady) "" else "Pre službu potrebujete presnú polohu a zapnuté GPS. Výber v Androide rešpektujeme; môžete ho zmeniť v nastaveniach."
    }
    // Set only by the permission answer, so a refused device-location dialog is never asked again by itself.
    var askDeviceLocation by remember(epoch) { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionReturned()
        askDeviceLocation = permissionState.first && !permissionState.second && DriverLocationService.problem(context) != null
    }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { permissionReturned() }
    val deviceLocationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { permissionReturned() }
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
    // Fully drawn once the server has confirmed the driver's own state, not when a skeleton appears.
    val root = LocalView.current
    ReportDrawnAfter {
        snapshotFlow { state.profile != null && state.fresh }.first { it }
        // The report must be followed by a drawn frame, also when the confirmation changes no pixel.
        withFrameNanos { }
        root.invalidate()
    }
    val shownProfileId = state.profile?.takeIf {
        destination == DriverDestination.PROFILE && lifecycleState.isAtLeast(Lifecycle.State.RESUMED) &&
            it.accountId == identity.accountId
    }?.driverId
    val ownProfileId = shownProfileId.takeIf { state.fresh }
    var driverProfile by remember(epoch, shownProfileId) { mutableStateOf<DriverView?>(null) }
    var profilePhoto by remember(epoch, shownProfileId) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var profileFailed by remember(epoch, shownProfileId) { mutableStateOf(false) }
    var profileReading by remember(epoch, shownProfileId) { mutableStateOf(false) }
    var accountRefreshing by remember(epoch) { mutableStateOf(false) }
    val accountScope = androidx.compose.runtime.rememberCoroutineScope()
    val openWeb = eu.taxido.mobile.feature.registration.rememberWebPage()
    suspend fun readProfile(id: java.util.UUID) {
        if (profileReading) return
        profileReading = true
        var detailsRead = false
        try {
            val profile = DriverJson.driver(auth.request("GET", "/api/v1/drivers/me/profile", expectedEpoch = epoch), identity.accountId)
            if (profile.driverId != id) return
            driverProfile = profile
            detailsRead = true
            profileFailed = false
            if (!profile.hasPhoto) { profilePhoto = null; return }
            profilePhoto = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val bytes = auth.profileImage(epoch)
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outMimeType == "image/png" && bounds.outWidth in 1..1024 && bounds.outHeight in 1..1024)
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) else null
            }
        } catch (error: eu.taxido.mobile.core.network.AuthException) {
            // A failed refresh keeps the last content; lost access removes it.
            if (error.failure.deniedRead) { driverProfile = null; profilePhoto = null }
            profileFailed = !detailsRead
        } finally { profileReading = false }
    }
    LaunchedEffect(auth, epoch, ownProfileId) { ownProfileId?.let { readProfile(it) } }
    val accountData = remember(auth, epoch) { eu.taxido.mobile.feature.registration.RegistrationFlowState(auth, epoch) }
    var editingStep by rememberSaveable { mutableStateOf<eu.taxido.mobile.feature.registration.RegistrationStep?>(null) }
    var vehiclePhoto by remember(epoch) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var passwordNotice by remember(epoch, ownProfileId) { mutableStateOf<String?>(null) }
    LaunchedEffect(accountData, ownProfileId, editingStep) {
        if (ownProfileId != null || editingStep != null && accountData.registration == null) accountData.load()
    }
    val vehicleFile = accountData.registration?.files?.get(eu.taxido.mobile.feature.registration.PhotoKind.VEHICLE)
    LaunchedEffect(accountData, vehicleFile) {
        vehiclePhoto = if (vehicleFile == null) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            accountData.image(eu.taxido.mobile.feature.registration.PhotoKind.VEHICLE)
        }
    }
    LaunchedEffect(accountRefreshing) {
        if (!accountRefreshing) return@LaunchedEffect
        try {
            if (model.state.value.canPullAccount()) {
                model.refresh()
                withTimeoutOrNull(8_000) { model.state.first { !it.refreshing } }
                if (model.state.value.fresh) ownProfileId?.let { readProfile(it) }
            }
        } finally { accountRefreshing = false }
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
    val routeScope = mapRide?.takeIf { it.stops.isNotEmpty() }?.scope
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
    var historyDetailOpen by remember(epoch) { mutableStateOf(false) }
    var offerNotice by remember(epoch) { mutableStateOf<String?>(null) }
    fun navigate(target: DriverDestination) {
        val current = model.state.value
        if (current.busy || target == destination) return
        if (current.active != null && target in setOf(DriverDestination.PROFILE, DriverDestination.VEHICLE,
                DriverDestination.SETTINGS, DriverDestination.EARNINGS, DriverDestination.HISTORY, DriverDestination.HELP)) return
        if (target != DriverDestination.OFFER_LIST) offerNotice = null
        if (target == DriverDestination.ACTIVE_RIDE) rideBookingId = model.state.value.active?.bookingId ?: rideBookingId
        if (target == DriverDestination.VEHICLE) vehicleOrigin = if (destination == DriverDestination.PROFILE) DriverDestination.PROFILE else DriverDestination.HOME
        destination = target
        model.section(target.section)
    }
    val completionReady = destination == DriverDestination.ACTIVE_RIDE && state.canReturnAfterCompletion(rideBookingId)
    val incomingId = state.incomingOfferId(destination, offerClock.now(), offerClock.elapsedNanos(), rideBookingId)
        .takeIf { state.newOffer || completionReady }
    LaunchedEffect(incomingId) {
        if (incomingId != null && model.state.value.incomingOfferId(destination, offerClock.now(),
                offerClock.elapsedNanos(), rideBookingId) == incomingId) {
            destination = DriverDestination.OFFERS
            model.selectOffer(incomingId)
        }
    }
    LaunchedEffect(completionReady, rideBookingId, lifecycleState) {
        if (completionReady && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) {
            delay(12_000)
            if (destination == DriverDestination.ACTIVE_RIDE && model.state.value.canReturnAfterCompletion(rideBookingId)) {
                navigate(DriverDestination.HOME)
            }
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
    var availabilityNotice by remember(epoch) { mutableStateOf<String?>(null) }
    val requestedOffline = remember(epoch) { booleanArrayOf(false) }
    val wasOnline = remember(epoch) { booleanArrayOf(false) }
    LaunchedEffect(epoch, state.profile?.online) {
        val online = state.profile?.online ?: return@LaunchedEffect
        if (online) {
            availabilityNotice = null
            requestedOffline[0] = false
        } else if (wasOnline[0] && !requestedOffline[0] && state.active == null && state.completion == null)
            availabilityNotice = "Prijímanie jázd sa skončilo. Skontrolujte polohu a pripojenie a znova prejdite online."
        wasOnline[0] = online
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
            awaitingSetupResult = true
            requestDeviceLocation(context,
                resolve = { deviceLocationLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(it).build()) },
                unavailable = { settingsLauncher.launch(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) },
                ready = { permissionReturned() })
        } else pendingStart = startAfterSetup
      } catch (_: Exception) {
        pendingStart = false; awaitingSetupResult = false; setupError = "Nastavenie polohy sa nepodarilo dokončiť. Skúste znova."
      }
    }
    LaunchedEffect(askDeviceLocation) { if (askDeviceLocation) { askDeviceLocation = false; continueSetup() } }
    fun beginSetup(start: Boolean = true) {
        if (pendingStart || awaitingSetupResult || consentOpen || model.state.value.busy) return
        startAfterSetup = start
        onlineRequestSubmitted = false
        setupError = ""
        if (start) availabilityNotice = null
        // The Android system permission prompt is the only location consent step (no second in-app dialog).
        if (start && disclosure.choice() == null) {
            try { disclosure.acknowledge(false); continueSetup() }
            catch (_: Exception) { pendingStart = false; setupError = "Nastavenie sa nepodarilo bezpečne uložiť. Skúste znova." }
        } else continueSetup()
    }
    LaunchedEffect(pendingStart, state.fresh, state.busy, state.pending, state.failure, state.active,
        state.profile, state.vehicle, permissionState, lifecycleState) {
        if (pendingStart && state.abandonsLocationStart()) {
            pendingStart = false
            return@LaunchedEffect
        }
        if (pendingStart && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && state.fresh && !state.busy && state.pending == null) {
            val permission = permissions()
            if (!permission.first || permission.second || DriverLocationService.problem(context) != null) {
                pendingStart = false; setupError = "Presná poloha nie je dostupná. Overte povolenie a zapnuté GPS."
            } else if (state.canStartShift() && activity != null && model.shift != null) {
                pendingStart = false
                DriverLocationService.start(activity, model.shift, disclosure.choice() == true)
            } else if (state.profile?.online == false && state.canChangePresence()) {
                if (onlineRequestSubmitted) {
                    pendingStart = false
                    availabilityNotice = "Prechod online sa nepotvrdil. Skúste to znova."
                }
                else {
                    onlineRequestSubmitted = true
                    model.presence(true)
                }
            } else if (state.canStartShift()) pendingStart = false
            else if (state.profile?.approvalStatus != Approval.APPROVED || !state.vehicleReady()) {
                pendingStart = false; setupError = "Služba potrebuje schválený profil a aktívne priradené vozidlo."
            }
        }
    }
    // Android allows a location service to start only from a visible app, so this runs while resumed.
    val visibleNow = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(model, activity, visibleNow) {
        val shift = model.shift ?: return@LaunchedEffect
        if (!visibleNow || activity == null) return@LaunchedEffect
        while (true) {
            val permission = permissions()
            val acknowledged = try {
                // The Android permission is the only consent step: a driver already online needs no further tap.
                if (disclosure.choice() == null && permission.first && !permission.second &&
                    model.state.value.profile?.online == true) disclosure.acknowledge(false)
                disclosure.choice() != null
            } catch (_: Exception) { false }
            val start = !pendingStart && !awaitingSetupResult &&
                model.state.value.canAutoResumeLocation(acknowledged, shift.stoppedByDriver, shift.state.value) &&
                permission.first && !permission.second && DriverLocationService.problem(context) == null
            if (start) {
                permissionState = permission
                model.permission(true, false)
                DriverLocationService.start(activity, shift, disclosure.choice() == true)
            }
            // A refused start is retried, but not in a tight loop.
            delay(if (start) 10_000 else 1_000)
        }
    }
    var tickNanos by remember { mutableLongStateOf(offerClock.elapsedNanos()) }
    val elapsedNanos = maxOf(tickNanos, offerClock.elapsedNanos())
    val now = offerClock.now()
    var recenterToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(destination, state.detail?.offerId, state.offers.takeIf { destination == DriverDestination.OFFER_LIST }) {
        while (destination == DriverDestination.OFFERS) {
            tickNanos = offerClock.elapsedNanos()
            delay(200)
        }
        // The list has no countdown, so it is redrawn only when an offer in it runs out.
        while (destination == DriverDestination.OFFER_LIST) {
            tickNanos = offerClock.elapsedNanos()
            delay(offerListChangeMillis(state.offers?.items.orEmpty(), offerClock.now(), tickNanos) ?: break)
        }
    }
    val selectedOffer = state.detail?.takeIf { it.offerId == state.selectedId }
    val remaining = selectedOffer?.remaining(now, elapsedNanos) ?: Duration.ZERO
    var rememberedExpiry by remember(epoch, state.selectedId) { mutableStateOf<Long?>(null) }
    val observedExpiry = selectedOffer?.let {
        elapsedNanos + remaining.coerceIn(Duration.ZERO, Duration.ofSeconds(15)).toNanos()
    }
    // Readiness loss can clear the rendered offer. Keep only its expiry so an offline panel still closes.
    SideEffect {
        if (observedExpiry != null) rememberedExpiry = minOf(rememberedExpiry ?: observedExpiry, observedExpiry)
    }
    val offerExpired = selectedOffer?.effectiveStatus == OfferStatus.EXPIRED ||
        minOf(observedExpiry ?: Long.MAX_VALUE, rememberedExpiry ?: Long.MAX_VALUE) <= elapsedNanos
    val declineConfirmed = state.selectedId != null && state.declined?.offerId == state.selectedId &&
        state.decisionOutcome == DecisionOutcome.CONFIRMED_COMMITTED && state.pending == null && !state.busy
    LaunchedEffect(declineConfirmed, destination) {
        if (declineConfirmed && destination == DriverDestination.OFFERS) {
            model.selectOffer(null)
            navigate(DriverDestination.HOME)
        }
    }
    val canRepairOfferLocation = model.shift != null
    val closeOffer = destination == DriverDestination.OFFERS && state.active == null && !state.busy && state.pending == null &&
        !declineConfirmed && (missingOffer || offerExpired || state.hasFinishedSelectedOffer(canRepairOfferLocation))
    val closeNotice = when {
        selectedOffer?.effectiveStatus == OfferStatus.REVOKED -> "Ponuka bola stiahnutá."
        offerExpired -> "Čas na prijatie ponuky uplynul."
        closeOffer -> "Ponuka už nie je dostupná."
        else -> null
    }
    LaunchedEffect(closeOffer, state.selectedId, closeNotice) {
        if (closeOffer) {
            offerNotice = closeNotice
            if (!missingOffer) model.selectOffer(null)
            navigate(DriverDestination.OFFER_LIST)
        }
    }
    val offerId = state.selectedId.takeIf { destination == DriverDestination.OFFERS }
    val offerLocationReady = model.shift?.canAcceptOffer() != false &&
        !(canRepairOfferLocation && selectedOffer?.unavailabilityReason == "CANDIDATE_NOT_ELIGIBLE" &&
            !model.location.hasFreshDispatchFix())
    val preciseLocationGranted = permissionState.first && !permissionState.second
    val pickupId = state.ride?.bookingId.takeIf { state.ride?.status == RideStatus.ASSIGNED && destination == DriverDestination.ACTIVE_RIDE }
    val resumedForArrival = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    var arrivalLocationRequest by remember(epoch, pickupId) { mutableIntStateOf(0) }
    var handledArrivalLocationRequest by remember(epoch, pickupId) { mutableIntStateOf(0) }
    var checkingArrivalLocation by remember(epoch, pickupId) { mutableStateOf(false) }
    var arrivalLocationResult by remember(epoch, pickupId) { mutableStateOf<Pair<ArrivalOutcome?, String>?>(null) }
    LaunchedEffect(pickupId, arrivalLocationRequest, resumedForArrival) {
        if (pickupId == null || !resumedForArrival || arrivalLocationRequest == handledArrivalLocationRequest) return@LaunchedEffect
        handledArrivalLocationRequest = arrivalLocationRequest
        checkingArrivalLocation = true
        arrivalLocationResult = null
        try {
            val tracking = model.shift?.location?.rideState
            val before = tracking?.value?.takeIf { it.active }
            if (before != null) {
                // Allow the authorized ride stream to publish its next fix within its normal upload limits.
                withTimeoutOrNull(12_000) { tracking.first { !it.active || it.receipt != null && it.receipt != before.receipt } }
            }
            model.refresh()
            val read = withTimeoutOrNull(8_000) { model.state.first { !it.refreshing || it.ride?.bookingId != pickupId } }
            val ride = read?.ride?.takeIf { it.bookingId == pickupId && it.status == RideStatus.ASSIGNED }
            val outcome = if (read != null && read.rideFresh && ride != null) read.arrivalOutcome(ride) else null
            arrivalLocationResult = outcome to when (outcome) {
                ArrivalOutcome.INSIDE_ZONE -> "Poloha pri mieste nástupu je potvrdená."
                ArrivalOutcome.OUTSIDE_ZONE -> "Poloha bola overená. Ste mimo miesta nástupu."
                null -> "Pri mieste nástupu sa polohu nepodarilo overiť."
                else -> "Aktuálna presná poloha zatiaľ nie je potvrdená."
            }
        } finally {
            checkingArrivalLocation = false
        }
    }
    val canRecoverOfferLocation = preciseLocationGranted && service.status == ShiftStatus.RUNNING
    var locationAttempt by remember(epoch, offerId) { mutableIntStateOf(0) }
    var lastLocationAttempt by remember(epoch, offerId) { mutableIntStateOf(-1) }
    var recoveringOfferLocation by remember(epoch, offerId) { mutableStateOf(false) }
    val latestOfferLocationReady by rememberUpdatedState(offerLocationReady)
    val liveOffer = offerId != null && selectedOffer != null && !closeOffer && remaining > Duration.ZERO &&
        state.pending == null && !state.busy && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(offerId, liveOffer, canRecoverOfferLocation, locationAttempt) {
        if (offerId != null && liveOffer && canRecoverOfferLocation && lastLocationAttempt != locationAttempt) {
            snapshotFlow { latestOfferLocationReady }.first { !it }
            lastLocationAttempt = locationAttempt
            recoveringOfferLocation = true
            val budget = selectedOffer.remaining(offerClock.now(), offerClock.elapsedNanos())
            try { model.recoverOfferLocation(offerId, budget.toMillis()) }
            finally { recoveringOfferLocation = false }
        }
    }
    val offlineHome = destination == DriverDestination.HOME && state.profile?.online == false && state.active == null
    val canReadHomeEarnings = offlineHome && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    var confirmedEarningsToday by remember(repository, canReadHomeEarnings) { mutableStateOf<String?>(null) }
    LaunchedEffect(repository, canReadHomeEarnings) {
        if (!canReadHomeEarnings) return@LaunchedEffect
        val accountingZone = ZoneId.of("Europe/Bratislava")
        while (true) {
            confirmedEarningsToday = null
            val day = try { repository.sandboxEarningsSummary().sandbox }
            catch (_: eu.taxido.mobile.core.network.AuthException) { null }
            val accountingNow = ZonedDateTime.now(accountingZone)
            confirmedEarningsToday = day?.takeIf { it.date == accountingNow.toLocalDate() }
                ?.let { formatEarnings(it.day.confirmedDemoEarnings) }
            val midnight = accountingNow.toLocalDate().plusDays(1).atStartOfDay(accountingZone)
            delay(Duration.between(accountingNow, midnight).toMillis().coerceAtLeast(1))
        }
    }
    val consentAllowed = state.active == null && state.pending == null &&
        destination in setOf(DriverDestination.HOME, DriverDestination.SETTINGS, DriverDestination.OFFERS)
    val setupBusy = pendingStart || awaitingSetupResult || consentOpen || service.status == ShiftStatus.STARTING
    val nested = when {
        destination == DriverDestination.OFFER_LIST || closeOffer -> DriverDestination.OFFER_LIST
        destination == DriverDestination.SETTINGS && state.active == null -> DriverDestination.SETTINGS
        else -> null
    }
    DriverNavigationHost(state.navigationSection(destination, dialogOpen = consentOpen && consentAllowed, keyboardOpen = driverKeyboardOpen(),
        detailOpen = historyDetailOpen),
        enabled = !state.busy && !(destination == DriverDestination.HOME && setupBusy),
        navigate = { navigate(it) }) { bottomInset ->
    if (state.profile == null && !state.fresh && state.pending == null && destination == DriverDestination.HOME) {
        val failure = state.failure
        if (failure == null) SessionStatusScreen("Overujeme stav jazdy…", "", loading = true)
        else SessionStatusScreen("Stav vodiča sa nepodarilo overiť", readinessFailure(failure),
            if (state.refreshing) "Overujeme stav…" else "Obnoviť stav", model::refresh, primaryLoading = state.refreshing)
    } else if (destination == DriverDestination.RECOVERY) {
        BackHandler { navigate(DriverDestination.HOME) }
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Box(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp)) {
                DriverSectionHeader("Posledná zmena", { navigate(DriverDestination.HOME) })
            }
            DriverRecoveryScreen(state, identity.accountId, model::reconcile,
                { original -> if (model.state.value.pending == original) model.retryPending() }, {
                    navigate(if (model.state.value.active != null || rideBookingId != null) DriverDestination.ACTIVE_RIDE else DriverDestination.HOME)
                })
        }
    } else {
        val profileState = driverProfile?.takeIf { it.driverId == ownProfileId && it.accountId == identity.accountId }?.let { details ->
            state.copy(profile = state.profile?.copy(displayName = details.displayName, hasPhoto = details.hasPhoto,
                ratingAverage = details.ratingAverage, ratingCount = details.ratingCount))
        } ?: state
        val mapped = profileState.toDriverUiState(destination, identity, now, rideBookingId, elapsedNanos)
        // While readiness is unverified the mapper hides the name; the account keeps the last one it read.
        val presentation = if (mapped.page != DriverPage.PROFILE) mapped else mapped.copy(
            name = if (mapped.name == "—") driverProfile?.displayName ?: "—" else mapped.name,
            feedback = if (profileFailed && state.failure == null) "server" else mapped.feedback,
            feedbackMessage = if (profileFailed && state.failure == null) "Profil sa nepodarilo načítať." else mapped.feedbackMessage)
        val home = presentation.page == DriverPage.OFFLINE || presentation.page == DriverPage.ONLINE
        val link = homeLink(state.profile?.online == true, setupBusy, service.status, location.status,
            location.receipt != null, state.failure == eu.taxido.mobile.core.network.Failure.NETWORK)
        val linkNotices = remember(epoch) { LinkNotices(offerClock::elapsedNanos) }
        var linkNotice by remember(epoch) { mutableStateOf<String?>(null) }
        LaunchedEffect(linkNotices, link) { linkNotices.observe(link)?.let { linkNotice = it } }
        val locationStopped = state.needsLocationResume(model.shift != null && activity != null, service)
        val visiblePresentation = if (presentation.page in setOf(DriverPage.PICKUP, DriverPage.ARRIVED, DriverPage.ACTIVE)) {
            val locationProblem = DriverLocationService.problem(context)
            val permissionMissing = !preciseLocationGranted
            val locationDisabled = locationProblem == LocationStatus.DISABLED
            presentation.copy(locationWarning = when {
                permissionMissing -> "Aplikácia nemá prístup k presnej polohe. Pokyny navigácie ju potrebujú."
                locationDisabled -> "Poloha zariadenia je vypnutá. Pokyny navigácie ju potrebujú."
                locationStopped -> "Zdieľanie polohy je vypnuté."
                service.status == ShiftStatus.NETWORK -> "Aktuálnu polohu sa nepodarilo odoslať."
                automaticRideTracking && rideTracking.receipt != null && state.rideFresh -> "Poloha sa zdieľa so zákazníkom."
                automaticRideTracking && rideTracking.active -> locationLabel(rideTracking.status)
                else -> ""
            }, locationRecovery = permissionMissing || locationDisabled || locationStopped, locationRecoveryLabel = when {
                permissionMissing -> "Povoliť presnú polohu"
                locationDisabled -> "Zapnúť polohu"
                else -> "Obnoviť polohu"
            })
        } else if (home && nested == null) {
            val locationIssue = when (DriverLocationService.problem(context)) {
                LocationStatus.DENIED -> HomeReadinessIssue("Povoľte prístup k presnej polohe.", ReadinessAction.PERMISSION)
                LocationStatus.INACCURATE -> HomeReadinessIssue("Povolená je iba približná poloha.", ReadinessAction.PERMISSION)
                LocationStatus.DISABLED -> HomeReadinessIssue("Poloha zariadenia je vypnutá.", ReadinessAction.GPS)
                LocationStatus.UNAVAILABLE -> HomeReadinessIssue("Poloha zariadenia nie je dostupná.", ReadinessAction.GPS)
                else -> when {
                    setupError.isNotEmpty() -> HomeReadinessIssue(setupError, ReadinessAction.RESUME_LOCATION)
                    presentation.page == DriverPage.ONLINE && !service.active ->
                        HomeReadinessIssue(service.reason ?: "Zdieľanie polohy je vypnuté.", ReadinessAction.RESUME_LOCATION)
                    else -> null
                }
            }
            presentation.copy(homeReadinessIssue = presentation.homeReadinessIssue ?: locationIssue,
                confirmedEarningsToday = confirmedEarningsToday, availabilityNotice = availabilityNotice,
                busy = if (setupBusy) "Pripájame vás…" else presentation.busy,
                homeLink = link)
        } else if (presentation.page == DriverPage.OFFER) {
            val permissionAction = if (preciseLocationGranted) "Obnoviť polohu" else "Povoliť presnú polohu"
            presentation.copy(offerLocationReady = offerLocationReady && selectedOffer?.actionable == true,
                offerLocationMessage = when {
                    recoveringOfferLocation -> "Overujeme polohu…"
                    offerLocationReady && selectedOffer?.actionable == false && liveOffer ->
                        "Dostupnosť ponuky sa teraz nepodarilo potvrdiť."
                    offerLocationReady -> null
                    !preciseLocationGranted -> "Na prijatie jazdy povoľte presnú polohu."
                    else -> "Aktuálna poloha zatiaľ nie je potvrdená."
                },
                offerLocationAction = permissionAction.takeIf { !offerLocationReady && !recoveringOfferLocation && liveOffer })
        } else presentation
        // The same value on home and on the pages above it, so a visit to another section does not reset the map.
        val rideMap = destination == DriverDestination.OFFERS || destination == DriverDestination.ACTIVE_RIDE || state.active != null
        val hasMap = demoMap || navigationViewport != null || activity != null && BuildConfig.NAVIGATION_API_KEY.isNotBlank()
        val navState = navigation?.state?.collectAsStateWithLifecycle()?.value
        val integratedNavigation = navigation != null && navState != null && destination == DriverDestination.ACTIVE_RIDE &&
            presentation.page in setOf(DriverPage.PICKUP, DriverPage.ACTIVE)
        val currentPlan = navState?.plan?.takeIf { it.bookingId == state.ride?.bookingId && it.serverStatus == state.ride?.status }
        val showGuidance = integratedNavigation && currentPlan != null && lifecycleState.isAtLeast(Lifecycle.State.RESUMED) &&
            (navState.status == NavigationStatus.GUIDING || navState.status == NavigationStatus.ARRIVED_AT_WAYPOINT)
        // Guidance starts by itself for each leg, and again after an interruption: background, outage or lost location.
        // A driver who stops it is not overridden; the button stays for starting it again.
        var guidedLeg by rememberSaveable { mutableStateOf("") }
        var stoppedLeg by rememberSaveable { mutableStateOf("") }
        val leg = state.ride?.let { "${it.bookingId}:${it.status}" }.orEmpty()
        val interrupted = state.failure != null || visiblePresentation.locationRecovery
        LaunchedEffect(interrupted) { if (interrupted) guidedLeg = "" }
        DisposableEffect(lifecycle) {
            // Reset before the state is saved, so a recreated process restores guidance too.
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) guidedLeg = "" }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        val stopGuidance = { stoppedLeg = leg; navigation?.stop(); Unit }
        val startGuidance = { stoppedLeg = ""; model.navigate() }
        val autoStart = integratedNavigation && !interrupted && leg != guidedLeg && leg != stoppedLeg && state.canPrepareRide() &&
            navState?.canExplicitlyStart(state.ride?.status) == true && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
        LaunchedEffect(autoStart, leg) {
            if (autoStart) {
                model.navigate()
                if (navigation?.state?.value?.plan != null) guidedLeg = leg
            }
        }
        val navigationControls: (@Composable () -> Unit)? = if (integratedNavigation) {
            {
                DriverNavigationControls(navState, state.ride?.status, state.canPrepareRide(), startGuidance,
                    stopGuidance, navigation::mute, onLocationSettings = if (visiblePresentation.locationRecovery) null else ({
                        beginSetup(start = false)
                    }))
            }
        } else null
        val screenPresentation = visiblePresentation.copy(routePreview = demoMap, profilePhoto = profilePhoto,
            arrivalLocationChecking = checkingArrivalLocation, arrivalLocationResult = arrivalLocationResult
                ?.takeIf { (outcome, _) -> outcome == null || outcome == visiblePresentation.arrivalOutcome }?.second)
        val guidanceUsesOwnLocation = showGuidance && !automaticRideTracking && preciseLocationGranted && !locationStopped
        DriverScreen((if (guidanceUsesOwnLocation) screenPresentation.copy(locationWarning = "", locationRecovery = false)
            else screenPresentation).copy(linkNotice = linkNotice), DriverActions(linkNoticeShown = { linkNotice = null },
            navigate = { page -> navigate(when(page) {
                DriverPage.PROFILE -> DriverDestination.PROFILE; DriverPage.VEHICLE -> DriverDestination.VEHICLE
                DriverPage.EARNINGS -> DriverDestination.EARNINGS
                DriverPage.HISTORY -> DriverDestination.HISTORY; DriverPage.HELP -> DriverDestination.HELP
                else -> DriverDestination.HOME
            }) }, back = { navigate(when (destination) {
                DriverDestination.VEHICLE -> vehicleOrigin
                DriverDestination.SETTINGS, DriverDestination.HELP -> DriverDestination.PROFILE
                else -> DriverDestination.HOME
            }) }, logout = {
                val current = model.state.value
                if (current.active == null && current.pending == null && !current.busy) onLogout()
            }, canLogout = state.active == null && state.pending == null && !state.busy,
            permissions = {
                settingsLauncher.launch(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + context.packageName)))
            },
            presence = {
                val current = model.state.value
                if (current.canChangePresence()) {
                    if (presentation.page == DriverPage.ONLINE && current.profile?.online == true) {
                        pendingStart = false
                        requestedOffline[0] = true
                        model.presence(false)
                    } else if (presentation.page == DriverPage.OFFLINE && current.profile?.online == false) beginSetup()
                }
            },
            accept = { offerId?.takeIf { visiblePresentation.offerLocationReady }?.let { model.decideOffer(it, DriverOperation.ACCEPT) } },
            decline = { offerId?.let { model.decideOffer(it, DriverOperation.DECLINE) } },
            arrive = { id, mode -> if (!checkingArrivalLocation) model.confirmArrival(id, mode) },
            start = { presentation.rideBookingId?.let { model.submitRide(it, DriverOperation.START) } },
            complete = { presentation.rideBookingId?.let { model.submitRide(it, DriverOperation.COMPLETE) } },
            abort = { model.prepareRide(DriverOperation.ABORT) }, confirmAbort = { model.confirmRide(it) },
            cancel = model::cancelRideDecision,
            call = {
                routeScope?.let(model::visibleContact)?.let { contact ->
                    activityContext.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL,
                        android.net.Uri.fromParts("tel", contact.phoneNumber, null)))
                }
            }, gps = {
                if (presentation.page == DriverPage.OFFER && liveOffer && canRecoverOfferLocation && !recoveringOfferLocation) locationAttempt++
                else beginSetup(start = locationStopped || presentation.page in setOf(DriverPage.ONLINE, DriverPage.OFFER))
            },
            navigation = startGuidance,
            recenter = if (hasMap) ({ recenterToken++ }) else null,
            retry = { if(model.state.value.pending != null) navigate(DriverDestination.RECOVERY) else model.refresh() },
            settings = { navigate(DriverDestination.SETTINGS) },
            offers = { navigate(DriverDestination.OFFER_LIST) },
            recheckArrivalLocation = {
                if (!preciseLocationGranted || DriverLocationService.problem(context) != null) beginSetup(start = false)
                else if (!checkingArrivalLocation && model.state.value.canPrepareRide()) arrivalLocationRequest++
            }
        ), Modifier.fillMaxSize().safeDrawingPadding(), map = { modifier, bottom, right ->
            val viewportModifier = if (showGuidance) modifier.testTag("navigation-viewport") else modifier
            if (!hasMap || currentPlan != null && !showGuidance) {
                Box(modifier)
            } else if (demoMap) {
                val data = DriverMapState(currentFix.takeIf { permissionState.first && !permissionState.second },
                    mapRide?.stops.orEmpty(), roadLine, roadUnavailable, recenterToken)
                with(LocalDensity.current) { DriverDemoMap(data, modifier.padding(bottom = bottom.toDp(), end = right.toDp())) }
            } else if (navigationViewport != null) {
                navigationViewport(viewportModifier)
            } else {
                GoogleNavigationViewport(requireNotNull(activity), viewportModifier, browsing = !showGuidance,
                    ride = mapRide.takeUnless { showGuidance },
                    contentBottom = bottom, contentRight = right, recenterToken = recenterToken,
                    locationAllowed = permissionState.first && (rideMap || !permissionState.second)) {
                    if (showGuidance) navigation.stop(NavigationStatus.LOCATION_UNAVAILABLE)
                }
            }
        }, earnings = { _ ->
            EarningsRoute(repository, { navigate(DriverDestination.HOME) }, state.profile?.online == true, bottomInset)
        }, history = { back ->
            DriverHistoryRoute(repository, model.readState, { navigate(DriverDestination.HOME) },
                state.profile?.online == true, bottomInset) { historyDetailOpen = it }
        }, completionEarning = {
            state.completion?.bookingId?.let { CompletionFinancialPanel(repository, it, model.readState) }
        }, navigationControls = navigationControls, navigationMapAvailable = hasMap,
            stopNavigationOnBack = if (integratedNavigation && currentPlan != null) stopGuidance else null,
            bottomInset = bottomInset, nested = nested, nestedPage = { page ->
                if (page == DriverDestination.OFFER_LIST) DriverOfferList(state, now, elapsedNanos, { navigate(DriverDestination.HOME) },
                    { if (model.state.value.pending != null) navigate(DriverDestination.RECOVERY) else model.refresh() },
                    model::page, if (closeOffer) closeNotice else offerNotice, bottomInset) { id ->
                    val current = model.state.value
                    if (current.fresh && current.offerFailure == null && !current.busy && current.pending == null && current.active == null &&
                        current.offers?.items?.any { it.offerId == id && it.canRespond(offerClock.now(), offerClock.elapsedNanos()) } == true) {
                        model.selectOffer(id)
                        destination = DriverDestination.OFFERS
                    }
                } else Box(Modifier.padding(bottom = bottomInset)) {
                    DriverSettingsScreen(state,if (rideTracking.active) location.copy(status = rideTracking.status, consent = true) else location,service,permissionState.second,
                        { navigate(DriverDestination.PROFILE) },onRevalidate,
                        onDisclosure = if (automaticRideTracking) null else ({ pendingStart = false; model.shift?.stop(); consentOpen = true }),
                        onOffline = { pendingStart = false; model.presence(false) }, tracking = rideTracking,
                        onLocationSettings = if (automaticRideTracking) ({
                            settingsLauncher.launch(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:" + context.packageName)))
                        }) else null) {
                        if(push!=null) eu.taxido.mobile.feature.notifications.NotificationSettings(push)
                    }
                }
            },
            accountLoading = when {
                state.failure != null -> false
                state.profile == null -> !state.fresh
                else -> shownProfileId != null && driverProfile == null && !profileFailed
            }, accountRefreshing = accountRefreshing,
            refreshAccount = if (state.canPullAccount()) ({ accountRefreshing = true }) else null,
            account = eu.taxido.mobile.feature.account.AccountUi(accountData.registration, vehiclePhoto,
                edit = if (accountData.registration != null) ({ editingStep = it }) else null,
                changePassword = {
                    accountScope.launch {
                        passwordNotice = try {
                            auth.anonymous("/api/v1/auth/password-reset/request",
                                eu.taxido.mobile.feature.registration.emailBody(identity.email))
                            "Poslali sme e-mail s odkazom na nastavenie nového hesla."
                        } catch (error: eu.taxido.mobile.core.network.AuthException) {
                            eu.taxido.mobile.feature.registration.registrationError(error.failure)
                        }
                    }
                }, passwordNotice = passwordNotice, openWeb = openWeb))
    }
    }
    editingStep?.let { step ->
        // Saved photos change the profile picture and the list shown underneath.
        fun close() {
            editingStep = null
            accountScope.launch { ownProfileId?.let { readProfile(it) } }
        }
        if (accountData.registration != null) androidx.compose.ui.window.Dialog(::close,
            androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            eu.taxido.mobile.feature.registration.StepContent(accountData, step, number = null, back = ::close) { close() }
        }
    }
    LaunchedEffect(consentAllowed) { if (!consentAllowed) consentOpen = false }
    if (consentOpen && consentAllowed) LocationConsentDialog({ customer ->
        consentOpen = false
        try { disclosure.acknowledge(customer); continueSetup() }
        catch (_: Exception) { pendingStart = false; setupError = "Nastavenie sa nepodarilo bezpečne uložiť. Skúste znova." }
    }, { consentOpen = false; pendingStart = false }, rideAvailable, automaticRideTracking)
}

/** Android's own "turn on device location" dialog; the settings screen is only the fallback without Google Play. */
private fun requestDeviceLocation(context: android.content.Context, resolve: (android.app.PendingIntent) -> Unit,
    unavailable: () -> Unit, ready: () -> Unit) {
    val request = com.google.android.gms.location.LocationSettingsRequest.Builder().addLocationRequest(
        com.google.android.gms.location.LocationRequest.Builder(
            com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY, 5_000).build()).build()
    com.google.android.gms.location.LocationServices.getSettingsClient(context).checkLocationSettings(request)
        .addOnSuccessListener { ready() }
        .addOnFailureListener { error ->
            val resolvable = error as? com.google.android.gms.common.api.ResolvableApiException
            if (resolvable != null) resolve(resolvable.resolution) else unavailable()
        }
}
