package eu.taxido.mobile.feature.driver

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import eu.taxido.mobile.feature.ride.visibleRideContact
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
import eu.taxido.mobile.feature.ride.RideSharingPanel
import eu.taxido.mobile.feature.ride.hasVerifiedRide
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
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import java.time.Duration
import java.time.Instant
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
    var rideBookingId by remember(epoch) { mutableStateOf<java.util.UUID?>(null) }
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
                auth.revalidate()
                currentCoroutineContext().ensureActive()
                if (target.belongsTo(auth.state.value) && push.tap.value == target) {
                    val current = awaitRead()
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && push.isCurrent(target) &&
                        current.canOpenOfferFromPush(auth.state.value, identity, epoch)) {
                        destination = DriverDestination.OFFERS
                        model.selectOffer(target.signal.offerId)
                    }
                }
            }
            push.consumed(target)
        }
        LaunchedEffect(signal) {
            if (signal != null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) { auth.revalidate(); model.refresh() }
        }
    }
    val location by model.location.state.collectAsStateWithLifecycle()
    val service = model.shift?.state?.collectAsStateWithLifecycle()?.value ?: ShiftState()
    val rideTracking = model.shift?.location?.rideState?.collectAsStateWithLifecycle()?.value ?: RideTrackingState()
    var rideStarting by remember(epoch) { mutableStateOf(false) }
    var vehicleOrigin by remember(epoch) { mutableStateOf(DriverDestination.HOME) }
    fun navigate(target: DriverDestination) {
        if (model.state.value.busy || target == destination) return
        if (target == DriverDestination.ACTIVE_RIDE) rideBookingId = model.state.value.active?.bookingId ?: rideBookingId
        if (target == DriverDestination.VEHICLE) vehicleOrigin = if (destination == DriverDestination.PROFILE) DriverDestination.PROFILE else DriverDestination.HOME
        destination = target
        model.section(target.section)
    }
    val incomingId = state.incomingOfferId(destination).takeIf { state.newOffer }
    LaunchedEffect(incomingId) {
        if (incomingId != null && model.state.value.incomingOfferId(destination) == incomingId) {
            destination = DriverDestination.OFFERS
            model.selectOffer(incomingId)
        }
    }
    LaunchedEffect(destination, state.active?.bookingId, state.busy, state.pending) {
        state.active?.bookingId?.let { rideBookingId = it }
        if(state.shouldOpenActiveRide(destination)) navigate(DriverDestination.ACTIVE_RIDE)
    }
    val missingOffer = state.fresh && state.selectedId == null && state.failure == Failure.NOT_FOUND
    LaunchedEffect(destination, state.detail, state.fresh, state.busy, state.pending, missingOffer) {
        if (destination == DriverDestination.OFFERS && state.active == null && !state.busy && state.pending == null &&
            (missingOffer || state.hasFinishedSelectedOffer())) {
            if (!missingOffer) model.selectOffer(null)
            navigate(DriverDestination.OFFER_LIST)
        }
    }
    val requestPermission = {
        launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    val startShift = {
        if (!permissions().first) requestPermission()
        else if (activity != null) model.shift?.let { DriverLocationService.start(activity, it) }
        Unit
    }
    var now by remember { mutableStateOf(Instant.now()) }
    var consentOpen by remember { mutableStateOf(false) }
    var recenterToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.detail?.expiresAt) { while (true) { now = Instant.now(); delay(1000) } }
    if (state.profile == null && !state.fresh && state.failure == null) {
        SessionStatusScreen("Overujeme stav jazdy…", "", loading = true)
    } else if (destination == DriverDestination.OFFER_LIST) {
        BackHandler { navigate(DriverDestination.HOME) }
        DriverOfferList(state, now, { navigate(DriverDestination.HOME) },
            { if (model.state.value.pending != null) navigate(DriverDestination.RECOVERY) else model.refresh() },
            model::page) { id ->
            val current = model.state.value
            if (current.fresh && !current.busy && current.pending == null && current.active == null &&
                current.offers?.items?.any { it.offerId == id && it.actionable && it.expiresAt.isAfter(Instant.now()) } == true) {
                model.selectOffer(id)
                destination = DriverDestination.OFFERS
            }
        }
    } else if (destination == DriverDestination.SETTINGS) {
        BackHandler { navigate(DriverDestination.PROFILE) }
        DriverSettingsScreen(state,location,service,permissionState.first,permissionState.second,
            model.shift != null && activity != null,{ consentOpen = true },{ model.shift?.stop() },
            { navigate(DriverDestination.PROFILE) },onRevalidate) {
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
        val presentation = state.toDriverUiState(destination, identity, now,rideBookingId).let { ui ->
            if (ui.page in setOf(DriverPage.OFFLINE, DriverPage.ONLINE) && (!permissionState.first ||
                (ui.page == DriverPage.ONLINE && !service.active)) && ui.inlineError.isEmpty()) ui.copy(inlineError = "Poloha je vypnutá") else ui
        }
        val hasMap = navigationViewport != null || activity != null && BuildConfig.NAVIGATION_API_KEY.isNotBlank()
        DriverScreen(presentation, DriverActions(
            navigate = { page -> navigate(when(page) {
                DriverPage.PROFILE -> DriverDestination.PROFILE; DriverPage.VEHICLE -> DriverDestination.VEHICLE
                DriverPage.EARNINGS -> DriverDestination.EARNINGS; else -> DriverDestination.HOME
            }) }, back = { navigate(if (destination == DriverDestination.VEHICLE) vehicleOrigin else DriverDestination.HOME) }, logout = onLogout,
            presence = { model.presence(state.profile?.online != true) },
            accept = { model.prepare(DriverOperation.ACCEPT) }, decline = { model.prepare(DriverOperation.DECLINE) },
            arrive = { model.prepareRide(DriverOperation.ARRIVE) }, start = { model.prepareRide(DriverOperation.START) },
            complete = { model.prepareRide(DriverOperation.COMPLETE) },
            confirm = { if(model.state.value.rideDecision != null) model.confirmRide() else model.confirm() },
            cancel = { model.cancelDecision(); model.cancelRideDecision() },
            call = {
                model.state.value.visibleRideContact()?.let { contact ->
                    activityContext.startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL,
                        android.net.Uri.fromParts("tel", contact.phoneNumber, null)))
                }
            }, gps = { consentOpen = true }, navigation = { if(model.state.value.canPrepareRide()) navigationOpen = true },
            recenter = if (hasMap) ({ recenterToken++ }) else null,
            retry = { if(model.state.value.pending != null) navigate(DriverDestination.RECOVERY) else model.refresh() },
            settings = { navigate(DriverDestination.SETTINGS) },
            offers = { navigate(DriverDestination.OFFER_LIST) }
        ), Modifier.fillMaxSize().safeDrawingPadding(), map = { modifier, bottom, right ->
            if (!navigationOpen && hasMap) {
                if (navigationViewport != null) navigationViewport(modifier)
                else GoogleNavigationViewport(requireNotNull(activity), modifier, browsing = true,
                    stops = if(state.hasVerifiedRide()) state.ride?.stops.orEmpty() else emptyList(),
                    contentBottom = bottom, contentRight = right, recenterToken = recenterToken, locationAllowed = permissionState.first)
            } else androidx.compose.foundation.layout.Box(modifier.background(DriverStyle.background))
        }, earnings = { back ->
            val repository = remember(auth, identity, epoch) { DriverRepository(auth, identity, epoch) }
            EarningsRoute(repository, back)
        }, auxiliary = {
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
    }
    if (consentOpen) LocationConsentDialog({consentOpen=false;startShift()},{consentOpen=false})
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
