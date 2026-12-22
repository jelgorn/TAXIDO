package eu.taxido.customer

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.ui.test.*
import eu.taxido.customer.feature.booking.BookingStatus
import eu.taxido.customer.feature.booking.BookingViewModel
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
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/**
 * Real production Activity, bearer and Keystore; private isolated fixture with the SYNTHETIC GoPay provider, no capture bypass.
 * Card only: the app creates one payment intent and the server alone creates the booking after a verified authorization.
 */
class BookingCreateE2eDeviceTest {
    @get:Rule(order = 0) val privacy = RouteE2ePrivacyRule()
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
            call.requestMethod = "POST"; call.connectTimeout = 3000; call.readTimeout = 75000
            call.setRequestProperty("Authorization", "Bearer " + c.getString("controlKey"))
            check(call.responseCode == 200) { "I25-A isolated invariant failed" }
            return JSONObject(call.inputStream.bufferedReader().use { it.readText() })
        } finally { call.disconnect() }
    }
    private fun waitText(text: String) { compose.waitUntil(30000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() } }
    private fun click(text: String) {
        if (text == "Zrušiť vyhľadávanie") compose.awaitKeyboard(compose.activity.window.decorView)
        // Icon-only controls (home, back) expose a content description instead of text.
        val action = (hasText(text) or hasContentDescription(text)) and hasClickAction()
        compose.waitUntil(30000) { compose.onAllNodes(action and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(action).scrollToVisible().performClick()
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
    private fun logout() { click("Účet"); click("Odhlásiť sa"); waitText("Server potvrdil odhlásenie.") }
    private fun bookings() = ViewModelProvider(compose.activity)[BookingViewModel::class.java]
    /** The hosted gateway is never opened; only the intent launch is intercepted. */
    private fun <T> withoutGateway(block: () -> T): T {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(IntentFilter(Intent.ACTION_VIEW).apply { addDataScheme("https"); addDataScheme("http") },
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        try { return block() } finally { instrumentation.removeMonitor(monitor) }
    }
    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    @Test fun createLostResponseAccountIsolationAndPrepareProcessDeath() = withoutGateway { runBlocking<Unit> {
        val c = fixture(); privacy.stage = "i25-a-login"
        login(c.getString("email"), c.getString("password"))
        click("Kam cestujete?"); click("Zrušiť vyhľadávanie"); click("Nástup"); fixturePoint("48.1", "17.1"); click("Cieľ"); fixturePoint("48.2", "17.2")
        // The binding offer for the selected category opens checkout by itself.
        click("Pokračovať ku kategórii"); click("Vybrať Comfort"); waitText("Potvrďte svoju jazdu"); waitText("1.23 € s DPH")
        compose.onNodeWithText("Platba kartou cez GoPay").assertExists(); compose.onNodeWithText("Hotovosť").assertDoesNotExist()
        control(c, "/counts").let { assertEquals(0, it.getInt("posts")); assertEquals(0, it.getInt("intents")); assertEquals(1, it.getInt("quotes")) }
        control(c, "/loss"); privacy.stage = "i25-a-committed-loss"
        click("Pokračovať k platbe"); waitText("Výsledok pôvodnej objednávky nie je potvrdený.")
        val committed = control(c, "/assert-one")
        val a = auth.state.value.identity!!.accountId; val pending = androidBookingStore(context).load(a)!!
        val keyHash = digest(pending.key); assertEquals(committed.getString("keyHash"), keyHash)
        val bytes = File(context.noBackupFilesDir, "booking-intents.v1").listFiles()!!.single().readBytes()
        assertFalse(bytes.toString(Charsets.UTF_8).contains(pending.key)); assertFalse(bytes.toString(Charsets.UTF_8).contains(a.toString()))
        privacy.stage = "i25-a-account-switch"
        click("Späť"); waitHome(); logout() // an unconfirmed payment never returns to the editor
        login(c.getString("otherEmail"), c.getString("password")); compose.onNodeWithText("Overiť objednávku").assertDoesNotExist()
        // No booking exists before authorization, so the foreign resource is the intent; the foreign booking is checked after it is created.
        control(c, "/reads")
        try { auth.payment(PaymentIntentRequest.Read(pending.intentId!!), auth.state.value.epoch); fail("Foreign payment intent exposed") }
        catch (error: AuthException) { assertEquals(Failure.NOT_FOUND, error.failure) }
        control(c, "/hide-reads")
        assertNull(androidBookingStore(context).load(auth.state.value.identity!!.accountId))
        assertNull(bookings().state.value.pending); assertNull(bookings().state.value.payment)
        assertNotNull(androidBookingStore(context).load(a))
        logout()
        login(c.getString("email"), c.getString("password")); click("Overiť objednávku"); waitText("Výsledok pôvodnej objednávky nie je potvrdený.")
        control(c, "/counts").let { assertEquals(1, it.getInt("posts")); assertEquals(1, it.getInt("intents")); assertEquals(0, it.getInt("bookingRows")) }
        File(context.noBackupFilesDir, "i25-a-prepared.json").writeText(JSONObject().put("keyHash", keyHash).put("processIdBefore", android.os.Process.myPid()).put("accountIsolation", true).toString())
    } }
    @Test fun afterHostDeathReadOnlyRecoveryAndExplicitOriginalReplay() = withoutGateway { runBlocking<Unit> {
        val c = fixture(); privacy.stage = "i25-a-after-process-death"
        compose.waitUntil(30000) { auth.state.value.status == SessionStatus.AUTHENTICATED }
        val prepared = JSONObject(File(context.noBackupFilesDir, "i25-a-prepared.json").readText())
        assertNotEquals(prepared.getInt("processIdBefore"), android.os.Process.myPid())
        val account = auth.state.value.identity!!.accountId
        val restored = androidBookingStore(context).load(account)!!
        assertEquals(prepared.getString("keyHash"), digest(restored.key))
        waitHome(); click("Overiť objednávku"); waitText("Výsledok pôvodnej objednávky nie je potvrdený.")
        compose.onNodeWithText("Pokračovať k platbe").assertDoesNotExist() // no second payment can be started
        assertEquals(1, control(c, "/counts").getInt("posts"))
        privacy.stage = "i25-a-explicit-replay"
        click("Overiť pôvodnú objednávku opätovným odoslaním"); waitText("Overiť pôvodnú objednávku?")
        assertEquals(1, control(c, "/counts").getInt("posts"))
        click("Opätovne odoslať pôvodnú objednávku")
        compose.waitUntil(30000) { control(c, "/counts").getInt("posts") == 2 }
        assertEquals(prepared.getString("keyHash"), control(c, "/assert-replay").getString("keyHash"))
        // The replay confirmed the original intent, not a ride: the durable record stays until the server creates the booking.
        control(c, "/reads"); compose.waitUntil(30000) { bookings().state.value.payment?.id == restored.intentId }
        assertEquals(restored.key, androidBookingStore(context).load(account)!!.key); assertNull(bookings().state.value.booking)
        privacy.stage = "i25-a-authorize"
        control(c, "/authorize/${restored.intentId}"); control(c, "/assert-booked")
        compose.waitUntil(60000) { bookings().state.value.booking != null }; waitText("Hľadáme dostupného vodiča.")
        val booking = bookings().state.value.booking!!
        assertEquals(BookingStatus.SEARCHING, booking.status); assertEquals("CARD", booking.paymentMethod); assertEquals(restored.quoteId, booking.quoteId)
        assertEquals(control(c, "/booking").getString("bookingId"), booking.id.toString())
        assertNull(androidBookingStore(context).load(account))
        privacy.stage = "i25-a-foreign-booking"
        click("Späť"); logout(); login(c.getString("otherEmail"), c.getString("password"))
        try { auth.booking(BookingRequest.Detail(booking.id), auth.state.value.epoch); fail("Foreign booking exposed") }
        catch (error: AuthException) { assertEquals(Failure.NOT_FOUND, error.failure) }
        compose.onNodeWithText("Otvoriť aktívnu jazdu").assertDoesNotExist()
        logout(); login(c.getString("email"), c.getString("password")) // the ride scenario continues with this session
        control(c, "/assert-booked")
        File(context.noBackupFilesDir, "i25-a-device-results.json").writeText("{\"status\":\"PASS\",\"realSpring\":true,\"cardConfirmation\":true,\"syntheticGoPay\":true,\"durableKeystore\":true,\"committedLoss\":true,\"processDeath\":true,\"readOnlyFirst\":true,\"explicitSameKeyReplay\":true,\"accountIsolation\":true}")
    } }
}
