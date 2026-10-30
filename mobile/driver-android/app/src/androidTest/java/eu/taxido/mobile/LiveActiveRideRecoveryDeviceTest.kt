package eu.taxido.mobile

import eu.taxido.mobile.feature.offers.DriverOperation
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Runs only after the host verified actual process replacement and zero bootstrap business mutations. */
class LiveActiveRideRecoveryDeviceTest : ActiveRideDeviceSupport() {
    /** Focused DRV-01 pending/process recovery gate, independent of the later contact/GPS fixture scenario. */
    @Test fun restoredCompleteReplayPreservesCurrentRideAndRequiresExplicitActions() = runBlocking<Unit> {
        val c = fixture(); privacy.stage = "drv01_restored_identity"; login(c)
        val scene = control(c, "/scenario"); val original = scene.getString("originalBookingId"); val next = scene.getString("nextBookingId")
        waitText("Výsledok dokončenia nie je potvrdený.", true)
        val pending = pendingStore().load()!!
        assertEquals(DriverOperation.COMPLETE, pending.operation); assertEquals(UUID.fromString(original), pending.bookingId)
        click("Aktívna jazda"); current(next, "ASSIGNED")
        absent("Dokončená jazda: $original", true); absent("Synthetic I22A"); absent("Synthetic I22B")
        privacy.stage = "drv01_explicit_original_replay"
        click("Overiť pôvodný príkaz"); click("Zopakovať pôvodný príkaz"); click("Áno, zopakovať pôvodný príkaz", false); click("Aktívna jazda")
        waitText("Dokončená jazda: $original", true); assertNull(pendingStore().load()); current(next, "ASSIGNED")
        control(c, "/assert-replayed-a-preserved-b"); waitText("Synthetic I22B"); absent("Synthetic I22A")
        action("Potvrdiť príchod", "Áno, potvrdiť príchod"); current(next, "ARRIVED")
        action("Začať jazdu", "Áno, začať jazdu"); current(next, "IN_PROGRESS")
        action("Dokončiť jazdu", "Áno, dokončiť jazdu"); waitText("Dokončená jazda: $next", true)
        waitText("Server nevrátil aktívnu jazdu.", true); absent("Synthetic I22B"); control(c, "/assert-next-completed")
    }

    @Test fun restoredCompleteAReplayPreservesBAndContactIsolation() = runBlocking {
        val c = fixture(); privacy.stage = "restored_identity"; login(c)
        val scene = control(c, "/scenario"); val original = scene.getString("originalBookingId"); val next = scene.getString("nextBookingId")
        waitText("Výsledok dokončenia nie je potvrdený.", true)
        val pending = pendingStore().load()!!; assertEquals(DriverOperation.COMPLETE, pending.operation); assertEquals(UUID.fromString(original), pending.bookingId)
        click("Aktívna jazda"); current(next, "ASSIGNED"); absent("Dokončená jazda: $original", true); absent("Synthetic I22A"); absent("Synthetic I22B")
        privacy.stage = "explicit_original_a_replay"
        click("Overiť pôvodný príkaz"); click("Zopakovať pôvodný príkaz"); click("Áno, zopakovať pôvodný príkaz", false); click("Aktívna jazda")
        waitText("Dokončená jazda: $original", true); assertNull(pendingStore().load()); current(next, "ASSIGNED")
        control(c, "/assert-replayed-a-preserved-b"); waitText("Synthetic I22B"); absent("Synthetic I22A")
        privacy.stage = "b_lifecycle_works"
        action("Potvrdiť príchod", "Áno, potvrdiť príchod"); current(next, "ARRIVED")
        action("Začať jazdu", "Áno, začať jazdu"); current(next, "IN_PROGRESS")
        action("Dokončiť jazdu", "Áno, dokončiť jazdu"); waitText("Dokončená jazda: $next", true)
        waitText("Server nevrátil aktívnu jazdu.", true); absent("Synthetic I22B"); control(c, "/assert-next-completed")
        privacy.stage = "fresh_contact_ownership"; consent()
        val contactRide = accept(c, "/book-contact")
        privacy.stage = "fresh_contact_visible"
        waitText("Synthetic I22A"); control(c, "/check-ownership")
        privacy.stage = "suspended_read_without_contact"; control(c, "/suspend")
        click("Obnoviť údaje"); current(contactRide, "ASSIGNED")
        waitText("Vodičský profil je pozastavený", true); absent("Synthetic I22A"); absent("+421900000021")
        control(c, "/approve"); click("Obnoviť údaje"); waitText("Synthetic I22A")
        // Hold an actual A contact response, cancel that owner, then accept a new D via another legitimate driver session.
        privacy.stage = "hold_actual_old_contact"
        click("Ponuky jázd"); control(c, "/hold-contact"); click("Aktívna jazda"); control(c, "/contact-held")
        privacy.stage = "held_contact_leave_active"
        click("Dostupnosť")
        privacy.stage = "held_contact_online"
        click("Prejsť ONLINE"); waitText("Serverová dostupnosť: ONLINE")
        privacy.stage = "held_contact_authorized_completion_and_release"
        control(c, "/finish-contact-ride")
        click("Aktívna jazda"); waitText("Server nevrátil aktívnu jazdu.", true)
        privacy.stage = "held_contact_consent"
        consent()
        privacy.stage = "late_contact_new_booking"
        val replacement = control(c, "/replace-contact-ride").getString("bookingId")
        click("Aktívna jazda"); current(replacement, "ASSIGNED"); waitText("Synthetic I22B")
        control(c, "/release-contact"); delay(500); absent("Synthetic I22A"); absent("+421900000021")
        privacy.stage = "actual_account_switch_clears_contact"
        login(c, other = true); absent("Synthetic I22B"); absent("+421900000022")
        login(c); click("Aktívna jazda"); current(replacement, "ASSIGNED"); waitText("Synthetic I22B")
        privacy.stage = "abort_revokes_contact"; control(c, "/abort"); click("Obnoviť údaje")
        waitText("Server nevrátil aktívnu jazdu.", true); absent("Synthetic I22B"); absent("+421900000022")
        click("Odhlásiť sa"); waitText("Prihlásenie vodiča")
        val results = control(c, "/evidence").put("androidContactRemovalAndCorrelation", "PASS").put("actualAccountSwitch", "PASS")
        File(context.noBackupFilesDir, "i22-device-results.json").writeText(results.toString())
    }
}
