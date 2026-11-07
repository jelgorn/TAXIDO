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
        var ui by mutableStateOf(DriverUiState(DriverPage.ONLINE,feedback="pending",busy="Overujeme stav jazdy…"))
        var recoveries=0;var profiles=0;var gps=0;var writes=0
        compose.setContent {DriverScreen(ui,DriverActions(retry={recoveries++},navigate={profiles++},gps={gps++},presence={writes++}))}
        compose.onNodeWithText("Overiť pôvodný príkaz").performClick()
        assertEquals(1,recoveries);assertEquals(0,writes)
        compose.runOnIdle {ui=DriverUiState(DriverPage.OFFLINE,inlineError="Účet je pozastavený.")}
        compose.onNodeWithText("Môj profil").performClick()
        assertEquals(1,profiles);assertEquals(0,gps);assertEquals(0,writes)
        compose.onNodeWithText("Prejsť online").assertIsNotEnabled()
    }
    @Test fun profileSettingsUseTheExistingServiceAndStopRemainsAvailableWhenStateIsStale() {
        var settings by mutableStateOf(false);var starts=0;var stops=0
        compose.setContent {
            if(settings) DriverSettingsScreen(DriverState(busy=true),LocationState(),ShiftState(ShiftStatus.RUNNING),false,false,true,
                {starts++},{stops++},{settings=false},{})
            else DriverScreen(DriverUiState(DriverPage.PROFILE),DriverActions(settings={settings=true}))
        }
        compose.onNodeWithText("Poloha a upozornenia").performScrollTo().performClick()
        compose.onNodeWithText("Zastaviť zdieľanie").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1,stops);assertEquals(0,starts)
        compose.onNodeWithContentDescription("Späť").performScrollTo().performClick()
        compose.onNodeWithText("Môj profil").assertExists()
    }
}
