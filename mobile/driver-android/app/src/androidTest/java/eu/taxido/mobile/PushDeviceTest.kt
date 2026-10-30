package eu.taxido.mobile

import android.Manifest
import android.app.NotificationManager
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.MainActivity
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.push.*
import eu.taxido.mobile.core.security.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** In-process push input exists only in the test APK; no exported receiver or production fake mode. */
class PushDeviceTest {
    @get:Rule(order = 0) val privacy = PushPrivacyRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun fixture(): JSONObject? = File(context.noBackupFilesDir, "md01-test-fixture.json").takeIf { it.exists() }?.let { JSONObject(it.readText()) }
    private fun control(c: JSONObject, path: String): JSONObject {
        val connection = URL("http://127.0.0.1:18131$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"; connection.connectTimeout = 2000; connection.readTimeout = 40000
            connection.setRequestProperty("Authorization", "Bearer " + c.getString("controlKey"))
            assertEquals("MD01 fixture invariant failed (details redacted)", 200, connection.responseCode)
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally { connection.disconnect() }
    }
    private fun text(value: String, substring: Boolean = false, timeout: Long = 15000) {
        compose.waitUntil(timeout) { compose.onAllNodesWithText(value, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun click(value: String) {
        val destination = when (value) {
            "Dostupnosť" -> "Domov"
            "Poloha" -> "Prevádzkové detaily"
            "Ponuky jázd", "Aktívna jazda", "Vozidlo" -> value
            "Odhlásiť sa" -> "Môj profil"
            else -> null
        }
        if (destination != null) {
            compose.onNodeWithText("Menu").performClick()
            compose.onNode(hasText(destination) and hasAnyAncestor(isPopup())).performClick()
            if (value != "Odhlásiť sa") return
        }
        if (value == "Zdieľať polohu počas používania aplikácie" &&
            compose.onAllNodesWithText(value).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithText("Rozšírená diagnostika").reveal().performClick()
        }

        compose.waitUntil(10000) { compose.onAllNodes(hasText(value) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(value).reveal().performClick()
    }
    private fun registration(auth: eu.taxido.mobile.core.auth.AuthRepository) = PushRegistration(auth,
        EncryptedPushStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "push.v1")), AndroidSecretKeyProvider("taxido.push.v1")), BuildConfig.APPLICATION_ID, "test")
    private fun payload(c: JSONObject): Map<String, String> {
        val json = control(c, "/push/book").getJSONObject("payload")
        return json.keys().asSequence().associateWith { json.getString(it) }
    }
    @Test fun isolatedSchedulerPushPermissionTapExpiryAndAccountSwitch() = runBlocking {
        val credentials = fixture(); assumeTrue("MD01 isolated fixture required", credentials != null); val c = requireNotNull(credentials)
        privacy.stage = "login"
        val app = context.applicationContext as TaxidoApplication; val auth = app.auth!!; val push = app.push!!
        withTimeout(10000) { while (auth.state.value.status == SessionStatus.BOOTSTRAPPING) delay(20) }
        auth.login(c.getString("email"), c.getString("password")); text("DRIVER ·", true)
        val registry = registration(auth); val fid = "c" + "m".repeat(21)
        privacy.stage = "permission-denial"
        assertFalse(push.allowed()); assertNotNull(context.getSystemService(NotificationManager::class.java).getNotificationChannel(AndroidPush.CHANNEL))
        click("Poloha"); click("Povoliť upozornenia")
        withTimeout(10000) {
            while (true) {
                val button = instrumentation.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByViewId("com.android.permissioncontroller:id/permission_deny_button")?.firstOrNull()
                if (button != null) { button.performAction(AccessibilityNodeInfo.ACTION_CLICK); break }; delay(50)
            }
        }
        text("Systémové upozornenia sú blokované.", substring = true); assertFalse(push.allowed())
        registry.synchronize(fid, false); control(c, "/push/permission-denied")
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        registry.synchronize(fid, true); assertTrue(push.allowed()); control(c, "/push/registered")
        privacy.stage = "foreground-gps"
        click("Dostupnosť"); click("Prejsť ONLINE"); text("Serverová dostupnosť: ONLINE")
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_COARSE_LOCATION)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_FINE_LOCATION)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        click("Poloha"); click("Zdieľať polohu počas používania aplikácie"); text("Server potvrdil aktuálny sample", timeout = 30000)
        privacy.stage = "background-notification-tap"
        val data = payload(c); val event = data.getValue("eventId")
        privacy.stage = "background-presentation"
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        push.receive(data); push.receive(data)
        val manager = context.getSystemService(NotificationManager::class.java)
        assertEquals(1, manager.activeNotifications.count { it.tag == event }); control(c, "/push/no-post")
        privacy.stage = "tap-fresh-detail"
        manager.activeNotifications.single { it.tag == event }.notification.contentIntent.send()
        text("Prijať túto ponuku"); control(c, "/push/no-post")
        privacy.stage = "explicit-accept-confirmation"
        click("Prijať túto ponuku"); text("Potvrdiť prijatie")
        compose.waitUntil(5000) { compose.onAllNodes(hasText("Áno, prijať ponuku") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Áno, prijať ponuku").performClick(); text("Server potvrdil ASSIGNED")
        privacy.stage = "single-reservation-sql"
        control(c, "/push/accepted")
        privacy.stage = "expired-offer"
        val stale = payload(c); push.receive(stale)
        val staleIntent = manager.activeNotifications.single { it.tag == stale.getValue("eventId") }.notification.contentIntent
        val until = Instant.parse(stale.getValue("expiresAt")).plusMillis(300)
        while (Instant.now() < until) delay(100)
        control(c, "/push/expired"); staleIntent.send()
        text("Platnosť uplynula · EXPIRED")
        compose.onNodeWithText("Prijať túto ponuku").assertIsNotEnabled(); control(c, "/push/no-post")
        control(c, "/push/cancel")
        privacy.stage = "logout-account-switch"
        val delayed = payload(c)
        control(c, "/push/lose-revoke")
        auth.logout(); assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status); assertTrue(manager.activeNotifications.isEmpty())
        text("Revokácia zariadenia nebola potvrdená.", substring = true)
        assertEquals(RegistrationStatus.REVOCATION_UNCONFIRMED, push.state.value)
        control(c, "/push/revoked")
        auth.login(c.getString("otherEmail"), c.getString("password")); text("DRIVER ·", true)
        registry.synchronize(fid, true); push.receive(delayed); assertTrue(manager.activeNotifications.isEmpty())
        assertFalse(registry.accepts(PushSignal.parse(delayed, BuildConfig.APPLICATION_ID, "test", Instant.now())!!))
        control(c, "/push/no-post"); control(c, "/push/cancel")
        compose.activityRule.scenario.recreate(); text("DRIVER ·", true)
        val binding = EncryptedPushStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "push.v1")), AndroidSecretKeyProvider("taxido.push.v1")).load()
        assertEquals(auth.state.value.identity!!.accountId, binding.accountId)
        File(context.noBackupFilesDir, "md01-device-results.json").writeText("""{"status":"PASS","permissionDenial":true,"backgroundNotification":true,"duplicate":true,"freshGetExplicitAccept":true,"expiry":true,"accountSwitch":true,"activityRecreate":true}""")
    }
    @Test fun afterActualProcessDeathContextRemainsBoundToCurrentOwner() = runBlocking {
        val credentials = fixture(); assumeTrue("MD01 isolated fixture required", credentials != null)
        val phase = InstrumentationRegistry.getArguments().getString("md01Recovery")
        assumeTrue("MD01 host process-death phase required", phase == "yes")
        privacy.stage = "process-death-recovery"
        val app = context.applicationContext as TaxidoApplication; val auth = app.auth!!
        withTimeout(15000) { while (auth.state.value.status in setOf(SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING)) delay(20) }
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        val binding = EncryptedPushStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "push.v1")), AndroidSecretKeyProvider("taxido.push.v1")).load()
        assertEquals(auth.state.value.identity!!.accountId, binding.accountId)
        val current = PushSignal(java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), binding.contextId!!, Instant.now().plusSeconds(20))
        assertTrue(registration(auth).accepts(current)); assertTrue(context.getSystemService(NotificationManager::class.java).activeNotifications.isEmpty())
        auth.logout()
    }
}
