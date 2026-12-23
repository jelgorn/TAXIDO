package eu.taxido.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.ui.TaxidoTheme
import eu.taxido.mobile.feature.driver.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Production pill and screen with synthetic state; no server and no map provider. */
class DriverPillDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun pillStaysUsableAndNeverCoversTheMainActionAtEverySize() {
        var width by mutableIntStateOf(320); var height by mutableIntStateOf(568); var font by mutableFloatStateOf(1f)
        var changes = 0
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, font)) { TaxidoTheme {
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                DriverScreenWithNavigation(DriverUiState(DriverPage.OFFLINE, enabled = true), DriverActions(presence = { changes++ }))
            }
        } } }
        for ((w, h) in listOf(320 to 568, 360 to 640, 393 to 792, 430 to 900, 640 to 360)) for (scale in listOf(1f, 2f)) {
            compose.runOnIdle { width = w; height = h; font = scale }
            for (label in listOf("Jazdiť", "História", "Zárobky", "Účet"))
                compose.driverTab(label).assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            val action = compose.onNodeWithTag("driver-availability-action").assertIsDisplayed()
            val pill = compose.onNodeWithTag("driver-navigation").fetchSemanticsNode().boundsInRoot
            assertTrue("$w x $h @ $scale", action.fetchSemanticsNode().boundsInRoot.bottom <= pill.top)
            action.performClick()
        }
        assertEquals(10, changes)
    }

    @Test fun lastContentOfEverySectionScrollsClearOfThePill() {
        var page by mutableStateOf(DriverPage.HISTORY); var height by mutableIntStateOf(640); var font by mutableFloatStateOf(1f)
        val emptyHistory = DriverHistoryState(page = DriverHistoryPage(emptyList(), 0, 10, false))
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, font)) { TaxidoTheme {
            Box(Modifier.requiredSize(360.dp, height.dp)) {
                DriverNavigationHost(if (page == DriverPage.HISTORY) DriverDestination.HISTORY else DriverDestination.PROFILE, true, {},
                    Modifier.consumeWindowInsets(WindowInsets.safeDrawing)) { inset ->
                    DriverScreen(DriverUiState(page), DriverActions(), bottomInset = inset,
                        history = { DriverHistoryScreen(emptyHistory, {}, {}, {}, {}, {}, inset) })
                }
            }
        } } }
        for ((shown, label) in listOf(DriverPage.HISTORY to "Začať jazdiť", DriverPage.PROFILE to "Odhlásiť sa"))
            for (h in listOf(640, 360)) for (scale in listOf(1f, 2f)) {
                compose.runOnIdle { page = shown; height = h; font = scale }
                compose.waitForIdle()
                compose.onNode(hasScrollAction()).performTouchInput { repeat(8) { swipeUp() } }
                val last = compose.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val pill = compose.onNodeWithTag("driver-navigation").fetchSemanticsNode().boundsInRoot
                assertTrue("$shown $h @ $scale", last.bottom <= pill.top)
            }
    }

    @Test fun mapIsCreatedOnceAcrossSectionsAndAnOffer() {
        var ui by mutableStateOf(DriverUiState(DriverPage.OFFLINE, enabled = true))
        var created = 0; var disposed = 0
        compose.setContent { TaxidoTheme {
            DriverScreen(ui, DriverActions(), map = { modifier, _, _ ->
                DisposableEffect(Unit) { created++; onDispose { disposed++ } }
                Box(modifier.testTag("test-map"))
            })
        } }
        for (page in listOf(DriverPage.HISTORY, DriverPage.EARNINGS, DriverPage.PROFILE, DriverPage.VEHICLE, DriverPage.OFFLINE, DriverPage.OFFER)) {
            compose.runOnIdle { ui = ui.copy(page = page) }
            compose.onNodeWithText("Ste offline").run { if (page == DriverPage.OFFLINE) assertIsDisplayed() else assertDoesNotExist() }
            compose.runOnIdle { assertEquals(1, created); assertEquals(0, disposed) }
        }
        compose.onNodeWithText("Nová ponuka jazdy").assertIsDisplayed()
        compose.onNodeWithText("Moje vozidlo").assertDoesNotExist()
    }
}
