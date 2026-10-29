package eu.taxido.mobile

import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.feature.offers.DriverOperation
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Existing I21 Spring/PostgreSQL relay + actual Keystore, process replacement and new Offers UI. */
class DriverOffersRecoveryDeviceTest : ActiveRideDeviceSupport() {
    private fun operation(): DriverOperation {
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("drv02aRecovery") == "yes")
        return DriverOperation.valueOf(requireNotNull(args.getString("operation"))).also {
            check(it in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE))
        }
    }

    @Test fun prepareLostDecision() = runBlocking<Unit> {
        val operation = operation(); val c = fixture()
        privacy.stage = "drv02a-prepare-${operation.name}"
        login(c); click("Dostupnosť"); click("Prejsť ONLINE"); waitText("Serverová dostupnosť: ONLINE")
        consent(); control(c, "/assert-location")
        val booking = control(c, "/book").getString("bookingId")
        val offer = control(c, "/offer").getString("offerId")
        if (operation == DriverOperation.DECLINE) control(c, "/enable-next")
        control(c, if (operation == DriverOperation.ACCEPT) "/lose-accept" else "/lose-decline")
        click("Ponuky jázd"); openOffer(offer)
        click(if (operation == DriverOperation.ACCEPT) "Prijať túto ponuku" else "Odmietnuť túto ponuku")
        click(if (operation == DriverOperation.ACCEPT) "Áno, prijať ponuku" else "Áno, odmietnuť ponuku")
        waitText("Výsledok príkazu nie je potvrdený")
        val pending = requireNotNull(pendingStore().load())
        assertEquals(operation, pending.operation); assertEquals(offer, pending.offerId.toString())
        assertEquals(booking, pending.bookingId.toString())
        absent("Server potvrdil ASSIGNED"); absent("Server potvrdil DECLINED")
        // The original next-driver gate requires B's OFFERED state within its unchanged 20-second window.
        // Assert it before spending time replacing processes; A's committed DECLINED remains reconcilable afterwards.
        privacy.stage = "drv02a-prepare-${operation.name}-sql"
        val declineSqlVerified = operation == DriverOperation.DECLINE && control(c, "/assert-decline").getBoolean("verified")
        File(context.noBackupFilesDir, "drv02a-offer-recovery.json").writeText(JSONObject(mapOf(
            "operation" to operation.name, "offerId" to offer, "bookingId" to booking,
            "declineSqlVerified" to declineSqlVerified)).toString())
    }

    @Test fun verifyOriginalReceiptAfterHostProcessDeath() = runBlocking<Unit> {
        val operation = operation(); val c = fixture()
        privacy.stage = "drv02a-recover-${operation.name}"
        val original = JSONObject(File(context.noBackupFilesDir, "drv02a-offer-recovery.json").readText())
        assertEquals(operation.name, original.getString("operation"))
        privacy.stage = "drv02a-recover-${operation.name}-login"
        login(c)
        privacy.stage = "drv02a-recover-${operation.name}-offers"
        click("Ponuky jázd"); waitText("Výsledok príkazu nie je potvrdený")
        // Release reads only after this Activity's owner is mounted, so an earlier owner cannot consume the receipt.
        control(c, "/recover"); click("Obnoviť údaje")
        privacy.stage = "drv02a-recover-${operation.name}-receipt"
        val receipt = if (operation == DriverOperation.ACCEPT) "Server potvrdil ASSIGNED" else "Server potvrdil DECLINED"
        waitText(receipt)
        waitText("Referencia ponuky: ${original.getString("offerId")}")
        privacy.stage = "drv02a-recover-${operation.name}-storage"
        assertNull(pendingStore().load())
        privacy.stage = "drv02a-recover-${operation.name}-next-action"
        if (operation == DriverOperation.ACCEPT) {
            click("Zobraziť aktívnu jazdu"); current(original.getString("bookingId"), "ASSIGNED")
        } else assertTrue(original.getBoolean("declineSqlVerified"))
        File(context.noBackupFilesDir, "drv02a-recovery-result.json").writeText(JSONObject(mapOf(
            "status" to "PASS", "operation" to operation.name, "originalReceipt" to true,
            "activeRideOpened" to (operation == DriverOperation.ACCEPT))).toString())
    }
}
