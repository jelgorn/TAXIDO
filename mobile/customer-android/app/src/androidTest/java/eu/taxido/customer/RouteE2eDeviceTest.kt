package eu.taxido.customer

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.app.CustomerApplication
import eu.taxido.customer.app.MainActivity
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.feature.route.RouteViewModel
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Requires the opt-in isolated Spring/PostgreSQL/Mailpit/Routes fixture; no Google key. */
class RouteE2eDeviceTest {
    @get:Rule(order = 0) val privacy = RouteE2ePrivacyRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val auth get() = (context.applicationContext as CustomerApplication).auth!!
    private fun waitHome() { compose.waitUntil(30000) { compose.onAllNodesWithTag("customer-home-search").fetchSemanticsNodes().isNotEmpty() } }
    private fun model() = ViewModelProvider(compose.activity)[RouteViewModel::class.java]
    private fun fixture(): JSONObject {
        check(InstrumentationRegistry.getArguments().getString("i24Live") == "yes")
        return JSONObject(File(context.noBackupFilesDir, "i24-test-fixture.json").readText())
    }
    private fun control(config: JSONObject, path: String): JSONObject {
        val connection = URI("http://127.0.0.1:18141$path").toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"; connection.setRequestProperty("Authorization", "Bearer ${config.getString("controlKey")}")
            connection.connectTimeout = 10000; connection.readTimeout = 10000
            check(connection.responseCode == 200) { "I24 private server assertion failed" }
            return JSONObject(connection.inputStream.bufferedReader().readText())
        } finally { connection.disconnect() }
    }
    private fun waitText(text: String) { compose.waitUntil(30000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() } }
    private fun click(text: String) {
        // Icon-only controls (for example the home button) expose a content description instead of text.
        compose.waitUntil(30000) { compose.onAllNodes((hasText(text, substring = true) or hasContentDescription(text)) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode((hasText(text) or hasContentDescription(text)) and hasClickAction()).scrollToVisible().performClick()
    }
    private fun fill(label: String, value: String) { compose.onNode(hasSetTextAction() and hasText(label)).scrollToVisible().performTextReplacement(value) }
    private fun fixturePoint(lat: String, lon: String) {
        compose.runOnIdle {
            val model = ViewModelProvider(compose.activity)[RouteViewModel::class.java]
            model.point(syntheticPoint(lat, lon))
        }
    }
    /** A binding offer opens checkout directly, without a separate summary step. */
    private fun checkout(price: String) { waitText("Potvrďte svoju jazdu"); waitText(price) }
    private fun quote() { click("Potvrdiť výpočet ceny"); compose.waitUntil(30000) { !model().state.value.busy } }
    @Test fun realQuoteInvalidationErrorsLossAndAccountIsolation() {
        val config = fixture(); privacy.stage = "i24-login"
        waitText("Prihlásenie"); fill("E-mail", config.getString("email")); fill("Heslo", config.getString("password")); click("Prihlásiť sa")
        waitHome(); click("Účet"); click("Osobné údaje"); waitText("Doplňte svoj profil"); click("Späť"); click("Domov"); click("Kam cestujete?"); compose.closeSearch(compose.activity.window.decorView); click("Nástup"); waitText("Mapa teraz nie je dostupná"); compose.closeSearch(compose.activity.window.decorView)
        compose.onNodeWithText("Diagnostika / test súradníc").assertDoesNotExist()
        click("Pokračovať ku kategórii"); waitText("Vyberte a potvrďte všetky body trasy.")
        assertEquals(0, control(config, "/counts").getInt("posts"))
        fixturePoint("48.1", "17.1"); click("Cieľ"); fixturePoint("48.2", "17.2")
        // Rotation recreates Activity while the memory-only ViewModel retains confirmed points.
        compose.activityRule.scenario.recreate(); waitText("Kam cestujete?")
        assertNotNull(model().state.value.draft.pickup); assertNotNull(model().state.value.draft.dropoff)
        compose.activityRule.scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(15000) { compose.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE }
        assertNotNull(model().state.value.draft.dropoff)
        compose.activityRule.scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        compose.waitUntil(15000) { compose.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT }
        click("Pokračovať ku kategórii"); waitText("Orientačný odhad ceny.")
        compose.onNodeWithText("Skontrolovať trasu a cenu").assertDoesNotExist() // the vehicle panel owns the only action
        assertEquals(0, control(config, "/counts").getInt("posts"))
        privacy.stage = "i24-economy"; click("Vybrať Economy"); checkout("1,23\u00A0€ s DPH"); control(config, "/assert-economy")
        // INT-04: the production panel priced all four categories from public ride-options requests that carried
        // neither Authorization nor Cookie; the binding quote exists only for the selected category.
        val publicCounts = control(config, "/counts")
        assertTrue(publicCounts.getInt("estimates") >= 1); assertEquals(0, publicCounts.getInt("estimatesAuthenticated"))
        assertEquals(1, publicCounts.getInt("posts"))
        val economy = model().state.value.quote!!.quoteId
        // The checkout has one way back: the vehicle step, the editor, then Home; nothing is lost on the way.
        click("Späť"); waitText("Potvrdená cena"); click("Späť"); waitText("Kam cestujete?"); click("Späť"); waitHome()
        compose.onNodeWithText("Kam cestujete?").assertIsDisplayed(); click("Účet"); click("Osobné údaje"); click("Späť"); click("Domov"); click("Kam cestujete?"); compose.closeSearch(compose.activity.window.decorView)
        // The editor reopens at step 1 with the complete draft; the retained quote must be shown again without a new POST.
        privacy.stage = "i24-retained-quote"
        click("Pokračovať ku kategórii"); waitText("Potvrdená cena"); click("Pokračovať")
        checkout("1,23\u00A0€ s DPH"); assertEquals(economy, model().state.value.quote!!.quoteId)
        assertEquals(1, control(config, "/counts").getInt("posts"))
        click("Späť"); waitText("Potvrdená cena"); click("Zmeniť kategóriu"); click("Business"); assertNull(model().state.value.quote)
        assertNull(model().state.value.draft.quoteReference); assertEquals(1, control(config, "/counts").getInt("posts"))
        privacy.stage = "i24-business"; click("Vybrať Business"); checkout("2,46\u00A0€ s DPH"); control(config, "/assert-business")
        assertNotEquals(economy, model().state.value.quote!!.quoteId)
        assertEquals(2, control(config, "/counts").getInt("posts"))
        privacy.stage = "i24-expiry"
        compose.waitUntil(35000) { model().state.value.expired }; waitText("Cenová ponuka už neplatí.")
        compose.onNodeWithText("Pokračovať k platbe").assertDoesNotExist(); compose.onNodeWithText("Obnoviť cenu").assertExists()
        click("Späť"); waitText("Vyberte vozidlo"); waitText("Cenová ponuka už neplatí.")
        compose.onNodeWithText("Pokračovať").assertDoesNotExist(); assertEquals(2, control(config, "/counts").getInt("posts"))
        // Refreshing after expiry is explicit, keeps the category and never creates a quote by itself.
        click("Obnoviť ceny"); waitText("Vybrať Business"); assertEquals(2, control(config, "/counts").getInt("posts"))
        privacy.stage = "i24-response-loss"; control(config, "/loss"); click("Vybrať Business")
        waitText("Odpoveď neprišla."); val counts = control(config, "/counts")
        assertEquals(3, counts.getInt("posts")); assertEquals(3, counts.getInt("quotes")); assertNull(model().state.value.quote)
        compose.onNodeWithText("Potvrďte svoju jazdu").assertDoesNotExist()
        // No automatic business retry while idle or after a foreground revalidation.
        compose.activityRule.scenario.recreate(); waitText("Vyberte vozidlo"); waitText("Odpoveď neprišla.")
        assertEquals(3, control(config, "/counts").getInt("posts"))
        privacy.stage = "i24-no-route"; control(config, "/no-route"); click("Vybrať Business"); waitText("nenašla cestná trasa")
        privacy.stage = "i24-unavailable"; control(config, "/unavailable"); click("Vybrať Business"); waitText("Cestnú trasu teraz nemožno overiť.")
        compose.onNodeWithText("Potvrďte svoju jazdu").assertDoesNotExist(); assertEquals(5, control(config, "/counts").getInt("posts"))
        // Without estimates for the changed route the separate summary step stays the fallback, including the read-only quote check.
        privacy.stage = "i24-fallback"
        click("Späť"); click("Nástup"); fixturePoint("47.1", "17.1"); assertNull(model().state.value.quote)
        click("Pokračovať ku kategórii"); compose.waitUntil(30000) { model().offers.value.failure != null }
        control(config, "/ok"); click("Skontrolovať trasu a cenu"); waitText("Zhrnutie jazdy"); quote(); waitText("€ s DPH")
        click("Overiť existujúcu ponuku"); compose.waitUntil(30000) { !model().state.value.busy }
        assertEquals(6, control(config, "/counts").getInt("posts"))
        // Approved product invariant: local/isolated mode has no hosted coverage rejection (ROUTING_OUTSIDE_COVERAGE is unit-tested).
        // Changing the pickup invalidates the previous quote and the server issues a fresh, server-priced quote for the new route.
        waitText("€ s DPH"); val changed = model().state.value.quote!!
        assertNotEquals(economy, changed.quoteId); assertNotNull(model().state.value.draft.quoteReference)
        assertEquals(changed.quoteId, model().state.value.draft.quoteReference)
        assertEquals(0, control(config, "/counts").getInt("bookings")); control(config, "/assert-business")
        privacy.stage = "i24-account-switch"; click("Späť"); waitText("Vyberte vozidlo"); click("Späť"); click("Späť"); waitHome(); click("Účet"); click("Odhlásiť sa"); waitText("Odhlásenie je potvrdené.")
        fill("E-mail", config.getString("otherEmail")); fill("Heslo", config.getString("password")); click("Prihlásiť sa"); waitHome()
        click("Kam cestujete?"); compose.closeSearch(compose.activity.window.decorView); click("Nástup"); assertNull(model().state.value.draft.pickup); assertNull(model().state.value.quote)
        fixturePoint("48.1", "17.1") // A new private draft must disappear on true process death.
        assertEquals(0, control(config, "/counts").getInt("bookings"))
        File(context.noBackupFilesDir, "i24-stage-one.json").writeText("""{"realSpring":true,"serverPricing":true,"quoteLossNoRetry":true,"accountSwitch":true,"invalidRoute":true,"rotation":true,"processIdBefore":${android.os.Process.myPid()}}""")
    }
    @Test fun afterRealProcessDeathSessionRestoresButSensitiveDraftDoesNot() {
        val config = fixture(); privacy.stage = "i24-process-death"
        compose.waitUntil(30000) { auth.state.value.status == SessionStatus.AUTHENTICATED }
        waitHome(); click("Kam cestujete?"); compose.closeSearch(compose.activity.window.decorView); click("Nástup")
        assertNull(model().state.value.draft.pickup); assertNull(model().state.value.quote)
        val counts = control(config, "/counts"); assertEquals(0, counts.getInt("bookings")); assertEquals(6, counts.getInt("posts"))
        val result = JSONObject(File(context.noBackupFilesDir, "i24-stage-one.json").readText())
        assertNotEquals(result.getInt("processIdBefore"), android.os.Process.myPid())
        result.put("processIdAfter", android.os.Process.myPid())
        result.put("processDeath", true); result.put("bookingPosts", 0); result.put("quotePosts", counts.getInt("posts")); result.put("status", "PASS")
        File(context.noBackupFilesDir, "i24-device-results.json").writeText(result.toString())
        runBlocking { auth.logout() }
    }
}

/** Keep actionable diagnostics private; Compose errors may contain credentials from login fields. */
class RouteE2ePrivacyRule : org.junit.rules.TestRule {
    var stage = "initial"
    override fun apply(base: org.junit.runners.model.Statement, description: org.junit.runner.Description) = object : org.junit.runners.model.Statement() {
        override fun evaluate() {
            try { base.evaluate() }
            catch (error: Throwable) {
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                File(context.noBackupFilesDir, "i24-private-failure.txt").writeText(error.stackTraceToString())
                throw AssertionError("I24 device failure at $stage (${error.javaClass.simpleName}); details in private test storage")
            }
        }
    }
}
