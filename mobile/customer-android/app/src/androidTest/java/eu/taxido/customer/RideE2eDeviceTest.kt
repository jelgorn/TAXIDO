package eu.taxido.customer

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.app.*
import eu.taxido.customer.core.auth.SessionStatus
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Runs after the A fault scenario on the same isolated real Spring fixture. */
class RideE2eDeviceTest {
    @org.junit.Before fun enableFixtureDiagnostics() { compose.activity.intent.putExtra("taxido.test.routeDiagnostics", true) }
    @get:Rule(order = 0) val privacy = CustomerPrivacyRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun config(): JSONObject {
        check(InstrumentationRegistry.getArguments().getString("i25A") == "yes")
        return JSONObject(File(context.noBackupFilesDir, "i25-a-fixture.json").readText())
    }
    private fun control(path: String): JSONObject {
        val c = config(); val call = URI("http://127.0.0.1:18141$path").toURL().openConnection() as HttpURLConnection
        try { call.requestMethod = "POST"; call.setRequestProperty("Authorization", "Bearer " + c.getString("controlKey"))
            call.connectTimeout = 3000; call.readTimeout = 15000; check(call.responseCode == 200)
            return JSONObject(call.inputStream.bufferedReader().use { it.readText() })
        } finally { call.disconnect() }
    }
    private fun waitText(text: String) { privacy.stage = "b-wait-" + text; compose.waitUntil(30000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() } }
    private fun click(text: String) {
        privacy.stage = "b-click-" + text
        compose.waitUntil(10000) { compose.onAllNodes(hasText(text) and hasClickAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode((hasText(text) or hasContentDescription(text)) and hasClickAction()).scrollToVisible().performClick()
    }
    private fun coordinate(lat: String, lon: String) {
        if (compose.onAllNodes(hasSetTextAction() and hasText("Zemepisná šírka")).fetchSemanticsNodes().isEmpty()) click("Diagnostika / test súradníc")
        compose.onNode(hasSetTextAction() and hasText("Zemepisná šírka")).scrollToVisible().performTextReplacement(lat)
        compose.onNode(hasSetTextAction() and hasText("Zemepisná dĺžka")).scrollToVisible().performTextReplacement(lon)
        click("Potvrdiť testovací bod")
    }
    private fun quote() {
        click("Vyhľadať cieľ"); click("Zrušiť vyhľadávanie"); click("Miesto nástupu"); coordinate("48.1", "17.1"); click("Cieľ jazdy"); coordinate("48.2", "17.2")
        click("Pridať zastávku (0/8)"); coordinate("48.15", "17.15")
        click("Pokračovať ku kategórii"); click("Economy"); click("Skontrolovať trasu a cenu"); click("Potvrdiť výpočet ceny")
        waitText("2.46 € s DPH"); click("Pokračovať k objednávke"); waitText("Potvrďte svoju jazdu")
    }
    @Test fun multipleActiveBookingsCommittedCancelLossAndHistory() {
        privacy.stage = "i25-b-multiple-cancel"
        control("/reads"); waitText("Kam to bude?")
        val first = control("/booking").getString("bookingId")
        quote(); click("Potvrdiť objednávku"); waitText("Objednávka je potvrdená"); click("Sledovať jazdu"); waitText("Hľadáme dostupného vodiča.")
        click("Moje jazdy")
        compose.waitUntil(10000) { compose.onAllNodes(hasContentDescription("Detail jazdy") and hasClickAction()).fetchSemanticsNodes().size == 2 }
        compose.onNodeWithTag("booking-$first").assertExists()
        val buttons = compose.onAllNodes(hasContentDescription("Detail jazdy") and hasClickAction())
        buttons[0].scrollToVisible().performClick(); waitText("Hľadáme dostupného vodiča.")
        control("/cancel-loss"); click("Zrušiť jazdu"); waitText("Zrušiť hľadanie vodiča?"); click("Potvrdiť zrušenie")
        waitText("Jazda zrušená"); compose.onNodeWithText("Zrušiť jazdu").assertDoesNotExist(); control("/assert-b")
        compose.onNodeWithContentDescription("Späť").performClick(); compose.waitUntil(10000) { compose.onAllNodes(hasContentDescription("Detail jazdy") and hasClickAction()).fetchSemanticsNodes().size == 2 }
        waitText("Zrušená")
        compose.onNode(hasContentDescription("Detail jazdy") and hasText("Zrušená") and hasClickAction()).scrollToVisible().performClick(); waitText("Jazda zrušená")
        File(context.noBackupFilesDir, "i25-b-before.json").writeText(JSONObject().put("pid", android.os.Process.myPid()).toString())
    }
    @Test fun historyAfterProcessDeathAndQuoteExpiresBeforeConfirmation() = runBlocking<Unit> {
        privacy.stage = "i25-b-history-restart-expiry"
        val before = JSONObject(File(context.noBackupFilesDir, "i25-b-before.json").readText()); assertNotEquals(before.getInt("pid"), android.os.Process.myPid())
        val auth = (context.applicationContext as CustomerApplication).auth!!
        compose.waitUntil(30000) { auth.state.value.status == SessionStatus.AUTHENTICATED }
        waitText("Kam to bude?"); click("Moje jazdy"); waitText("Zrušená")
        compose.onNode(hasContentDescription("Detail jazdy") and hasText("Zrušená") and hasClickAction()).scrollToVisible().performClick(); waitText("Jazda zrušená")
        click("Úvod"); quote(); val count = control("/counts").getInt("posts")
        compose.waitUntil(40000) { compose.onAllNodesWithText("Cenová ponuka už nie je platná. Vráťte sa na trasu.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Potvrdiť objednávku").scrollToVisible().assertIsNotEnabled(); assertEquals(count, control("/counts").getInt("posts"))
        File(context.noBackupFilesDir, "i25-b-device-results.json").writeText("{\"status\":\"PASS\",\"multipleActive\":true,\"cancelCommittedLoss\":true,\"historyAfterProcessDeath\":true,\"expiredQuoteNoPost\":true}")
    }
}
