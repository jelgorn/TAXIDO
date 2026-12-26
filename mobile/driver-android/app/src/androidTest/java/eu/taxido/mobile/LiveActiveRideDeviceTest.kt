package eu.taxido.mobile

import eu.taxido.mobile.feature.offers.DriverOperation
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Phase one ends with a real committed COMPLETE response lost and a different ACTIVE booking B. */
class LiveActiveRideDeviceTest : ActiveRideDeviceSupport() {
    @Test fun prepareCommittedCompleteLoss() = runBlocking {
        val c = fixture(); privacy.stage = "normal_login"; login(c)
        online()
        consent(); control(c, "/assert-location")
        privacy.stage = "normal_system_offer_accept"
        val first = accept(c, "/book-first"); waitText("Synthetic I22A")
        waitText("Vyzdvihnutie")
        // Real logout/account epoch disposes the contact owner. Accepted capacity survives.
        privacy.stage = "contact_logout_cleanup"; auth.logout(); waitText("Prihlásenie vodiča"); absent("Synthetic I22A"); absent("+421900000021")
        login(c); active(); current(first, "ASSIGNED"); waitText("Synthetic I22A")
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        current(first, "ASSIGNED"); waitText("Synthetic I22A")
        privacy.stage = "normal_arrive_confirm_back"
        compose.checkUnfinishedArrival(); compose.confirmArrival(); current(first, "ARRIVED")
        privacy.stage = "real_start_response_loss"; control(c, "/lose-start")
        action("Začať jazdu", "Potvrdiť")
        privacy.stage = "start_loss_wait_stored_command"; compose.waitUntil(15_000) { pendingStore().load() != null }
        privacy.stage = "start_loss_wait_recovery_offer"; waitText("Overiť poslednú zmenu")
        assertEquals(DriverOperation.START, pendingStore().load()!!.operation); waitText("Synthetic I22A")
        control(c, "/assert-start-loss")
        val startMutations = control(c, "/transport").getInt("mobileMutations")
        privacy.stage = "start_loss_open_recovery"; recovery(); control(c, "/recover")
        // Entering RECOVERY starts the original read-only polling/reconciliation. START may already
        // be resolved before its manual-read button can be pressed; no additional command is needed.
        privacy.stage = "start_loss_return_to_ride"; active()
        current(first, "IN_PROGRESS"); assertNull(pendingStore().load())
        assertEquals(startMutations, control(c, "/transport").getInt("mobileMutations"))
        privacy.stage = "start_loss_details"; click("Podrobnosti")
        // Rides are A to B only: the collapsed sheet names the destination, the details name the pickup.
        privacy.stage = "start_loss_details_destination"; waitText("48.4°, 17.4°"); waitText("48.123456°, 17.123456°")
        privacy.stage = "normal_complete_and_history"
        action("Dokončiť jazdu", "Potvrdiť dokončenie"); waitText("Jazda dokončená")
        noActive(); absent("Synthetic I22A"); absent("+421900000021"); control(c, "/assert-normal")
        // A new explicit consent is required after the earlier logout, before the next automatic offer.
        privacy.stage = "loss_ride_system_offer"; afterCompletion(); consent(); val original = accept(c, "/book-loss"); waitText("Synthetic I22A")
        compose.confirmArrival(); current(original, "ARRIVED")
        action("Začať jazdu", "Potvrdiť"); current(original, "IN_PROGRESS")
        privacy.stage = "committed_complete_loss_and_404"; control(c, "/lose-complete")
        action("Dokončiť jazdu", "Potvrdiť dokončenie")
        privacy.stage = "complete_loss_pending_control"
        waitText("Overiť poslednú zmenu")
        privacy.stage = "complete_loss_recovery_panel"
        recovery()
        privacy.stage = "complete_loss_uncertainty"
        waitText("Poslednú zmenu zatiaľ nevieme potvrdiť.")
        waitText("Dokončenie a stav úhrady čakajú na potvrdenie.")
        noActive(); absent("Jazda dokončená"); absent("Synthetic I22A")
        val pending = pendingStore().load()!!
        assertEquals(DriverOperation.COMPLETE, pending.operation); assertEquals(UUID.fromString(original), pending.bookingId)
        control(c, "/assert-loss-404")
        privacy.stage = "new_b_does_not_confirm_a"
        val next = control(c, "/create-b").getString("bookingId")
        refresh(); active(); current(next, "ASSIGNED"); absent("Jazda dokončená")
        absent("Synthetic I22B"); assertEquals(pending, pendingStore().load())
        saveProcessContext("i22-process-context.json", pending)
        // No fixture contacts/stops are saved. The host now kills/relaunches the actual process.
    }
}
