package eu.taxido.mobile

import android.graphics.Bitmap
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.OfferPage
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DriverOffersUiDeviceTest {
    @get:Rule val compose=createComposeRule()
    @Test fun bothDecisionsTakeOneTapAndBackNeverSubmits() {
        val ready = DriverUiState(DriverPage.OFFER, enabled = true)
        var ui by mutableStateOf(ready)
        val submissions = mutableListOf<String>()
        fun submit(choice: String) {
            submissions.add(choice)
            ui = ui.copy(busy = "Overujeme stav jazdy…", enabled = false)
        }
        compose.setContent { TaxidoTheme { DriverScreen(ui, DriverActions(
            accept = { submit("accept") }, decline = { submit("decline") })) } }
        androidx.test.espresso.Espresso.pressBack()
        assertTrue(submissions.isEmpty())
        for (label in listOf("Prijať jazdu", "Odmietnuť")) {
            compose.runOnIdle { ui = ready }
            compose.onNodeWithText(label).assertIsEnabled().performClick()
            compose.onNodeWithText("Potvrdiť").assertDoesNotExist()
            compose.onNodeWithText("Overujeme stav jazdy…").assertIsNotEnabled()
            compose.onNodeWithText("Odmietnuť").assertIsNotEnabled()
        }
        assertEquals(listOf("accept", "decline"), submissions)
    }
    @Test fun serverBlockedOfferCannotAcceptEvenWhenTheClockShowsTime() {
        var calls=0
        compose.setContent {TaxidoTheme {DriverScreen(DriverUiState(DriverPage.OFFER,enabled=false,seconds=15),DriverActions(accept={calls++},decline={calls++}))}}
        compose.onNodeWithText("Prijať jazdu").assertIsNotEnabled();compose.onNodeWithText("Odmietnuť").assertIsNotEnabled()
        compose.onNodeWithText("Zostávajúci čas · 15 s").assertIsDisplayed();assertEquals(0,calls)
    }

    @Test fun offerListShowsSkeletonFirstAndPullsOnlyWithoutACommand() {
        var state by mutableStateOf(DriverState(refreshing = true))
        var refreshed = 0
        compose.setContent { TaxidoTheme {
            DriverOfferList(state, java.time.Instant.now(), 0L, {}, { refreshed++ }, {}, open = {})
        } }
        fun pull() = compose.onNodeWithTag("offer-list").performTouchInput { swipeDown() }
        compose.onNodeWithContentDescription("Overujeme ponuky…").assertIsDisplayed()
        compose.runOnIdle { state = DriverState(fresh = true, offers = OfferPage(emptyList(), 0, 20, false)) }
        compose.onNodeWithContentDescription("Overujeme ponuky…").assertDoesNotExist()
        pull()
        compose.runOnIdle { assertEquals(1, refreshed); state = state.copy(busy = true) }
        pull()
        compose.runOnIdle { assertEquals(1, refreshed) }
    }

    @Test fun estimateFallbackLoadingAndExpiry() {
        val standard = DriverUiState(DriverPage.OFFER, enabled = true, seconds = 12, tripMetric = "Približne 8 min · 3 km")
        var ui by mutableStateOf(standard)
        compose.setContent { TaxidoTheme { DriverScreen(ui, DriverActions(), Modifier.safeDrawingPadding()) } }
        compose.onNodeWithText("Približne 8 min · 3 km").assertIsDisplayed()
        compose.onNodeWithText("Cena jazdy nie je dostupná").assertIsDisplayed()
        captureOffer("standard")
        compose.runOnIdle { ui = standard.copy(tripMetric = null) }
        // Only the trip says so; the pickup row shows its area and never a time or distance.
        compose.onAllNodesWithText("Čas a vzdialenosť nie sú dostupné").assertCountEquals(1)
        captureOffer("missing")
        compose.runOnIdle { ui = standard.copy(busy = "Overujeme stav jazdy…", enabled = false) }
        compose.onNodeWithText("Overujeme stav jazdy…").assertIsNotEnabled()
        captureOffer("loading")
        compose.runOnIdle {
            ui = standard.copy(seconds = 0, enabled = false, tripMetric = null,
                feedback = "expired", feedbackMessage = "Čas na prijatie ponuky uplynul.")
        }
        compose.onNodeWithText("Čas na prijatie ponuky uplynul.").assertIsDisplayed()
        compose.onNodeWithText("Prijať jazdu").assertIsNotEnabled()
        compose.onNodeWithText("Odmietnuť").assertIsNotEnabled()
        captureOffer("expired")
    }

    private fun captureOffer(state: String) {
        if (InstrumentationRegistry.getArguments().getString("captureOffer04") != "true") return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = compose.onNodeWithTag("incoming-offer-sheet").captureToImage().asAndroidBitmap()
        File(context.noBackupFilesDir, "driver-offer-04-$state.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun permissionAndRecoveryAreExplicitAndNeitherCanSubmitAcceptance() {
        var ui by mutableStateOf(DriverUiState(DriverPage.OFFER, enabled = true, seconds = 12,
            offerLocationReady = false, offerLocationAction = "Povoliť presnú polohu"))
        var recovery = 0
        var accepted = 0
        compose.setContent {
            TaxidoTheme {
                DriverScreen(ui, DriverActions(accept = { accepted++ }, gps = { recovery++ }))
            }
        }
        compose.onNodeWithText("Prijať jazdu").assertIsNotEnabled()
        compose.onNodeWithText("Povoliť presnú polohu").performClick()
        compose.runOnIdle {
            assertEquals(1, recovery)
            ui = ui.copy(offerLocationAction = null, offerLocationMessage = "Obnovujeme vašu polohu")
        }
        compose.onNodeWithText("Obnovujeme vašu polohu").assertIsDisplayed()
        compose.onNodeWithText("Prijať jazdu").assertIsNotEnabled()
        compose.runOnIdle { ui = ui.copy(offerLocationAction = "Obnoviť polohu", offerLocationMessage = "Aktuálna poloha zatiaľ nie je potvrdená.") }
        compose.onNodeWithText("Obnoviť polohu").performClick()
        compose.runOnIdle {
            assertEquals(2, recovery)
            ui = ui.copy(offerLocationReady = true, offerLocationAction = null, offerLocationMessage = null)
            assertEquals(0, accepted)
        }
        compose.onNodeWithText("Prijať jazdu").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, accepted) }
    }
}
