package eu.taxido.customer.app

import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import android.os.Bundle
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
                    CustomerAppShell(state, navigation, shell, model::logout, model::recover, model::forgetLocal,
                        home = { HomeScreen(graph.map, navigation.sheet, shell::sheet,
                            { shell.open(CustomerDestination.ROUTE) }, { shell.open(CustomerDestination.PROFILE) },
                            if (booking.epoch == state.epoch && (booking.pending != null || booking.failure != null)) ({ shell.open(CustomerDestination.BOOKING_CONFIRMATION) }) else null, { shell.rides(eu.taxido.customer.core.network.BookingScope.ACTIVE) }) },
                        route = { RouteScreen(route, graph.map, book = { bookings.prepare(); shell.open(CustomerDestination.BOOKING_CONFIRMATION) }) { shell.open(CustomerDestination.HOME) } },
                        profile = { ProfileScreen(if (profile.epoch == state.epoch) profile else ProfileState(), profiles,
                            { shell.open(CustomerDestination.HOME) }, model::logout) },
                        account = { AccountScreen(form, state, model) },
                        booking = { BookingScreen(if (booking.epoch == state.epoch) booking else BookingState(), routeState, profile, bookings,
                            { shell.open(CustomerDestination.HOME) }, { shell.open(CustomerDestination.PROFILE) }, shell::detail) },
                        rides = { RideScreen(if (ride.epoch == state.epoch) ride else RideState(), navigation.bookingScope, navigation.bookingId,
                            rides, graph.map, shell::detail, shell::rides, { shell.open(CustomerDestination.HOME) }) })
                }
            }
        }
    }
}
