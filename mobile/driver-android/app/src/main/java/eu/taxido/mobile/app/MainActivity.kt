package eu.taxido.mobile.app

import android.os.Bundle
import android.content.Intent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.ui.TaxidoTheme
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
            TaxidoTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        Text("TAXIDO", style = MaterialTheme.typography.headlineLarge)
                        if (model == null) {
                            Text("Pripojenie nie je nakonfigurované. Nastavte lokálnu build konfiguráciu podľa android-foundation.md.")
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
                                when (state.status) {
                                    SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING, SessionStatus.LOGGING_OUT -> {
                                        CircularProgressIndicator()
                                        Text(when (state.status) {
                                            SessionStatus.LOGGING_OUT -> "Odhlasovanie…"
                                            SessionStatus.REFRESHING -> "Overovanie session…"
                                            else -> "Obnovovanie session…"
                                        })
                                    }
                                    SessionStatus.AUTHENTICATED -> HomeScreen(requireNotNull(state.identity), model::logout, model::revalidate) {
                                        DriverWorkspace(requireNotNull(auth), requireNotNull(state.identity), state.epoch,
                                            (application as TaxidoApplication).driverCommands)
                                    }
                                    SessionStatus.LOGOUT_UNCONFIRMED -> {
                                        Text("Serverové odhlásenie nebolo potvrdené. Chránený obsah zostáva skrytý.")
                                        Button(onClick = model::logout) { Text("Zopakovať odhlásenie") }
                                        Button(onClick = model::forgetLocal) { Text("Vymazať iba lokálne prihlásenie") }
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
