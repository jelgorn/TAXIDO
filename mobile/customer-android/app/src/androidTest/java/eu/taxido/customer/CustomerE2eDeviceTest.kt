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
    private fun waitHome() { compose.waitUntil(30000) { compose.onAllNodesWithTag("customer-home-search").fetchSemanticsNodes().isNotEmpty() } }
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
        compose.onNode((hasText(text) or hasContentDescription(text)) and hasClickAction()).apply { if (text !in listOf("Účet", "Domov", "Moje jazdy", "Späť na úvod", "Späť")) performScrollTo() }.performClick()
    }
    private fun fill(label: String, value: String) { compose.onNode(hasSetTextAction() and (hasText(label) or hasContentDescription(label))).performScrollTo().performTextReplacement(value) }
    private fun restoredProfile() {
        compose.waitUntil(30000) {
            compose.onAllNodesWithTag("customer-home-search").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("Zuzana Šťastná").fetchSemanticsNodes().isNotEmpty()
        }
        if (compose.onAllNodesWithTag("customer-home-search").fetchSemanticsNodes().isNotEmpty()) { click("Účet"); click("Osobné údaje") }
        waitText("Zuzana Šťastná")
    }
    @Test fun registerDeliveredCodeLoginCreateUpdateAndPrepareRealProcessDeath() = runBlocking<Unit> {
        val c = fixture(); privacy.stage = "registration"
        assertTrue(compose.activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
        waitText("Prihlásenie"); click("Vytvoriť účet")
        fill("E-mail", c.getString("email")); fill("Heslo", c.getString("password")); click("Zaregistrovať sa")
        waitText("Overte svoj e-mail")
        fill("Overovací kód", control(c, "/code").getString("code")); click("Overiť e-mail")
        waitText("E-mail bol overený. Teraz sa prihláste.")
        click("Prihlásiť sa"); waitText("Prihlásenie"); fill("E-mail", c.getString("email"))
        privacy.stage = "login"
        fill("Heslo", c.getString("password")); click("Prihlásiť sa"); waitHome()
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        assertTrue(auth.state.value.identity!!.roles.any { it.name == "CUSTOMER" })
        control(c, "/assert-onboarding")
        click("Účet"); click("Osobné údaje"); waitText("Doplňte svoj profil")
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
        waitHome(); click("Účet"); click("Osobné údaje"); waitText("Zuzana Šťastná")
        control(c, "/assert-restored")
        privacy.stage = "logout"
        click("Odhlásiť sa"); waitText("Server potvrdil odhlásenie.")
        assertNull(androidSessionStore(context).load()); control(c, "/assert-logout")
        privacy.stage = "account-switch"
        fill("E-mail", c.getString("otherEmail")); fill("Heslo", c.getString("password")); click("Prihlásiť sa")
        waitHome(); click("Účet"); click("Osobné údaje"); waitText("Doplňte svoj profil")
        assertTrue(compose.onAllNodesWithText("Zuzana", substring = true).fetchSemanticsNodes().isEmpty())
        assertEquals(c.getString("otherEmail"), auth.state.value.identity!!.email)
        click("Odhlásiť sa"); waitText("Server potvrdil odhlásenie.")
        File(context.noBackupFilesDir, "i23-device-results.json").writeText("{\"status\":\"PASS\",\"restoredServerProfile\":true,\"logout\":true,\"accountSwitch\":true,\"realSpring\":true,\"api\":37}")
    }

    /** Run after the two original I23 methods on the same disposable fixture. */
    @Test fun accountProfileRecoveryThroughRealSpringAndDeliveredResetToken() = runBlocking<Unit> {
        val c = fixture(); privacy.stage = "ap01-wrong-login"
        waitText("Prihlásenie")
        fill("E-mail", c.getString("email")); fill("Heslo", c.getString("password") + "-wrong"); click("Prihlásiť sa")
        compose.waitUntil(30000) { auth.state.value.failure != null && !auth.state.value.busy }
        assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status)
        waitText("Prihlásenie alebo overenie sa nepodarilo.", true)
        fill("Heslo", c.getString("password")); click("Prihlásiť sa"); waitHome(); click("Účet"); click("Osobné údaje"); waitText("Zuzana Šťastná")
        privacy.stage = "ap01-patch-loss"
        val beforePatch = control(c, "/counts").optInt("PATCH /api/v1/customers/me")
        click("Upraviť profil"); fill("Telefón", "+421900000024"); click("English"); control(c, "/loss-patch")
        click("Uložiť profil"); waitText("Uloženie nebolo potvrdené.", true); waitText("+421900000024"); waitText("English")
        assertEquals(beforePatch + 1, control(c, "/counts").optInt("PATCH /api/v1/customers/me"))
        privacy.stage = "ap01-cancel-edit"
        click("Upraviť profil"); fill("Meno", "Neuložené"); click("Zrušiť úpravu"); waitText("Zuzana Šťastná")
        assertTrue(compose.onAllNodesWithText("Neuložené").fetchSemanticsNodes().isEmpty())
        assertEquals(beforePatch + 1, control(c, "/counts").optInt("PATCH /api/v1/customers/me"))
        privacy.stage = "ap01-confirmed-phone-language"
        click("Upraviť profil"); click("Slovenčina"); click("Uložiť profil"); waitText("Profil bol uložený.")
        click("Upraviť profil"); click("English"); click("Uložiť profil"); waitText("Profil bol uložený.")
        waitText("+421900000024"); waitText("English")
        privacy.stage = "ap01-logout-loss"
        control(c, "/loss-logout"); click("Odhlásiť sa"); waitText("Odhlásenie nebolo potvrdené")
        assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
        compose.onNodeWithText("Zuzana Šťastná").assertDoesNotExist()
        privacy.stage = "ap01-logout-retry"
        click("Zopakovať odhlásenie"); waitText("Server potvrdil odhlásenie.")
        assertNull(androidSessionStore(context).load())
        privacy.stage = "ap01-create-loss"
        fill("E-mail", c.getString("otherEmail")); fill("Heslo", c.getString("password")); click("Prihlásiť sa")
        waitHome(); click("Účet"); click("Osobné údaje"); waitText("Doplňte svoj profil")
        val beforeCreate = control(c, "/counts").optInt("POST /api/v1/customers/me")
        fill("Meno", "Jana"); fill("Priezvisko", "Testová"); fill("Telefón", "+421900000025"); control(c, "/loss-create")
        click("Uložiť profil"); waitText("Uloženie nebolo potvrdené.", true); waitText("Jana Testová")
        assertEquals(beforeCreate + 1, control(c, "/counts").optInt("POST /api/v1/customers/me"))
        control(c, "/assert-recovery"); click("Odhlásiť sa"); waitText("Server potvrdil odhlásenie.")
        privacy.stage = "ap01-password-recovery"
        click("Zabudli ste heslo?"); fill("E-mail", c.getString("email")); click("Odoslať obnovu hesla")
        waitText("Ak je obnova účtu dostupná, odošleme e-mail s tokenom.")
        val token = control(c, "/reset-token").getString("token")
        val newPassword = c.getString("password") + "-renewed"
        fill("Token z e-mailu", "x".repeat(43)); fill("Nové heslo", newPassword); click("Zmeniť heslo")
        waitText("Skontrolujte zadané údaje. Server ich neprijal.")
        fill("Token z e-mailu", token); fill("Nové heslo", newPassword); click("Zmeniť heslo")
        waitText("Heslo bolo zmenené. Prihláste sa novým heslom.")
        fill("Heslo", newPassword); click("Prihlásiť sa"); waitHome(); click("Účet"); click("Osobné údaje"); waitText("Zuzana Šťastná")
        click("Odhlásiť sa"); waitText("Server potvrdil odhlásenie.")
        privacy.stage = "ap01-verification-rate-limit"
        click("Mám overovací kód"); fill("E-mail", "ap01-rate-" + c.getString("email"))
        fill("Overovací kód", "000000"); click("Overiť e-mail"); waitText("Skontrolujte zadané údaje. Server ich neprijal.")
        val beforeResend = control(c, "/counts").optInt("POST /api/v1/auth/verification/resend")
        repeat(3) { click("Poslať kód znova"); waitText("Ak je registrácia dostupná, odošleme overovací e-mail.") }
        click("Poslať kód znova"); waitText("Príliš veľa pokusov. Počkajte a skúste to neskôr.")
        assertEquals(beforeResend + 4, control(c, "/counts").optInt("POST /api/v1/auth/verification/resend"))
        // No token/password/PII is written into this receipt or a screenshot.
        File(context.noBackupFilesDir, "i23-ap01-recovery-results.json").writeText("{\"status\":\"PASS\",\"wrongLogin\":true,\"postResponseLoss\":true,\"patchResponseLoss\":true,\"cancelEdit\":true,\"logoutResponseLoss\":true,\"deliveredResetToken\":true,\"invalidResetToken\":true,\"invalidVerification\":true,\"realResend429\":true}")
    }

    @Test fun prepareRealProcessDeathDuringRefresh() = runBlocking<Unit> {
        val c = fixture(); privacy.stage = "ap01-prepare-interrupted-refresh"
        waitText("Prihlásenie"); fill("E-mail", c.getString("email")); fill("Heslo", c.getString("password") + "-renewed")
        click("Prihlásiť sa"); waitHome()
        assertEquals(eu.taxido.customer.core.security.Recovery.READY, androidSessionStore(context).load()!!.recovery)
        val before = control(c, "/counts").optInt("POST /api/v1/auth/refresh")
        File(context.noBackupFilesDir, "i23-ap01-refresh-before.json").writeText("{\"refreshPosts\":$before,\"processIdBefore\":" + android.os.Process.myPid() + "}")
    }

    @Test fun afterPhoneLanguageProcessDeathRestoresConfirmedServerProfile() = runBlocking<Unit> {
        val c = fixture(); privacy.stage = "ap01-phone-language-after-process-death"
        compose.waitUntil(20000) { auth.state.value.status == SessionStatus.AUTHENTICATED }
        val before = JSONObject(File(context.noBackupFilesDir, "i23-ap01-refresh-before.json").readText())
        assertNotEquals(before.getInt("processIdBefore"), android.os.Process.myPid())
        waitHome(); click("Účet"); click("Osobné údaje"); waitText("Zuzana Šťastná"); waitText("+421900000024"); waitText("English")
        control(c, "/assert-recovery")
        val refreshes = control(c, "/counts").optInt("POST /api/v1/auth/refresh")
        File(context.noBackupFilesDir, "i23-ap01-refresh-before.json").writeText("{\"refreshPosts\":$refreshes}")
        File(context.noBackupFilesDir, "i23-ap01-profile-restored.json").writeText("{\"status\":\"PASS\",\"confirmedPhoneLanguageRestored\":true,\"realProcessDeath\":true}")
    }

    @Test fun afterDeathDuringCommittedRefreshFailsClosedWithoutCredentialReplay() = runBlocking<Unit> {
        val c = fixture(); privacy.stage = "ap01-after-interrupted-refresh"
        compose.waitUntil(20000) { auth.state.value.status == SessionStatus.SESSION_EXPIRED }
        assertNull(androidSessionStore(context).load()); assertNull(auth.state.value.identity)
        val before = JSONObject(File(context.noBackupFilesDir, "i23-ap01-refresh-before.json").readText()).getInt("refreshPosts")
        assertEquals(before + 1, control(c, "/counts").optInt("POST /api/v1/auth/refresh"))
        compose.onNodeWithText("Zuzana Šťastná").assertDoesNotExist(); compose.onNodeWithTag("customer-home-search").assertDoesNotExist()
        click("Prejsť na prihlásenie"); waitText("Prihlásenie")
        File(context.noBackupFilesDir, "i23-ap01-interrupted-refresh.json").writeText("{\"status\":\"PASS\",\"committedRefreshInterrupted\":true,\"noCredentialReplay\":true,\"processIdAfter\":" + android.os.Process.myPid() + "}")
    }
}
