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
import eu.taxido.customer.core.ui.CustomerTheme
import eu.taxido.customer.core.ui.message
import eu.taxido.customer.core.ui.design.*

@Composable
fun CustomerAppShell(
    session: SessionState, navigation: CustomerNavigation, shell: CustomerShellViewModel,
    logout: () -> Unit, recover: () -> Unit, forget: () -> Unit,
    home: @Composable () -> Unit, route: @Composable () -> Unit,
    profile: @Composable () -> Unit, account: @Composable () -> Unit,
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
                    when (visibleNavigation.destination) {
                        CustomerDestination.HOME -> home()
                        CustomerDestination.ROUTE -> LegacyPresentation("Trasa", logout = logout, content = route)
                        CustomerDestination.PROFILE -> LegacyPresentation("Profil", { shell.open(CustomerDestination.HOME) }, logout, profile)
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
                SessionStatus.ANONYMOUS -> LegacyPresentation("Prihlásenie", content = {
                    session.logoutResult?.let { Text(when (it) {
                        LogoutResult.CONFIRMED -> "Server potvrdil odhlásenie."
                        LogoutResult.CREDENTIAL_REJECTED -> "Relácia už nie je platná."
                        LogoutResult.LOCAL_ONLY -> "Lokálna relácia bola odstránená. Serverové odhlásenie nebolo potvrdené."
                    }) }
                    account()
                })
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

/** Existing forms remain intact; this wrapper owns scrolling and labels their migration boundary. */
@Composable
private fun LegacyPresentation(title: String, back: (() -> Unit)? = null, logout: (() -> Unit)? = null, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(TaxidoSpacing.lg), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
        Text("$title · dočasné rozhranie", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Text("Táto obrazovka čaká na úplnú prestavbu.", style = MaterialTheme.typography.bodySmall)
        back?.let { TaxidoButton("Späť na úvod", it, variant = TaxidoButtonVariant.TEXT) }
        CustomerTheme { content() }
        logout?.let { TaxidoButton("Odhlásiť sa", it, variant = TaxidoButtonVariant.TEXT) }
    }
}
