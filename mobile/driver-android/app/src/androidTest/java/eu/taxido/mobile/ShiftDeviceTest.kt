package eu.taxido.mobile

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationManager
import android.os.PowerManager
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.MainActivity
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.push.*
import eu.taxido.mobile.core.security.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Shell GPS and provider callback injection exist exclusively in the instrumentation/host fixture. */
class ShiftDeviceTest {
    @get:Rule(order = 0) val privacy = RidePrivacyRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as TaxidoApplication
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val shift get() = requireNotNull(app.currentShift)
    private fun fixture(): JSONObject {
        val file = File(context.noBackupFilesDir, "md02-test-fixture.json")
        assumeTrue("MD02 isolated fixture required", file.isFile)
        return JSONObject(file.readText())
    }
    private fun control(c: JSONObject, path: String): JSONObject {
        val connection = URL("http://127.0.0.1:18131$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"; connection.connectTimeout = 2000; connection.readTimeout = 40000
            connection.setRequestProperty("Authorization", "Bearer " + c.getString("controlKey"))
            assertEquals("MD02 fixture invariant failed (details redacted)", 200, connection.responseCode)
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally { connection.disconnect() }
    }
    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.bufferedReader().readText() }
    private fun text(value: String, substring: Boolean = false, timeout: Long = 20000) {
        compose.waitUntil(timeout) {
            try { compose.onAllNodesWithText(value, substring = substring).fetchSemanticsNodes().isNotEmpty() }
            catch (_: IllegalStateException) { false } // Activity root may still be attaching after a system notification tap.
        }
    }
    private fun click(value: String, scroll: Boolean = true) {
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

        compose.waitUntil(15000) { compose.onAllNodes(hasText(value) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        val node = compose.onNodeWithText(value); if (scroll) node.reveal(); node.performClick()
        if (value == "Začať službu a zdieľať polohu") compose.onNodeWithText("Súhlasím a začať službu").performClick()
    }
    private suspend fun until(timeout: Long = 20000, condition: () -> Boolean) = withTimeout(timeout) { while (!condition()) delay(100) }
    private suspend fun start() {
        click("Poloha"); click("Začať službu a zdieľať polohu")
        try {
            until { shift.state.value.status == ShiftStatus.RUNNING }
            until(30000) { shift.location.state.value.status == LocationStatus.CONFIRMED }
        } catch (error: TimeoutCancellationException) {
            File(context.noBackupFilesDir, "md02-start-diagnostic.json").writeText(JSONObject(mapOf(
                "shift" to shift.state.value.status.name, "location" to shift.location.state.value.status.name,
                "session" to app.auth!!.state.value.status.name, "reason" to shift.state.value.reason)).toString())
            throw error
        }
        assertTrue(manager.activeNotifications.any { it.id == DriverLocationService.NOTIFICATION && it.notification.channelId == DriverLocationService.CHANNEL })
    }
    private fun stopNotification() {
        manager.activeNotifications.single { it.id == DriverLocationService.NOTIFICATION }.notification.actions.single().actionIntent.send()
    }
    @Test fun lockedScreenSchedulerStopExpiryNetworkAndActiveRide() = runBlocking {
        val c = fixture(); privacy.stage = "md02-login"
        val auth = app.auth!!
        until { auth.state.value.status != SessionStatus.BOOTSTRAPPING }
        auth.login(c.getString("email"), c.getString("password")); text("DRIVER ·", true)
        for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.POST_NOTIFICATIONS))
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        compose.activityRule.scenario.recreate(); text("DRIVER ·", true)
        click("Dostupnosť"); click("Prejsť ONLINE"); text("Serverová dostupnosť: ONLINE")
        val registration = PushRegistration(auth, EncryptedPushStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "push.v1")),
            AndroidSecretKeyProvider("taxido.push.v1")), BuildConfig.APPLICATION_ID, "test")
        registration.synchronize("d" + "m".repeat(21), true)
        privacy.stage = "md02-start-recreate"
        start(); val owner = shift.location
        val previousStop = manager.activeNotifications.single { it.id == DriverLocationService.NOTIFICATION }.notification.actions.single().actionIntent
        compose.activityRule.scenario.recreate(); text("DRIVER ·", true); assertSame(owner, shift.location)
        assertTrue(shift.state.value.active)
        privacy.stage = "md02-locked-new-receipt"
        shell("input keyevent 3"); shell("input keyevent 223"); delay(1500)
        assertFalse(context.getSystemService(PowerManager::class.java).isInteractive)
        assertTrue(context.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
        control(c, "/shift/mark") // Fence only after the screen and keyguard assertions above.
        delay(12000); control(c, "/shift/locked-fresh")
        privacy.stage = "md02-locked-ad03-provider-contract"
        val json = control(c, "/push/book").getJSONObject("payload")
        val data = json.keys().asSequence().associateWith { json.getString(it) }
        app.push!!.receive(data); control(c, "/push/no-post")
        assertTrue(manager.activeNotifications.any { it.tag == data.getValue("eventId") })
        shell("input keyevent 224"); shell("wm dismiss-keyguard")
        privacy.stage = "md02-notification-open"
        // Open the visible app before invoking the actual notification PendingIntent. The test
        // does not grant a background-activity-start exemption to the production application.
        shell("am start -n eu.taxido.mobile.debug/eu.taxido.mobile.app.MainActivity")
        text("DRIVER ·", true)
        manager.activeNotifications.single { it.tag == data.getValue("eventId") }.notification.contentIntent.send()
        text("Prijať túto ponuku"); click("Prijať túto ponuku"); click("Áno, prijať ponuku", false)
        text("Server potvrdil ASSIGNED"); control(c, "/shift/accepted")
        until { !shift.state.value.active }; assertFalse(shift.location.state.value.consent)
        privacy.stage = "md02-active-ride"
        click("Zobraziť aktívnu jazdu")
        click("Potvrdiť príchod"); click("Áno, potvrdiť príchod", false)
        click("Začať jazdu"); click("Áno, začať jazdu", false)
        click("Dokončiť jazdu"); click("Áno, dokončiť jazdu", false)
        text("Dokončenie potvrdil server."); control(c, "/shift/completed"); delay(2000)
        assertFalse(shift.state.value.active); assertFalse(shift.location.state.value.consent)
        privacy.stage = "md02-doze-battery-saver"
        start()
        previousStop.send(); delay(500); assertTrue(shift.state.value.active)
        try {
            shell("dumpsys battery unplug"); shell("settings put global low_power 1")
            shell("input keyevent 3"); shell("input keyevent 223"); shell("dumpsys deviceidle force-idle")
            assertEquals("IDLE", shell("dumpsys deviceidle get deep").trim())
            delay(12000); assertTrue(shift.state.value.active)
            control(c, "/shift/snapshot") // No promise of freshness while Doze delays fixes/network.
        } finally {
            shell("dumpsys deviceidle unforce"); shell("settings put global low_power 0"); shell("dumpsys battery reset")
            shell("input keyevent 224"); shell("wm dismiss-keyguard")
            shell("am start -n eu.taxido.mobile.debug/eu.taxido.mobile.app.MainActivity")
        }
        text("DRIVER ·", true); instrumentation.runOnMainSync { shift.stop() }
        privacy.stage = "md02-network-recovery"
        start(); control(c, "/shift/block-reads")
        until(25000) { shift.state.value.status == ShiftStatus.NETWORK }
        control(c, "/shift/mark"); delay(6500)
        val before = control(c, "/shift/snapshot").getInt("uploads")
        control(c, "/shift/restore-reads")
        until(30000) { shift.state.value.status == ShiftStatus.RUNNING }
        until(30000) { control(c, "/shift/snapshot").getInt("uploads") > before }
        privacy.stage = "md02-notification-stop-expiry"
        stopNotification(); until { !shift.state.value.active }; delay(1000); control(c, "/shift/mark")
        assertFalse(manager.activeNotifications.any { it.id == DriverLocationService.NOTIFICATION })
        delay(31000); control(c, "/shift/expired")
        privacy.stage = "md02-background-start-guard"
        shell("input keyevent 3"); delay(500)
        instrumentation.runOnMainSync { DriverLocationService.start(compose.activity, shift) }
        assertFalse(shift.state.value.active)
        shell("am start -n eu.taxido.mobile.debug/eu.taxido.mobile.app.MainActivity")
        privacy.stage = "md02-foreground-return"
        text("DRIVER ·", true)
        privacy.stage = "md02-start-after-background-guard"
        start()
        privacy.stage = "md02-logout"
        auth.logout(); until { !shift.state.value.active }
        assertFalse(shift.location.state.value.consent)
        auth.login(c.getString("otherEmail"), c.getString("password")); text("DRIVER ·", true)
        assertFalse(shift.state.value.active); assertFalse(shift.location.state.value.consent)
        File(context.noBackupFilesDir, "md02-device-results.json").writeText("""{"status":"PASS","api":37,"lockedNewReceipt":true,"backendFresh":true,"lockedAd03":true,"activeRidePrivacy":true,"naturalExpiry":true,"networkRecovery":true,"notificationStop":true,"activityRecreate":true,"backgroundStartRejected":true,"logoutAccountSwitch":true,"liveFirebase":false}""")
    }
    @Test fun afterActualProcessDeathNoGpsRestart() = runBlocking<Unit> {
        val c = fixture()
        assumeTrue("MD02 host recovery phase required", InstrumentationRegistry.getArguments().getString("md02Recovery") == "yes")
        privacy.stage = "md02-recovery-bootstrap"
        until { app.auth!!.state.value.status !in setOf(SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING) }
        privacy.stage = "md02-recovery-ui"
        text("DRIVER ·", true)
        assertFalse(shift.state.value.active); assertFalse(shift.location.state.value.consent)
        assertFalse(manager.activeNotifications.any { it.id == DriverLocationService.NOTIFICATION })
        control(c, "/shift/snapshot")
    }
}
