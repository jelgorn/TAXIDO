package eu.taxido.customer

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.ui.test.*
import eu.taxido.customer.core.security.androidBookingStore
import eu.taxido.customer.feature.booking.BookingViewModel
import eu.taxido.customer.feature.booking.RideViewModel
import eu.taxido.customer.feature.route.RouteViewModel
import androidx.lifecycle.ViewModelProvider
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

/** Runs after the A fault scenario on the same isolated real Spring fixture (CARD only, SYNTHETIC GoPay). */
class RideE2eDeviceTest {
    @get:Rule(order = 0) val privacy = RouteE2ePrivacyRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun waitHome() { compose.waitUntil(30000) { compose.onAllNodesWithTag("customer-home-search").fetchSemanticsNodes().isNotEmpty() } }
    private fun config(): JSONObject {
        check(InstrumentationRegistry.getArguments().getString("i25A") == "yes")
        return JSONObject(File(context.noBackupFilesDir, "i25-a-fixture.json").readText())
    }
    private fun control(path: String): JSONObject {
        val c = config(); val call = URI("http://127.0.0.1:18141$path").toURL().openConnection() as HttpURLConnection
        try { call.requestMethod = "POST"; call.setRequestProperty("Authorization", "Bearer " + c.getString("controlKey"))
            call.connectTimeout = 3000; call.readTimeout = 75000; check(call.responseCode == 200)
            return JSONObject(call.inputStream.bufferedReader().use { it.readText() })
        } finally { call.disconnect() }
    }
    private fun waitText(text: String) { privacy.stage = "b-wait-" + text; compose.waitUntil(30000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() } }
    private fun click(text: String) {
        privacy.stage = "b-click-" + text
        // Icon-only controls (home, back) expose a content description instead of text.
        val action = (hasText(text) or hasContentDescription(text)) and hasClickAction()
        compose.waitUntil(30000) { compose.onAllNodes(action and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(action).scrollToVisible().performClick()
    }
    private fun waitRideList() {
        privacy.stage = "b-wait-ride-list"
        compose.waitUntil(30000) { ViewModelProvider(compose.activity)[RideViewModel::class.java].state.value.let { it.overview && it.loaded && !it.loading } }
    }
    private fun bookings() = ViewModelProvider(compose.activity)[BookingViewModel::class.java]
    /** The hosted gateway is never opened; only the intent launch is intercepted. */
    private fun <T> withoutGateway(block: () -> T): T {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(IntentFilter(Intent.ACTION_VIEW).apply { addDataScheme("https"); addDataScheme("http") },
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        try { return block() } finally { instrumentation.removeMonitor(monitor) }
    }
    private fun fixturePoint(lat: String, lon: String) {
        compose.runOnIdle {
            val model = ViewModelProvider(compose.activity)[RouteViewModel::class.java]
            model.point(syntheticPoint(lat, lon))
        }
    }
    private fun quote() {
        click("Kam cestujete?"); compose.closeSearch(compose.activity.window.decorView); click("Nástup"); fixturePoint("48.1", "17.1"); click("Cieľ"); fixturePoint("48.2", "17.2")
        click("Pokračovať ku kategórii"); click("Vybrať Economy"); waitText("Potvrďte svoju jazdu"); waitText("1,23\u00A0€ s DPH")
    }
    /** One card intent, then only the verified authorization creates the booking and opens the active ride. */
    private fun pay(): String {
        val before = control("/counts")
        click("Pokračovať k platbe")
        compose.waitUntil(45000) { bookings().state.value.pending?.intentId != null && bookings().state.value.payment != null }
        val intent = bookings().state.value.pending!!.intentId
        control("/counts").let {
            assertEquals(before.getInt("posts") + 1, it.getInt("posts")); assertEquals(before.getInt("intents") + 1, it.getInt("intents"))
            assertEquals(before.getInt("bookingRows"), it.getInt("bookingRows"))
        }
        control("/authorize/$intent")
        compose.waitUntil(60000) { bookings().state.value.booking != null }; waitText("Hľadáme dostupného vodiča.")
        return bookings().state.value.booking!!.id.toString()
    }
    @Test fun multipleActiveBookingsCommittedCancelLossAndHistory() = withoutGateway {
        privacy.stage = "i25-b-multiple-cancel"
        control("/reads"); waitHome()
        val first = control("/booking").getString("bookingId")
        quote(); val second = pay(); assertNotEquals(first, second)
        // The ride detail has no bottom bar: back leads to the ride list.
        click("Späť"); click("Moje jazdy"); waitRideList()
        assertEquals(setOf(first, second), compose.listedRides())
        compose.listedRide(hasTestTag("booking-$second")).scrollToVisible().performClick(); waitText("Hľadáme dostupného vodiča.")
        control("/cancel-loss"); click("Zrušiť jazdu"); waitText("Zrušiť hľadanie vodiča?"); click("Potvrdiť zrušenie")
        waitText("Jazda zrušená"); compose.onNodeWithText("Zrušiť jazdu").assertDoesNotExist(); control("/assert-b")
        compose.onNodeWithContentDescription("Späť").performClick(); waitRideList()
        assertEquals(setOf(first, second), compose.listedRides())
        compose.listedRide(hasContentDescription("Detail jazdy") and hasText("Zrušená") and hasClickAction()).scrollToVisible().performClick(); waitText("Jazda zrušená")
        File(context.noBackupFilesDir, "i25-b-before.json").writeText(JSONObject().put("pid", android.os.Process.myPid()).toString())
    }
    @Test fun historyAfterProcessDeathAndQuoteExpiresBeforeConfirmation() = runBlocking<Unit> {
        privacy.stage = "i25-b-history-restart-expiry"
        val before = JSONObject(File(context.noBackupFilesDir, "i25-b-before.json").readText()); assertNotEquals(before.getInt("pid"), android.os.Process.myPid())
        val auth = (context.applicationContext as CustomerApplication).auth!!
        compose.waitUntil(30000) { auth.state.value.status == SessionStatus.AUTHENTICATED }
        waitHome(); click("Moje jazdy"); waitRideList()
        compose.listedRide(hasContentDescription("Detail jazdy") and hasText("Zrušená") and hasClickAction()).scrollToVisible().performClick(); waitText("Jazda zrušená")
        click("Späť"); click("Domov"); control("/short-quotes"); quote(); val posted = control("/counts")
        compose.onNodeWithText("Pokračovať k platbe").scrollToVisible().assertIsEnabled()
        compose.waitUntil(40000) { compose.onAllNodesWithText("Cenová ponuka už neplatí.").fetchSemanticsNodes().isNotEmpty() }
        // An expired price cannot be paid: the only action left renews it, and nothing is sent by itself.
        compose.onNodeWithText("Pokračovať k platbe").assertDoesNotExist()
        compose.onNodeWithText("Obnoviť cenu").scrollToVisible().assertIsEnabled()
        control("/counts").let { for (name in listOf("posts", "intents", "bookingRows", "bookingPosts", "quotes")) assertEquals(posted.getInt(name), it.getInt(name)) }
        assertNull(androidBookingStore(context).load(auth.state.value.identity!!.accountId))
        File(context.noBackupFilesDir, "i25-b-device-results.json").writeText("{\"status\":\"PASS\",\"multipleActive\":true,\"cancelCommittedLoss\":true,\"historyAfterProcessDeath\":true,\"expiredQuoteNoPost\":true}")
    }
}
