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
    private fun open(api: RouteDeviceApi = RouteDeviceApi(), map: CustomerMapAdapter = FakeMapProvider(), dark: Boolean = false, font: Float = 1f, allowDiagnostics: Boolean = true) {
        auth = AuthRepository(api, RouteTestStore()); runBlocking { auth.login("synthetic@example.test", "synthetic-password") }
        model = RouteViewModel(auth, QuoteRepository(auth), DeviceFakePlacesProvider(), DeviceFakeLocationProvider())
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, font)) {
                TaxidoDesignTheme(dark) { Surface(Modifier.fillMaxSize()) {
                    RouteScreen(model, map, allowDiagnostics = allowDiagnostics) {}
                } }
            }
        }
        compose.waitUntil(10000) { model.state.value.epoch == auth.state.value.epoch }
    }
    @Test fun normalRouteDoesNotExposeFixtureCoordinateInputs() {
        open(allowDiagnostics=false)
        compose.onNodeWithText("Diagnostika / test súradníc").assertDoesNotExist()
        compose.onNodeWithText("Vyhľadať / zmeniť adresu").assertExists()
    }
    private fun click(text: String) { compose.onNodeWithText(text, substring = false).scrollToVisible().performClick() }
    private fun snapshot(name: String) {
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("taxido.capture") != "true") return
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        java.io.File(context.noBackupFilesDir, name).outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun ready() {
        click("Test mapa: potvrdiť bod")
        click("Cieľ jazdy"); click("Test mapa: potvrdiť bod")
        click("Pokračovať ku kategórii")
        assertEquals("Route primary action must advance a valid draft", 2, model.state.value.step)
        click("Skontrolovať trasu a cenu")
    }
    @Test fun routeMapTargetViaReorderRemovalAndCategory() {
        open()
        click("Test mapa: potvrdiť bod"); assertNotNull(model.state.value.draft.pickup)
        click("Cieľ jazdy"); click("Test mapa: potvrdiť bod"); assertNotNull(model.state.value.draft.dropoff)
        click("Pridať zastávku (0/8)")
        val id = model.state.value.target
        click("Vyhľadať / zmeniť adresu")
        compose.onNode(hasSetTextAction() and hasText("Adresa alebo miesto")).performTextInput("synthetic")
        compose.waitUntil(10000) { model.search.state.value.suggestions.isNotEmpty() }
        click("Syntetická adresa · test adapter")
        compose.waitUntil(10000) { model.state.value.draft.stops.single().point != null }
        click("Pridať zastávku (1/8)"); click("Vyššie: zastávka 2")
        assertEquals(id, model.state.value.draft.stops.last().id)
        click("Odstrániť: zastávka 1"); compose.onNodeWithText("Ponechať").performClick(); assertEquals(2, model.state.value.draft.stops.size)
        click("Odstrániť: zastávka 1"); compose.onNodeWithText("Odstrániť").performClick(); assertEquals(1, model.state.value.draft.stops.size)
        model.viewModelScope.cancel()
    }
    @Test fun quoteLoadingSuccessAndInvalidationRequireExplicitPost() {
        val api = RouteDeviceApi(); api.delayMillis = 600
        open(api); ready(); assertEquals(0, api.posts)
        click("Potvrdiť výpočet ceny")
        compose.onNodeWithText("Server overuje trasu a cenu…").assertExists()
        compose.waitUntil(10000) { model.state.value.quote != null }
        compose.onNodeWithText("2.46 € s DPH").assertExists(); assertEquals(1, api.posts)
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
        compose.onNodeWithText("Mapa teraz nie je dostupná. Vyhľadajte adresu alebo skúste mapu neskôr.").scrollToVisible().assertIsDisplayed()
        snapshot("i24-route-dark200.png")
        click("Pokračovať ku kategórii")
        compose.onNodeWithText("Vyberte a potvrďte všetky body trasy.").scrollToVisible().assertIsDisplayed()
        click("Diagnostika / test súradníc")
        compose.onNode(hasSetTextAction() and hasText("Zemepisná šírka")).scrollToVisible().performTextInput("91")
        compose.onNode(hasSetTextAction() and hasText("Zemepisná dĺžka")).scrollToVisible().performTextInput("17")
        click("Potvrdiť testovací bod")
        compose.onNodeWithText("Šírka −90 až 90", substring = true).scrollToVisible().assertIsDisplayed()
        val error = SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Error, "Neplatné súradnice.")
        compose.onNode(hasSetTextAction() and hasText("Zemepisná šírka")).assert(error)
        compose.onNode(hasSetTextAction() and hasText("Zemepisná dĺžka")).assert(
            SemanticsMatcher.keyNotDefined(androidx.compose.ui.semantics.SemanticsProperties.Error))
        assertNull(model.state.value.draft.pickup); model.viewModelScope.cancel()
    }
    @Test fun sessionTimeoutClearsQuoteAndSensitiveDraft() {
        val api = RouteDeviceApi(); open(api); ready(); click("Potvrdiť výpočet ceny")
        compose.waitUntil(10000) { model.state.value.quote != null }
        api.sessionRejected = true; runBlocking { auth.revalidate() }
        compose.waitUntil(10000) { model.state.value.draft.pickup == null }
        assertNull(model.state.value.quote); assertEquals(1, api.posts); model.viewModelScope.cancel()
    }
}
