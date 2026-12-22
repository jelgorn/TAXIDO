package eu.taxido.customer

import android.view.View
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.maps.MapsInitializer
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.maps.GoogleCustomerMapAdapter
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import eu.taxido.customer.feature.quote.QuoteRepository
import eu.taxido.customer.feature.rideoptions.*
import eu.taxido.customer.feature.route.*
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** The real map view of a synthetic build (no key, so no tiles or requests) under the production route sheet. */
class RouteMapSheetDeviceTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var model: RouteViewModel
    private lateinit var host: View
    private val estimates = CompletableDeferred<Unit>()

    private fun open(step: Int) {
        val auth = AuthRepository(RouteDeviceApi(), RouteTestStore())
        runBlocking { auth.login("synthetic@example.test", "synthetic-password") }
        val transport = object : RideOptionsTransport {
            override suspend fun rideOptions(body: String): String {
                estimates.await()
                val now = Instant.now()
                val categories = VehicleCategory.entries.joinToString { """{"category":"$it","grossTotal":${12 + it.ordinal}.40,"currency":"EUR","availability":"AVAILABILITY_UNKNOWN"}""" }
                return """{"calculatedAt":"$now","expiresAt":"${now.plusSeconds(90)}","route":{"distanceMeters":12000,"durationSeconds":900,"provider":"google_routes","encodedPolyline":null},"categories":[$categories],"acceptanceGuaranteed":false}"""
            }
        }
        model = RouteViewModel(auth, QuoteRepository(auth), DeviceFakePlacesProvider(), DeviceFakeLocationProvider(), RideOptionsClient(transport))
        compose.setContent {
            val view = LocalView.current
            SideEffect { host = view }
            TaxidoDesignTheme(false) {
                Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) { RouteScreen(model, GoogleCustomerMapAdapter(true), book = {}) {} }
            }
        }
        compose.waitUntil(10_000) { model.state.value.epoch == model.session.value.epoch }
        compose.runOnIdle { model.point(syntheticPoint()); model.target("dropoff"); model.point(syntheticPoint("48.2", "17.2")); model.step(step) }
        compose.waitForIdle()
    }
    @After fun close() { if (::model.isInitialized) model.viewModelScope.cancel() }

    /** An emulator image without Google Play services draws no map, so there is no logo to check. */
    private val mapsAvailable = MapsInitializer.initialize(InstrumentationRegistry.getInstrumentation().targetContext) == ConnectionResult.SUCCESS

    private fun assertLogoAboveTheSheet(state: String, handle: String) {
        if (!mapsAvailable) return
        compose.onNodeWithContentDescription(handle).assertExists()
        val top = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle)).getBoundsInRoot().top.let { with(compose.density) { it.toPx() } }
        compose.waitUntil(10_000) { compose.runOnIdle { logo()?.height ?: 0 } > 0 }
        compose.waitForIdle()
        val (logoTop, logoBottom) = compose.runOnIdle {
            val at = IntArray(2).also { requireNotNull(logo()).getLocationInWindow(it) }
            val root = IntArray(2).also(host::getLocationInWindow)
            at[1] - root[1] to at[1] - root[1] + requireNotNull(logo()).height
        }
        val bar = compose.onNodeWithContentDescription("Späť na úvod").fetchSemanticsNode().boundsInRoot.bottom
        assertTrue("$state: logo $logoTop..$logoBottom must be between the bar $bar and the sheet $top", logoTop >= bar && logoBottom <= top)
    }
    /** Tag the Maps SDK gives its logo. */
    private fun logo(): View? = host.rootView.findViewWithTag("GoogleWatermark")

    @Test fun googleLogoStaysVisibleWithTheRouteSheetCollapsedAndExpanded() {
        assumeTrue("Google Play services required", mapsAvailable)
        open(3)
        assertLogoAboveTheSheet("collapsed", "Rozbaliť panel trasy")
        compose.onNodeWithContentDescription("Rozbaliť panel trasy").performClick(); compose.waitForIdle()
        assertLogoAboveTheSheet("expanded", "Zbaliť panel trasy")
        compose.onNodeWithContentDescription("Zbaliť panel trasy").performClick(); compose.waitForIdle()
        assertLogoAboveTheSheet("collapsed again", "Rozbaliť panel trasy")
    }

    @Test fun allFourVehiclesFitAboveTheFooterNextToTheLogo() {
        open(2)
        assertLogoAboveTheSheet("loading", "Rozbaliť panel trasy")
        estimates.complete(Unit)
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Vybrať Comfort").fetchSemanticsNodes().isNotEmpty() }
        for (category in VehicleCategory.entries) {
            val name = category.displayName()
            compose.onNode(hasText(name) and isSelectable()).scrollToVisible().performClick(); compose.waitForIdle()
            val footer = compose.onNodeWithText("Vybrať $name").getUnclippedBoundsInRoot().top
            for (row in VehicleCategory.entries) {
                val card = compose.onNode(hasText(row.displayName()) and isSelectable())
                // A phone of 1080x2400 at 420 dpi shows all four at once; a shorter window scrolls the last one clear of the footer.
                if (host.resources.configuration.screenHeightDp < 900) card.performScrollTo()
                card.assertIsDisplayed()
                val bottom = card.getUnclippedBoundsInRoot().bottom
                assertTrue("${row.displayName()} $bottom under the footer $footer", bottom <= footer)
            }
            assertLogoAboveTheSheet("selected $name", "Rozbaliť panel trasy")
        }
        compose.onNodeWithContentDescription("Rozbaliť panel trasy").scrollToVisible().performClick(); compose.waitForIdle()
        assertLogoAboveTheSheet("expanded", "Zbaliť panel trasy")
    }
}