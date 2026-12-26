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
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import eu.taxido.customer.feature.rideoptions.*
import eu.taxido.customer.feature.route.VehicleCategory
import java.math.BigDecimal
import java.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Assertion-only checks of the production vehicle panel (typed state in, callbacks out; no API, no screenshots). */
class VehicleSelectionDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val now = Instant.parse("2026-12-21T10:00:00Z")
    private val dark = mutableStateOf(false)
    private val font = mutableFloatStateOf(1f)
    private val model = mutableStateOf(RideOfferModel())
    private val selected = mutableListOf<VehicleCategory>()
    private val actions = mutableListOf<VehicleAction>()

    private fun estimate() = RideOptionsEstimate(now, now.plusSeconds(90),
        RideRouteSummary(BigDecimal("12000"), BigDecimal("900"), "google_routes", null, null),
        VehicleCategory.entries.map { c ->
            when (c) {
                VehicleCategory.FIRST_CLASS -> RideOptionEstimate(c, null, null, RideAvailability.UNPRICED)
                else -> RideOptionEstimate(c, BigDecimal(8 + c.ordinal * 2), "EUR", RideAvailability.AVAILABILITY_UNKNOWN)
            }
        })
    private fun ready(selectedCategory: VehicleCategory? = null) {
        var m = RideOfferModel().routeChanged(1).estimateRequested(1).estimateLoaded(1, RideEstimateSnapshot(estimate()))
        if (selectedCategory != null) m = m.select(selectedCategory)
        model.value = m
    }
    @Composable private fun Host() = CompositionLocalProvider(LocalDensity provides Density(1f, font.floatValue)) {
        Box(Modifier.requiredSize(if (font.floatValue >= 2f) 320.dp else 412.dp, 640.dp)) {
            TaxidoDesignTheme(dark.value) {
                Surface { Column(Modifier.verticalScroll(rememberScrollState())) { // the production host (route screen) owns the vertical scroll
                    VehicleSelectionPanel(model.value.presentation(now.plusSeconds(1)), { selected += it }, { actions += it }, {}) } }
            }
        }
    }

    @Test fun fourCategoriesShowCustomerNamesServerPricesAndTheContextualAction() {
        ready(VehicleCategory.ECONOMY); compose.setContent { Host() }
        for (name in listOf("Economy", "Business", "First Class", "XXL")) compose.onNodeWithText(name).assertIsDisplayed()
        compose.onNodeWithText("Vybrať Economy").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("Vybrať Economy").performClick()
        assertEquals(listOf(VehicleAction.REQUEST_OFFER), actions)
    }

    @Test fun loadingShowsOnlyPlaceholdersWithTheHeightOfTheFourCards() {
        val all = RideOptionsEstimate(now, now.plusSeconds(90), estimate().route,
            VehicleCategory.entries.map { RideOptionEstimate(it, BigDecimal(8 + it.ordinal * 2), "EUR", RideAvailability.AVAILABILITY_UNKNOWN) })
        val loading = RideOfferModel().routeChanged(1).estimateRequested(1)
        model.value = loading
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, font.floatValue)) { TaxidoDesignTheme(false) {
            Column(Modifier.requiredWidth(600.dp).verticalScroll(rememberScrollState())) {
                VehicleSelectionPanel(model.value.presentation(now.plusSeconds(1)), {}, {}, {}, scrollRows = false)
            }
        } } }
        for (scale in listOf(1f, 2f)) {
            compose.runOnIdle { font.floatValue = scale; model.value = loading }
            val skeleton = compose.onNodeWithContentDescription("Načítavame ceny…").getUnclippedBoundsInRoot()
            compose.onNodeWithText("Načítavame ceny…").assertDoesNotExist()
            compose.onNodeWithText("Vyberte kategóriu vozidla").assertIsNotEnabled()
            compose.runOnIdle { model.value = loading.estimateLoaded(1, RideEstimateSnapshot(all)) }
            val first = compose.onNodeWithText("Economy").getUnclippedBoundsInRoot()
            val last = compose.onNodeWithText("XXL").getUnclippedBoundsInRoot()
            assertEquals("font $scale", first.top.value, skeleton.top.value, 1f)
            assertEquals("font $scale", last.bottom.value, skeleton.bottom.value, 2f)
        }
    }

    @Test fun selectingAPricedCategoryReportsItAndAnUnpricedOneIsNotSelectable() {
        ready(); compose.setContent { Host() }
        compose.onNodeWithText("Business").performClick()
        compose.onNodeWithText("First Class").performClick()
        assertEquals(listOf(VehicleCategory.BUSINESS), selected)
    }

    @Test fun anOldEstimateKeepsItsPricesAndHasNoRefreshOrValidity() {
        ready(VehicleCategory.ECONOMY)
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
            Box(Modifier.requiredSize(412.dp, 640.dp)) { TaxidoDesignTheme(false) { Surface {
                VehicleSelectionPanel(model.value.presentation(now.plusSeconds(1800)), {}, { actions += it }, {})
            } } } } }
        compose.onNodeWithText("Obnoviť", substring = true).assertDoesNotExist()
        compose.onNodeWithText("latí do", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Vybrať Economy").assertIsDisplayed().performClick()
        assertEquals(listOf(VehicleAction.REQUEST_OFFER), actions)
    }

    @Test fun aHeldOfferContinuesToCheckoutAndStillAllowsAnotherCategory() {
        ready(VehicleCategory.ECONOMY)
        val held = model.value.offerAcquired(1, AuthoritativeOffer(java.util.UUID.randomUUID(), VehicleCategory.ECONOMY, BigDecimal(8), now.plusSeconds(60)), now)
        var changes = 0
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
            Box(Modifier.requiredSize(412.dp, 640.dp)) { TaxidoDesignTheme(false) { Surface { Column(Modifier.verticalScroll(rememberScrollState())) {
                VehicleSelectionPanel(held.presentation(now.plusSeconds(1)), {}, { actions += it }, { changes++ })
            } } } } } }
        compose.onNodeWithText("Zmeniť kategóriu").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, changes); assertTrue(actions.isEmpty())
        compose.onNodeWithText("Pokračovať").performScrollTo().performClick()
        assertEquals(listOf(VehicleAction.CONTINUE), actions)
    }

    @Test fun darkThemeAndTwoHundredPercentFontKeepEveryActionReachableByScrolling() {
        dark.value = true; font.floatValue = 2f
        ready(VehicleCategory.ECONOMY); compose.setContent { Host() }
        compose.onNodeWithText("Vybrať Economy").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("XXL").performScrollTo().assertIsDisplayed()
    }
}
