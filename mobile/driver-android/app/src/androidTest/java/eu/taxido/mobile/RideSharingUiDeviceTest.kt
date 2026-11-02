package eu.taxido.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.ui.design.TaxidoDesignTheme
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.ride.RideSharingPanel
import eu.taxido.mobile.feature.ride.ActiveRide
import eu.taxido.mobile.feature.ride.RideStatus
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RideSharingUiDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val id = UUID.randomUUID()
    private val time = Instant.parse("2026-11-02T12:00:00Z")
    private val state = DriverState(section = DriverSection.ACTIVE, fresh = true, rideFresh = true,
        profile = DriverView(id, id, Approval.APPROVED, false, time, time, time),
        ride = ActiveRide(id, RideStatus.ASSIGNED, null, null, id, id, emptyList()))

    @Test fun explicitStartPermissionPendingStopAndUnavailableReceipt() {
        var starts = 0; var stops = 0
        var pending by mutableStateOf(false)
        var service by mutableStateOf(ShiftState())
        var tracking by mutableStateOf(RideTrackingState())
        compose.setContent { TaxidoDesignTheme {
            RideSharingPanel(state, service, tracking, pending, false, { starts++; pending = true }, { stops++; pending = false })
        } }
        compose.runOnIdle { assertEquals(0, starts) }
        compose.onNodeWithText("Chýba oprávnenie na polohu. Povoľte ho a potom znovu stlačte Zdieľať.").assertExists()
        compose.onNodeWithTag("ride-sharing-start").performClick()
        compose.runOnIdle { assertEquals(1, starts) }
        compose.onNodeWithTag("ride-sharing-start").assertDoesNotExist()
        compose.onNodeWithTag("ride-sharing-stop").performClick()
        compose.runOnIdle { assertEquals(1, stops); service = ShiftState(ShiftStatus.RUNNING); tracking = RideTrackingState(true, LocationStatus.SEARCHING) }
        compose.onNodeWithTag("ride-sharing-stop").assertIsEnabled()
        compose.runOnIdle { tracking = RideTrackingState(true, LocationStatus.CONFIRMED, RideLocationReceipt(time, time, time.plusSeconds(45))) }
        compose.onNodeWithText("Server prijal polohu:", substring = true).assertExists()
        compose.runOnIdle { service = ShiftState(); tracking = RideTrackingState() }
        compose.onNodeWithText("Server prijal polohu:", substring = true).assertDoesNotExist()
    }

    @Test fun staleRideCannotStartAndNetworkHasNoInventedReceipt() {
        var service by mutableStateOf(ShiftState())
        var tracking by mutableStateOf(RideTrackingState())
        compose.setContent { TaxidoDesignTheme {
            RideSharingPanel(state.copy(fresh = false), service, tracking, false, true, {}, {})
        } }
        compose.onNodeWithTag("ride-sharing-start").assertIsNotEnabled()
        compose.onNodeWithText("Server prijal polohu:", substring = true).assertDoesNotExist()
        compose.runOnIdle { service = ShiftState(ShiftStatus.NETWORK); tracking = RideTrackingState(true, LocationStatus.NETWORK) }
        compose.onNodeWithText("Zdieľanie je prerušené pripojením alebo obnovou session.").assertExists()
        compose.onNodeWithTag("ride-sharing-stop").assertIsEnabled()
    }
}
