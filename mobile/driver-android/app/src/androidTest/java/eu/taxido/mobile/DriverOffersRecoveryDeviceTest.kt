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
        login(c); online()
        consent(); control(c, "/assert-location")
        click("Ponuky jázd")
        val booking = control(c, "/book").getString("bookingId")
        val offer = control(c, "/offer").getString("offerId")
        if (operation == DriverOperation.DECLINE) control(c, "/enable-next")
        control(c, if (operation == DriverOperation.ACCEPT) "/lose-accept" else "/lose-decline")
        openOffer(offer)
        click(if (operation == DriverOperation.ACCEPT) "Prijať jazdu" else "Odmietnuť")
        click("Potvrdiť")
        waitText("Overiť pôvodný príkaz")
        val pending = requireNotNull(pendingStore().load())
        assertEquals(operation, pending.operation); assertEquals(offer, pending.offerId.toString())
        assertEquals(booking, pending.bookingId.toString())
        absent("Na ceste k zákazníkovi"); absent("Server potvrdil odmietnutie ponuky $offer.")
        // The original next-driver gate requires B's OFFERED state within its unchanged 20-second window.
        // Assert it before spending time replacing processes; A's committed DECLINED remains reconcilable afterwards.
        privacy.stage = "drv02a-prepare-${operation.name}-sql"
        val declineSqlVerified = operation == DriverOperation.DECLINE && control(c, "/assert-decline").getBoolean("verified")
        if (operation == DriverOperation.ACCEPT) control(c, "/assert-accepted")
        saveProcessContext("drv02a-offer-recovery.json", pending)
        val saved = JSONObject(File(context.noBackupFilesDir, "drv02a-offer-recovery.json").readText())
        saved.put("declineSqlVerified", declineSqlVerified)
        File(context.noBackupFilesDir, "drv02a-offer-recovery.json").writeText(saved.toString())
    }

    @Test fun verifyOriginalReceiptAfterHostProcessDeath() = runBlocking<Unit> {
        val operation = operation(); val c = fixture()
        privacy.stage = "drv02a-recover-${operation.name}"
        val original = JSONObject(File(context.noBackupFilesDir, "drv02a-offer-recovery.json").readText())
        assertEquals(operation.name, original.getString("operation"))
        privacy.stage = "drv02a-recover-${operation.name}-login"
        login(c)
        privacy.stage = "drv02a-recover-${operation.name}-offers"
        verifyProcessContext("drv02a-offer-recovery.json")
        recovery()
        // Release reads only after this Activity's owner is mounted, so an earlier owner cannot consume the receipt.
        control(c, "/recover"); click("Overiť výsledok")
        privacy.stage = "drv02a-recover-${operation.name}-receipt"
        val receipt = if (operation == DriverOperation.ACCEPT) "Server potvrdil prijatie ponuky ${original.getString("offerId")}. Jazda: ${original.getString("bookingId")}." else "Server potvrdil odmietnutie ponuky ${original.getString("offerId")}."
        if (operation == DriverOperation.ACCEPT) {
            // Authoritative ACCEPT activates the ride automatically; the original references remain server-correlated.
            current(original.getString("bookingId"), "ASSIGNED")
            val owned = JSONObject(auth.request("GET", "/api/v1/drivers/me/offers/${original.getString("offerId")}"))
            assertEquals("ACCEPTED", owned.getString("status"))
            assertEquals(original.getString("bookingId"), owned.getString("bookingId"))
            assertEquals(original.getString("vehicleId"), owned.getString("vehicleId"))
            control(c, "/assert-accepted")
        } else waitText(receipt)
        privacy.stage = "drv02a-recover-${operation.name}-storage"
        assertNull(pendingStore().load())
        privacy.stage = "drv02a-recover-${operation.name}-next-action"
        if (operation == DriverOperation.ACCEPT) {
            current(original.getString("bookingId"), "ASSIGNED")
        } else {
            assertTrue(original.getBoolean("declineSqlVerified"))
            val owned = JSONObject(auth.request("GET", "/api/v1/drivers/me/offers/${original.getString("offerId")}"))
            assertEquals("DECLINED", owned.getString("status"))
            assertEquals(original.getString("bookingId"), owned.getString("bookingId"))
            assertEquals(original.getString("vehicleId"), owned.getString("vehicleId"))
            click("Späť"); waitText("Ste online")
            compose.onNodeWithText("Prejsť offline").assertIsEnabled()
        }
        File(context.noBackupFilesDir, "drv02a-recovery-result.json").writeText(JSONObject(mapOf(
            "status" to "PASS", "operation" to operation.name, "originalReceipt" to true,
            "activeRideOpened" to (operation == DriverOperation.ACCEPT), "identityCorrelated" to true,
            "inspectorPid" to android.os.Process.myPid())).toString())
    }
}
