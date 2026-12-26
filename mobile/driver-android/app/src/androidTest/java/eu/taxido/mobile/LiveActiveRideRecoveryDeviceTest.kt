package eu.taxido.mobile

import androidx.compose.ui.test.*
import eu.taxido.mobile.feature.offers.DriverOperation
import eu.taxido.mobile.feature.offers.PendingCommand
import eu.taxido.mobile.feature.driver.DriverState
import eu.taxido.mobile.feature.driver.Approval
import eu.taxido.mobile.app.TaxidoApplication
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Runs only after the host verified actual process replacement and zero bootstrap business mutations. */
class LiveActiveRideRecoveryDeviceTest : ActiveRideDeviceSupport() {
    private fun observed(): DriverState = compose.runOnIdle {
        val shift = requireNotNull((context.applicationContext as TaxidoApplication).currentShift)
        shift.repository.checkSession()
        shift.javaClass.getDeclaredField("ui").apply { isAccessible = true }.get(shift) as DriverState
    }
    private fun recoveredCompletion(original: PendingCommand, next: String) {
        // Active B takes precedence over the old raw-ID receipt UI; observe the actual decoded A receipt without issuing a command.
        compose.waitUntil(25000) { observed().let { it.pending == null && it.completion?.bookingId == original.bookingId && it.fresh && !it.busy } }
        val state = observed(); val receipt = requireNotNull(state.completion)
        assertEquals(original.bookingId, receipt.bookingId); assertEquals("COMPLETED", receipt.status)
        assertEquals(original.driverId, receipt.driverId); assertEquals(original.vehicleId, receipt.vehicleId)
        assertTrue(receipt.completed); assertFalse(receipt.startedAt.isBefore(receipt.arrivedAt)); assertFalse(receipt.completedAt.isBefore(receipt.startedAt))
        assertEquals(UUID.fromString(next), state.active?.bookingId); assertEquals("ASSIGNED", state.active?.status)
        assertNull(pendingStore().load()); active(); current(next, "ASSIGNED"); absent("Jazda dokončená")
    }
    /** Focused DRV-01 pending/process recovery gate, independent of the later contact/GPS fixture scenario. */
    @Test fun restoredCompleteReplayPreservesCurrentRideAndRequiresExplicitActions() = runBlocking<Unit> {
        val c = fixture(); privacy.stage = "drv01_restored_identity"; login(c); verifyProcessContext("i22-process-context.json")
        val scene = control(c, "/scenario"); val original = scene.getString("originalBookingId"); val next = scene.getString("nextBookingId")
        recovery(); waitText("Poslednú zmenu zatiaľ nevieme potvrdiť.")
        waitText("Dokončenie a stav úhrady čakajú na potvrdenie.")
        val pending = pendingStore().load()!!
        assertEquals(DriverOperation.COMPLETE, pending.operation); assertEquals(UUID.fromString(original), pending.bookingId)
        active(); current(next, "ASSIGNED")
        absent("Jazda dokončená"); absent("Synthetic I22A"); absent("Synthetic I22B")
        privacy.stage = "drv01_explicit_original_replay"
        recovery(); click("Zopakovať zmenu"); click("Áno, zopakovať zmenu", false)
        recoveredCompletion(pending, next)
        control(c, "/assert-replayed-a-preserved-b"); waitText("Synthetic I22B"); absent("Synthetic I22A")
        compose.confirmArrival(); current(next, "ARRIVED")
        action("Začať jazdu", "Potvrdiť"); current(next, "IN_PROGRESS")
        action("Dokončiť jazdu", "Potvrdiť dokončenie"); waitText("Jazda dokončená")
        noActive(); absent("Synthetic I22B"); control(c, "/assert-next-completed")
    }

