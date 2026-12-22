package eu.taxido.customer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.app.*
import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.maps.GoogleCustomerMapAdapter
import eu.taxido.customer.core.model.*
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import eu.taxido.customer.feature.home.HomeScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Isolated capture host. Synthetic data only. */
class CustomerShellDeviceTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var hostView: android.view.View
    private lateinit var inputMode: InputModeManager
    private val identity = Identity(java.util.UUID.fromString("23e4567e-e89b-12d3-a456-426614174000"), "synthetic@example.test", setOf(Role.CUSTOMER))
    private val session = mutableStateOf(SessionState(SessionStatus.AUTHENTICATED, identity, 10))
    private val backendConfigured = mutableStateOf(true)
    private val dark = mutableStateOf(false)
    private val font = mutableFloatStateOf(1f)
    private val shell = CustomerShellViewModel()
    private fun open() {
        compose.setContent {
            if (InstrumentationRegistry.getArguments().getString("cust01Landscape") == "yes") {
                assertEquals(android.content.res.Configuration.ORIENTATION_LANDSCAPE, LocalConfiguration.current.orientation)
            }
            val view = LocalView.current
            SideEffect { hostView = view }
            val density = LocalDensity.current
            val manager = LocalInputModeManager.current
            SideEffect { inputMode = manager }
            CompositionLocalProvider(LocalDensity provides Density(density.density, font.floatValue)) {
                TaxidoDesignTheme(dark.value) {
                    val navigation by shell.navigation.collectAsState()
                    if (!backendConfigured.value) CustomerSessionPanel("Pripojenie nie je nastavené", "Customer API nie je nakonfigurované. Skúste to po nastavení pripojenia.")
                    else CustomerAppShell(session.value, navigation, shell,
                        logout = { session.value = SessionState(SessionStatus.ANONYMOUS, epoch = 11, logoutResult = LogoutResult.CONFIRMED) },
                        recover = { session.value = SessionState(SessionStatus.AUTHENTICATED, identity, 12) },
                        forget = { session.value = SessionState(SessionStatus.ANONYMOUS, epoch = 12) },
                        home = { HomeScreen(GoogleCustomerMapAdapter(false), navigation.sheet, shell::sheet,
                            { shell.open(CustomerDestination.ROUTE) }, { shell.open(CustomerDestination.PROFILE) }) },
                        route = { Column(Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState())) { TextButton({ shell.open(CustomerDestination.HOME) }) { Text("Späť na úvod") }; var text by remember { mutableStateOf("") }; Text("Súkromná testovacia trasa"); OutlinedTextField(text, { text = it }, label = { Text("Testovacia adresa") }) } },
                        profile = { Text("Súkromný testovací profil") }, account = { Text("Prihlásenie") })
                }
            }
        }
    }
    private fun click(text: String) { compose.onNodeWithText(text).performClick(); compose.waitForIdle() }
    private fun capture(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = context.resources.configuration
        val suffix = "${config.screenWidthDp}x${config.screenHeightDp}"
        java.io.File(context.noBackupFilesDir, "cust01-$suffix-$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    @Test fun homeMatrixHasAccessibleActionsAndExpandableSheetWithoutProvider() {
        open()
        for (isDark in listOf(false, true)) for (scale in listOf(1f, 2f)) {
            compose.runOnIdle { dark.value = isDark; font.floatValue = scale; shell.sheet(HomeSheet.COLLAPSED) }
            val name = "${if (isDark) "dark" else "light"}-font${(scale * 100).toInt()}"
            compose.onNodeWithText("Kam cestujete?").performScrollTo().assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            compose.onNodeWithContentDescription("Upozornenia").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            compose.onNodeWithText("Mapa teraz nie je dostupná", substring = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("NOT_CONFIGURED", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Účet").assertHasClickAction()
            capture("home-$name-compact-not-configured")
            // Provider fallback must expose the destination without a hidden sheet at 200%.
            compose.onNodeWithText("Kam cestujete?").performScrollTo().assertIsDisplayed()

        }
    }
    @Test fun navigationBackAndImeUseDirectDestinations() {
        open()
        compose.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
        for (index in 0 until 8) {
            if (compose.onNodeWithText("Účet").fetchSemanticsNode().config[SemanticsProperties.Focused]) break
            compose.onRoot().performKeyInput { pressKey(Key.Tab) }
        }
        compose.onNodeWithText("Účet").assertIsFocused(); capture("home-keyboard-focus")
        click("Účet")
        compose.onNodeWithText("Súkromný testovací profil").assertIsDisplayed(); capture("profile-navigation")
        Espresso.pressBack(); compose.onNodeWithText("Kam cestujete?").assertIsDisplayed()
        click("Kam cestujete?")
        compose.onNodeWithText("Testovacia adresa").performScrollTo().performClick().performTextInput("Dlhá slovenská syntetická adresa Žltučká ulica")
        compose.onNode(hasSetTextAction()).performScrollTo().assertIsDisplayed(); capture("route-ime")
        compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(hostView)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        Espresso.pressBack()
        compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(hostView)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
        compose.onNodeWithText("Súkromná testovacia trasa").assertExists()
        compose.onNodeWithText("Späť na úvod").performScrollTo().performClick()
        compose.onNodeWithText("Kam cestujete?").assertIsDisplayed()
    }
    @Test fun configuredMapLoadsAutomaticallyAndStaysAcrossSheetRecomposition() {
        compose.setContent {
            var value by remember { mutableStateOf(HomeSheet.COLLAPSED) }
            TaxidoDesignTheme { HomeScreen(GoogleCustomerMapAdapter(true), value, { value = it }, {}, {}) }
        }
        // Product decision (dev feedback): a configured map loads on Home without the opt-in button.
        compose.onNodeWithText("Zobraziť Google mapu").assertDoesNotExist()
        compose.onNodeWithContentDescription("Rozbaliť panel").performClick(); compose.waitForIdle(); compose.onNodeWithContentDescription("Zbaliť panel").performClick(); compose.waitForIdle()
        compose.onNodeWithText("Zobraziť Google mapu").assertDoesNotExist()
    }
    @Test fun recoveryDark200AndMissingBackendKeepActionsReachable() {
        open()
        compose.runOnIdle { dark.value = true; font.floatValue = 2f }
        val actions = mapOf(
            SessionStatus.SESSION_EXPIRED to listOf("Obnoviť reláciu", "Prejsť na prihlásenie"),
            SessionStatus.LOGOUT_UNCONFIRMED to listOf("Zopakovať odhlásenie", "Vymazať iba lokálnu reláciu"),
            SessionStatus.ROLE_DENIED to listOf("Odhlásiť sa"))
        for ((status, labels) in actions) {
            compose.runOnIdle { session.value = SessionState(status, epoch = 11) }
            for (label in labels) compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
            capture("recovery-${status.name.lowercase()}-dark-font200")
        }
        compose.runOnIdle { backendConfigured.value = false }
        compose.onNodeWithText("Pripojenie nie je nastavené").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Kam cestujete?").assertDoesNotExist()
        capture("backend-not-configured-dark-font200")
    }
    @Test fun sessionStatesRemoveProtectedContentAndExposeRecovery() {
        open()
        for (status in listOf(SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING, SessionStatus.ROLE_DENIED,
            SessionStatus.SESSION_EXPIRED, SessionStatus.LOGGING_OUT, SessionStatus.LOGOUT_UNCONFIRMED, SessionStatus.ANONYMOUS)) {
            compose.runOnIdle { session.value = SessionState(SessionStatus.AUTHENTICATED, identity, 10); shell.session(session.value); shell.open(CustomerDestination.PROFILE) }
            compose.onNodeWithText("Súkromný testovací profil").assertExists()
            compose.runOnIdle { session.value = SessionState(status, epoch = if (status == SessionStatus.REFRESHING) 10 else 11) }
            compose.onNodeWithText("Súkromný testovací profil").assertDoesNotExist()
            compose.onNodeWithText("Kam cestujete?").assertDoesNotExist()
            capture("session-${status.name.lowercase()}")
        }
        compose.runOnIdle { session.value = SessionState(SessionStatus.LOGOUT_UNCONFIRMED, epoch = 11) }
        compose.onNodeWithText("Zopakovať odhlásenie").assertHasClickAction()
        compose.onNodeWithText("Vymazať iba lokálnu reláciu").performScrollTo().performClick()
        compose.onNodeWithText("Prihlásenie").assertExists()
    }
    @Test fun offlineRecoveryHidesProtectedContentAndRestoresSameOwnerNavigation() {
        open()
        compose.runOnIdle { font.floatValue = 2f; shell.open(CustomerDestination.PROFILE) }
        compose.onNodeWithText("Súkromný testovací profil").assertExists()
        for ((failure, title) in listOf(
            eu.taxido.customer.core.network.Failure.NETWORK to "Bez internetového pripojenia",
            eu.taxido.customer.core.network.Failure.UNAVAILABLE to "Server je dočasne nedostupný",
        )) {
            compose.runOnIdle { session.value = SessionState(SessionStatus.UNAVAILABLE, epoch = 10, failure = failure) }
            compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Súkromný testovací profil").assertDoesNotExist()
            compose.onNodeWithText("Prihlásenie").assertDoesNotExist()
            compose.onNodeWithText("Skúsiť znova").performScrollTo().assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
            compose.runOnIdle { session.value = SessionState(SessionStatus.REVALIDATING, epoch = 10) }
            compose.onNodeWithText("Súkromný testovací profil").assertDoesNotExist()
            compose.runOnIdle { session.value = SessionState(SessionStatus.AUTHENTICATED, identity, 10) }
            compose.onNodeWithText("Súkromný testovací profil").assertIsDisplayed()
        }
    }
}
