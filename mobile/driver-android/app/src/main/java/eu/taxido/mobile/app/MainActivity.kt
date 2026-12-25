package eu.taxido.mobile.app

import android.widget.Toast
import eu.taxido.mobile.core.push.PushOpenInbox

import eu.taxido.mobile.feature.session.*
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import android.os.Bundle
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.login.*
import eu.taxido.mobile.feature.settings.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.graphics.toArgb
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.Surface
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.feature.session.DriverSessionPresentation
import eu.taxido.mobile.feature.session.driverPresentation
import eu.taxido.mobile.feature.session.DriverAccessGate
import eu.taxido.mobile.feature.driver.DriverWorkspace
import eu.taxido.mobile.feature.login.LoginScreen

class MainActivity : ComponentActivity() {
    private var pushIntent by mutableStateOf<Intent?>(null)
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pushIntent = intent
    }
    private var applyBars: () -> Unit = {}

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        splash.setOnExitAnimationListener { provider ->
            provider.view.animate().alpha(0f).setDuration(200L)
                .withEndAction { provider.remove(); applyBars() }.start()
        }
        pushIntent = intent
        // Compose owns system-bar and IME insets, including on Android versions before enforced edge-to-edge.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        val auth = (application as TaxidoApplication).auth
        val model = auth?.let {
            ViewModelProvider(this, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = AuthViewModel(it) as T
            })[AuthViewModel::class.java]
        }
        val placeNames = if (eu.taxido.mobile.BuildConfig.PLACE_NAMES) eu.taxido.mobile.core.location.AndroidPlaceNames(applicationContext) else null
        setContent {
            TaxidoTheme {
                androidx.compose.runtime.CompositionLocalProvider(eu.taxido.mobile.core.location.LocalPlaceNames provides placeNames) {
                    val backdrop = DriverStyle.background
                    val light = !isSystemInDarkTheme()
                    SideEffect {
                        applyBars = {
                        val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                        controller.isAppearanceLightStatusBars = light
                        controller.isAppearanceLightNavigationBars = light
                        @Suppress("DEPRECATION")
                        window.statusBarColor = backdrop.toArgb()
                        @Suppress("DEPRECATION")
                        window.navigationBarColor = backdrop.toArgb()
                        }
                        applyBars()
                    }
                    Surface(Modifier.fillMaxSize(), color = backdrop, contentColor = DriverStyle.text) {
                        Column(Modifier.fillMaxSize()) {
                            if (model == null) {
                                SessionStatusScreen("Pripojenie k službe nie je nastavené", "Obráťte sa na správcu aplikácie.")
                            } else {
                                val state by model.state.collectAsStateWithLifecycle()
                                (application as TaxidoApplication).push?.let { push ->
                                    val pushStatus by push.state.collectAsStateWithLifecycle()
                                    if (state.status != SessionStatus.AUTHENTICATED && pushStatus == eu.taxido.mobile.core.push.RegistrationStatus.REVOCATION_UNCONFIRMED)
                                        DriverText("Vypnutie upozornení na tomto zariadení sa nepodarilo potvrdiť. Overíme ho pri ďalšom prihlásení.",14,color=DriverStyle.muted)
                                }
                                LaunchedEffect(pushIntent, state.status, state.epoch) {
                                    if (state.status == SessionStatus.AUTHENTICATED && pushIntent?.action?.startsWith(eu.taxido.mobile.core.push.AndroidPush.TAP + ":") == true) {
                                        if ((application as TaxidoApplication).push?.open(pushIntent) == PushOpenInbox.Admission.CAPACITY_FULL) {
                                            Toast.makeText(this@MainActivity,
                                                "Otváranie z upozornení je dočasne nedostupné. Ponuky nájdete v zozname.",
                                                Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                                DisposableEffect(model) {
                                    val observer = LifecycleEventObserver { _, event ->
                                        if (event == Lifecycle.Event.ON_RESUME) {
                                            model.revalidate()
                                            (application as TaxidoApplication).push?.refresh()
                                        }
                                    }
                                    lifecycle.addObserver(observer)
                                    onDispose { lifecycle.removeObserver(observer) }
                                }
                                // Epoch keys dispose all future role-specific feature state at the account boundary.
                                key(state.epoch) {
                                    var expiredLogin by remember { mutableStateOf(false) }
                                    val presentation = state.driverPresentation()
                                    // A same-epoch access-token refresh keeps the verified identity of this epoch. The workspace,
                                    // its ViewModel and a command in flight stay composed behind the unchanged status screen;
                                    // another identity or a failed refresh advances the epoch and disposes them.
                                    val verified = remember { arrayOfNulls<eu.taxido.mobile.core.model.Identity>(1) }
                                    val authenticated = presentation == DriverSessionPresentation.AUTHENTICATED ||
                                        presentation == DriverSessionPresentation.ROLE_DENIED
                                    if (authenticated) verified[0] = state.identity
                                    val workspaceIdentity = if (authenticated) state.identity
                                        else verified[0].takeIf { presentation == DriverSessionPresentation.REFRESHING }
                                    if (workspaceIdentity != null) {
                                        // During an outage the confirmed ride stays readable; nothing can be sent without a token.
                                        val offline = !authenticated && state.failure != null
                                        val refreshing = !authenticated && !offline
                                        Box(Modifier.fillMaxSize()) {
                                            Box(if (refreshing) Modifier.fillMaxSize().clearAndSetSemantics { } else Modifier.fillMaxSize()) {
                                                DriverAccessGate(workspaceIdentity, model::logout, model::revalidate,
                                                    registration = {
                                                        eu.taxido.mobile.feature.registration.RegistrationFlow(requireNotNull(auth), state.epoch,
                                                            onContinue = model::revalidate, onLogout = model::logout)
                                                    }) {
                                                    DriverWorkspace(requireNotNull(auth), workspaceIdentity, state.epoch,
                                                        (application as TaxidoApplication).driverCommands,
                                                        onLogout = model::logout, onRevalidate = model::revalidate)
                                                }
                                            }
                                            if (offline) eu.taxido.mobile.core.ui.DriverText(
                                                "Pripojenie prerušené. Automaticky obnovujeme spojenie.", 14,
                                                modifier = Modifier.fillMaxWidth().background(eu.taxido.mobile.core.ui.DriverStyle.surface)
                                                    .statusBarsPadding().padding(16.dp, 10.dp)
                                                    .semantics { liveRegion = LiveRegionMode.Polite })
                                            if (refreshing) Box(Modifier.fillMaxSize().pointerInput(Unit) {
                                                // Protected content stays hidden and unreachable until the refresh completes.
                                                awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
                                            }) {
                                                BackHandler { }
                                                SessionStatusScreen("Overujeme prihlásenie…", "Chránený obsah čaká na bezpečné overenie.", loading = true, brand = false)
                                            }
                                        }
                                    } else when (presentation) {
                                        DriverSessionPresentation.BOOTSTRAPPING, DriverSessionPresentation.REFRESHING, DriverSessionPresentation.LOGGING_OUT -> {
                                            if (state.failure != null && state.status != SessionStatus.LOGGING_OUT) SessionStatusScreen(
                                                "Pripojenie prerušené", "Automaticky obnovujeme spojenie. Prihlásenie ostáva uložené.",
                                                "Odhlásiť sa", model::logout)
                                            else SessionStatusScreen(when (state.status) {
                                                SessionStatus.LOGGING_OUT -> "Odhlasovanie…"
                                                SessionStatus.REFRESHING -> "Overujeme prihlásenie…"
                                                else -> "Obnovujeme prihlásenie…"
                                            }, "Chránený obsah čaká na bezpečné overenie.", loading = true)
                                        }
                                        DriverSessionPresentation.LOGOUT_UNCONFIRMED -> {
                                            SessionStatusScreen("Odhlásenie nie je potvrdené", "Odhlásenie sa zatiaľ nepodarilo potvrdiť. Vaše údaje zostávajú skryté.",
                                                "Zopakovať odhlásenie", model::logout, "Odhlásiť iba toto zariadenie", model::forgetLocal)
                                        }
                                        DriverSessionPresentation.SESSION_EXPIRED -> if (expiredLogin) SignIn(state, model)
                                            else DriverScreen(DriverUiState(DriverPage.SESSION), DriverActions(back = { expiredLogin = true }), Modifier.fillMaxSize().safeDrawingPadding())
                                        else -> SignIn(state, model)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun SignIn(state: eu.taxido.mobile.core.auth.SessionState, model: AuthViewModel) =
    LoginScreen(state, model::login, Modifier.fillMaxSize().safeDrawingPadding(), post = model.post,
        pendingEmail = model.pendingEmail, pendingPassword = model.pendingPassword,
        onRegistered = model::remember, onVerificationClosed = model::forgetPending)
