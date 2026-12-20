package eu.taxido.mobile

import android.Manifest
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.MainActivity
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.security.*
import eu.taxido.mobile.feature.offers.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule

abstract class ActiveRideDeviceSupport {
    @get:Rule(order = 0) val privacy = RidePrivacyRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    protected val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    protected val auth get() = (context.applicationContext as TaxidoApplication).auth!!
    protected fun fixture(): JSONObject {
        val file = File(context.noBackupFilesDir, "i22-test-fixture.json")
        assumeTrue("Isolated I22 fixture required", file.isFile)
        return JSONObject(file.readText()).also {
            require(it.getString("email").endsWith("@example.test") && it.getString("otherEmail").endsWith("@example.test"))
        }
    }
    protected fun control(c: JSONObject, path: String): JSONObject {
        val connection = URL("http://127.0.0.1:18131$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"; connection.connectTimeout = 2000; connection.readTimeout = 20000
            connection.setRequestProperty("Authorization", "Bearer " + c.getString("controlKey"))
            check(connection.responseCode == 200) { "Isolated I22 control failed" }
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally { connection.disconnect() }
    }
    protected suspend fun login(c: JSONObject, other: Boolean = false) {
        withTimeout(10000) { while (auth.state.value.status in setOf(SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING)) delay(20) }
        val email = c.getString(if (other) "otherEmail" else "email")
        if (auth.state.value.status != SessionStatus.AUTHENTICATED || auth.state.value.identity?.email != email) auth.login(email, c.getString("password"))
        check(auth.state.value.status == SessionStatus.AUTHENTICATED)
        assertEquals(email, auth.state.value.identity?.email)
        compose.waitUntil(25000) {
            compose.onAllNodesWithTag("driver-screen").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithTag("recovery-status").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
    }
    protected fun waitText(text: String, substring: Boolean = false, timeout: Long = 25000) {
        try { compose.waitUntil(timeout) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() } }
        catch (error: ComposeTimeoutException) {
            val shift = (context.applicationContext as TaxidoApplication).currentShift
            if (shift != null) {
                val field = shift.javaClass.getDeclaredField("ui").apply { isAccessible = true }
                val ui = field.get(shift) as eu.taxido.mobile.feature.driver.DriverState
                File(context.noBackupFilesDir, "drv01-wait-state.json").writeText(JSONObject(mapOf(
                    "stage" to privacy.stage, "section" to ui.section.name, "fresh" to ui.fresh, "busy" to ui.busy,
                    "active" to (ui.active != null), "ride" to ui.ride?.status?.name, "pending" to ui.pending?.operation?.name,
                    "profile" to (ui.profile != null), "online" to ui.profile?.online,
                    "failure" to ui.failure?.name, "contactFailure" to ui.contactFailure?.name,
                    "session" to auth.state.value.status.name)).toString())
            }
            throw error
        }
    }
    protected fun absent(text: String, substring: Boolean = false) { assertTrue("Sensitive value must be absent", compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isEmpty()) }
    protected fun click(text: String, scroll: Boolean = true) {
        val matcher = hasText(text) and hasClickAction()
        try { compose.waitUntil(10000) { compose.onAllNodes(matcher and isEnabled()).fetchSemanticsNodes().isNotEmpty() } }
        catch (error: ComposeTimeoutException) {
            val shift = (context.applicationContext as TaxidoApplication).currentShift
            if (shift != null) {
                val field = shift.javaClass.getDeclaredField("ui").apply { isAccessible = true }
                val ui = field.get(shift) as eu.taxido.mobile.feature.driver.DriverState
                File(context.noBackupFilesDir, "drv01-click-state.json").writeText(JSONObject(mapOf(
                    "stage" to privacy.stage, "section" to ui.section.name, "fresh" to ui.fresh, "busy" to ui.busy,
                    "active" to (ui.active != null), "pending" to ui.pending?.operation?.name,
                    "profile" to (ui.profile != null), "online" to ui.profile?.online,
                    "consent" to shift.location.state.value.consent, "failure" to ui.failure?.name,
                    "session" to auth.state.value.status.name)).toString())
            }
            throw error
        }
        val node = compose.onNode(matcher); if (scroll) node.reveal(); node.performClick()
    }
    protected fun openOffer(id: String) {
        if (compose.onAllNodesWithText("Nová ponuka jazdy").fetchSemanticsNodes().isEmpty()) {
            compose.waitUntil(25000) { compose.onAllNodesWithTag("offer-open-$id").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("offer-open-$id").reveal().performClick()
        }
        waitText("Nová ponuka jazdy")
        // Current UI omits raw references; correlate the visible offer with its authorized server record.
        assertEquals(id, runBlocking { JSONObject(auth.request("GET", "/api/v1/drivers/me/offers/$id")).getString("offerId") })
    }
    protected fun pendingStore() = EncryptedCommandStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "driver-command.v1")), AndroidSecretKeyProvider("taxido.driver-command.v1"))
    protected fun current(id: String, status: String) {
        waitText(when (status) { "ASSIGNED" -> "Na ceste k zákazníkovi"; "ARRIVED" -> "Čakáte na zákazníka"; else -> "Prebieha jazda" })
        val active = runBlocking { JSONObject(auth.request("GET", "/api/v1/drivers/me/active-booking")) }
        assertEquals(id, active.getString("bookingId")); assertEquals(status, active.getString("status"))
    }
    protected fun consent(shareWithCustomer: Boolean = false) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_COARSE_LOCATION)
        automation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_FINE_LOCATION)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        val shift = (context.applicationContext as TaxidoApplication).currentShift
        if (shift?.state?.value?.active != true) activateTestShift(compose, shareWithCustomer) {
            click(when {
                compose.onAllNodesWithText("Prejsť online").fetchSemanticsNodes().isNotEmpty() -> "Prejsť online"
                compose.onAllNodesWithText("Obnoviť polohu").fetchSemanticsNodes().isNotEmpty() -> "Obnoviť polohu"
                else -> "Zapnúť polohu"
            })
        }
        compose.onNodeWithText("Rozumiem, pokračovať ONLINE").assertDoesNotExist()
    }
    protected fun accept(c: JSONObject, bookOperation: String): String {
        compose.openDriverOffersMenu()
        val booking = control(c, bookOperation).getString("bookingId"); val offer = control(c, "/offer").getString("offerId")
        openOffer(offer); click("Prijať jazdu")
        privacy.stage = "accepted_receipt"
        current(booking, "ASSIGNED")
        val accepted = runBlocking { JSONObject(auth.request("GET", "/api/v1/drivers/me/offers/$offer")) }
        assertEquals("ACCEPTED", accepted.getString("status")); assertEquals(booking, accepted.getString("bookingId"))
        privacy.stage = "accepted_open_active"
        privacy.stage = "accepted_active_snapshot"
        return booking
    }
    protected fun action(action: String, confirmation: String, backFirst: Boolean = false) {
        when (action) {
            "Začať jazdu" -> { compose.confirmStart(); return }
            "Dokončiť jazdu" -> { compose.confirmCompletion(); return }
        }
        click(action)
        if (backFirst) { click("Späť", false); click(action) }
        click(confirmation, false)
    }
    protected fun online() {
        consent()
        waitText("Ste online")
    }
    protected fun recovery() {
        if (compose.onAllNodesWithTag("recovery-status").fetchSemanticsNodes().isEmpty()) click("Overiť pôvodný príkaz")
        waitText("Výsledok posledného príkazu zatiaľ nevieme potvrdiť.")
    }
    protected fun active() {
        if (compose.onAllNodesWithText("Zobraziť aktívnu jazdu").fetchSemanticsNodes().isNotEmpty()) click("Zobraziť aktívnu jazdu")
    }
    protected fun refresh() {
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
    }
    protected fun noActive() {
        try { runBlocking { auth.request("GET", "/api/v1/drivers/me/active-booking") }; fail("Unexpected active ride") }
        catch (error: eu.taxido.mobile.core.network.AuthException) { assertEquals(eu.taxido.mobile.core.network.Failure.NOT_FOUND, error.failure) }
        val actions = listOf("Som na mieste", "Potvrdiť manuálny príchod", "Začať jazdu", "Dokončiť jazdu")
        compose.waitUntil(25000) { actions.all { compose.onAllNodes(hasText(it) and hasClickAction()).fetchSemanticsNodes().isEmpty() } }
        for (action in actions) compose.onAllNodes(hasText(action) and hasClickAction()).assertCountEquals(0)
    }
    protected fun afterCompletion() {
        if (compose.onAllNodesWithText("Späť na mapu").fetchSemanticsNodes().isNotEmpty()) click("Späť na mapu")
        compose.waitUntil(25000) { compose.onAllNodesWithText("Ste offline").fetchSemanticsNodes().isNotEmpty() ||
            compose.onAllNodesWithText("Ste online").fetchSemanticsNodes().isNotEmpty() }
    }
    protected fun saveProcessContext(name: String, intent: PendingCommand) {
        val value = JSONObject(mapOf("accountId" to intent.accountId, "driverId" to intent.driverId,
            "operation" to intent.operation.name, "createdAt" to intent.createdAt.toString(),
            "offerId" to intent.offerId?.toString(), "bookingId" to intent.bookingId?.toString(),
            "vehicleId" to intent.vehicleId?.toString(), "phaseAPid" to android.os.Process.myPid(),
            "ciphertextSha256" to commandHash()))
        File(context.noBackupFilesDir, name).writeText(value.toString())
    }
    protected fun commandHash() = java.security.MessageDigest.getInstance("SHA-256")
        .digest(File(context.noBackupFilesDir, "driver-command.v1").readBytes()).joinToString("") { "%02x".format(it) }
    protected fun verifyProcessContext(name: String): JSONObject {
        val original = JSONObject(File(context.noBackupFilesDir, name).readText())
        val pending = requireNotNull(pendingStore().load())
        assertEquals(original.getString("accountId"), auth.state.value.identity!!.accountId.toString())
        assertEquals(original.getString("accountId"), pending.accountId.toString())
        assertEquals(original.getString("driverId"), pending.driverId.toString())
        assertEquals(original.getString("operation"), pending.operation.name)
        assertEquals(original.getString("createdAt"), pending.createdAt.toString())
        for ((key, actual) in listOf("offerId" to pending.offerId, "bookingId" to pending.bookingId, "vehicleId" to pending.vehicleId))
            assertEquals(original.optString(key, "null"), actual?.toString() ?: "null")
        assertEquals(original.getString("ciphertextSha256"), commandHash())
        val host = JSONObject(File(context.noBackupFilesDir, "recovery-host.json").readText())
        assertTrue(host.getBoolean("oldPidConfirmedDead"))
        assertTrue(host.getBoolean("phaseAPidConfirmedDead"))
        assertNotEquals(host.getInt("oldPid"), host.getInt("newPid"))
        assertNotEquals(original.getInt("phaseAPid"), android.os.Process.myPid())
        assertEquals(original.getString("ciphertextSha256"), host.getString("ciphertextSha256"))
        return original
    }
}
