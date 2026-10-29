package eu.taxido.mobile.app

import android.os.Bundle
import android.content.Intent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.ui.design.*
import eu.taxido.mobile.feature.home.DriverSessionPanel
import eu.taxido.mobile.feature.home.DriverSessionPresentation
import eu.taxido.mobile.feature.home.driverPresentation
import eu.taxido.mobile.feature.home.HomeScreen
import eu.taxido.mobile.feature.driver.DriverWorkspace
import eu.taxido.mobile.feature.login.LoginScreen

class MainActivity : ComponentActivity() {
    private var pushIntent by mutableStateOf<Intent?>(null)
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pushIntent = intent
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pushIntent = intent
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val auth = (application as TaxidoApplication).auth
        val model = auth?.let {
            ViewModelProvider(this, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = AuthViewModel(it) as T
            })[AuthViewModel::class.java]
        }
        setContent {
            TaxidoDesignTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize()) {
                        if (model == null) {
                            DriverSessionPanel("Pripojenie nie je nakonfigurované", "Nastavte lokálnu build konfiguráciu podľa android-foundation.md.")
                        } else {
                            val state by model.state.collectAsStateWithLifecycle()
                            (application as TaxidoApplication).push?.let { push ->
                                val pushStatus by push.state.collectAsStateWithLifecycle()
                                if (state.status != SessionStatus.AUTHENTICATED && pushStatus == eu.taxido.mobile.core.push.RegistrationStatus.REVOCATION_UNCONFIRMED)
                                    Text("Revokácia zariadenia nebola potvrdená. Pri ďalšom prihlásení sa registrácia overí znovu.")
                            }
                            LaunchedEffect(pushIntent, state.status, state.epoch) {
                                if (state.status == SessionStatus.AUTHENTICATED && pushIntent?.action?.startsWith(eu.taxido.mobile.core.push.AndroidPush.TAP + ":") == true) {
                                    auth.revalidate()
                                    (application as TaxidoApplication).push?.open(pushIntent)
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
                                when (state.driverPresentation()) {
                                    DriverSessionPresentation.BOOTSTRAPPING, DriverSessionPresentation.REFRESHING, DriverSessionPresentation.LOGGING_OUT -> {
                                        DriverSessionPanel(when (state.status) {
                                            SessionStatus.LOGGING_OUT -> "Odhlasovanie…"
                                            SessionStatus.REFRESHING -> "Overovanie session…"
                                            else -> "Obnovovanie session…"
                                        }, "Chránený obsah čaká na bezpečné overenie.")
                                    }
                                    DriverSessionPresentation.AUTHENTICATED, DriverSessionPresentation.ROLE_DENIED -> HomeScreen(requireNotNull(state.identity), model::logout, model::revalidate) {
                                        DriverWorkspace(requireNotNull(auth), requireNotNull(state.identity), state.epoch,
                                            (application as TaxidoApplication).driverCommands,
                                            onLogout = model::logout, onRevalidate = model::revalidate)
                                    }
                                    DriverSessionPresentation.LOGOUT_UNCONFIRMED -> {
                                        DriverSessionPanel("Odhlásenie nie je potvrdené", "Serverové odhlásenie nebolo potvrdené. Chránený obsah zostáva skrytý.") {
                                            TaxidoButton("Zopakovať odhlásenie", model::logout)
                                            TaxidoButton("Vymazať iba lokálne prihlásenie", model::forgetLocal, variant = TaxidoButtonVariant.SECONDARY)
                                        }
                                    }
                                    else -> LoginScreen(state, model::login)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
