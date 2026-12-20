package eu.taxido.mobile.app

import android.widget.Toast
import eu.taxido.mobile.core.push.PushOpenInbox

import eu.taxido.mobile.feature.session.*
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import android.os.Bundle
import android.content.Intent
import android.view.WindowManager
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
import androidx.compose.foundation.layout.imePadding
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
    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        splash.setOnExitAnimationListener { provider ->
            provider.view.animate().alpha(0f).setDuration(200L)
                .withEndAction { provider.remove() }.start()
        }
        pushIntent = intent
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // Compose owns system-bar and IME insets, including on Android versions before enforced edge-to-edge.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        val auth = (application as TaxidoApplication).auth
        val model = auth?.let {
            ViewModelProvider(this, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = AuthViewModel(it) as T
            })[AuthViewModel::class.java]
        }
        setContent {
            TaxidoTheme {
                val backdrop = DriverStyle.background
                val light = !isSystemInDarkTheme()
                SideEffect {
                    val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                    controller.isAppearanceLightStatusBars = light
                    controller.isAppearanceLightNavigationBars = light
                    @Suppress("DEPRECATION")
                    window.statusBarColor = backdrop.toArgb()
                    @Suppress("DEPRECATION")
                    window.navigationBarColor = backdrop.toArgb()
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
                                    DriverText("Revokácia zariadenia nebola potvrdená. Pri ďalšom prihlásení sa registrácia overí znovu.",14,color=DriverStyle.muted)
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
                                when (state.driverPresentation()) {
                                    DriverSessionPresentation.BOOTSTRAPPING, DriverSessionPresentation.REFRESHING, DriverSessionPresentation.LOGGING_OUT -> {
                                        SessionStatusScreen(when (state.status) {
                                            SessionStatus.LOGGING_OUT -> "Odhlasovanie…"
                                            SessionStatus.REFRESHING -> "Overujeme prihlásenie…"
                                            else -> "Obnovujeme prihlásenie…"
                                        }, "Chránený obsah čaká na bezpečné overenie.", loading = true)
                                    }
                                    DriverSessionPresentation.AUTHENTICATED, DriverSessionPresentation.ROLE_DENIED -> DriverAccessGate(requireNotNull(state.identity), model::logout, model::revalidate) {
                                        DriverWorkspace(requireNotNull(auth), requireNotNull(state.identity), state.epoch,
                                            (application as TaxidoApplication).driverCommands,
                                            onLogout = model::logout, onRevalidate = model::revalidate)
                                    }
                                    DriverSessionPresentation.LOGOUT_UNCONFIRMED -> {
                                        SessionStatusScreen("Odhlásenie nie je potvrdené", "Serverové odhlásenie nebolo potvrdené. Chránený obsah zostáva skrytý.",
                                            "Zopakovať odhlásenie", model::logout, "Vymazať iba lokálne prihlásenie", model::forgetLocal)
                                    }
                                    DriverSessionPresentation.SESSION_EXPIRED -> if (expiredLogin) LoginScreen(state, model::login, Modifier.fillMaxSize().safeDrawingPadding().imePadding())
                                        else DriverScreen(DriverUiState(DriverPage.SESSION), DriverActions(back = { expiredLogin = true }), Modifier.fillMaxSize().safeDrawingPadding())
                                    else -> LoginScreen(state, model::login, Modifier.fillMaxSize().safeDrawingPadding().imePadding())
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
