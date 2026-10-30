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
        click("Dostupnosť"); click("Prejsť ONLINE"); waitText("Serverová dostupnosť: ONLINE")
        consent(); control(c, "/assert-location")
        privacy.stage = "normal_system_offer_accept"
        val first = accept(c, "/book-first"); waitText("Synthetic I22A")
        waitText("Vyzdvihnutie"); waitText("48.234567°, 17.234567°")
        // Real logout/account epoch disposes the contact owner. Accepted capacity survives.
        privacy.stage = "contact_logout_cleanup"; click("Odhlásiť sa"); waitText("Prihlásenie vodiča"); absent("Synthetic I22A"); absent("+421900000021")
        login(c); click("Aktívna jazda"); current(first, "ASSIGNED"); waitText("Synthetic I22A")
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        current(first, "ASSIGNED"); waitText("Synthetic I22A")
        privacy.stage = "normal_arrive_confirm_back"
        action("Potvrdiť príchod", "Áno, potvrdiť príchod", backFirst = true); current(first, "ARRIVED")
        privacy.stage = "real_start_response_loss"; control(c, "/lose-start")
        action("Začať jazdu", "Áno, začať jazdu"); waitText("Výsledok príkazu nie je potvrdený")
        assertEquals(DriverOperation.START, pendingStore().load()!!.operation); absent("Synthetic I22A")
        control(c, "/assert-start-loss")
        val startMutations = control(c, "/transport").getInt("mobileMutations")
        control(c, "/recover"); click("Overiť pôvodný príkaz")
        // Entering RECOVERY starts the original read-only polling/reconciliation. START may already
        // be resolved before its manual-read button can be pressed; no additional command is needed.
        click("Aktívna jazda")
        current(first, "IN_PROGRESS"); assertNull(pendingStore().load())
        assertEquals(startMutations, control(c, "/transport").getInt("mobileMutations"))
        privacy.stage = "normal_complete_and_history"
        action("Dokončiť jazdu", "Áno, dokončiť jazdu"); waitText("Dokončená jazda: $first", true)
        waitText("Server nevrátil aktívnu jazdu.", true); absent("Synthetic I22A"); absent("+421900000021"); control(c, "/assert-normal")
        // A new explicit consent is required after the earlier logout, before the next automatic offer.
        privacy.stage = "loss_ride_system_offer"; consent(); val original = accept(c, "/book-loss"); waitText("Synthetic I22A")
        action("Potvrdiť príchod", "Áno, potvrdiť príchod"); current(original, "ARRIVED")
        action("Začať jazdu", "Áno, začať jazdu"); current(original, "IN_PROGRESS")
        privacy.stage = "committed_complete_loss_and_404"; control(c, "/lose-complete")
        action("Dokončiť jazdu", "Áno, dokončiť jazdu"); waitText("Výsledok dokončenia nie je potvrdený.", true)
        waitText("Server nevrátil aktívnu jazdu.", true); absent("Dokončená jazda: $original", true); absent("Synthetic I22A")
        val pending = pendingStore().load()!!
        assertEquals(DriverOperation.COMPLETE, pending.operation); assertEquals(UUID.fromString(original), pending.bookingId)
        control(c, "/assert-loss-404")
        privacy.stage = "new_b_does_not_confirm_a"
        val next = control(c, "/create-b").getString("bookingId")
        click("Obnoviť údaje"); current(next, "ASSIGNED"); absent("Dokončená jazda: $original", true)
        absent("Synthetic I22B"); assertEquals(pending, pendingStore().load())
        // No fixture contacts/stops are saved. The host now kills/relaunches the actual process.
    }
}
