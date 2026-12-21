package eu.taxido.customer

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
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.location.*
import eu.taxido.customer.core.maps.*
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import eu.taxido.customer.feature.places.*
import eu.taxido.customer.feature.quote.QuoteRepository
import eu.taxido.customer.feature.route.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/**
 * Route editor states on the production composition with explicitly synthetic Places/GPS/map adapters.
 * Screenshots are written only with `-e taxido.capture true`; without it the same states run as assertions.
 */
class CustomerRouteEditorVisualDeviceTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var model: RouteViewModel
    private val dark = mutableStateOf(false)
    private val font = mutableFloatStateOf(1f)
    private var tag = "x"

    private class LongPlaces(private val fail: Boolean = false) : PlaceSearchProvider {
        override val configured = true
        private class Session : PlaceSession
        override fun session(): PlaceSession = Session()
        override suspend fun predictions(query: String, session: PlaceSession): List<PlaceSuggestion> {
            if (fail) throw PlaceException(PlaceFailure.NETWORK)
            return listOf(
                PlaceSuggestion("a", "Hlavná stanica, Bratislava, Staré Mesto"),
                PlaceSuggestion("b", "Letisko M. R. Štefánika, Ivanská cesta 30/B, 821 04 Bratislava - Ružinov, Slovensko"),
                PlaceSuggestion("c", "Aupark Shopping Center, Einsteinova 18, Bratislava"))
        }
        override suspend fun details(suggestion: PlaceSuggestion, session: PlaceSession) = syntheticPoint().copy(label = suggestion.label)
    }
    private class Gps(var reason: LocationFailure? = null) : CustomerLocationProvider {
        override suspend fun current(): LocationFix { reason?.let { throw LocationException(it) }; return LocationFix(syntheticPoint().coordinates, true, 500f, 0) }
    }

    private fun open(places: PlaceSearchProvider = LongPlaces(), gps: CustomerLocationProvider = Gps(), map: CustomerMapAdapter = GoogleCustomerMapAdapter(false)) {
        val api = RouteDeviceApi(); val auth = AuthRepository(api, RouteTestStore())
        runBlocking { auth.login("synthetic@example.test", "synthetic-password") }
        model = RouteViewModel(auth, QuoteRepository(auth), places, gps)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, font.floatValue)) {
                TaxidoDesignTheme(dark.value) {
                    Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) { RouteScreen(model, map) {} }
                }
            }
        }
        compose.waitUntil(10000) { model.state.value.epoch == auth.state.value.epoch }
    }

    private fun shot(name: String, system: Boolean = false) {
        compose.waitForIdle()
        if (InstrumentationRegistry.getArguments().getString("taxido.capture") != "true") return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = context.resources.configuration
        val theme = if (dark.value) "dark" else "light"
        java.io.File(context.noBackupFilesDir, "int03-${config.screenWidthDp}dp-$theme-f${(font.floatValue * 100).toInt()}-$name.png").outputStream().use {
            val bitmap = if (system) InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() else compose.onRoot().captureToImage().asAndroidBitmap()
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun assertTouchTargets() {
        for (description in listOf("Vymazať: Nástup", "Vymazať: Cieľ", "Vymazať text: Nástup", "Vymazať text: Cieľ"))
            compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().forEachIndexed { index, _ ->
                compose.onAllNodesWithContentDescription(description)[index].assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            }
        for (field in listOf("route-field-pickup", "route-field-dropoff"))
            compose.onAllNodesWithTag(field).fetchSemanticsNodes().forEachIndexed { index, _ ->
                compose.onAllNodesWithTag(field)[index].assertHeightIsAtLeast(48.dp)
            }
    }

    private fun states(name: String) {
        // Empty editor and active field.
        shot("$name-01-empty")
        compose.onNodeWithTag("route-field-pickup").scrollToVisible().performClick(); compose.waitForIdle()
        shot("$name-02-active-field")
        compose.onNode(hasSetTextAction()).performTextInput("Hlavn"); compose.waitUntil(10000) { model.search.state.value.suggestions.isNotEmpty() }
        shot("$name-03-suggestions")
        assertTouchTargets()
        // Select, then both ends confirmed with a long address kept inside the field.
        compose.onNodeWithText("Hlavná stanica, Bratislava, Staré Mesto").scrollToVisible().performClick(); compose.waitUntil(10000) { model.state.value.draft.pickup != null }
        compose.onNodeWithTag("route-field-dropoff").scrollToVisible().performClick(); compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("Letisko"); compose.waitUntil(10000) { model.search.state.value.suggestions.isNotEmpty() }
        compose.onNodeWithText("Letisko M. R. Štefánika, Ivanská cesta 30/B, 821 04 Bratislava - Ružinov, Slovensko").scrollToVisible().performClick(); compose.waitUntil(10000) { model.state.value.draft.dropoff != null }
        shot("$name-04-confirmed")
        assertEquals(2, model.state.value.draft.entries().count { it.point != null })
        assertTouchTargets()
        // CTA stays reachable.
        compose.onNodeWithText("Pokračovať ku kategórii").scrollToVisible().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }

    private fun variant(isDark: Boolean, scale: Float) {
        dark.value = isDark; font.floatValue = scale
        open(); states("w"); model.viewModelScope.cancel()
    }

    @Test fun editorStatesLight100() = variant(false, 1f)
    @Test fun editorStatesDark100() = variant(true, 1f)
    @Test fun editorStatesLight150() = variant(false, 1.5f)

    @Test fun criticalStatesAtLargeFont() {
        font.floatValue = 2f
        open(); states("big"); model.viewModelScope.cancel()
    }

    @Test fun gpsAndPlacesAndMapFailuresAreTruthfulText() {
        val gps = Gps(LocationFailure.DISABLED)
        open(places = LongPlaces(fail = true), gps = gps)
        // Map unavailable: truthful text, no map-pick action.
        compose.onNodeWithText("Mapa teraz nie je dostupná. Adresu potvrdíte výberom z návrhov vyhľadávania.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Vybrať na mape").assertDoesNotExist()
        shot("20-map-unavailable")
        // Places failure.
        compose.onNodeWithTag("route-field-pickup").scrollToVisible().performClick(); compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("Hlavn")
        compose.waitUntil(10000) { model.search.state.value.message != null }
        compose.onNodeWithText(model.search.state.value.message!!, substring = true).assertExists()
        assertTrue(model.search.state.value.suggestions.isEmpty())
        shot("21-places-failure")
        // GPS disabled and denied, both text recoveries; no draft is invented.
        model.cancelInput(); compose.waitForIdle()
        compose.runOnIdle { model.locate() }
        compose.waitUntil(10000) { model.state.value.message != null }
        assertNull(model.state.value.draft.pickup)
        shot("22-gps-disabled")
        compose.runOnIdle { model.locationPermissionResult(model.locationPermissionRequest(), false) }
        compose.waitUntil(10000) { model.state.value.message?.contains("nepovolili") == true }
        assertNull(model.state.value.draft.pickup)
        shot("23-gps-denied")
        model.viewModelScope.cancel()
    }

    @Test fun mapModeIsOfferedOnlyWithConfiguredMapAndManualCorrectionStaysLocal() {
        open(map = FakeMapProvider())
        compose.onNodeWithText("Vybrať na mape").performClick(); compose.waitForIdle()
        shot("30-map-mode")
        compose.onNodeWithText("Test mapa: potvrdiť bod").scrollToVisible().performClick(); compose.waitForIdle()
        compose.onNodeWithText("Potvrdiť miesto nástupu").scrollToVisible().performClick(); compose.waitForIdle()
        assertNotNull(model.state.value.draft.pickup)
        shot("31-after-manual-correction")
        model.viewModelScope.cancel()
    }
}
