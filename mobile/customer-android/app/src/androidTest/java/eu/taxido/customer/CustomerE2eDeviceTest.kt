package eu.taxido.customer

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.app.CustomerApplication
import eu.taxido.customer.app.MainActivity
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.security.androidSessionStore
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Real APK + Spring + PostgreSQL + delivered Mailpit code. No production test hook or SQL writes. */
class CustomerE2eDeviceTest {
    @get:Rule(order = 0) val privacy = CustomerPrivacyRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val auth get() = (context.applicationContext as CustomerApplication).auth!!
    private fun fixture(): JSONObject {
        val file = File(context.noBackupFilesDir, "i23-test-fixture.json")
        if (InstrumentationRegistry.getArguments().getString("i23Live") == "yes") check(file.isFile) { "I23 private fixture missing" }
        else org.junit.Assume.assumeTrue("Opt-in I23 fixture required", file.isFile)
        return JSONObject(file.readText()).also {
        require(it.getString("email").endsWith("@example.test") && it.getString("otherEmail").endsWith("@example.test"))
        require(BuildConfig.API_BASE_URL == "http://127.0.0.1:18140")
        }
    }
    private fun control(c: JSONObject, path: String): JSONObject {
        val connection = URL("http://127.0.0.1:18141$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"; connection.connectTimeout = 2000; connection.readTimeout = 25000
            connection.setRequestProperty("Authorization", "Bearer " + c.getString("controlKey"))
            check(connection.responseCode == 200) { "I23 isolated invariant failed" }
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally { connection.disconnect() }
    }
    private fun waitText(text: String, substring: Boolean = false) {
        compose.waitUntil(30000) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun click(text: String) {
        compose.waitUntil(10000) { compose.onAllNodes(hasText(text) and hasClickAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(text) and hasClickAction()).apply { if (text != "Profil") performScrollTo() }.performClick()
    }
    private fun fill(label: String, value: String) { compose.onNode(hasSetTextAction() and hasText(label)).performScrollTo().performTextReplacement(value) }
    private fun restoredProfile() {
        compose.waitUntil(30000) {
            compose.onAllNodesWithText("Vaša cesta začína tu").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("Zuzana Šťastná").fetchSemanticsNodes().isNotEmpty()
        }
        if (compose.onAllNodesWithText("Vaša cesta začína tu").fetchSemanticsNodes().isNotEmpty()) click("Profil")
        waitText("Zuzana Šťastná")
    }
    @Test fun registerDeliveredCodeLoginCreateUpdateAndPrepareRealProcessDeath() = runBlocking<Unit> {
        val c = fixture(); privacy.stage = "registration"
        waitText("Vitajte v TAXIDO"); click("Vytvoriť účet")
        fill("E-mail", c.getString("email")); fill("Heslo", c.getString("password")); click("Zaregistrovať sa")
        waitText("Overte svoj e-mail")
        fill("Overovací kód", control(c, "/code").getString("code")); click("Overiť e-mail")
        waitText("E-mail bol overený. Teraz sa prihláste.")
        privacy.stage = "login"
        fill("Heslo", c.getString("password")); click("Prihlásiť sa"); waitText("Vaša cesta začína tu")
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        assertTrue(auth.state.value.identity!!.roles.any { it.name == "CUSTOMER" })
        control(c, "/assert-onboarding")
        click("Profil"); waitText("Doplňte svoj profil")
        privacy.stage = "profile-create"
        fill("Meno", "Žofia"); fill("Priezvisko", "Šťastná"); fill("Telefón", "+421900000023")
        click("Uložiť profil"); waitText("Profil bol uložený."); waitText("Žofia Šťastná")
        control(c, "/assert-created")
        privacy.stage = "profile-update"
        click("Upraviť profil"); fill("Meno", "Zuzana"); click("Uložiť profil")
        waitText("Zuzana Šťastná"); control(c, "/assert-updated")
        privacy.stage = "recreate-and-resume"
        compose.activityRule.scenario.recreate(); restoredProfile()
        compose.activityRule.scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(15000) { compose.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE }
        restoredProfile()
        compose.activityRule.scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        compose.waitUntil(15000) { compose.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT }
        restoredProfile()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        restoredProfile()
        assertNotNull(androidSessionStore(context).load())
        assertFalse(File(context.noBackupFilesDir, "customer-refresh.v1").readText().contains(c.getString("password")))
        File(context.noBackupFilesDir, "i23-prepared.json").writeText("{\"registrationUi\":true,\"verificationMailpit\":true,\"profileCreatePatch\":true,\"recreateResume\":true}")
    }
    @Test fun afterHostProcessDeathRestoresServerProfileThenLogoutAndSwitchAccount() = runBlocking<Unit> {
        val c = fixture(); privacy.stage = "after-process-death"
        withTimeout(20000) { while (auth.state.value.status in setOf(SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING)) delay(20) }
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        assertEquals(c.getString("email"), auth.state.value.identity!!.email)
        waitText("Vaša cesta začína tu"); click("Profil"); waitText("Zuzana Šťastná")
        control(c, "/assert-restored")
        privacy.stage = "logout"
        click("Odhlásiť sa"); waitText("Server potvrdil odhlásenie.")
        assertNull(androidSessionStore(context).load()); control(c, "/assert-logout")
        privacy.stage = "account-switch"
        fill("E-mail", c.getString("otherEmail")); fill("Heslo", c.getString("password")); click("Prihlásiť sa")
        waitText("Vaša cesta začína tu"); click("Profil"); waitText("Doplňte svoj profil")
        assertTrue(compose.onAllNodesWithText("Zuzana", substring = true).fetchSemanticsNodes().isEmpty())
        assertEquals(c.getString("otherEmail"), auth.state.value.identity!!.email)
        click("Odhlásiť sa"); waitText("Server potvrdil odhlásenie.")
        File(context.noBackupFilesDir, "i23-device-results.json").writeText("{\"status\":\"PASS\",\"restoredServerProfile\":true,\"logout\":true,\"accountSwitch\":true,\"realSpring\":true,\"api\":37}")
    }
}
