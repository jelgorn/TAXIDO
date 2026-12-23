package eu.taxido.customer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.maps.*
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import eu.taxido.customer.feature.quote.*
import eu.taxido.customer.feature.route.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RouteUiDeviceTest {
    // All data in this suite is explicitly synthetic; normal assertions retain useful diagnostics.
    @get:Rule val compose = createComposeRule()
    private lateinit var auth: AuthRepository
    private lateinit var model: RouteViewModel
    private lateinit var view: android.view.View
    private fun open(api: RouteDeviceApi = RouteDeviceApi(), map: CustomerMapAdapter = FakeMapProvider(), dark: Boolean = false, font: Float = 1f,
        estimates: eu.taxido.customer.feature.rideoptions.RideOptionsClient? = null) {
        auth = AuthRepository(api, RouteTestStore()); runBlocking { auth.login("synthetic@example.test", "synthetic-password") }
        model = RouteViewModel(auth, QuoteRepository(auth), DeviceFakePlacesProvider(), DeviceFakeLocationProvider(), estimates)
        compose.setContent {
            val density = LocalDensity.current
            view = androidx.compose.ui.platform.LocalView.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, font)) {
                TaxidoDesignTheme(dark) { Surface(Modifier.fillMaxSize()) {
                    RouteScreen(model, map) {}
                } }
            }
        }
        compose.waitUntil(10000) { model.state.value.epoch == auth.state.value.epoch }
    }
    @Test fun normalRouteDoesNotExposeFixtureCoordinateInputs() {
        open()
        compose.onNodeWithText("Diagnostika / test súradníc").assertDoesNotExist()
        compose.onNodeWithTag("route-field-pickup").assertExists()
    }
    private fun click(text: String) { compose.onNodeWithText(text, substring = false).scrollToVisible().performClick() }
    private fun openDropoff() { click("Cieľ"); compose.awaitKeyboard(view) }
    private fun snapshot(name: String) {
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("taxido.capture") != "true") return
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        java.io.File(context.noBackupFilesDir, name).outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun ready() {
        click("Vybrať na mape"); click("Test mapa: potvrdiť bod"); click("Potvrdiť nástup")
        openDropoff(); click("Vybrať na mape"); click("Test mapa: potvrdiť bod"); click("Potvrdiť cieľ")
        click("Pokračovať ku kategórii")
        assertEquals("Route primary action must advance a valid draft", 2, model.state.value.step)
        click("Skontrolovať trasu a cenu")
    }
    @Test fun routeMapTargetAndCategory() {
        open()
        click("Vybrať na mape"); click("Test mapa: potvrdiť bod"); assertNull(model.state.value.draft.pickup)
        snapshot("location-android-pin-preview.png")
        // Back without confirmation drops only the candidate.
        compose.onNodeWithContentDescription("Späť").performClick(); compose.waitForIdle(); assertNull(model.state.value.draft.pickup); assertNull(model.state.value.pendingMapPoint)
        click("Vybrať na mape")
        click("Test mapa: potvrdiť bod"); click("Potvrdiť nástup"); assertNotNull(model.state.value.draft.pickup)
        openDropoff(); click("Vybrať na mape"); click("Test mapa: potvrdiť bod"); click("Potvrdiť cieľ"); assertNotNull(model.state.value.draft.dropoff)
        snapshot("location-android-confirmed.png")
        model.viewModelScope.cancel()
    }
    @Test fun quoteLoadingSuccessAndInvalidationRequireExplicitPost() {
        val api = RouteDeviceApi(); api.delayMillis = 600
        open(api); ready(); assertEquals(0, api.posts)
        click("Potvrdiť výpočet ceny")
        compose.onNodeWithText("Overujeme trasu a cenu…").assertExists()
        compose.waitUntil(10000) { model.state.value.quote != null }
        compose.onNodeWithText("2,46\u00A0€ s DPH").assertExists(); assertEquals(1, api.posts)
        snapshot("i24-quote-light.png")
        click("Zmeniť kategóriu"); click("Business"); assertNull(model.state.value.quote)
        assertEquals(1, api.posts); model.viewModelScope.cancel()
    }
    @Test fun quoteExpiryResponseLossAndAccountSwitchNeverInventSuccess() {
        val api = RouteDeviceApi(); api.ttl = 1
        open(api); ready(); click("Potvrdiť výpočet ceny")
        compose.waitUntil(10000) { model.state.value.expired }
        compose.onNodeWithText("Cenová ponuka už neplatí.", substring = true).assertExists()
        api.loss = true; click("Vyžiadať novú cenu")
        compose.waitUntil(10000) { model.state.value.message?.contains("nezopakovali") == true }
        assertEquals(2, api.posts)
        runBlocking { auth.logout(); api.identity = api.identity.copy(accountId = java.util.UUID.randomUUID()); auth.login("other@example.test", "synthetic-password") }
        compose.waitUntil(10000) { model.state.value.draft.pickup == null }
        assertNull(model.state.value.quote); model.viewModelScope.cancel()
    }
    @Test fun disabledGoogleDark200PercentFontAndValidationRemainAccessible() {
        open(map = GoogleCustomerMapAdapter(false), dark = true, font = 2f)
        compose.onNodeWithText("Mapa teraz nie je dostupná. Adresu potvrdíte výberom z návrhov vyhľadávania.").scrollToVisible().assertIsDisplayed()
        snapshot("i24-route-dark200.png")
        click("Pokračovať ku kategórii")
        compose.onNodeWithText("Vyberte a potvrďte všetky body trasy.").scrollToVisible().assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText("Zemepisná šírka")).assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText("Zemepisná dĺžka")).assertDoesNotExist()
        assertNull(model.state.value.draft.pickup); model.viewModelScope.cancel()
    }
    @Test fun failedEstimatesCanBeRetriedOnceAndKeepTheChosenCategory() {
        var requests = 0; var held: CompletableDeferred<String>? = null
        open(estimates = eu.taxido.customer.feature.rideoptions.RideOptionsClient(object : eu.taxido.customer.feature.rideoptions.RideOptionsTransport {
            override suspend fun rideOptions(body: String): String { requests++; return held?.await() ?: throw eu.taxido.customer.core.network.AuthException(eu.taxido.customer.core.network.Failure.NETWORK) }
        }))
        compose.runOnIdle { model.point(syntheticPoint()); model.target("dropoff"); model.point(syntheticPoint("48.2", "17.2")); model.step(2) }
        compose.waitUntil(10000) { model.offers.value.failure != null }
        for (name in listOf("Economy", "Business", "First Class", "XXL")) compose.onNodeWithText(name).scrollToVisible().assertExists()
        click("Business")
        val answer = CompletableDeferred<String>(); held = answer
        compose.onNodeWithText("Skúsiť znova").scrollToVisible().assertHeightIsAtLeast(48.dp).performClick()
        compose.waitUntil(10000) { requests == 2 }
        // While it runs only the placeholders are shown: no second retry, no spinner text next to them.
        compose.onNodeWithText("Skúsiť znova").assertDoesNotExist()
        compose.onNodeWithContentDescription("Načítavame ceny…").assertExists()
        compose.onNodeWithText("Načítavame ceny…").assertDoesNotExist()
        compose.runOnIdle { model.refreshEstimates() }; assertEquals(2, requests)
        answer.completeExceptionally(eu.taxido.customer.core.network.AuthException(eu.taxido.customer.core.network.Failure.NETWORK))
        compose.waitUntil(10000) { model.offers.value.failure != null }
        compose.onNodeWithText("Skúsiť znova").scrollToVisible().assertIsEnabled()
        assertEquals(VehicleCategory.BUSINESS, model.state.value.draft.vehicleCategory)
        model.viewModelScope.cancel()
    }
    @Test fun sessionTimeoutClearsQuoteAndSensitiveDraft() {
        val api = RouteDeviceApi(); open(api); ready(); click("Potvrdiť výpočet ceny")
        compose.waitUntil(10000) { model.state.value.quote != null }
        api.sessionRejected = true; runBlocking { auth.revalidate() }
        compose.waitUntil(10000) { model.state.value.draft.pickup == null }
        assertNull(model.state.value.quote); assertEquals(1, api.posts); model.viewModelScope.cancel()
    }
}
