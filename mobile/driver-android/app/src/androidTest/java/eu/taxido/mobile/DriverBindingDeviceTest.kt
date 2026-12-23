package eu.taxido.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.login.*
import eu.taxido.mobile.feature.session.*
import eu.taxido.mobile.feature.settings.*
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.feature.driver.DriverState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DriverBindingDeviceTest {
    @get:Rule val compose=createComposeRule()
    @Test fun uncertaintyAndApprovalHaveDifferentGuardedActions() {
        var ui by mutableStateOf(DriverUiState(DriverPage.ONLINE, busy = "Overujeme stav jazdy…",
            homeReadinessIssue = HomeReadinessIssue("Poslednú zmenu sa zatiaľ nepodarilo potvrdiť. Zostáva uložená, overte jej výsledok.", ReadinessAction.RECOVERY)))
        var recoveries=0;var profiles=0;var gps=0;var writes=0
        compose.setContent {DriverScreen(ui,DriverActions(retry={recoveries++},navigate={profiles++},gps={gps++},presence={writes++}))}
        // While the outcome is still being read the action stays visible, but it is not tappable.
        compose.onNodeWithText("Overiť poslednú zmenu").assertIsDisplayed().assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(0, recoveries); assertEquals(0, writes); ui = ui.copy(busy = "") }
        compose.onNodeWithText("Overiť poslednú zmenu").assertIsEnabled().performClick()
        assertEquals(1,recoveries);assertEquals(0,writes)
        compose.runOnIdle { ui = DriverUiState(DriverPage.OFFLINE,
            homeReadinessIssue = HomeReadinessIssue("Účet je pozastavený.", ReadinessAction.PROFILE)) }
        compose.onNodeWithText("Môj profil").performClick()
        assertEquals(1,profiles);assertEquals(0,gps);assertEquals(0,writes)
        compose.onNodeWithText("Prejsť online").assertDoesNotExist()
    }
    @Test fun profileSettingsUseTheExistingServiceAndStopRemainsAvailableWhenStateIsStale() {
        var settings by mutableStateOf(false);var starts=0;var stops=0;var permissions=0
        compose.setContent {
            if(settings) DriverSettingsScreen(DriverState(busy=true),LocationState(),ShiftState(ShiftStatus.RUNNING),false,false,true,
                {starts++},{stops++},{settings=false},{})
            else DriverScreen(DriverUiState(DriverPage.PROFILE),DriverActions(settings={settings=true}, permissions={permissions++}))
        }
        compose.onNodeWithText("Oprávnenia aplikácie v Androide").performScrollTo().performClick()
        assertEquals(1, permissions)
        assertEquals(0, starts)
        compose.onNodeWithText("Poloha a upozornenia").performScrollTo().performClick()
        compose.onNodeWithText("Zastaviť zdieľanie").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1,stops);assertEquals(0,starts)
        compose.onNodeWithContentDescription("Späť").performScrollTo().performClick()
        compose.onNodeWithText("Môj účet").assertExists()
    }
}
