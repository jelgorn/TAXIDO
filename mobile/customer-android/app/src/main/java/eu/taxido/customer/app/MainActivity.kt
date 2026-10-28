package eu.taxido.customer.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.taxido.customer.core.auth.LogoutResult
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.ui.CustomerTheme
import eu.taxido.customer.core.ui.Notice
import eu.taxido.customer.core.ui.Title
import eu.taxido.customer.core.ui.message
import eu.taxido.customer.feature.authentication.AccountPage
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
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val graph = application as CustomerApplication
        val auth = graph.auth
        val provider = if (auth == null) null else ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = when (modelClass) {
                AccountViewModel::class.java -> AccountViewModel(auth, requireNotNull(graph.accounts))
                ProfileViewModel::class.java -> ProfileViewModel(auth, requireNotNull(graph.profiles))
                RouteViewModel::class.java -> RouteViewModel(auth, requireNotNull(graph.quotes), graph.places, graph.location)
                else -> error("Unknown ViewModel")
            } as T
        })
        val model = provider?.get(AccountViewModel::class.java)
        val profiles = provider?.get(ProfileViewModel::class.java)
        val route = provider?.get(RouteViewModel::class.java)
        setContent {
            CustomerTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
                        .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                            Text("TAXIDO · Cestujúci", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                            if (model == null || profiles == null) {
                                Title("Pripojenie nie je nastavené")
                                Text("Nastavte Customer API podľa android-customer-foundation.md.")
                            } else {
                                val state by model.session.collectAsStateWithLifecycle()
                                val form by model.form.collectAsStateWithLifecycle()
                                val profile by profiles.state.collectAsStateWithLifecycle()
                                var showProfile by rememberSaveable(state.epoch) { mutableStateOf(false) }
                                var showRoute by rememberSaveable(state.epoch) { mutableStateOf(false) }
                                DisposableEffect(model) {
                                    val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) model.revalidate() }
                                    lifecycle.addObserver(observer)
                                    onDispose { lifecycle.removeObserver(observer) }
                                }
                                when (state.status) {
                                    SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING, SessionStatus.LOGGING_OUT -> {
                                        CircularProgressIndicator()
                                        Notice("Bezpečne overujeme reláciu…")
                                    }
                                    SessionStatus.AUTHENTICATED -> key(state.epoch) {
                                        val ownedProfile = if (profile.epoch == state.epoch) profile else ProfileState()
                                        BackHandler(showProfile || showRoute) { showProfile = false; showRoute = false }
                                        if (showRoute && route != null) {
                                            RouteScreen(route, graph.map) { showRoute = false }
                                        } else if (showProfile) {
                                            ProfileScreen(ownedProfile, profiles)
                                            TextButton({ showProfile = false }) { Text("Späť na úvod") }
                                        } else HomeScreen(requireNotNull(state.identity), ownedProfile, { showProfile = true }, { showRoute = true })
                                        TextButton(model::logout) { Text("Odhlásiť sa") }
                                    }
                                    SessionStatus.ROLE_DENIED -> {
                                        Title("Zákaznícky účet nie je dostupný")
                                        Text("Tento účet nemá zákaznícky prístup. Prihláste sa zákazníckym účtom.")
                                        TextButton(model::logout) { Text("Odhlásiť sa") }
                                    }
                                    SessionStatus.SESSION_EXPIRED -> {
                                        Title("Reláciu treba obnoviť")
                                        state.failure?.let { Notice(it.message()) }
                                        Button(model::recover) { Text("Obnoviť reláciu") }
                                        TextButton(model::forgetLocal) { Text("Prejsť na prihlásenie") }
                                    }
                                    SessionStatus.LOGOUT_UNCONFIRMED -> {
                                        Title("Odhlásenie nebolo potvrdené")
                                        Text("Zákaznícke údaje sú skryté. Zopakujte odhlásenie po obnovení pripojenia.")
                                        Button(model::logout) { Text("Zopakovať odhlásenie") }
                                        TextButton(model::forgetLocal) { Text("Vymazať iba lokálnu reláciu") }
                                    }
                                    SessionStatus.ANONYMOUS -> {
                                        state.logoutResult?.let { Notice(when (it) {
                                            LogoutResult.CONFIRMED -> "Server potvrdil odhlásenie."
                                            LogoutResult.CREDENTIAL_REJECTED -> "Relácia už nie je platná."
                                            LogoutResult.LOCAL_ONLY -> "Lokálna relácia bola odstránená. Serverové odhlásenie nebolo potvrdené."
                                        }) }
                                        BackHandler(form.page != AccountPage.LOGIN && !form.busy) { model.open(AccountPage.LOGIN) }
                                        AccountScreen(form, state, model)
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
