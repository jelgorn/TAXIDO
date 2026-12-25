package eu.taxido.customer.app

import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import android.os.Bundle
import android.content.Intent
import android.widget.Toast
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.*
import eu.taxido.customer.BuildConfig
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import eu.taxido.customer.feature.profile.AccountOverview
import eu.taxido.customer.feature.profile.CustomerAccountPage
import eu.taxido.customer.feature.route.LocationPermissionRequest
import androidx.activity.ComponentActivity
import androidx.activity.compose.ReportDrawn
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.setContent
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import eu.taxido.customer.feature.booking.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import eu.taxido.customer.feature.authentication.AccountScreen
import eu.taxido.customer.feature.authentication.AccountViewModel
import eu.taxido.customer.feature.authentication.AccountPage
import eu.taxido.customer.feature.authentication.FilePendingVerificationStore
import eu.taxido.customer.feature.authentication.PasswordResetLink
import eu.taxido.customer.feature.home.HomeScreen
import eu.taxido.customer.feature.profile.ProfileScreen
import eu.taxido.customer.feature.profile.ProfileViewModel
import eu.taxido.customer.feature.profile.ProfileState
import eu.taxido.customer.feature.route.RouteViewModel
import eu.taxido.customer.feature.route.RouteScreen
import eu.taxido.customer.R
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.BookingScope
import eu.taxido.customer.core.network.transient
import eu.taxido.customer.core.push.AndroidPush
import eu.taxido.customer.core.ui.LocalContentShown
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {
    private var accountModel: AccountViewModel? = null
    private var pushIntent by mutableStateOf<Intent?>(null)
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action?.startsWith(AndroidPush.TAP) == true) {
            pushIntent = intent
            return
        }
        setIntent(intent)
        acceptResetLink()
    }
    private fun acceptResetLink() {
        if (intent.action != android.content.Intent.ACTION_VIEW || intent.data == null) return
        val value = intent.data.toString()
        intent.data = null
        accountModel?.resetLink(PasswordResetLink.token(value, BuildConfig.AUTH_LINK_HOST))
    }
    override fun onStart() {
        super.onStart()
        (application as CustomerApplication).realtime?.foreground(this, true)
    }
    override fun onStop() {
        (application as CustomerApplication).realtime?.foreground(this, false)
        super.onStop()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        splash.setOnExitAnimationListener { provider ->
            provider.view.animate().alpha(0f).setDuration(200L)
                .withEndAction { provider.remove() }.start()
        }
        // Compose owns system-bar and IME insets, including on Android versions before enforced edge-to-edge.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        // The recents card never holds a picture of the app. Before Android 13 only the cover drawn on pause stands in.
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        val graph = application as CustomerApplication
        if (intent.action?.startsWith(AndroidPush.TAP) == true) pushIntent = intent
        val auth = graph.auth
        val provider = if (auth == null) null else ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = when (modelClass) {
                AccountViewModel::class.java -> AccountViewModel(auth, requireNotNull(graph.accounts), FilePendingVerificationStore(noBackupFilesDir))
                ProfileViewModel::class.java -> ProfileViewModel(auth, requireNotNull(graph.profiles))
                RouteViewModel::class.java -> RouteViewModel(auth, requireNotNull(graph.quotes), graph.places, graph.location, graph.rideOptions,
                    addresses = eu.taxido.customer.core.location.AndroidAddressResolver(applicationContext), drafts = graph.routeDrafts)
                RideViewModel::class.java -> RideViewModel(auth, requireNotNull(graph.bookings),
                    trackingEnabled = graph.realtime == null && BuildConfig.RIDE_TRACKING_ENABLED, realtime = graph.realtime,
                        retryJitter = { kotlin.random.Random.nextLong(1500) })
                BookingViewModel::class.java -> BookingViewModel(auth, requireNotNull(graph.bookings))
                else -> error("Unknown ViewModel")
            } as T
        })
        val model = provider?.get(AccountViewModel::class.java)
        accountModel = model
        acceptResetLink()
        val profiles = provider?.get(ProfileViewModel::class.java)
        val route = provider?.get(RouteViewModel::class.java)
        val bookings = provider?.get(BookingViewModel::class.java)
        val rides = provider?.get(RideViewModel::class.java)
        val shell = ViewModelProvider(this)[CustomerShellViewModel::class.java]
        setContent {
            TaxidoDesignTheme {
                // Edge-to-edge: status and navigation icons must contrast with the current theme.
                val light = !androidx.compose.foundation.isSystemInDarkTheme()
                androidx.compose.runtime.SideEffect {
                    val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                    controller.isAppearanceLightStatusBars = light
                    controller.isAppearanceLightNavigationBars = light
                }
                if (model == null || profiles == null || route == null || bookings == null || rides == null) {
                    CustomerSessionPanel("Pripojenie nie je nastavené", "Aplikácia zatiaľ nie je pripojená k službe TAXIDO.")
                    ReportDrawn()
                } else {
                    var state by remember(model) { mutableStateOf(model.session.value) }
                    LaunchedEffect(model) { model.session.collect { state = it } }
                    // Outside the foreground the owner's screens are covered, and stay so until a check has started.
                    var away by remember { mutableStateOf(false) }
                    fun uncover() { state = model.session.value; away = false }
                    val form by model.form.collectAsStateWithLifecycle()
                    val profile by profiles.state.collectAsStateWithLifecycle()
                    val navigation by shell.navigation.collectAsStateWithLifecycle()
                    val booking by bookings.state.collectAsStateWithLifecycle()
                    val ride by rides.state.collectAsStateWithLifecycle()
                    val routeState by route.state.collectAsStateWithLifecycle()
                    // Time to full display: the session is settled and a signed-in Home has its first ride read.
                    ReportDrawnWhen {
                        when (state.status) {
                            SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING, SessionStatus.REVALIDATING -> false
                            else -> !state.customerAccess() || (ride.epoch == state.epoch && (ride.loaded || ride.failure != null))
                        }
                    }
                    LaunchedEffect(booking.booking?.id) { booking.booking?.let { route.bookingCreated(it.quoteId) } }
                    // An unavailable backend or network is checked again by itself while the app is in front.
                    LaunchedEffect(auth) {
                        if (auth != null) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { auth.recoverWhenUnavailable() }
                    }
                    val push = graph.push
                    LaunchedEffect(push, rides) {
                        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                            push?.foreground?.collect(rides::refreshFromPush)
                        }
                    }
                    LaunchedEffect(pushIntent, push, rides) {
                        val incoming = pushIntent ?: return@LaunchedEffect
                        if (auth == null || push == null) return@LaunchedEffect
                        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                            if (pushIntent !== incoming) return@repeatOnLifecycle
                            var checked = false
                            val signal = push.tapSignal(incoming)
                            val opened = if (signal == null) false else withTimeoutOrNull(
                                java.time.Duration.between(java.time.Instant.now(), signal.expires).toMillis(),
                            ) {
                                fun eu.taxido.customer.core.auth.SessionState.checking() = status == SessionStatus.BOOTSTRAPPING || status.checking
                                val before = auth.state.first { !it.checking() }
                                if (!before.customerAccess() && before.status != SessionStatus.UNAVAILABLE) return@withTimeoutOrNull false
                                val check = launch(start = CoroutineStart.UNDISPATCHED) { auth.revalidate() }
                                checked = true
                                uncover()
                                check.join()
                                val current = auth.state.first { it.epoch != before.epoch || (!it.checking() && it.status != SessionStatus.UNAVAILABLE) }
                                val account = current.identity?.accountId ?: return@withTimeoutOrNull false
                                if (current.epoch != before.epoch || !push.claimTap(signal, current.epoch, account)) return@withTimeoutOrNull false
                                val detail = rides.verifyPushRide(signal.booking, current.epoch)
                                if (detail != null && push.matches(signal, current.epoch, account) && pushIntent === incoming) {
                                    shell.session(auth.state.value)
                                    shell.rides(if (detail.status.active()) BookingScope.ACTIVE else BookingScope.HISTORY)
                                    shell.detail(detail.id)
                                    true
                                } else false
                            } == true
                            if (pushIntent === incoming) {
                                if (!opened) {
                                    Toast.makeText(this@MainActivity, R.string.ride_push_unavailable, Toast.LENGTH_LONG).show()
                                }
                                incoming.action = null
                                pushIntent = null
                                // A tap that never reached its own check still gets the one every return owes.
                                if (!checked) model.revalidate()
                                uncover()
                            }
                        }
                    }
                    DisposableEffect(model) {
                        val observer = LifecycleEventObserver { _, event ->
                            if (event == Lifecycle.Event.ON_PAUSE) away = true
                            if (event == Lifecycle.Event.ON_RESUME) {
                                push?.refresh()
                                if (pushIntent == null) { model.revalidate(); uncover() }
                            }
                        }
                        lifecycle.addObserver(observer)
                        onDispose { lifecycle.removeObserver(observer) }
                    }
                    var locationRequest by remember { mutableStateOf<LocationPermissionRequest?>(null) }
                    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
                        locationRequest?.let { route.locationPermissionResult(it, result[Manifest.permission.ACCESS_COARSE_LOCATION] == true || result[Manifest.permission.ACCESS_FINE_LOCATION] == true) }
                        locationRequest = null
                    }
                    val paymentInProgress = booking.paymentInProgress(state.epoch)
                    if (form.page in setOf(AccountPage.RESET_CONFIRM, AccountPage.RESET_SUCCESS)) {
                        androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = eu.taxido.customer.core.ui.design.LocalTaxidoColors.current.background) {
                            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing).imePadding()) {
                                AccountScreen(form, state, model)
                            }
                        }
                    } else CustomerAppShell(state, navigation, shell, model::logout, model::recover, model::forgetLocal,
                        home = {
                            // The screen's own lifecycle: it stops while Home is covered, not only when the activity does.
                            val screen = LocalLifecycleOwner.current.lifecycle
                            DisposableEffect(rides, state.epoch, screen) {
                                fun show() = rides.show(eu.taxido.customer.core.network.BookingScope.ACTIVE, null, screen.currentState.isAtLeast(Lifecycle.State.RESUMED))
                                fun cancelHomeLocation() { locationRequest = null; route.cancelHomeLocation() }
                                val observer = LifecycleEventObserver { _, event ->
                                    show()
                                    if (event == Lifecycle.Event.ON_STOP) cancelHomeLocation()
                                }
                                screen.addObserver(observer); show()
                                onDispose {
                                    screen.removeObserver(observer)
                                    cancelHomeLocation()
                                    rides.show(eu.taxido.customer.core.network.BookingScope.ACTIVE, null, false)
                                }
                            }
                            val home = ride.takeIf { it.epoch == state.epoch && it.id == null && !it.overview && it.scope == eu.taxido.customer.core.network.BookingScope.ACTIVE }
                            HomeScreen(graph.map, navigation.sheet, shell::sheet,
                                {
                                    if (paymentInProgress) shell.open(CustomerDestination.BOOKING_CONFIRMATION)
                                    // A route restored after a restart is shown as it is; typing in the search would drop its destination.
                                    else if (routeState.restored && routeState.draft.dropoff != null) shell.open(CustomerDestination.ROUTE)
                                    else { route.suggestPickup(); route.target("dropoff"); shell.open(CustomerDestination.ROUTE); route.openSearch() }
                                },
                                recovery = if (booking.epoch == state.epoch && (booking.pending != null ||
                                    booking.failure != null && !(booking.ready && booking.failure?.transient == true))) ({ shell.open(CustomerDestination.BOOKING_CONFIRMATION) }) else null,
                                locate = {
                                    locationRequest = route.locationPermissionRequest(home = true)
                                    permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                                },
                                active = home?.items?.maxByOrNull { it.createdAt },
                                checkingRide = home?.loaded != true, rideFailure = home?.failure, retryRide = rides::refresh,
                                support = { shell.open(CustomerDestination.SUPPORT) },
                                openActive = { id -> shell.rides(eu.taxido.customer.core.network.BookingScope.ACTIVE); shell.detail(id) },
                                location = routeState.homeLocation.takeIf { routeState.epoch == state.epoch } ?: eu.taxido.customer.feature.route.HomeLocation())
                        },
                        accountRoot = { AccountOverview(if (profile.epoch == state.epoch) profile else ProfileState(), shell::open, model::logout, refresh = profiles::reload) },
                        extra = { destination -> CustomerAccountPage(destination, { shell.back() },
                            notificationControls = if (push != null) {
                                { eu.taxido.customer.feature.profile.RideNotificationControls(push) }
                            } else null, rideId = navigation.bookingId.takeIf { navigation.supportFromRide }) },
                        route = {
                            // A covered screen waits: the shell ignores navigation until the session is confirmed again.
                            val shown = LocalContentShown.current
                            if (paymentInProgress) LaunchedEffect(shown) { if (shown) shell.open(CustomerDestination.BOOKING_CONFIRMATION) }
                            else RouteScreen(route, graph.map, book = { bookings.prepare(); shell.open(CustomerDestination.BOOKING_CONFIRMATION) }) {
                                shell.open(CustomerDestination.HOME)
                            }
                        },
                        profile = {
                            // Opened from the checkout to fill in what is missing: a saved profile leads straight back to the ride.
                            val shown = LocalContentShown.current
                            if (navigation.profileFromCheckout) LaunchedEffect(profile.saveConfirmed, profile.profile != null, shown) {
                                if (shown && profile.epoch == state.epoch && profile.profile != null && !profile.editing && !profile.busy && profile.saveConfirmed != false) shell.back()
                            }
                            ProfileScreen(if (profile.epoch == state.epoch) profile else ProfileState(), profiles,
                            { shell.back() }) },
                        account = { AccountScreen(form, state, model) },
                        booking = { BookingScreen(if (booking.epoch == state.epoch) booking else BookingState(), routeState, profile, bookings,
                            // The held quote stays valid, so back returns to the order. A payment in progress never reopens the editor.
                            { shell.open(if (paymentInProgress || booking.booking != null || routeState.draft.error() != null) CustomerDestination.HOME else CustomerDestination.ROUTE) },
                            { shell.open(CustomerDestination.PROFILE) }, { id -> shell.rides(eu.taxido.customer.core.network.BookingScope.ACTIVE); shell.detail(id) },
                            reloadProfile = profiles::reload,
                            renewPrice = { route.step(2); route.refreshEstimates(); shell.open(CustomerDestination.ROUTE) }) },
                        rides = { RideScreen(if (ride.epoch == state.epoch) ride else RideState(), navigation.bookingScope, navigation.bookingId,
                            rides, graph.map, shell::detail, shell::rides, { shell.open(CustomerDestination.HOME) },
                            { shell.open(CustomerDestination.SUPPORT) },
                            // The confirmed places are still in memory; a new order only needs a fresh price.
                            retry = { route.step(if (routeState.draft.error() == null) 2 else 1); shell.open(CustomerDestination.ROUTE) }) }, revalidate = model::revalidate, away = away)
                }
            }
        }
    }
}
