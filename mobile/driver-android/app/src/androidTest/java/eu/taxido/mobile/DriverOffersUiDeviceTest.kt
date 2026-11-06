package eu.taxido.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DriverOffersUiDeviceTest {
    @get:Rule val compose=createComposeRule()
    @Test fun bothDecisionsRequireConfirmationAndBackNeverSubmits() {
        var ui by mutableStateOf(DriverUiState(DriverPage.OFFER,enabled=true));var submissions=0
        compose.setContent {TaxidoTheme {DriverScreen(ui,DriverActions(
            accept={ui=ui.copy(confirmation="Prijať jazdu?")},decline={ui=ui.copy(confirmation="Odmietnuť ponuku?")},
            confirm={submissions++;ui=ui.copy(busy="Overujeme stav jazdy…",enabled=false,confirmation=null)},cancel={ui=ui.copy(confirmation=null)}))}}
        for((label,title) in listOf("Prijať jazdu" to "Prijať jazdu?","Odmietnuť" to "Odmietnuť ponuku?")) {
            compose.runOnIdle {ui=DriverUiState(DriverPage.OFFER,enabled=true)}
            val before=submissions
            compose.onNodeWithText(label).performClick();compose.onNodeWithText(title).assertIsDisplayed()
            androidx.test.espresso.Espresso.pressBack();assertEquals(before,submissions)
            compose.onNodeWithText(label).performClick();compose.onNodeWithText("Potvrdiť").performTouchInput {doubleClick()}
            assertEquals(before+1,submissions);compose.onNodeWithText("Nová ponuka jazdy").assertIsDisplayed()
            compose.onNodeWithText("Overujeme stav jazdy…").assertIsNotEnabled()
        }
        assertEquals(2,submissions)
    }
    @Test fun serverBlockedOfferCannotAcceptEvenWhenTheClockShowsTime() {
        var calls=0
        compose.setContent {TaxidoTheme {DriverScreen(DriverUiState(DriverPage.OFFER,enabled=false,seconds=15),DriverActions(accept={calls++},decline={calls++}))}}
        compose.onNodeWithText("Prijať jazdu").assertIsNotEnabled();compose.onNodeWithText("Odmietnuť").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Zostáva 15 sekúnd").assertExists();assertEquals(0,calls)
    }
}
