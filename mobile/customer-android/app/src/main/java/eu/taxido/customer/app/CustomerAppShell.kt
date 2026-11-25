package eu.taxido.customer.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.ui.message
import eu.taxido.customer.core.ui.design.*

@Composable
fun CustomerAppShell(
    session: SessionState, navigation: CustomerNavigation, shell: CustomerShellViewModel,
    logout: () -> Unit, recover: () -> Unit, forget: () -> Unit,
    home: @Composable () -> Unit, route: @Composable () -> Unit,
    profile: @Composable () -> Unit, account: @Composable () -> Unit, booking: @Composable () -> Unit = {}, rides: @Composable () -> Unit = {},
    accountRoot: @Composable () -> Unit = profile, extra: @Composable (CustomerDestination) -> Unit = {},
) {
    val visibleNavigation = if (shell.matches(session)) navigation else CustomerNavigation()
    // Immediate render gate uses the current session, never the previous navigation permission.
    SideEffect { shell.session(session) }
    Surface(Modifier.fillMaxSize(), color = LocalTaxidoColors.current.background) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            when (session.status) {
                SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING -> CustomerSessionPanel("Overujeme prihlásenie", "Bezpečne overujeme reláciu…", busy = true)
                SessionStatus.LOGGING_OUT -> CustomerSessionPanel("Odhlasujeme vás", "Bezpečne ukončujeme reláciu…", busy = true)
                SessionStatus.AUTHENTICATED -> if (session.customerAccess()) key(session.epoch) {
                    BackHandler(visibleNavigation.destination != CustomerDestination.HOME) { shell.back() }
                    Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (visibleNavigation.destination) {
                        CustomerDestination.HOME -> home()
                        CustomerDestination.ROUTE -> route()
                        CustomerDestination.PROFILE -> profile()
                        CustomerDestination.ACCOUNT -> accountRoot()
                        CustomerDestination.NOTIFICATIONS, CustomerDestination.SETTINGS, CustomerDestination.SUPPORT -> extra(visibleNavigation.destination)
                        CustomerDestination.BOOKING_CONFIRMATION -> booking()
                        CustomerDestination.ACTIVE_BOOKINGS, CustomerDestination.BOOKING_HISTORY, CustomerDestination.BOOKING_DETAIL -> rides()
                    }
                    }
                    if (visibleNavigation.destination.isMainSection()) CustomerBottomNavigation(visibleNavigation.destination,
                        { shell.open(CustomerDestination.HOME) }, { shell.rides(eu.taxido.customer.core.network.BookingScope.ACTIVE) },
                        { shell.open(CustomerDestination.ACCOUNT) })
                    }
                } else CustomerSessionPanel("Zákaznícky účet nie je dostupný", "Prihláste sa zákazníckym účtom.") { TaxidoButton("Odhlásiť sa", logout) }
                SessionStatus.ROLE_DENIED -> CustomerSessionPanel("Zákaznícky účet nie je dostupný", "Tento účet nemá zákaznícky prístup. Prihláste sa zákazníckym účtom.") { TaxidoButton("Odhlásiť sa", logout) }
                SessionStatus.SESSION_EXPIRED -> CustomerSessionPanel("Reláciu treba obnoviť", session.failure?.message() ?: "Prihlásenie už nie je platné.") {
                    TaxidoButton("Obnoviť reláciu", recover)
                    TaxidoButton("Prejsť na prihlásenie", forget, variant = TaxidoButtonVariant.TEXT)
                }
                SessionStatus.LOGOUT_UNCONFIRMED -> CustomerSessionPanel("Odhlásenie nebolo potvrdené", "Zákaznícke údaje sú skryté. Zopakujte odhlásenie po obnovení pripojenia.") {
                    TaxidoButton("Zopakovať odhlásenie", logout)
                    TaxidoButton("Vymazať iba lokálnu reláciu", forget, variant = TaxidoButtonVariant.TEXT)
                }
                SessionStatus.ANONYMOUS -> account()
            }
        }
    }
}

@Composable
fun CustomerSessionPanel(title: String, message: String, busy: Boolean = false, actions: @Composable ColumnScope.() -> Unit = {}) {
    Surface(Modifier.fillMaxSize(), color = LocalTaxidoColors.current.background, contentColor = LocalTaxidoColors.current.foreground) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
            .verticalScroll(rememberScrollState()).padding(TaxidoSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.lg)) {
            Text("TAXIDO", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(TaxidoSpacing.xl))
            TaxidoSurface(Modifier.fillMaxWidth()) {
                Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
                Spacer(Modifier.height(TaxidoSpacing.base))
                Text(message)
                if (busy) { Spacer(Modifier.height(TaxidoSpacing.lg)); CircularProgressIndicator(Modifier.semantics { contentDescription = "Prebieha bezpečné overenie" }) }
            }
            actions()
        }
    }
}
