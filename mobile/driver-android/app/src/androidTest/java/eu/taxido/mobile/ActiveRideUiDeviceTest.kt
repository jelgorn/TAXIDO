package eu.taxido.mobile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.location.LocationState
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.design.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.home.*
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
    private val time = Instant.parse("2026-10-30T12:00:00Z")
    private val profile = DriverView(id, id, Approval.APPROVED, false, time, time, time)
    private fun ride(status: RideStatus = RideStatus.ASSIGNED, booking: UUID = id) = ActiveRide(booking, status,
        time.takeIf { status != RideStatus.ASSIGNED }, time.plusSeconds(1).takeIf { status == RideStatus.IN_PROGRESS }, id, id,
        listOf(RideStop(0, "PICKUP", 0.0, 0.0), RideStop(1, "VIA", 0.0, 0.0), RideStop(2, "DROPOFF", 0.0, 0.0)))
    private fun state(status: RideStatus = RideStatus.ASSIGNED) = DriverState(section = DriverSection.ACTIVE, profile = profile, fresh = true,
        rideFresh = true, ride = ride(status))
    private fun completion() = CompletionView(id, "COMPLETED", time, time.plusSeconds(1), time.plusSeconds(2), id, id, true)
    private fun pending() = PendingCommand(id, id, DriverOperation.COMPLETE, time, bookingId = id, vehicleId = id)
    @Composable private fun Host(s: DriverState, onPrepare: (DriverOperation) -> Unit = {}, onConfirm: () -> Unit = {},
        onCancel: () -> Unit = {}, onBack: () -> Unit = {}, onRecovery: () -> Unit = {}) {
        DriverAppShell(DriverDestination.ACTIVE_RIDE, s, {}, onBack, home = {}, profile = {}, operations = {}, legacy = {}, activeRide = {
            ActiveRideScreen(s, onPrepare, onConfirm, onCancel, onRecovery = onRecovery)
        })
    }
    private fun capture(name: String, dialog: Boolean = false) {
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val metrics = context.resources.displayMetrics
        java.io.File(context.noBackupFilesDir, "drv02b-${metrics.widthPixels}x${metrics.heightPixels}-$name.png")
            .outputStream().use { (if (dialog) compose.onNode(isDialog()) else compose.onRoot())
                .captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
    @Test fun phasesExposeOnlyTheCorrespondingServerAction() {
        var s by mutableStateOf(state())
        compose.setContent { TaxidoDesignTheme { Host(s) } }
        for ((status, label) in listOf(RideStatus.ASSIGNED to "Potvrdiť príchod", RideStatus.ARRIVED to "Začať jazdu", RideStatus.IN_PROGRESS to "Dokončiť jazdu")) {
            compose.runOnIdle { s = state(status) }
            compose.onNodeWithText(label).reveal().assertIsEnabled().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            for (other in listOf("Potvrdiť príchod", "Začať jazdu", "Dokončiť jazdu") - label)
                compose.onNodeWithText(other).assertDoesNotExist()
        }
    }
    @Test fun allCommandsRequireNamedConfirmationAndBackDoesNotSubmit() {
        var s by mutableStateOf(state()); var submitted = 0; var backs = 0
        compose.setContent { TaxidoDesignTheme { Host(s,
            onPrepare = { s = s.copy(rideDecision = RideDecision(s.ride!!, it)) },
            onConfirm = { submitted++; s = s.copy(busy = true, rideDecision = null) },
            onCancel = { s = s.copy(rideDecision = null) }, onBack = { backs++ }) } }
        for ((status, operation) in listOf(RideStatus.ASSIGNED to DriverOperation.ARRIVE, RideStatus.ARRIVED to DriverOperation.START, RideStatus.IN_PROGRESS to DriverOperation.COMPLETE)) {
            compose.runOnIdle { s = state(status) }
            compose.onNodeWithText(rideAction(operation)).reveal().performClick()
            val before = submitted
            privacy.stage = "${operation}_system_back"
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.isRoot())
                .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                .perform(androidx.test.espresso.action.ViewActions.pressBack())
            compose.waitUntil(5000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            assertEquals(before, submitted); assertEquals(0, backs)
            compose.onNodeWithText(rideAction(operation)).reveal().performClick()
            compose.onNodeWithText("Späť").reveal().performClick(); assertEquals(before, submitted)
            compose.onNodeWithText(rideAction(operation)).reveal().performClick()
            compose.onNodeWithText(rideConfirmation(operation)).reveal().performTouchInput { doubleClick() }
            assertEquals(before + 1, submitted)
            compose.onNodeWithText(rideAction(operation)).reveal().assertIsNotEnabled()
            compose.onNodeWithText("Jazda dokončená").assertDoesNotExist()
        }
    }
    @Test fun staleSuspendedAndWrongBookingNeverRenderContact() {
        val contact = CustomerContact(id, "Synthetic I22A", "+421900000021")
        var s by mutableStateOf(state().copy(contact = contact))
        compose.setContent { TaxidoDesignTheme { Host(s) } }
        compose.onNodeWithText(contact.name).reveal().assertIsDisplayed()
        for (value in listOf(state().copy(rideFresh = false), state().copy(fresh = false), state().copy(profile = profile.copy(approvalStatus = Approval.SUSPENDED)),
            state().copy(ride = ride(booking = next)), state().copy(contactFailure = Failure.NOT_FOUND), state().copy(busy = true),
            state().copy(pending = pending()), state().copy(section = DriverSection.OFFERS))) {
            compose.runOnIdle { s = value.copy(contact = contact) }
            compose.onNodeWithText(contact.name).assertDoesNotExist(); compose.onNodeWithText(contact.phoneNumber).assertDoesNotExist()
        }
    }
    @Test fun darkTwoHundredPercentCompletionReceiptAIsSeparateFromActiveB() {
        val s = state().copy(ride = ride(booking = next), completion = completion())
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
            TaxidoDesignTheme(dark = true) { Host(s) }
        } }
        compose.onNodeWithText("Jazda dokončená").reveal().assertIsDisplayed()
        compose.onNodeWithTag("active-ride-$next").assertExists()
        compose.onNodeWithText("Dokončená jazda: $id").reveal().assertIsDisplayed()
        compose.onNodeWithText("Potvrdiť príchod").reveal().assertIsEnabled()
    }
    @Test fun pendingCompleteRetryIsExplicitAndNamesOriginalA() {
        // RECOVERY continues to use the original DriverScreen workflow.
        val s = state().copy(section = DriverSection.PROFILE, ride = ride(booking = next), pending = pending()); var retries = 0
        compose.setContent { TaxidoDesignTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
            DriverScreen(s, LocationState(), {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { retries++ })
        } } }
        compose.onNodeWithText("Výslovne zopakovať pôvodný príkaz").reveal().performClick(); assertEquals(0, retries)
        compose.onNodeWithText("Späť").performClick(); assertEquals(0, retries)
        compose.onNodeWithText("Výslovne zopakovať pôvodný príkaz").reveal().performClick()
        compose.onNode(hasText("Pôvodná jazda: $id", substring = true) and hasAnyAncestor(isDialog())).assertExists()
        compose.onNodeWithText("Zopakovať COMPLETE").performClick(); assertEquals(1, retries)
    }
    @Test fun refreshKeepsPrimaryIdentityAndBoundsAndRecompositionNeverInvokesCommands() {
        var s by mutableStateOf(state()); var calls = 0; var recovery = 0
        compose.setContent { TaxidoDesignTheme { Host(s, onPrepare = { calls++ }, onConfirm = { calls++ }, onRecovery = { recovery++ }) } }
        val primary = compose.onNodeWithTag("ride-primary-$id").reveal()
        val bounds = primary.fetchSemanticsNode().boundsInRoot
        val metrics = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics
        val pinned = metrics.heightPixels / metrics.density >= 700
        repeat(6) {
            compose.runOnIdle { s = state().copy(refreshing = it % 2 == 0, rideFresh = it % 2 != 0) }
            compose.waitForIdle()
            if (pinned) assertEquals(bounds, primary.fetchSemanticsNode().boundsInRoot)
            assertEquals(0, calls)
        }
        compose.runOnIdle { s = state().copy(pending = pending()) }
        compose.onNodeWithText("Overiť pôvodný príkaz").reveal().performClick(); assertEquals(1, recovery)
        primary.reveal().assertIsNotEnabled(); assertEquals(0, calls)
    }
    @Test fun longContactAndEightViaStopsRemainReachableAtTwoHundredPercent() {
        val contact = CustomerContact(id, "Syntetické dlhé meno ".repeat(9), "+421900000000")
        val stops = (0..9).map { RideStop(it, when (it) { 0 -> "PICKUP"; 9 -> "DROPOFF"; else -> "VIA" }, 0.0, 0.0) }
        val s = state(RideStatus.IN_PROGRESS).copy(ride = ride(RideStatus.IN_PROGRESS).copy(stops = stops), contact = contact)
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
            TaxidoDesignTheme { Host(s) }
        } }
        compose.onNodeWithText("Medzizastávka 8").reveal().assertIsDisplayed()
        compose.onNodeWithText(contact.name).reveal().assertIsDisplayed()
        compose.onNodeWithText(contact.phoneNumber).reveal().assertIsDisplayed()
        compose.onNodeWithText("Dokončiť jazdu").reveal().assertIsDisplayed().assertIsEnabled()
    }
    @Test fun screensAndConfirmationsLightDarkLargeTextScreenshots() {
        var s by mutableStateOf(state()); var dark by mutableStateOf(false); var scale by mutableFloatStateOf(1f)
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
            TaxidoDesignTheme(dark) { Host(s) }
        } }
        val scenes = listOf("assigned", "arrived", "in-progress", "arrive", "start", "complete", "completed", "loading", "refreshing",
            "stale", "error", "suspended", "pending", "completion-a-active-b", "absent")
        for (theme in listOf(false, true)) for (font in listOf(1f, 2f)) for (scene in scenes) {
            compose.runOnIdle {
                dark = theme; scale = font
                s = when (scene) {
                    "arrived" -> state(RideStatus.ARRIVED).copy(lifecycleReceipt = ride(RideStatus.ARRIVED).summary())
                    "in-progress" -> state(RideStatus.IN_PROGRESS).copy(lifecycleReceipt = ride(RideStatus.IN_PROGRESS).summary())
                    "arrive" -> state().copy(rideDecision = RideDecision(ride(), DriverOperation.ARRIVE))
                    "start" -> state(RideStatus.ARRIVED).copy(rideDecision = RideDecision(ride(RideStatus.ARRIVED), DriverOperation.START))
                    "complete" -> state(RideStatus.IN_PROGRESS).copy(rideDecision = RideDecision(ride(RideStatus.IN_PROGRESS), DriverOperation.COMPLETE))
                    "completed" -> state().copy(ride = null, completion = completion())
                    "completion-a-active-b" -> state().copy(ride = ride(booking = next), completion = completion())
                    "loading" -> DriverState(section = DriverSection.ACTIVE, refreshing = true)
                    "refreshing" -> state().copy(refreshing = true, rideFresh = false)
                    "stale" -> state().copy(fresh = false, rideFresh = false)
                    "error" -> state().copy(fresh = false, rideFresh = false, failure = Failure.NETWORK)
                    "suspended" -> state().copy(profile = profile.copy(approvalStatus = Approval.SUSPENDED))
                    "pending" -> state().copy(pending = pending())
                    "absent" -> state().copy(ride = null)
                    else -> state()
                }
            }
            val prefix = "${if (theme) "dark" else "light"}-${(font * 100).toInt()}-$scene"
            val decision = s.rideDecision
            if (decision != null) compose.onNodeWithText(rideConfirmation(decision.operation)).reveal()
                .assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            else if (s.ride != null) compose.onNodeWithTag("active-ride-${s.ride!!.bookingId}").reveal()
            // Native Dialog windows use the Android configuration density, not this host's LocalDensity.
            // Actual system-font200 confirmations are captured separately by ActiveRideLargeFontDeviceTest.
            if (decision == null || font == 1f) capture(prefix, decision != null)
            if (decision == null && s.ride != null) {
                compose.onNodeWithText(rideAction(s.ride!!.status.nextRideOperation())).reveal().assertIsDisplayed()
                capture("$prefix-action")
            }
            if (scene in listOf("completed", "completion-a-active-b")) {
                compose.onNodeWithText("Dokončená jazda: $id").reveal().assertIsDisplayed()
                capture("$prefix-receipt")
            }
        }
    }
}
