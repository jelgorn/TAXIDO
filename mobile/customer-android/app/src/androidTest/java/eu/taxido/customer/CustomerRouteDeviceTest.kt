package eu.taxido.customer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.viewModelScope
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.maps.*
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import eu.taxido.customer.feature.route.*
import eu.taxido.customer.feature.quote.QuoteRepository
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Production route composition, synthetic providers, offline capture. */
class CustomerRouteDeviceTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var model: RouteViewModel
    private lateinit var auth: AuthRepository
    private lateinit var view: android.view.View
    private var home = mutableStateOf(false)
    private val dark = mutableStateOf(false)
    private val font = mutableFloatStateOf(1f)
    private fun open(api: RouteDeviceApi = RouteDeviceApi(), map: CustomerMapAdapter = GoogleCustomerMapAdapter(false)) {
        auth = AuthRepository(api, RouteTestStore())
        runBlocking { auth.login("synthetic@example.test", "synthetic-password") }
        model = RouteViewModel(auth, QuoteRepository(auth), DeviceFakePlacesProvider(), DeviceFakeLocationProvider())
        compose.setContent {
            val density = LocalDensity.current
            val host = LocalView.current
            SideEffect { view = host }
            CompositionLocalProvider(LocalDensity provides Density(density.density, font.floatValue)) {
                TaxidoDesignTheme(dark.value) {
                    Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                        if (!home.value) RouteScreen(model, map, book = { home.value = true }) { home.value = true }
                        else eu.taxido.customer.core.ui.design.TaxidoButton("Znovu otvoriť trasu", { home.value = false })
                    }
                }
            }
        }
        compose.waitUntil(10000) { model.state.value.epoch == auth.state.value.epoch }
    }
    private fun openActiveField() { compose.onNodeWithTag("route-field-" + model.state.value.target).performScrollTo().performClick(); compose.waitForIdle() }
    private fun click(label: String) {
        val node = compose.onNode((if (label == "Späť") hasContentDescription(label) else hasText(label)) and hasClickAction())
        if (label !in listOf("Späť", "Znovu otvoriť trasu")) node.scrollToVisible()
        node.performClick(); compose.waitForIdle()
    }
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("polishCapture") == "true" && name !in setOf("empty-light-font100","category-selected","quote-light-font100","via")) return
        if (!home.value && !model.state.value.searching) {
            compose.onNodeWithText(model.state.value.stepTitle()).scrollToVisible()
            if (model.state.value.step == 1) compose.onNodeWithTag("route-field-" + model.state.value.target).performScrollTo()
            if (model.state.value.step == 2) compose.onNodeWithText(model.state.value.draft.vehicleCategory.displayName()).scrollToVisible()
        }
        if (InstrumentationRegistry.getArguments().getString("taxido.capture") != "true" &&
            InstrumentationRegistry.getArguments().getString("polishCapture") != "true") return
        // Opt-in evidence shows the normal app, while assertions can still use fixture inputs.
        val polishCapture = InstrumentationRegistry.getArguments().getString("polishCapture") == "true"
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = context.resources.configuration
        java.io.File(context.noBackupFilesDir, "cust02-${config.screenWidthDp}x${config.screenHeightDp}-$name.png").outputStream().use {
            val bitmap = if (name.contains("ime")) InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                else compose.onRoot().captureToImage().asAndroidBitmap()
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    @Test fun routeStatesAndQuoteMatrix() {
        val api = RouteDeviceApi(); open(api)
        capture("empty-google-not-configured")
        for (isDark in listOf(false, true)) for (scale in listOf(1f, 2f)) {
            compose.runOnIdle { dark.value = isDark; font.floatValue = scale }
            compose.onNodeWithText("Pokračovať ku kategórii").scrollToVisible().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            capture("empty-${if (isDark) "dark" else "light"}-font${(scale * 100).toInt()}")
        }
        compose.runOnIdle { dark.value = false; font.floatValue = 1f }
        compose.runOnIdle { model.point(syntheticPoint()) }; capture("pickup-selected")
        compose.runOnIdle { model.target("dropoff"); model.point(syntheticPoint("48.2", "17.2")) }; capture("dropoff-selected")
        click("Pokračovať ku kategórii"); click("Business"); capture("category-selected")
        click("Skontrolovať trasu a cenu"); assertEquals(0, api.posts)
        click("Potvrdiť výpočet ceny"); compose.waitUntil(10000) { model.state.value.quote != null }
        for (isDark in listOf(false, true)) for (scale in listOf(1f, 2f)) {
            compose.runOnIdle { dark.value = isDark; font.floatValue = scale }
            compose.onNodeWithText("Vyžiadať novú cenu").assertDoesNotExist()
            compose.onNodeWithText("2,46\u00A0€ s DPH").scrollToVisible().assertIsDisplayed()
            capture("quote-${if (isDark) "dark" else "light"}-font${(scale * 100).toInt()}")
        }
        compose.runOnIdle { font.floatValue = 1f; dark.value = false }
        click("Späť"); assertEquals(2, model.state.value.step); click("Späť"); assertEquals(1, model.state.value.step)
        // Leaving for Home and returning keeps the draft and the retained quote without another request.
        click("Späť"); click("Znovu otvoriť trasu"); assertEquals(1, api.posts); assertNotNull(model.state.value.quote)
        assertNotNull(model.state.value.draft.pickup); assertEquals(1, api.posts)
        model.viewModelScope.cancel()
    }
    @Test fun expiryUnavailableAndResponseLossAreTruthful() {
        val api = RouteDeviceApi(); api.ttl = 1; open(api)
        compose.runOnIdle { model.point(syntheticPoint()); model.target("dropoff"); model.point(syntheticPoint("48.2", "17.2")); model.step(3) }
        api.loss = true; click("Potvrdiť výpočet ceny")
        compose.waitUntil(10000) { model.state.value.quoteFailure != null }
        compose.onNodeWithText("Výsledok výpočtu nie je potvrdený.", substring = true).scrollToVisible().assertIsDisplayed(); capture("quote-response-loss")
        assertEquals(1, api.posts); assertNull(model.state.value.quote)
        api.loss = false; api.failure = eu.taxido.customer.core.network.Failure.UNAVAILABLE
        click("Skúsiť znova"); compose.waitUntil(10000) { !model.state.value.busy }
        compose.onNodeWithText("Cenová ponuka nie je dostupná.").scrollToVisible().assertIsDisplayed(); capture("quote-unavailable")
        assertEquals(2, api.posts); assertNull(model.state.value.quote)
        // An older price stays on screen; nothing counts down and nothing is requested until the customer continues.
        api.failure = null; click("Skúsiť znova"); compose.waitUntil(10000) { model.state.value.expired }
        compose.onNodeWithText("2,46\u00A0€ s DPH").scrollToVisible().assertIsDisplayed(); capture("quote-expired")
        assertEquals(3, api.posts)
        // Existing protocol validation is exercised by the original I24 suite and JVM parser tests.
        model.viewModelScope.cancel()
    }
    @Test fun quotedRoadReachesMapAdapterInOrderAndCancelRetainsIt() {
        val api = RouteDeviceApi()
        api.road = "_p~iF~ps|U_c_\\fhde@"
        val map = FakeMapProvider()
        open(api, map)
        compose.runOnIdle {
            model.point(syntheticPoint("38.5", "-120.2"))
            model.target("dropoff")
            model.point(syntheticPoint("43.252", "-126.453"))
            model.step(3)
        }
        click("Potvrdiť výpočet ceny")
        compose.waitUntil(10_000) { map.quoteRoad?.size == 2 }
        val expected = model.state.value.draft.entries().map { it.point!!.coordinates }
        assertEquals(expected, map.quoteRoad)
        val id = model.state.value.quote!!.quoteId
        click("Upraviť body trasy")
        openActiveField()
        click("Späť")
        compose.runOnIdle { model.step(3) }
        compose.waitUntil(10_000) { map.quoteRoad == expected }
        assertEquals(id, model.state.value.draft.quoteReference)
        assertEquals(1, api.posts)
        model.viewModelScope.cancel()
    }
    @Test fun addressFocusImeBackAndSheetGesture() {
        open(map = FakeMapProvider())
        compose.runOnIdle { font.floatValue = 2f }
        // The draggable sheet belongs to the map steps; step 1 is the compact form and the picker is its own screen.
        compose.runOnIdle { model.point(syntheticPoint()); model.target("dropoff"); model.point(syntheticPoint("48.2", "17.2")); model.step(2) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Rozbaliť panel trasy").performClick(); compose.onNodeWithContentDescription("Zbaliť panel trasy").assertExists()
        compose.onNodeWithContentDescription("Zbaliť panel trasy").scrollToVisible().performTouchInput { swipeDown() }
        compose.onNodeWithContentDescription("Rozbaliť panel trasy").assertExists()
        compose.runOnIdle { model.target("pickup") }
        openActiveField()
        compose.onNode(hasSetTextAction()).scrollToVisible().performTextInput("synthetic")
        compose.waitUntil(10000) { model.search.state.value.suggestions.isNotEmpty() }
        compose.waitUntil(5000) {
            val insets = ViewCompat.getRootWindowInsets(view)
            insets?.isVisible(WindowInsetsCompat.Type.ime()) == true &&
                insets.getInsets(WindowInsetsCompat.Type.ime()).bottom > insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom + 48 * view.resources.displayMetrics.density
        }
        capture("address-search-ime")
        compose.onNode(hasSetTextAction()).assertIsFocused().assertIsDisplayed()
        Espresso.pressBack()
        compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
        assertFalse(home.value); assertTrue(model.state.value.searching)
        click("Syntetická adresa · test adapter")
        assertNotNull(model.state.value.draft.pickup); assertFalse(model.state.value.searching)
        openActiveField(); click("Späť")
        assertFalse(model.state.value.searching); assertTrue(model.search.state.value.suggestions.isEmpty())
        model.viewModelScope.cancel()
    }
    /** Revoked and user-fixed: Android answers the request as denied without showing the system dialog nobody can answer here. */
    private fun denyLocationWithoutDialog() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val pkg = instrumentation.targetContext.packageName
        for (permission in listOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION")) {
            for (command in listOf("pm revoke $pkg $permission", "pm set-permission-flags $pkg $permission user-fixed")) {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
            }
        }
    }
    @Test fun compactFieldsClearSwapAndMapActionFollowAvailability() {
        open() // map not configured: no map action and a truthful text state
        compose.onNodeWithText("Vybrať na mape").assertDoesNotExist()
        compose.onNodeWithText("Mapa teraz nie je dostupná. Adresu potvrdíte výberom z návrhov vyhľadávania.").assertExists()
        compose.onNodeWithTag("route-swap").assertExists()
        compose.runOnIdle { model.point(syntheticPoint()); model.target("dropoff"); model.point(syntheticPoint("48.2", "17.2")) }
        val first = model.state.value.draft.pickup!!.coordinates; val second = model.state.value.draft.dropoff!!.coordinates
        compose.onNodeWithTag("route-swap").scrollToVisible().performClick(); compose.waitForIdle()
        assertEquals(second, model.state.value.draft.pickup!!.coordinates); assertEquals(first, model.state.value.draft.dropoff!!.coordinates)
        compose.onNodeWithContentDescription("Vymazať: Nástup").scrollToVisible().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("Vymazať: Cieľ").scrollToVisible().performClick(); compose.waitForIdle()
        assertNull(model.state.value.draft.dropoff); assertNotNull(model.state.value.draft.pickup)
        compose.onNodeWithContentDescription("Vymazať: Cieľ").assertDoesNotExist()
        compose.onNodeWithText("Pokračovať ku kategórii").scrollToVisible().performClick(); compose.waitForIdle()
        assertEquals(1, model.state.value.step)
        model.viewModelScope.cancel()
    }
    @Test fun mapActionIsOfferedOnlyWithAConfiguredMapAndStepOneIsTheFormUntilChosen() {
        open(map = FakeMapProvider())
        compose.onNodeWithText("Test mapa: potvrdiť bod").assertDoesNotExist()
        click("Vybrať na mape")
        compose.onNodeWithText("Test mapa: potvrdiť bod").assertExists()
        click("Späť")
        compose.onNodeWithText("Test mapa: potvrdiť bod").assertDoesNotExist()
        compose.onNodeWithText("Vybrať na mape").assertExists()
        model.viewModelScope.cancel()
    }
    @Test fun pickerPinTipMarksTheCentreOfTheMapAndNothingConfirmsWithoutAPoint() {
        open(map = GoogleCustomerMapAdapter(true)) // no key in synthetic builds: geometry only, no tiles or requests
        compose.runOnIdle { model.openPicker("dropoff") }
        compose.waitForIdle()
        compose.onNodeWithText("Cieľ jazdy").assertExists()
        compose.onNodeWithText("Potvrdiť cieľ").assertIsNotEnabled()
        val area = compose.onNodeWithTag("picker-map").fetchSemanticsNode().boundsInRoot
        val pin = compose.onNodeWithTag("picker-pin", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val dp = view.resources.displayMetrics.density
        assertEquals(area.center.x, pin.center.x, 1.5f * dp)
        assertEquals("pin tip", area.center.y, pin.top + 52 * dp, 1.5f * dp)
        model.viewModelScope.cancel()
    }
    @Test fun deniedLocationAndLongAddressHaveTextRecoveryAtLargeFont() {
        denyLocationWithoutDialog()
        open()
        click("Použiť moju polohu")
        compose.waitUntil(10000) { model.state.value.message?.contains("nepovolili") == true }
        assertNull(model.state.value.draft.pickup)
        compose.runOnIdle {
            font.floatValue = 2f
            model.point(RoutePoint(syntheticPoint().coordinates, "Syntetická dlhá adresa vyzdvihnutia, Žltučká ulica 123, Bratislava, Slovensko"))
            model.target("dropoff"); model.point(syntheticPoint("48.2", "17.2"))
        }
        compose.onNodeWithContentDescription("Späť").scrollToVisible()
            .assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
        capture("long-address-font200-recovery")
        model.viewModelScope.cancel()
    }
}
