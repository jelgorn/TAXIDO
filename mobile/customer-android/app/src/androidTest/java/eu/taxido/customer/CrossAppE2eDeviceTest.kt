package eu.taxido.customer

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.app.MainActivity
import eu.taxido.customer.feature.booking.BookingViewModel
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CrossAppE2eDeviceTest {
    @org.junit.Before fun enableFixtureDiagnostics() { compose.activity.intent.putExtra("taxido.test.routeDiagnostics", true) }
    @get:Rule(order = 0) val privacy = CustomerPrivacyRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun config(): JSONObject {
        check(InstrumentationRegistry.getArguments().getString("i25C") == "yes")
        return JSONObject(File(context.noBackupFilesDir, "i25-c-fixture.json").readText())
    }
    private fun control(path: String): JSONObject {
        val call = URI("http://127.0.0.1:18141$path").toURL().openConnection() as HttpURLConnection
        try { call.requestMethod = "POST"; call.setRequestProperty("Authorization", "Bearer " + config().getString("controlKey"))
            call.connectTimeout = 3000; call.readTimeout = 20000; check(call.responseCode == 200) { "I25-C invariant failed" }
            return JSONObject(call.inputStream.bufferedReader().use { it.readText() })
        } finally { call.disconnect() }
    }
    private suspend fun awaitState(predicate: (JSONObject) -> Boolean) {
        withTimeout(180000) { while (!predicate(control("/c/state"))) delay(200) }
    }
    private fun waitText(text: String) {
        privacy.stage = "i25-c-wait-" + text
        compose.waitUntil(45000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun click(text: String) {
        privacy.stage = "i25-c-click-" + text
        compose.waitUntil(10000) { compose.onAllNodes(hasText(text) and hasClickAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode((hasText(text) or hasContentDescription(text)) and hasClickAction()).scrollToVisible().performClick()
    }
    private fun fill(label: String, text: String) = compose.onNode(hasSetTextAction() and hasText(label)).scrollToVisible().performTextReplacement(text)
    private fun coordinate(lat: String, lon: String) {
        if (compose.onAllNodes(hasSetTextAction() and hasText("Zemepisná šírka")).fetchSemanticsNodes().isEmpty()) click("Diagnostika / test súradníc")
        fill("Zemepisná šírka", lat); fill("Zemepisná dĺžka", lon); click("Potvrdiť testovací bod")
    }
    private fun create(): String {
        click("Vyhľadať cieľ"); click("Zrušiť vyhľadávanie"); click("Miesto nástupu"); coordinate("48.123456", "17.123456"); click("Cieľ jazdy"); coordinate("48.4", "17.4")
        click("Pridať zastávku (0/8)"); coordinate("48.234567", "17.234567")
        click("Pokračovať ku kategórii"); click("Economy"); click("Skontrolovať trasu a cenu"); click("Potvrdiť výpočet ceny")
        waitText("2.46 € s DPH"); click("Pokračovať k objednávke"); waitText("Potvrďte svoju jazdu")
        compose.onNodeWithText("Hotovosť").assertExists(); click("Potvrdiť objednávku"); waitText("Objednávka je potvrdená")
        var id = ""
        compose.runOnIdle { id = ViewModelProvider(compose.activity)[BookingViewModel::class.java].state.value.booking!!.id.toString() }
        click("Sledovať jazdu"); waitText("Hľadáme dostupného vodiča.")
        return id
    }
    @Test fun customerCreatesCashAndObservesEveryDriverAndroidTransition() = runBlocking<Unit> {
        val c = config(); waitText("Prihlásenie"); fill("E-mail", c.getString("customerEmail")); fill("Heslo", c.getString("password"))
        click("Prihlásiť sa"); waitText("Kam to bude?")
        val id = create(); control("/c/adopt/$id"); control("/c/observed/SEARCHING")
        for ((status, text) in listOf("ASSIGNED" to "Vodič prijal jazdu.", "ARRIVED" to "Vodič dorazil.", "IN_PROGRESS" to "Jazda prebieha.", "COMPLETED" to "Jazda bola dokončená.")) {
            waitText(text)
            if (status != "COMPLETED") waitText("EČV I22TESTA")
            control("/c/observed/$status")
        }
        control("/c/assert-main")
        File(context.noBackupFilesDir, "i25-c-prepared.json").writeText(JSONObject().put("pid", android.os.Process.myPid()).put("bookingId", id).toString())
    }
    @Test fun completedHistoryAfterHostDeathAndRealCancelAcceptRace() = runBlocking<Unit> {
        config(); val before = JSONObject(File(context.noBackupFilesDir, "i25-c-prepared.json").readText())
        assertNotEquals(before.getInt("pid"), android.os.Process.myPid())
        waitText("Kam to bude?"); click("Moje jazdy"); waitText("Dokončená")
        compose.onNodeWithTag("booking-" + before.getString("bookingId")).performScrollTo().performClick(); waitText("Jazda dokončená"); control("/c/history")
        click("Úvod"); awaitState { it.getBoolean("raceShiftReady") }
        val race = create(); control("/c/race-adopt/$race")
        click("Zrušiť jazdu"); waitText("Zrušiť hľadanie vodiča?"); control("/c/race-customer-ready")
        awaitState { it.getBoolean("raceDriverReady") }; click("Potvrdiť zrušenie")
        var outcome = control("/c/race-result")
        withTimeout(45000) { while (!outcome.getBoolean("done")) { delay(200); outcome = control("/c/race-result") } }
        val assigned = outcome.getString("status") == "ASSIGNED"
        waitText(if (assigned) "Vodič prijal jazdu." else "Objednávka bola zrušená.")
        compose.onNodeWithText("Zrušiť jazdu").assertDoesNotExist(); control("/c/assert-race"); control("/c/race-observed")
        File(context.noBackupFilesDir, "i25-c-customer-results.json").writeText("{\"status\":\"PASS\",\"realCashBooking\":true,\"observedSearchingAssignedArrivedInProgressCompleted\":true,\"historyAfterProcessDeath\":true,\"realAndroidCancelAcceptRace\":true}")
    }
}
