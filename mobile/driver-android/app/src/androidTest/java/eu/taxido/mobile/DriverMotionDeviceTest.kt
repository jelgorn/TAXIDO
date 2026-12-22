package eu.taxido.mobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.session.SessionStatusScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DriverMotionDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun dialogScrimBlocksTouchesAndButtonsStayUsable() {
        var below = 0; var confirmed = 0
        compose.setContent { TaxidoTheme { Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().testTag("below").clickable { below++ })
            DriverDialog("Titulok", "Správa", "Potvrdiť", { confirmed++ }, {})
        } } }
        compose.onNodeWithTag("below").performTouchInput { click(Offset(centerX, 4f)) }
        compose.onNodeWithText("Správa").performTouchInput { click() }
        assertEquals(0, below)
        compose.onNodeWithText("Potvrdiť").performClick()
        assertEquals(1, confirmed)
    }

    @Test fun returningThumbNeverCompletesAnUnfinishedGesture() {
        var calls = 0
        compose.setContent { TaxidoTheme { DriverSlideConfirmation("Začať jazdu", { calls++ }, Modifier.testTag("slider")) } }
        val slider = compose.onNodeWithTag("slider")
        compose.mainClock.autoAdvance = false
        slider.performTouchInput { swipe(Offset(10f, centerY), Offset(right - 2f, centerY)) }
        assertEquals(1, calls)
        slider.performTouchInput { swipe(Offset(10f, centerY), center) }
        assertEquals(1, calls)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        slider.performTouchInput { swipe(Offset(10f, centerY), Offset(right - 2f, centerY)) }
        assertEquals(2, calls)
    }

    @Test fun snackbarReportsDismissalOnceAfterItLeaves() {
        var dismissed = 0
        compose.setContent { TaxidoTheme { DriverSnackbar("Ponuka vypršala") { dismissed++ } } }
        compose.onNodeWithText("Ponuka vypršala").assertIsDisplayed()
        assertEquals(0, dismissed)
        compose.waitUntil(60_000) { dismissed == 1 }
        compose.onNodeWithText("Ponuka vypršala").assertDoesNotExist()
    }

    @Test fun sessionStatusActionsStayReachableWithLargeText() {
        var secondary = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                TaxidoTheme { Box(Modifier.size(320.dp, 240.dp)) {
                    SessionStatusScreen("Odhlásenie nie je potvrdené", "Chránený obsah zostáva skrytý.",
                        "Zopakovať odhlásenie", {}, "Vymazať iba lokálne prihlásenie", { secondary++ })
                } }
            }
        }
        compose.onNodeWithText("Vymazať iba lokálne prihlásenie").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, secondary)
    }

    @Test fun fieldErrorIsPrintedOnlyWhenRequested() {
        var show by mutableStateOf(false)
        compose.setContent { TaxidoTheme { DriverTextField("E-mail", "x", {}, error = "Zadajte platný e-mail.", showError = show) } }
        compose.onNodeWithText("Zadajte platný e-mail.").assertDoesNotExist()
        compose.runOnIdle { show = true }
        compose.onNodeWithText("Zadajte platný e-mail.").assertIsDisplayed()
    }
}
