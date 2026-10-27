package eu.taxido.mobile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import eu.taxido.mobile.core.location.LocationState
import eu.taxido.mobile.core.ui.TaxidoTheme
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.ride.*
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ActiveRideUiDeviceTest {
    @get:Rule(order = 0) val privacy = RidePrivacyRule()
    @get:Rule(order = 1) val compose = createComposeRule()
    private val id = UUID.fromString("23e4567e-e89b-12d3-a456-426614174000")
    private val next = UUID.fromString("23e4567e-e89b-12d3-a456-426614174001")
    private val time = Instant.parse("2026-10-27T12:00:00Z")
    private val profile = DriverView(id, id, Approval.APPROVED, false, time, time, time)
    private fun ride(status: RideStatus = RideStatus.ASSIGNED, booking: UUID = id) = ActiveRide(booking, status,
        time.takeIf { status != RideStatus.ASSIGNED }, time.plusSeconds(1).takeIf { status == RideStatus.IN_PROGRESS }, id, id,
        listOf(RideStop(0, "PICKUP", 48.123456, 17.123456), RideStop(1, "DROPOFF", 48.4, 17.4)))
    private fun state(status: RideStatus = RideStatus.ASSIGNED) = DriverState(section = DriverSection.ACTIVE, profile = profile, fresh = true,
        rideFresh = true, ride = ride(status), contact = CustomerContact(id, "Synthetic I22A", "+421900000021"))
    @Test fun phasesExposeOnlyTheCorrespondingServerAction() {
        var s by mutableStateOf(state())
        compose.setContent { TaxidoTheme { Column(Modifier.verticalScroll(rememberScrollState())) { ActiveRideScreen(s, {}, {}, {}) } } }
        for ((status, label) in listOf(RideStatus.ASSIGNED to "Potvrdiť príchod", RideStatus.ARRIVED to "Začať jazdu", RideStatus.IN_PROGRESS to "Dokončiť jazdu")) {
            compose.runOnIdle { s = state(status) }
            compose.onNodeWithText(label).performScrollTo().assertIsEnabled()
            for (other in listOf("Potvrdiť príchod", "Začať jazdu", "Dokončiť jazdu") - label)
                assertTrue(compose.onAllNodesWithText(other).fetchSemanticsNodes().isEmpty())
        }
    }
    @Test fun allCommandsRequireNamedConfirmationAndBackDoesNotSubmit() {
        var s by mutableStateOf(state()); var submitted = 0
        compose.setContent { TaxidoTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
            ActiveRideScreen(s, { s = s.copy(rideDecision = RideDecision(s.ride!!, it)) }, { submitted++; s = s.copy(busy = true, rideDecision = null) }, { s = s.copy(rideDecision = null) })
        } } }
        for ((status, operation) in listOf(RideStatus.ASSIGNED to DriverOperation.ARRIVE, RideStatus.ARRIVED to DriverOperation.START, RideStatus.IN_PROGRESS to DriverOperation.COMPLETE)) {
            compose.runOnIdle { s = state(status) }
            compose.onNodeWithText(rideAction(operation)).performScrollTo().performClick()
            val before = submitted
            privacy.stage = "${operation}_system_back"
            compose.onNodeWithText("Späť").performKeyInput { pressKey(Key.Back) }; compose.waitForIdle()
            privacy.stage = "${operation}_back_did_not_submit"
            assertEquals(before, submitted)
            privacy.stage = "${operation}_reopen_after_back"
            compose.onNodeWithText(rideAction(operation)).performScrollTo().performClick()
            privacy.stage = "${operation}_touch_double_submit"
            compose.onNodeWithText("Potvrdiť $operation").performTouchInput { doubleClick() }; assertEquals(before + 1, submitted)
            privacy.stage = "${operation}_busy_action_disabled"
            compose.onNodeWithText(rideAction(operation)).assertIsNotEnabled()
        }
    }
    @Test fun staleSuspendedAndWrongBookingNeverRenderContact() {
        var s by mutableStateOf(state())
        compose.setContent { TaxidoTheme { Column(Modifier.verticalScroll(rememberScrollState())) { ActiveRideScreen(s, {}, {}, {}) } } }
        for (value in listOf(state().copy(rideFresh = false), state().copy(fresh = false), state().copy(profile = profile.copy(approvalStatus = Approval.SUSPENDED)),
            state().copy(ride = ride(booking = next)), state().copy(pending = PendingCommand(id, id, DriverOperation.COMPLETE, time, bookingId = id, vehicleId = id)))) {
            compose.runOnIdle { s = value }
            assertTrue(compose.onAllNodesWithText("Synthetic I22A").fetchSemanticsNodes().isEmpty())
            assertTrue(compose.onAllNodesWithText("+421900000021").fetchSemanticsNodes().isEmpty())
        }
    }
    @Test fun darkTwoHundredPercentCompletionReceiptAIsSeparateFromActiveB() {
        val s = state().copy(ride = ride(booking = next), contact = CustomerContact(next, "Synthetic I22B", "+421900000022"),
            completion = CompletionView(id, "COMPLETED", time, time.plusSeconds(1), time.plusSeconds(2), id, id, true))
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
            TaxidoTheme(dark = true) { Column(Modifier.verticalScroll(rememberScrollState())) { ActiveRideScreen(s, {}, {}, {}) } }
        } }
        compose.onNodeWithText("Server potvrdil COMPLETED").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Aktuálna jazda: $next").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Dokončená jazda: $id", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Potvrdiť príchod").performScrollTo().assertIsEnabled()
    }
    @Test fun pendingCompleteRetryIsExplicitAndNamesOriginalA() {
        val pending = PendingCommand(id, id, DriverOperation.COMPLETE, time, bookingId = id, vehicleId = id)
        val s = state().copy(ride = ride(booking = next), pending = pending); var retries = 0
        compose.setContent { TaxidoTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
            DriverScreen(s, LocationState(), {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { retries++ })
        } } }
        compose.onNodeWithText("Výslovne zopakovať pôvodný príkaz").performScrollTo().performClick(); assertEquals(0, retries)
        compose.onNodeWithText("Späť").performClick(); assertEquals(0, retries)
        compose.onNodeWithText("Výslovne zopakovať pôvodný príkaz").performScrollTo().performClick()
        compose.onNodeWithText("Zopakovať COMPLETE").performClick(); assertEquals(1, retries)
    }
}
