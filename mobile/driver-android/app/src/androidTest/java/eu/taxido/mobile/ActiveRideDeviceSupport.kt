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
import eu.taxido.mobile.feature.offers.EncryptedCommandStore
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
        waitText("DRIVER ·", true)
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
        val destination = when (text) {
            "Dostupnosť" -> "Domov"
            "Poloha" -> "Prevádzkové detaily"
            "Ponuky jázd", "Aktívna jazda", "Vozidlo" -> text
            "Odhlásiť sa" -> "Môj profil"
            else -> null
        }
        if (destination != null) {
            compose.onNodeWithText("Menu").performClick()
            compose.onNode(hasText(destination) and hasAnyAncestor(isPopup())).performClick()
            if (text != "Odhlásiť sa") return
        }
        if (text == "Zdieľať polohu počas používania aplikácie" &&
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithText("Rozšírená diagnostika").reveal().performClick()
        }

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
        if (text == "Začať službu a zdieľať polohu") compose.onNodeWithText("Súhlasím a začať službu").performClick()
    }
    protected fun openOffer(id: String) {
        if (compose.onAllNodesWithText("Späť na ponuky").fetchSemanticsNodes().isNotEmpty()) click("Späť na ponuky")
        compose.waitUntil(25000) { compose.onAllNodesWithTag("offer-open-$id").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("offer-open-$id").reveal().performClick()
        waitText("Referencia ponuky: $id")
    }
    protected fun pendingStore() = EncryptedCommandStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "driver-command.v1")), AndroidSecretKeyProvider("taxido.driver-command.v1"))
    protected fun current(id: String, status: String) {
        val phase = eu.taxido.mobile.feature.ride.ridePhase(eu.taxido.mobile.feature.ride.RideStatus.valueOf(status))
        compose.waitUntil(25000) {
            compose.onAllNodes(hasTestTag("active-ride-$id") and hasStateDescription(phase)).fetchSemanticsNodes().isNotEmpty()
        }
    }
    protected fun consent() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_COARSE_LOCATION)
        automation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_FINE_LOCATION)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        click("Poloha"); click("Zdieľať polohu počas používania aplikácie")
        waitText("Server potvrdil aktuálny sample", timeout = 30000)
    }
    protected fun accept(c: JSONObject, bookOperation: String): String {
        val booking = control(c, bookOperation).getString("bookingId"); val offer = control(c, "/offer").getString("offerId")
        click("Ponuky jázd"); openOffer(offer); click("Prijať túto ponuku"); click("Áno, prijať ponuku", false)
        privacy.stage = "accepted_receipt"
        waitText("Referencia ponuky: $offer"); waitText("Jazda: $booking")
        privacy.stage = "accepted_open_active"
        click("Zobraziť aktívnu jazdu")
        privacy.stage = "accepted_active_snapshot"
        current(booking, "ASSIGNED")
        return booking
    }
    protected fun action(action: String, confirmation: String, backFirst: Boolean = false) {
        click(action)
        if (backFirst) { click("Späť", false); click(action) }
        click(confirmation, false)
    }
}