    @Test fun restoredCompleteAReplayPreservesBAndContactIsolation() = runBlocking {
        val c = fixture(); privacy.stage = "restored_identity"; login(c); verifyProcessContext("i22-process-context.json")
        val scene = control(c, "/scenario"); val original = scene.getString("originalBookingId"); val next = scene.getString("nextBookingId")
        recovery(); waitText("Poslednú zmenu zatiaľ nevieme potvrdiť.")
        waitText("Dokončenie a stav úhrady čakajú na potvrdenie.")
        val pending = pendingStore().load()!!; assertEquals(DriverOperation.COMPLETE, pending.operation); assertEquals(UUID.fromString(original), pending.bookingId)
        active(); current(next, "ASSIGNED"); absent("Jazda dokončená"); absent("Synthetic I22A"); absent("Synthetic I22B")
        privacy.stage = "explicit_original_a_replay"
        recovery(); click("Zopakovať zmenu"); click("Áno, zopakovať zmenu", false)
        recoveredCompletion(pending, next)
        control(c, "/assert-replayed-a-preserved-b"); waitText("Synthetic I22B"); absent("Synthetic I22A")
        privacy.stage = "b_lifecycle_works"
        compose.confirmArrival(); current(next, "ARRIVED")
        action("Začať jazdu", "Potvrdiť"); current(next, "IN_PROGRESS")
        action("Dokončiť jazdu", "Potvrdiť dokončenie"); waitText("Jazda dokončená")
        noActive(); absent("Synthetic I22B"); control(c, "/assert-next-completed")
        privacy.stage = "fresh_contact_ownership"
        // Location is always on: once permitted, an online driver's tracking resumes without a tap.
        for (permission in listOf(android.Manifest.permission.ACCESS_COARSE_LOCATION, android.Manifest.permission.ACCESS_FINE_LOCATION))
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, permission)
        afterCompletion()
        compose.waitUntil(25000) { (context.applicationContext as TaxidoApplication).currentShift?.state?.value?.active == true }
        val contactRide = accept(c, "/book-contact")
        privacy.stage = "fresh_contact_visible"
        waitText("Synthetic I22A"); control(c, "/check-ownership")
        privacy.stage = "suspended_read_without_contact"; control(c, "/suspend")
        refresh(); current(contactRide, "ASSIGNED")
        // Active-ride UI represents suspension with disabled controls, rather than the old profile warning text.
        compose.waitUntil(25000) { observed().let { it.fresh && it.profile?.approvalStatus == Approval.SUSPENDED } }
        compose.onNodeWithTag("arrival-confirmation").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Zavolať zákazníkovi").assertIsNotEnabled()
        absent("Synthetic I22A"); absent("+421900000021")
        control(c, "/approve"); refresh(); waitText("Synthetic I22A")
        // Hold an actual A contact response, cancel that owner, then accept a new D via another legitimate driver session.
        privacy.stage = "hold_actual_old_contact"
        control(c, "/hold-contact"); refresh(); control(c, "/contact-held")
        privacy.stage = "held_contact_leave_active"
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        privacy.stage = "held_contact_online"
        // The old contact owner is cancelled by the actual Activity lifecycle, not a ViewModel helper.
        privacy.stage = "held_contact_authorized_completion_and_release"
        control(c, "/finish-contact-ride")
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED); noActive()
        afterCompletion()
        privacy.stage = "held_contact_consent"
        consent()
        privacy.stage = "late_contact_new_booking"
        val replacement = control(c, "/replace-contact-ride").getString("bookingId")
        active(); current(replacement, "ASSIGNED"); waitText("Synthetic I22B")
        control(c, "/release-contact"); compose.waitForIdle(); absent("Synthetic I22A"); absent("+421900000021")
        privacy.stage = "actual_account_switch_clears_contact"
        login(c, other = true); absent("Synthetic I22B"); absent("+421900000022")
        login(c); active(); current(replacement, "ASSIGNED"); waitText("Synthetic I22B")
        privacy.stage = "abort_revokes_contact"; control(c, "/abort"); refresh()
        noActive(); absent("Synthetic I22B"); absent("+421900000022")
        auth.logout(); waitText("Prihlásenie vodiča")
        val results = control(c, "/evidence").put("androidContactRemovalAndCorrelation", "PASS").put("actualAccountSwitch", "PASS").put("status", "PASS").put("inspectorPid", android.os.Process.myPid())
        File(context.noBackupFilesDir, "i22-device-results.json").writeText(results.toString())
    }
}
