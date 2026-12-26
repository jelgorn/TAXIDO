package eu.taxido.customer

import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.app.MainActivity
import eu.taxido.customer.core.network.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.After
import org.junit.Rule
import org.junit.Test

/** Real native UI -> Spring -> PostgreSQL -> SMTP/Mailpit. Run each phase in a fresh app process. */
class AuthUxLiveDeviceTest {
    @get:Rule(order=0) val privacy = CustomerPrivacyRule()
    @get:Rule(order=1) val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var scenarioIntent: Intent
    @Before fun rememberScenarioIntent() { scenarioIntent = Intent(compose.activity.intent) }
    @After fun restoreScenarioIntent() {
        // ActivityScenario matches lifecycle events against its original launch Intent.
        compose.runOnUiThread { compose.activity.intent = scenarioIntent }
    }
    private fun configuration(): JSONObject {
        assumeTrue(InstrumentationRegistry.getArguments().getString("authUxLive") == "yes")
        return JSONObject(File(compose.activity.noBackupFilesDir,"auth-ux-fixture.json").readText())
    }
    private fun waitFor(text: String) = compose.waitUntil(25_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun click(text: String) = compose.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    private fun input(label: String, value: String) = compose.onNode(hasSetTextAction() and hasText(label)).performScrollTo().performTextReplacement(value)
    private fun mail(config: JSONObject, purpose: String): String {
        val connection=URI(config.getString("controlOrigin")+"/mail").toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod="POST"; connection.doOutput=true; connection.connectTimeout=5000; connection.readTimeout=25_000
            connection.setRequestProperty("X-Fixture-Key",config.getString("controlKey")); connection.setRequestProperty("Content-Type","application/json")
            connection.outputStream.use { it.write(JSONObject().put("email",config.getString("email")).put("purpose",purpose).toString().toByteArray()) }
            check(connection.responseCode==200)
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).getString("proof")
        } finally { connection.disconnect() }
    }
    @Test fun registrationPersistsContext() {
        val config=configuration(); privacy.stage="registration"
        waitFor("Prihlásenie"); click("Vytvoriť účet")
        input("E-mail",config.getString("email")); input("Heslo",config.getString("password")); click("Zaregistrovať sa")
        waitFor("Overte svoj e-mail")
        compose.onNodeWithText(config.getString("email")).assertExists()
        compose.onNode(hasSetTextAction() and hasContentDescription("Overovací kód")).assertExists()
        privacy.stage="pending-account-login"
        click("Späť na prihlásenie"); waitFor("Prihlásenie")
        input("E-mail",config.getString("email")); input("Heslo",config.getString("password")); click("Prihlásiť sa")
        waitFor("Overte svoj e-mail")
        val session=(compose.activity.application as eu.taxido.customer.app.CustomerApplication).auth!!.state.value
        assertEquals(eu.taxido.customer.core.auth.SessionStatus.ANONYMOUS,session.status)
        assertNull(session.identity)
        val saved=File(compose.activity.noBackupFilesDir,"pending-verification.v1").readText()
        assertTrue(saved.contains(config.getString("email"))); assertFalse(saved.contains(config.getString("password")))
        assertFalse(saved.contains(mail(config,"verification")))
    }
    @Test fun resumeVerifyAndResetThroughDeliveredLink() = runBlocking<Unit> {
        val config=configuration(); privacy.stage="process-restart-verification"
        waitFor("Overte svoj e-mail"); compose.onNodeWithText(config.getString("email")).assertExists()
        val code=mail(config,"verification")
        val field=compose.onNode(hasSetTextAction() and hasContentDescription("Overovací kód"))
        field.performScrollTo().performTextReplacement(if (code=="000000") "111111" else "000000"); click("Overiť e-mail")
        waitFor(compose.activity.getString(R.string.auth_invalid_code))
        field.performScrollTo().performTextReplacement(code); click("Overiť e-mail"); waitFor("E-mail je overený")
        assertFalse(File(compose.activity.noBackupFilesDir,"pending-verification.v1").exists())
        click("Prihlásiť sa"); waitFor("Prihlásenie")
        val api=MobileHttpApi(config.getString("apiOrigin"),true)
        val old=api.login(config.getString("email"),config.getString("password"),0)
        privacy.stage="reset-mail-delivery"; click("Zabudli ste heslo?"); input("E-mail",config.getString("email")); click("Odoslať odkaz")
        waitFor("Skontrolujte si e-mail")
        val link=mail(config,"reset")
        privacy.stage="app-link-navigation"
        fun openLink() = compose.runOnUiThread { compose.activity.startActivity(Intent(Intent.ACTION_VIEW,link.toUri())
            .setClass(compose.activity,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)) }
        openLink(); waitFor("Nastavte nové heslo")
        compose.onNodeWithText("Token z e-mailu").assertDoesNotExist()
        val replacement=config.getString("password")+"-Changed"
        input("Nové heslo",replacement); input("Potvrďte nové heslo","mismatch"); click("Zmeniť heslo")
        waitFor("Heslá sa musia zhodovať.")
        input("Nové heslo",replacement); input("Potvrďte nové heslo",replacement); click("Zmeniť heslo")
        waitFor("Heslo je zmenené"); privacy.stage="session-revocation-and-new-login"
        try { api.me(old.access,0); fail("Old access survived reset") } catch(error:AuthException) { assertEquals(Failure.UNAUTHORIZED,error.failure) }
        try { api.refresh(old.refresh,"s".repeat(43),0); fail("Old refresh survived reset") } catch(error:AuthException) { assertEquals(Failure.UNAUTHORIZED,error.failure) }
        try { api.login(config.getString("email"),config.getString("password"),0); fail("Old password survived reset") } catch(error:AuthException) { assertEquals(Failure.UNAUTHORIZED,error.failure) }
        val fresh=api.login(config.getString("email"),replacement,0); api.logout(fresh.refresh,0)
        click("Prihlásiť sa"); waitFor("Prihlásenie")
        privacy.stage="replayed-link-navigation"; openLink(); waitFor("Nastavte nové heslo")
        privacy.stage="replayed-link-input"
        input("Nové heslo",replacement+"-Again"); input("Potvrďte nové heslo",replacement+"-Again"); click("Zmeniť heslo")
        privacy.stage="replayed-link-rejection"; waitFor(compose.activity.getString(R.string.auth_invalid_link))
        privacy.stage="replayed-link-recovery"; click("Vyžiadať nový odkaz")
        compose.onNodeWithText(compose.activity.getString(R.string.auth_reset_title)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Odoslať odkaz").performScrollTo().assertIsDisplayed()
    }

    @Test fun replayDeliveredLinkShowsRecovery() {
        val config=configuration(); privacy.stage="replay-navigation"
        val link=mail(config,"reset")
        compose.runOnUiThread { compose.activity.startActivity(Intent(Intent.ACTION_VIEW,link.toUri())
            .setClass(compose.activity,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)) }
        waitFor("Nastavte nové heslo"); privacy.stage="replay-input"
        val replacement=config.getString("password")+"-Other"
        input("Nové heslo",replacement); input("Potvrďte nové heslo",replacement); click("Zmeniť heslo")
        privacy.stage="replay-rejection"; waitFor(compose.activity.getString(R.string.auth_invalid_link))
        privacy.stage="replay-recovery-click"; click("Vyžiadať nový odkaz")
        privacy.stage="replay-recovery-title"
        compose.onNodeWithText(compose.activity.getString(R.string.auth_reset_title)).performScrollTo().assertIsDisplayed()
        privacy.stage="replay-recovery-action"
        compose.onNodeWithText("Odoslať odkaz").performScrollTo().assertIsDisplayed()
        privacy.stage="replay-completed"
    }
}
