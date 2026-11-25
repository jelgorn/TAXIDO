package eu.taxido.customer.app

import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import android.os.Bundle
import eu.taxido.customer.BuildConfig
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import eu.taxido.customer.feature.profile.AccountOverview
import eu.taxido.customer.feature.profile.CustomerAccountPage
import eu.taxido.customer.feature.route.LocationPermissionRequest
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import eu.taxido.customer.feature.booking.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import eu.taxido.customer.feature.authentication.AccountScreen
import eu.taxido.customer.feature.authentication.AccountViewModel
import eu.taxido.customer.feature.home.HomeScreen
import eu.taxido.customer.feature.profile.ProfileScreen
import eu.taxido.customer.feature.profile.ProfileViewModel
import eu.taxido.customer.feature.profile.ProfileState
import eu.taxido.customer.feature.route.RouteViewModel
import eu.taxido.customer.feature.route.RouteScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        splash.setOnExitAnimationListener { provider ->
            provider.view.animate().alpha(0f).setDuration(200L)
                .withEndAction { provider.remove() }.start()
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // Compose owns system-bar and IME insets, including on Android versions before enforced edge-to-edge.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        val graph = application as CustomerApplication
        val auth = graph.auth
        val provider = if (auth == null) null else ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = when (modelClass) {
                AccountViewModel::class.java -> AccountViewModel(auth, requireNotNull(graph.accounts))
                ProfileViewModel::class.java -> ProfileViewModel(auth, requireNotNull(graph.profiles))
                RouteViewModel::class.java -> RouteViewModel(auth, requireNotNull(graph.quotes), graph.places, graph.location)
                RideViewModel::class.java -> RideViewModel(auth, requireNotNull(graph.bookings))
                BookingViewModel::class.java -> BookingViewModel(auth, requireNotNull(graph.bookings))
                else -> error("Unknown ViewModel")
            } as T
        })
        val model = provider?.get(AccountViewModel::class.java)
        val profiles = provider?.get(ProfileViewModel::class.java)
        val route = provider?.get(RouteViewModel::class.java)
        val bookings = provider?.get(BookingViewModel::class.java)
        val rides = provider?.get(RideViewModel::class.java)
        val shell = ViewModelProvider(this)[CustomerShellViewModel::class.java]
        setContent {
            TaxidoDesignTheme {
                if (model == null || profiles == null || route == null || bookings == null || rides == null) {
                    CustomerSessionPanel("Pripojenie nie je nastavené", "Customer API nie je nakonfigurované. Skúste to po nastavení pripojenia.")
                } else {
                    val state by model.session.collectAsStateWithLifecycle()
                    val form by model.form.collectAsStateWithLifecycle()
                    val profile by profiles.state.collectAsStateWithLifecycle()
                    val navigation by shell.navigation.collectAsStateWithLifecycle()
                    val booking by bookings.state.collectAsStateWithLifecycle()
                    val ride by rides.state.collectAsStateWithLifecycle()
                    val routeState by route.state.collectAsStateWithLifecycle()
                    LaunchedEffect(booking.booking?.id) { booking.booking?.let { route.bookingCreated(it.quoteId) } }
                    DisposableEffect(model) {
                        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) model.revalidate() }
                        lifecycle.addObserver(observer)
                        onDispose { lifecycle.removeObserver(observer) }
                    }
                    var locationRequest by remember { mutableStateOf<LocationPermissionRequest?>(null) }
                    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
                        locationRequest?.let { route.locationPermissionResult(it, result[Manifest.permission.ACCESS_COARSE_LOCATION] == true || result[Manifest.permission.ACCESS_FINE_LOCATION] == true) }
                        locationRequest = null
                    }
                    CustomerAppShell(state, navigation, shell, model::logout, model::recover, model::forgetLocal,
                        home = {
                            DisposableEffect(rides, state.epoch) {
                                fun show() = rides.show(eu.taxido.customer.core.network.BookingScope.ACTIVE, null, lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                                val observer = LifecycleEventObserver { _, _ -> show() }
                                lifecycle.addObserver(observer); show()
                                onDispose { lifecycle.removeObserver(observer); rides.show(eu.taxido.customer.core.network.BookingScope.ACTIVE, null, false) }
                            }
                            HomeScreen(graph.map, navigation.sheet, shell::sheet,
                                { route.target("dropoff"); shell.open(CustomerDestination.ROUTE); route.openSearch() },
                                { shell.open(CustomerDestination.ACCOUNT) },
                                if (booking.epoch == state.epoch && (booking.pending != null || booking.failure != null)) ({ shell.open(CustomerDestination.BOOKING_CONFIRMATION) }) else null,
                                { shell.rides(eu.taxido.customer.core.network.BookingScope.ACTIVE) },
                                notifications = { shell.open(CustomerDestination.NOTIFICATIONS) },
                                locate = {
                                    route.target("pickup"); locationRequest = route.locationPermissionRequest()
                                    shell.open(CustomerDestination.ROUTE)
                                    permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                                },
                                active = ride.items.takeIf { ride.epoch == state.epoch && !ride.overview && ride.scope == eu.taxido.customer.core.network.BookingScope.ACTIVE }?.maxByOrNull { it.createdAt }, openActive = { id -> shell.rides(eu.taxido.customer.core.network.BookingScope.ACTIVE); shell.detail(id) })
                        },
                        accountRoot = { AccountOverview(if (profile.epoch == state.epoch) profile else ProfileState(), shell::open, model::logout) },
                        extra = { destination -> CustomerAccountPage(destination, { shell.back() },
                            { shell.rides(eu.taxido.customer.core.network.BookingScope.ACTIVE) }, { shell.open(CustomerDestination.PROFILE) }) },
                        route = { RouteScreen(route, graph.map, book = { bookings.prepare(); shell.open(CustomerDestination.BOOKING_CONFIRMATION) },
                            allowDiagnostics = BuildConfig.DEBUG && intent.getBooleanExtra("taxido.test.routeDiagnostics", false)) { shell.open(CustomerDestination.HOME) } },
                        profile = { ProfileScreen(if (profile.epoch == state.epoch) profile else ProfileState(), profiles,
                            { shell.open(CustomerDestination.ACCOUNT) }, model::logout) },
                        account = { AccountScreen(form, state, model) },
                        booking = { BookingScreen(if (booking.epoch == state.epoch) booking else BookingState(), routeState, profile, bookings,
                            { shell.open(CustomerDestination.HOME) }, { shell.open(CustomerDestination.PROFILE) }, { id -> shell.rides(eu.taxido.customer.core.network.BookingScope.ACTIVE); shell.detail(id) }) },
                        rides = { RideScreen(if (ride.epoch == state.epoch) ride else RideState(), navigation.bookingScope, navigation.bookingId,
                            rides, graph.map, shell::detail, shell::rides, { shell.open(CustomerDestination.HOME) }) })
                }
            }
        }
    }
}
