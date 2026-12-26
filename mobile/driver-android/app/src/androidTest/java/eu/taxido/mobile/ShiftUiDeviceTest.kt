package eu.taxido.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.settings.*
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ShiftUiDeviceTest {
    @get:Rule val compose=createComposeRule()
    @Test fun thereIsNoManualSharingSwitchEvenWhileTheStateIsStale() {
        compose.setContent {CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density,2f)) {
            TaxidoTheme {DriverSettingsScreen(DriverState(busy=true),LocationState(),ShiftState(ShiftStatus.RUNNING),false,{},{})}
        }}
        compose.onNodeWithText("Polohu zapne prechod ONLINE", substring = true).performScrollTo().assertIsDisplayed()
        for (label in listOf("Zastaviť zdieľanie", "Zastaviť GPS službu", "Začať ONLINE službu", "Nastaviť presnú polohu"))
            compose.onNodeWithText(label).assertDoesNotExist()
    }

    @Test fun automaticRideHidesAvailabilityAndStopButKeepsAndroidPermissionControl() {
        val driver = UUID.randomUUID()
        val now = Instant.parse("2026-12-05T05:00:00Z")
        var state by mutableStateOf(DriverState(fresh = true,
            profile = DriverView(driver, UUID.randomUUID(), Approval.APPROVED, true, now, now, now)))
        var automatic by mutableStateOf(false)
        var offline = 0
        var permissionSettings = 0
        compose.setContent {
            TaxidoTheme {
                DriverSettingsScreen(state, LocationState(), ShiftState(ShiftStatus.RUNNING), false,
                    {}, {}, onOffline = { offline++ },
                    onLocationSettings = if (automatic) ({ permissionSettings++ }) else null)
            }
        }
        compose.onNodeWithText("Prejsť OFFLINE").performScrollTo().assertIsEnabled()
        for (phase in listOf("ASSIGNED", "ARRIVED", "IN_PROGRESS")) {
            compose.runOnIdle {
                state = state.copy(active = ActiveBooking(UUID.randomUUID(), phase, null, null, driver, UUID.randomUUID()))
            }
            compose.onNodeWithText("Prejsť OFFLINE").assertDoesNotExist()
            compose.onNodeWithText("Zastaviť zdieľanie").assertDoesNotExist()
        }
        compose.runOnIdle { automatic = true }
        compose.onNodeWithText("Prejsť OFFLINE").assertDoesNotExist()
        compose.onNodeWithText("Zastaviť zdieľanie so zákazníkom").assertDoesNotExist()
        compose.onNodeWithText("Zastaviť GPS službu").assertDoesNotExist()
        compose.onNodeWithText("Povolenia aplikácie v Androide").performScrollTo().performClick()
        assertEquals(1, permissionSettings)
        compose.runOnIdle { state = state.copy(active = null) }
        compose.onNodeWithText("Zastaviť GPS službu").assertDoesNotExist()
        compose.onNodeWithText("Prejsť OFFLINE").performScrollTo().performClick()
        assertEquals(1, offline)
    }

}
