package eu.taxido.customer

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.app.CustomerApplication
import eu.taxido.customer.app.MainActivity
import eu.taxido.customer.feature.booking.BookingViewModel
import eu.taxido.customer.feature.route.RouteViewModel
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/**
 * INT-05 checkout and payment against the real local Spring Boot + PostgreSQL stack with the SYNTHETIC GoPay provider
 * (never a live or sandbox GoPay). One scenario per fixture run; run process-death tests as two instrumentations.
 */
class CheckoutPaymentE2eDeviceTest {
    @get:Rule(order = 0) val privacy = RouteE2ePrivacyRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private fun fixture(): JSONObject {
        check(InstrumentationRegistry.getArguments().getString("i24Live") == "yes")
        return JSONObject(File(context.noBackupFilesDir, "i24-test-fixture.json").readText())
    }
    private fun control(config: JSONObject, path: String): JSONObject {
        val connection = URI("http://127.0.0.1:18141$path").toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"; connection.setRequestProperty("Authorization", "Bearer ${config.getString("controlKey")}")
            connection.connectTimeout = 20000; connection.readTimeout = 60000
            check(connection.responseCode == 200) { "I24 private server assertion failed" }
            return JSONObject(connection.inputStream.bufferedReader().readText())
        } finally { connection.disconnect() }
    }
    private fun waitText(text: String, millis: Long = 30000) {
        try { compose.waitUntil(millis) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() } }
        catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            val state = bookings().state.value // redacted diagnostics: status enums and the visible customer messages only
            throw AssertionError("missing text '$text'; failure=${state.failure} code=${state.code} busy=${state.busy} payment=${state.payment?.status} gw=${state.payment?.gwUrl != null} screen=" +
                compose.onRoot().printToString(30).lines().filter { it.contains("Text =") }.joinToString("|").take(1500))
        }
    }
    private fun click(text: String) {
        if (text == "Zrušiť vyhľadávanie") compose.awaitKeyboard(compose.activity.window.decorView)
        compose.waitUntil(30000) { compose.onAllNodes((hasText(text, substring = true) or hasContentDescription(text)) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode((hasText(text, substring = true) or hasContentDescription(text)) and hasClickAction()).scrollToVisible().performClick()
    }
    private fun fill(label: String, value: String) { compose.onNode(hasSetTextAction() and hasText(label)).scrollToVisible().performTextReplacement(value) }
    private fun bookings() = ViewModelProvider(compose.activity)[BookingViewModel::class.java]
    private fun point(lat: String, lon: String) = compose.runOnIdle { ViewModelProvider(compose.activity)[RouteViewModel::class.java].point(syntheticPoint(lat, lon)) }
    private fun gatewayMonitor() = instrumentation.addMonitor(IntentFilter(Intent.ACTION_VIEW).apply { addDataScheme("https"); addDataScheme("http") },
        Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)

    private fun login(config: JSONObject) {
        privacy.stage = "i24-checkout-login"
        waitText("Prihlásenie"); fill("E-mail", config.getString("checkoutEmail")); fill("Heslo", config.getString("password")); click("Prihlásiť sa")
        compose.waitUntil(30000) { compose.onAllNodesWithTag("customer-home-search").fetchSemanticsNodes().isNotEmpty() }
    }
    /** Home -> editor A/B -> four estimates -> selected category -> authoritative quote -> checkout. */
    private fun reachCheckout() {
        privacy.stage = "i24-checkout-route"
        click("Kam cestujete?"); click("Zrušiť vyhľadávanie"); click("Nástup"); point("48.1", "17.1"); click("Cieľ"); point("48.2", "17.2")
        click("Pokračovať ku kategórii")
        waitText("Vybrať Comfort"); click("Vybrať Comfort")
        // The binding offer opens checkout by itself; there is no separate summary step.
        waitText("Potvrďte svoju jazdu"); waitText("1.23 € s DPH")
    }
    private fun payAndWaitForIntent(config: JSONObject): String {
        privacy.stage = "i24-checkout-pay"
        compose.onNodeWithText("Pokračovať k platbe").performScrollTo().performClick()
        runCatching { compose.onNodeWithText("Pokračovať k platbe", substring = true).performClick() } // a second tap while the action shows progress must not start another command
        try { compose.waitUntil(45000) { bookings().state.value.pending?.intentId != null && !bookings().state.value.busy } }
        catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            val state = bookings().state.value
            // Redacted diagnostics only: server error code and the visible customer messages.
            throw AssertionError("payment intent not pending; failure=${state.failure} code=${state.code} busy=${state.busy} ready=${state.ready} payment=${state.payment?.status} screen=" +
                compose.onRoot().printToString(30).lines().filter { it.contains("Text =") }.joinToString("|").take(1500))
        }
        val intent = bookings().state.value.pending!!.intentId.toString()
        val counts = control(config, "/counts")
        assertEquals(1, counts.getInt("intents")); assertEquals(0, counts.getInt("bookingRows"))
        return intent
    }

    @Test fun cardPaymentCreatesOneIntentAuthorizesAndContinuesToTheActiveRide() {
        val config = fixture(); val gateway = gatewayMonitor()
        try {
            login(config); reachCheckout()
            waitText("z toho DPH"); compose.onNodeWithText("Upraviť trasu").assertExists()
            compose.onNodeWithText("Platba kartou cez GoPay").assertExists(); compose.onNodeWithText("Hotovosť").assertDoesNotExist()
            val intent = payAndWaitForIntent(config)
            control(config, "/batch") // the real worker creates the synthetic GoPay payment; the gateway URL then reaches the app
            waitText("Otvoriť GoPay", 60000) // the gateway URL is known; the payment is neither paid nor confirmed yet
            compose.onNodeWithText("Zaplatené", substring = true).assertDoesNotExist()
            compose.waitUntil(15000) { gateway.hits >= 1 }; assertEquals(1, gateway.hits) // the gateway opens once, by itself
            assertEquals(1, control(config, "/counts").getInt("intentPosts"))
            // Only the verified server-side authorization creates the booking; the app then continues to the active ride.
            privacy.stage = "i24-checkout-authorize"
            control(config, "/authorize/$intent")
            waitText("Hľadáme dostupného vodiča.", 60000)
            val counts = control(config, "/counts")
            assertEquals(1, counts.getInt("intents")); assertEquals(1, counts.getInt("bookingRows")); assertEquals(1, counts.getInt("intentPosts"))
        } finally { instrumentation.removeMonitor(gateway) }
    }

    @Test fun providerCancellationIsAKnownFailureAndCreatesNoBooking() {
        val config = fixture(); val gateway = gatewayMonitor()
        try {
            login(config); reachCheckout()
            val intent = payAndWaitForIntent(config)
            control(config, "/cancel/$intent")
            waitText("Platba bola zrušená. Objednávka nevznikla.", 60000)
            compose.onNodeWithText("Hľadáme dostupného vodiča.").assertDoesNotExist()
            val counts = control(config, "/counts"); assertEquals(0, counts.getInt("bookingRows")); assertEquals(1, counts.getInt("intents"))
        } finally { instrumentation.removeMonitor(gateway) }
    }

    @Test fun lostIntentResponseIsReplayedWithTheOriginalKeyWithoutASecondIntent() {
        val config = fixture(); val gateway = gatewayMonitor()
        try {
            login(config); reachCheckout()
            control(config, "/loss-intent")
            compose.onNodeWithText("Pokračovať k platbe").performScrollTo().performClick()
            waitText("Výsledok pôvodnej objednávky nie je potvrdený.", 60000)
            assertEquals(1, control(config, "/counts").getInt("intentPosts"))
            click("Overiť pôvodnú objednávku opätovným odoslaním"); click("Opätovne odoslať pôvodnú objednávku")
            compose.waitUntil(60000) { bookings().state.value.payment != null && !bookings().state.value.busy }
            val counts = control(config, "/counts")
            assertEquals(2, counts.getInt("intentPosts")); assertEquals(1, counts.getInt("intents")); assertEquals(0, counts.getInt("bookingRows"))
        } finally { instrumentation.removeMonitor(gateway) }
    }

    @Test fun pendingPaymentSurvivesActivityRecreationWithoutANewIntentOrGateway() {
        val config = fixture(); val gateway = gatewayMonitor()
        try {
            login(config); reachCheckout()
            val intent = payAndWaitForIntent(config)
            control(config, "/batch"); waitText("Otvoriť GoPay", 60000)
            compose.waitUntil(15000) { gateway.hits >= 1 }
            compose.activityRule.scenario.recreate()
            waitText("Otvoriť GoPay", 60000)
            assertEquals(intent, bookings().state.value.pending!!.intentId.toString())
            assertEquals(1, gateway.hits) // restoring never reopens the gateway by itself
            val counts = control(config, "/counts"); assertEquals(1, counts.getInt("intents")); assertEquals(1, counts.getInt("intentPosts"))
            control(config, "/authorize/$intent"); waitText("Hľadáme dostupného vodiča.", 60000)
        } finally { instrumentation.removeMonitor(gateway) }
    }

    @Test fun anotherAccountNeverRestoresOrReadsThePreviousCustomersPayment() {
        val config = fixture(); val gateway = gatewayMonitor()
        try {
            login(config); reachCheckout()
            val intent = payAndWaitForIntent(config)
            control(config, "/batch"); waitText("Otvoriť GoPay", 60000)
            // The server hides a foreign intent from another authenticated customer.
            assertTrue(control(config, "/foreign-intent/$intent").getBoolean("hidden"))
            privacy.stage = "i24-checkout-account-switch"
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(15000) { compose.onAllNodes(hasText("Účet") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
            click("Účet"); click("Osobné údaje"); click("Odhlásiť sa"); waitText("Server potvrdil odhlásenie.")
            fill("E-mail", config.getString("otherEmail")); fill("Heslo", config.getString("password")); click("Prihlásiť sa")
            compose.waitUntil(30000) { compose.onAllNodesWithTag("customer-home-search").fetchSemanticsNodes().isNotEmpty() }
            assertNull(bookings().state.value.pending); assertNull(bookings().state.value.payment)
            compose.onNodeWithText("Overiť objednávku").assertDoesNotExist()
            compose.onNodeWithText("Otvoriť GoPay").assertDoesNotExist()
            assertEquals(1, gateway.hits)
            val counts = control(config, "/counts"); assertEquals(1, counts.getInt("intents")); assertEquals(1, counts.getInt("intentPosts"))
            assertEquals(0, counts.getInt("bookingRows"))
        } finally { instrumentation.removeMonitor(gateway) }
    }

    /** Stage one of process death: leave an unfinished payment behind. Stage two must run in a fresh process. */
    @Test fun processDeathStageOnePreparesAnUnfinishedPayment() {
        val config = fixture(); val gateway = gatewayMonitor()
        try { login(config); reachCheckout(); payAndWaitForIntent(config); control(config, "/batch"); compose.waitUntil(30000) { gateway.hits >= 1 } }
        finally { instrumentation.removeMonitor(gateway) }
    }
    @Test fun processDeathStageTwoRecoversTheOriginalPaymentAndContinuesToTheActiveRide() {
        val config = fixture()
        compose.waitUntil(60000) { bookings().state.value.pending?.intentId != null }
        // After process death the app restarts on Home, which offers the unfinished payment; nothing is redirected or recreated.
        waitText("Overiť objednávku"); click("Overiť objednávku"); waitText("Overenie objednávky")
        val intent = bookings().state.value.pending!!.intentId.toString()
        val counts = control(config, "/counts"); assertEquals(1, counts.getInt("intents")); assertEquals(1, counts.getInt("intentPosts"))
        compose.onNodeWithText("Pokračovať k platbe").assertDoesNotExist() // no second payment can be started
        control(config, "/authorize/$intent"); waitText("Hľadáme dostupného vodiča.", 60000)
        assertEquals(1, control(config, "/counts").getInt("bookingRows"))
    }
}
