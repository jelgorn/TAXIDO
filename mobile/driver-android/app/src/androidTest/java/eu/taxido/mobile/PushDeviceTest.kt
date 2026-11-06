package eu.taxido.mobile

import android.Manifest
import android.app.NotificationManager
import android.app.Notification
import android.app.PendingIntent
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.service.notification.StatusBarNotification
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
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

/** In-process push input exists only in the test APK; no exported receiver or production fake mode. */
class PushDeviceTest {
    private companion object {
        // Keep one worker per instrumentation process, including after a stalled Binder call.
        val notificationWorker = NotificationWorker()
    }
    @get:Rule(order = 0) val privacy = PushPrivacyRule()
    private val compose by lazy { createAndroidComposeRule<MainActivity>() }
    @get:Rule(order = 1) val screen = TestRule { base, description ->
        if (description.methodName == "isolatedSchedulerPushPermissionTapExpiryAndAccountSwitch") compose.apply(base, description) else base
    }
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
        compose.waitUntil(10000) { compose.onAllNodes(hasText(value) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(value) and hasClickAction()).reveal().performClick()
    }
    private fun settings() {
        compose.onNodeWithContentDescription("Otvoriť menu").performClick()
        click("Môj profil"); click("Poloha a upozornenia")
    }
    private fun home() {
        compose.onNodeWithContentDescription("Späť").performClick()
        compose.onNodeWithContentDescription("Späť").performClick()
    }
    private fun deliver(pending: PendingIntent, composeIdle: Boolean = true) {
        val delivered = CountDownLatch(1)
        pending.send(context, 0, null, { _, _, _, _, _ -> delivered.countDown() }, Handler(Looper.getMainLooper()))
        assertTrue("System PendingIntent delivery did not finish", delivered.await(10, TimeUnit.SECONDS))
        if (composeIdle) compose.waitForIdle()
    }
    private fun bindingHash() = MessageDigest.getInstance("SHA-256")
        .digest(File(context.noBackupFilesDir, "push.v1").readBytes()).joinToString("") { "%02x".format(it) }
    private suspend fun keepForRecovery(event: String, title: String = "MD01 · opakovaný event") {
        val n = awaitPostedNotification(event)
        // Keep the original production PendingIntent beyond the 20s offer TTL for the post-TTL recovery window.
        context.getSystemService(NotificationManager::class.java).notify(n.tag, n.id,
            Notification.Builder.recoverBuilder(context, n.notification).setContentTitle(title)
                .setAutoCancel(false).setTimeoutAfter(600000).build())
    }
    private fun registration(auth: eu.taxido.mobile.core.auth.AuthRepository) = PushRegistration(auth,
        EncryptedPushStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "push.v1")), AndroidSecretKeyProvider("taxido.push.v1")), BuildConfig.APPLICATION_ID, "test")
    private fun payload(c: JSONObject): Map<String, String> {
        val json = control(c, "/push/book").getJSONObject("payload")
        return json.keys().asSequence().associateWith { json.getString(it) }
    }
    private suspend fun awaitPostedNotification(event: String): StatusBarNotification {
        val deadline = NotificationDeadline(SystemClock::elapsedRealtimeNanos)
        return notificationWorker.observe(deadline) {
            val manager = context.getSystemService(NotificationManager::class.java)
            val observed = deadline.await {
                val match = manager.activeNotifications.filter { it.tag == event }.also {
                    assertTrue("Duplicate notification for one event", it.size <= 1)
                }.singleOrNull() ?: return@await null
                // The app API can already expose an enqueued notification before the system posts it.
                deadline.remaining()
                val automation = instrumentation.uiAutomation
                deadline.remaining()
                val keys = deadline.readKeys(automation.executeShellCommand("cmd notification list"))
                match.takeIf { keys.lineSequence().any { row -> row.trim() == match.key } }
            }
            assertEquals(context.packageName, observed.packageName)
            assertEquals(AndroidPush.CHANNEL, observed.notification.channelId)
            assertEquals(1, observed.id)
            observed
        }
    }
    @Test fun isolatedSchedulerPushPermissionTapExpiryAndAccountSwitch() = runBlocking<Unit> {
        val credentials = fixture(); assumeTrue("MD01 isolated fixture required", credentials != null); val c = requireNotNull(credentials)
        privacy.stage = "login"
        val app = context.applicationContext as TaxidoApplication; val auth = app.auth!!; val push = app.push!!
        withTimeout(10000) { while (auth.state.value.status == SessionStatus.BOOTSTRAPPING) delay(20) }
        auth.login(c.getString("email"), c.getString("password")); text("Ste offline")
        val registry = registration(auth); val fid = "c" + "m".repeat(21)
        privacy.stage = "permission-denial"
        assertFalse(push.allowed()); assertNotNull(context.getSystemService(NotificationManager::class.java).getNotificationChannel(AndroidPush.CHANNEL))
        settings(); click("Povoliť upozornenia")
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
        home(); click("Prejsť online"); text("Ste online")
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_COARSE_LOCATION)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_FINE_LOCATION)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        click("Zapnúť polohu"); click("Súhlasím a začať službu")
        control(c, "/await-location")
        privacy.stage = "background-notification-tap"
        val data = payload(c); val event = data.getValue("eventId")
        privacy.stage = "background-presentation"
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        push.receive(data); push.receive(data)
        val manager = context.getSystemService(NotificationManager::class.java)
        val fresh = awaitPostedNotification(event)
        assertEquals(1, manager.activeNotifications.count { it.tag == event }); control(c, "/push/no-post")
        privacy.stage = "tap-fresh-detail"
        deliver(fresh.notification.contentIntent)
        text("Nová ponuka jazdy"); control(c, "/push/no-post")
        compose.waitUntil(10000) { push.tap.value == null }
        // Selected-detail polling may read independently; replay itself must leave admission and the tap unchanged.
        val admittedLedger = File(context.noBackupFilesDir, "push-open.v1").readBytes()
        deliver(manager.activeNotifications.single { it.tag == event }.notification.contentIntent)
        compose.waitForIdle()
        assertArrayEquals(admittedLedger, File(context.noBackupFilesDir, "push-open.v1").readBytes())
        assertNull(push.tap.value)
        control(c, "/push/no-post")
        privacy.stage = "explicit-accept-confirmation"
        click("Prijať jazdu"); text("Prijať jazdu?")
        click("Potvrdiť"); text("Na ceste k zákazníkovi")
        privacy.stage = "single-reservation-sql"
        control(c, "/push/accepted")
        privacy.stage = "expired-offer"
        val stale = payload(c); push.receive(stale)
        val staleIntent = awaitPostedNotification(stale.getValue("eventId")).notification.contentIntent
        val until = Instant.parse(stale.getValue("expiresAt")).plusMillis(300)
        while (Instant.now() < until) delay(100)
        control(c, "/push/expired"); deliver(staleIntent)
        text("Vypršala · Platnosť do", substring = true)
        compose.onNodeWithTag("offer-open-${stale.getValue("offerId")}").assertIsNotEnabled()
        compose.onNodeWithText("Prijať jazdu").assertDoesNotExist(); control(c, "/push/no-post")
        control(c, "/push/cancel")
        privacy.stage = "logout-account-switch"
        val delayed = payload(c)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        push.receive(delayed)
        val oldNotification = awaitPostedNotification(delayed.getValue("eventId"))
        val oldEpoch = auth.state.value.epoch
        control(c, "/push/lose-revoke")
        auth.logout(); assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status); assertTrue(manager.activeNotifications.isEmpty())
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        text("Revokácia zariadenia nebola potvrdená.", substring = true)
        assertEquals(RegistrationStatus.REVOCATION_UNCONFIRMED, push.state.value)
        control(c, "/push/revoked")
        auth.login(c.getString("otherEmail"), c.getString("password")); text("Ste offline")
        assertTrue(auth.state.value.epoch > oldEpoch)
        registry.synchronize(fid, true); push.receive(delayed); assertTrue(manager.activeNotifications.isEmpty())
        assertFalse(registry.accepts(PushSignal.parse(delayed, BuildConfig.APPLICATION_ID, "test", Instant.now())!!))
        control(c, "/push/no-post"); control(c, "/push/cancel")
        deliver(oldNotification.notification.contentIntent)
        compose.waitForIdle(); compose.onNodeWithText("Nová ponuka jazdy").assertDoesNotExist()
        compose.activityRule.scenario.recreate(); text("Ste offline")
        val binding = EncryptedPushStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "push.v1")), AndroidSecretKeyProvider("taxido.push.v1")).load()
        assertEquals(auth.state.value.identity!!.accountId, binding.accountId)
        privacy.stage = "prepare-persisted-notifications"
        click("Prejsť online"); text("Ste online")
        click("Zapnúť polohu"); click("Súhlasím a začať službu")
        control(c, "/await-other-location")
        val currentJson = control(c, "/push/book-other").getJSONObject("payload")
        val current = currentJson.keys().asSequence().associateWith { currentJson.getString(it) }
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        push.receive(current); keepForRecovery(current.getValue("eventId"))
        deliver(awaitPostedNotification(current.getValue("eventId")).notification.contentIntent)
        text("Nová ponuka jazdy"); control(c, "/push/no-post")
        compose.waitUntil(10000) { push.tap.value == null }
        val ledger = File(context.noBackupFilesDir, "push-open.v1").readBytes()
        assertEquals(2, ledger[0].toInt())
        control(c, "/push/cancel")
        control(c, "/push/cancelled-other")
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        // A stale owner's real PendingIntent must also survive the controlled process termination.
        manager.notify(oldNotification.tag, oldNotification.id,
            Notification.Builder.recoverBuilder(context, oldNotification.notification).setContentTitle("MD01 · starý účet")
                .setAutoCancel(false).setTimeoutAfter(600000).build())
        awaitPostedNotification(delayed.getValue("eventId"))
        keepForRecovery(current.getValue("eventId"))
        assertEquals(2, manager.activeNotifications.count {
            it.tag in setOf(current.getValue("eventId"), delayed.getValue("eventId")) })
        File(context.noBackupFilesDir, "md01-recovery.json").writeText(JSONObject(mapOf(
            "eventId" to current.getValue("eventId"), "staleEventId" to delayed.getValue("eventId"),
            "payload" to JSONObject(current), "oldPayload" to JSONObject(delayed),
            "accountId" to auth.state.value.identity!!.accountId.toString(), "epoch" to auth.state.value.epoch,
            "bindingHash" to bindingHash(), "phaseAPid" to android.os.Process.myPid())).toString())
        File(context.noBackupFilesDir, "md01-device-results.json").writeText("""{"status":"PASS","permissionDenial":true,"backgroundNotification":true,"duplicate":true,"freshGetExplicitAccept":true,"expiry":true,"accountSwitch":true,"activityRecreate":true}""")

    }
    @Test fun prepareNotificationForActualProcessDeath() = runBlocking<Unit> {
        privacy.stage = "process-preparation"
        val c = requireNotNull(fixture()) { "MD01 fixture required" }
        val app = context.applicationContext as TaxidoApplication
        val auth = requireNotNull(app.auth); val push = requireNotNull(app.push)
        withTimeout(15000) { while (auth.state.value.status in setOf(SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING)) delay(20) }
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        assertEquals(c.getString("otherEmail"), auth.state.value.identity!!.email)
        val original = JSONObject(File(context.noBackupFilesDir, "md01-recovery.json").readText())
        control(c, "/refresh-other-location")
        val json = control(c, "/push/book-other").getJSONObject("payload")
        val data = json.keys().asSequence().associateWith { json.getString(it) }
        fun background() {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("input keyevent 3")).use { it.readBytes() }
            instrumentation.waitForIdleSync()
        }
        background()
        push.receive(data)
        val n = awaitPostedNotification(data.getValue("eventId"))
        val previous = File(context.noBackupFilesDir, "push-open.v1").readBytes()
        deliver(n.notification.contentIntent, composeIdle = false)
        withTimeout(15000) {
            while (File(context.noBackupFilesDir, "push-open.v1").readBytes().contentEquals(previous) || push.tap.value != null) delay(20)
        }
        control(c, "/push/no-post"); control(c, "/push/cancel"); control(c, "/push/cancelled-other")
        background()
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notify(n.tag, n.id, Notification.Builder.recoverBuilder(context, n.notification)
            .setContentTitle("MD01 · opakovaný event").setAutoCancel(false).setTimeoutAfter(600000).build())
        assertEquals(1, manager.activeNotifications.count { it.tag == data.getValue("eventId") })
        original.put("eventId", data.getValue("eventId")).put("payload", json)
            .put("bindingHash", bindingHash()).put("phaseAPid", android.os.Process.myPid())
        File(context.noBackupFilesDir, "md01-recovery.json").writeText(original.toString())
    }
    @Test fun afterActualProcessDeathContextRemainsBoundToCurrentOwner() = runBlocking {
        val credentials = fixture(); assumeTrue("MD01 isolated fixture required", credentials != null)
        val phase = InstrumentationRegistry.getArguments().getString("md01Recovery")
        assumeTrue("MD01 host process-death phase required", phase == "yes")
        privacy.stage = "process-death-recovery"
        val app = context.applicationContext as TaxidoApplication; val auth = app.auth!!
        withTimeout(15000) { while (auth.state.value.status in setOf(SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING)) delay(20) }
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        val original = JSONObject(File(context.noBackupFilesDir, "md01-recovery.json").readText())
        assertNotEquals(original.getInt("phaseAPid"), android.os.Process.myPid())
        assertEquals(original.getString("accountId"), auth.state.value.identity!!.accountId.toString())
        assertEquals(original.getString("bindingHash"), bindingHash())
        val binding = EncryptedPushStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "push.v1")), AndroidSecretKeyProvider("taxido.push.v1")).load()
        assertEquals(auth.state.value.identity!!.accountId, binding.accountId)
        val current = PushSignal(java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), binding.contextId!!, Instant.now().plusSeconds(20))
        assertTrue(registration(auth).accepts(current))
        val before = File(context.noBackupFilesDir, "push-open.v1").readBytes()
        val payload = original.getJSONObject("payload")
        val replay = PushSignal(java.util.UUID.fromString(payload.getString("eventId")),
            java.util.UUID.fromString(payload.getString("offerId")), java.util.UUID.fromString(payload.getString("contextId")),
            Instant.parse(payload.getString("expiresAt")))
        assertTrue("Recovery must run inside the documented replay window", Instant.now().isBefore(replay.expiresAt.plusSeconds(600)))
        assertEquals(PushOpenInbox.Admission.DUPLICATE,
            PushOpenInbox(AndroidAtomicBlob(File(context.noBackupFilesDir, "push-open.v1"))).admit(replay, Instant.now()))
        val oldPayload = original.getJSONObject("oldPayload")
        val oldSignal = PushSignal(java.util.UUID.fromString(oldPayload.getString("eventId")),
            java.util.UUID.fromString(oldPayload.getString("offerId")), java.util.UUID.fromString(oldPayload.getString("contextId")),
            Instant.parse(oldPayload.getString("expiresAt")))
        assertFalse(registration(auth).accepts(oldSignal))
        // The host already tapped the preserved system notifications in a normal new process before starting this inspector.
        val host = JSONObject(File(context.noBackupFilesDir, "md01-host-recovery.json").readText())
        assertEquals(original.getInt("phaseAPid"), host.getInt("oldPid"))
        assertNotEquals(host.getInt("oldPid"), host.getInt("newPid"))
        assertEquals(host.getInt("newPid"), android.os.Process.myPid())
        assertTrue(host.getBoolean("notificationsPreserved"))
        assertEquals(1, host.getInt("systemTaps"))
        assertTrue(host.getBoolean("oldNotificationsWithdrawn"))
        assertTrue(context.getSystemService(NotificationManager::class.java).activeNotifications.isEmpty())
        val c = requireNotNull(credentials)
        assertNull(app.push!!.tap.value)
        assertEquals(host.getInt("detailReads"), control(c, "/push/read-count").getInt("count"))
        control(c, "/push/no-post")
        assertArrayEquals(before, File(context.noBackupFilesDir, "push-open.v1").readBytes())
        File(context.noBackupFilesDir, "md01-recovered-pid").writeText(android.os.Process.myPid().toString())
        auth.logout()
    }
}
