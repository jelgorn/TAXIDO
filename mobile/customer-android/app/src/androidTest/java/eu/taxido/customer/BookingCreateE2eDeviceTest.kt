package eu.taxido.customer

import androidx.compose.ui.test.*
import eu.taxido.customer.feature.route.RouteViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.app.*
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.security.androidBookingStore
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Real production Activity, bearer and Keystore; private isolated fixture, no capture bypass. */
class BookingCreateE2eDeviceTest {
    @get:Rule(order = 0) val privacy = CustomerPrivacyRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val auth get() = (context.applicationContext as CustomerApplication).auth!!
    private fun waitHome() { compose.waitUntil(30000) { compose.onAllNodesWithTag("customer-home-search").fetchSemanticsNodes().isNotEmpty() } }
    private fun fixture(): JSONObject {
        check(InstrumentationRegistry.getArguments().getString("i25A") == "yes")
        return JSONObject(File(context.noBackupFilesDir, "i25-a-fixture.json").readText()).also {
            check(it.getString("email").endsWith("@example.test") && BuildConfig.API_BASE_URL == "http://127.0.0.1:18140")
        }
    }
    private fun control(c: JSONObject, path: String): JSONObject {
        val call = URI("http://127.0.0.1:18141$path").toURL().openConnection() as HttpURLConnection
        try {
            call.requestMethod = "POST"; call.connectTimeout = 3000; call.readTimeout = 15000
            call.setRequestProperty("Authorization", "Bearer " + c.getString("controlKey"))
            check(call.responseCode == 200) { "I25-A isolated invariant failed" }
            return JSONObject(call.inputStream.bufferedReader().use { it.readText() })
        } finally { call.disconnect() }
    }
    private fun waitText(text: String) { compose.waitUntil(30000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() } }
    private fun click(text: String) {
        compose.waitUntil(10000) { compose.onAllNodes(hasText(text) and hasClickAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode((hasText(text) or hasContentDescription(text)) and hasClickAction()).scrollToVisible().performClick()
    }
    private fun fill(label: String, value: String) { compose.onNode(hasSetTextAction() and hasText(label)).scrollToVisible().performTextReplacement(value) }
    private fun fixturePoint(lat: String, lon: String) {
        compose.runOnIdle {
            val model = ViewModelProvider(compose.activity)[RouteViewModel::class.java]
            model.point(syntheticPoint(lat, lon))
        }
    }
    private fun login(email: String, password: String) {
        waitText("Prihlásenie"); fill("E-mail", email); fill("Heslo", password); click("Prihlásiť sa"); waitHome()
    }
    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    @Test fun createLostResponseAccountIsolationAndPrepareProcessDeath() = runBlocking<Unit> {
        val c = fixture(); privacy.stage = "i25-a-login"
        login(c.getString("email"), c.getString("password"))
        click("Kam cestujete?"); click("Zrušiť vyhľadávanie"); click("Miesto nástupu"); fixturePoint("48.1", "17.1"); click("Cieľ jazdy"); fixturePoint("48.2", "17.2")
        click("Pridať zastávku (0/8)"); fixturePoint("48.15", "17.15")
        click("Pokračovať ku kategórii"); click("Economy"); click("Skontrolovať trasu a cenu"); click("Potvrdiť výpočet ceny")
        waitText("2.46 € s DPH"); click("Pokračovať k objednávke"); waitText("Potvrďte svoju jazdu")
        compose.onNodeWithText("Hotovosť").assertExists()
        assertEquals(0, control(c, "/counts").getInt("posts"))
        control(c, "/loss"); privacy.stage = "i25-a-committed-loss"
        click("Potvrdiť objednávku"); waitText("Výsledok pôvodnej objednávky nie je potvrdený.")
        control(c, "/assert-one")
        val a = auth.state.value.identity!!.accountId; val pending = androidBookingStore(context).load(a)!!
        val keyHash = digest(pending.key)
        val bytes = File(context.noBackupFilesDir, "booking-intents.v1").listFiles()!!.single().readBytes()
        assertFalse(bytes.toString(Charsets.UTF_8).contains(pending.key)); assertFalse(bytes.toString(Charsets.UTF_8).contains(a.toString()))
        privacy.stage = "i25-a-account-switch"
        click("Späť na úvod"); click("Účet"); click("Osobné údaje"); click("Odhlásiť sa"); waitText("Server potvrdil odhlásenie.")
        login(c.getString("otherEmail"), c.getString("password")); compose.onNodeWithText("Overiť objednávku").assertDoesNotExist()
        val foreign = UUID.fromString(control(c, "/booking").getString("bookingId"))
        try { auth.booking(BookingRequest.Detail(foreign), auth.state.value.epoch); fail("Foreign booking exposed") }
        catch (error: AuthException) { assertEquals(Failure.NOT_FOUND, error.failure) }
        assertNull(androidBookingStore(context).load(auth.state.value.identity!!.accountId))
        assertNotNull(androidBookingStore(context).load(a))
        click("Účet"); click("Osobné údaje"); click("Odhlásiť sa"); waitText("Server potvrdil odhlásenie.")
        login(c.getString("email"), c.getString("password")); click("Overiť objednávku"); waitText("Výsledok pôvodnej objednávky nie je potvrdený.")
        assertEquals(1, control(c, "/counts").getInt("posts"))
        File(context.noBackupFilesDir, "i25-a-prepared.json").writeText(JSONObject().put("keyHash", keyHash).put("processIdBefore", android.os.Process.myPid()).put("accountIsolation", true).toString())
    }
    @Test fun afterHostDeathReadOnlyRecoveryAndExplicitOriginalReplay() = runBlocking<Unit> {
        val c = fixture(); privacy.stage = "i25-a-after-process-death"
        compose.waitUntil(30000) { auth.state.value.status == SessionStatus.AUTHENTICATED }
        val prepared = JSONObject(File(context.noBackupFilesDir, "i25-a-prepared.json").readText())
        assertNotEquals(prepared.getInt("processIdBefore"), android.os.Process.myPid())
        val account = auth.state.value.identity!!.accountId
        assertEquals(prepared.getString("keyHash"), digest(androidBookingStore(context).load(account)!!.key))
        waitHome(); click("Overiť objednávku"); waitText("Výsledok pôvodnej objednávky nie je potvrdený.")
        assertEquals(1, control(c, "/counts").getInt("posts"))
        privacy.stage = "i25-a-explicit-replay"
        click("Overiť pôvodnú objednávku opätovným odoslaním"); waitText("Overiť pôvodnú objednávku?")
        assertEquals(1, control(c, "/counts").getInt("posts"))
        click("Opätovne odoslať pôvodnú objednávku"); waitText("Objednávka je potvrdená"); waitText("Hľadáme dostupného vodiča.")
        assertNull(androidBookingStore(context).load(account)); control(c, "/assert-replay")
        File(context.noBackupFilesDir, "i25-a-device-results.json").writeText("{\"status\":\"PASS\",\"realSpring\":true,\"cashConfirmation\":true,\"durableKeystore\":true,\"committedLoss\":true,\"processDeath\":true,\"readOnlyFirst\":true,\"explicitSameKeyReplay\":true,\"accountIsolation\":true}")
    }
}
