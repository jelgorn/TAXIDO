package eu.taxido.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.ui.TaxidoTheme
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.settings.DriverSettingsScreen
import java.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RideSharingUiDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val time = Instant.parse("2026-11-02T12:00:00Z")

    @Test fun expandedRideHasNoSharingCardAndManualControlsRemainUsable() {
        var starts = 0
        compose.setContent { TaxidoTheme {
            DriverScreen(DriverUiState(DriverPage.ARRIVED, enabled = true), DriverActions(start = { starts++ }))
        } }
        compose.onNodeWithText("Podrobnosti").performClick()
        compose.onNodeWithText("Zdieľanie polohy počas jazdy").assertDoesNotExist()
        compose.onNodeWithText("Zdieľať polohu počas jazdy").assertDoesNotExist()
        compose.onNodeWithTag("ride-sharing").assertDoesNotExist()
        compose.onNodeWithText("Začať jazdu").assertIsEnabled().performTouchInput { click() }
        assertEquals(0, starts)
        compose.confirmStart()
        assertEquals(1, starts)
    }

    @Test fun settingsRetainStopAndOnlyShowServerConfirmedReceipt() {
        var stops = 0
        var service by mutableStateOf(ShiftState(ShiftStatus.NETWORK, "Serverový stav nie je overený."))
        var tracking by mutableStateOf(RideTrackingState(true, LocationStatus.NETWORK))
        compose.setContent { TaxidoTheme {
            DriverSettingsScreen(DriverState(fresh = false, busy = true), LocationState(), service,
                true, false, true, { fail("No automatic restart") }, { stops++ }, {}, {}, tracking = tracking)
        } }
        compose.onNodeWithText("Server prijal polohu:", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Serverový stav nie je overený.").assertExists()
        compose.onNodeWithText("Zastaviť zdieľanie").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, stops)
        compose.runOnIdle {
            service = ShiftState(ShiftStatus.RUNNING)
            tracking = RideTrackingState(true, LocationStatus.CONFIRMED, RideLocationReceipt(time, time, time.plusSeconds(45)))
        }
        compose.onNodeWithText("Server prijal polohu:", substring = true).assertExists()
        compose.runOnIdle { service = ShiftState(); tracking = RideTrackingState() }
        compose.onNodeWithText("Server prijal polohu:", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Začať ONLINE službu").performScrollTo().assertIsNotEnabled()
    }
}
