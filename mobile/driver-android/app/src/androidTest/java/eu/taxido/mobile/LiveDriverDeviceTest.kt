package eu.taxido.mobile

import android.Manifest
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
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Test APK only. Real MOBILE session, platform emulator GPS, scheduler, PostgreSQL and post-commit loss. */
class LiveDriverDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun fixture(): JSONObject? = File(context.noBackupFilesDir, "i21-test-fixture.json").takeIf { it.exists() }?.let { JSONObject(it.readText()) }
    private fun control(credentials: JSONObject, path: String): JSONObject {
        val connection = URL("http://127.0.0.1:18131$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"; connection.connectTimeout = 2000; connection.readTimeout = 40000
            connection.setRequestProperty("Authorization", "Bearer " + credentials.getString("controlKey"))
            assertEquals("Isolated control invariant failed (details redacted)", 200, connection.responseCode)
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally { connection.disconnect() }
    }
    private fun enabled(text: String) {
        compose.waitUntil(5000) { compose.onAllNodes(hasText(text) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun click(text: String) {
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
 enabled(text); compose.onNodeWithText(text).reveal().performClick() }
    private fun openOffer(id: String) {
        if (compose.onAllNodesWithText("Späť na ponuky").fetchSemanticsNodes().isNotEmpty()) click("Späť na ponuky")
        compose.waitUntil(25000) { compose.onAllNodesWithTag("offer-open-$id").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("offer-open-$id").reveal().performClick()
        waitText("Referencia ponuky: $id")
    }
    private fun waitText(text: String, substring: Boolean = false, timeout: Long = 25000) {
        try { compose.waitUntil(timeout) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() } }
        catch (error: ComposeTimeoutException) {
            val state = (context.applicationContext as TaxidoApplication).auth!!.state.value
            val messages = listOf("Údaje čakajú na aktuálne serverové overenie.", "Údaje alebo výsledok sa nepodarilo bezpečne overiť.", "Serverový stav sa zmenil. Obnovte údaje.",
                "Pending úložisko nie je dostupné. Nový príkaz sa neodošle.", "Výsledok príkazu nie je potvrdený", "Zatiaľ nemáte ponuky jázd.")
                .filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
            throw AssertionError("Device wait failed; session=${state.status}; states=$messages", error)
        }
    }
    @Test fun schedulerOffersForegroundGpsDeclineAcceptAndActualResponseLoss() = runBlocking {
        val credentials = fixture(); assumeTrue("I21 isolated device fixture required", credentials != null); val c = requireNotNull(credentials)
        val auth = (context.applicationContext as TaxidoApplication).auth!!
        withTimeout(10000) { while (auth.state.value.status == SessionStatus.BOOTSTRAPPING) delay(20) }
        auth.login(c.getString("email"), c.getString("password"))
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        waitText("DRIVER ·", true)
        click("Dostupnosť"); waitText("Prejsť ONLINE")
        compose.waitUntil(10000) { compose.onAllNodes(hasText("Prejsť ONLINE") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        click("Prejsť ONLINE"); waitText("Serverová dostupnosť: ONLINE")
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_COARSE_LOCATION)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_FINE_LOCATION)
        // Refresh permission snapshot without any production debug hook.
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        click("Poloha"); click("Rozšírená diagnostika"); waitText("Zdieľať polohu počas používania aplikácie")
        click("Zdieľať polohu počas používania aplikácie")
        waitText("Server potvrdil aktuálny sample", timeout = 30000)
        control(c, "/assert-location")
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        control(c, "/assert-paused")
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        waitText("Server potvrdil aktuálny sample", timeout = 30000)
        click("Vypnúť zdieľanie polohy"); control(c, "/assert-expired")
        click("Zdieľať polohu počas používania aplikácie"); waitText("Server potvrdil aktuálny sample", timeout = 30000)
        // A gets the first SYSTEM offer while B is OFFLINE; B joins only after the first offer exists.
        control(c, "/book"); val declinedOffer = control(c, "/offer").getString("offerId")
        control(c, "/enable-next"); control(c, "/lose-decline")
        val snapshot = eu.taxido.mobile.feature.driver.DriverRepository(auth, auth.state.value.identity!!, auth.state.value.epoch).offers(0)
        assertTrue("Real offer must be in the driver's first page", snapshot.items.any { it.offerId.toString() == declinedOffer })
        click("Ponuky jázd"); openOffer(declinedOffer)
        waitText("Odmietnuť túto ponuku")
        click("Odmietnuť túto ponuku"); waitText("Potvrdiť odmietnutie")
        enabled("Áno, odmietnuť ponuku"); compose.onNodeWithText("Áno, odmietnuť ponuku").performClick()
        waitText("Výsledok príkazu nie je potvrdený")
        val pendingStore = EncryptedCommandStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "driver-command.v1")), AndroidSecretKeyProvider("taxido.driver-command.v1"))
        assertEquals(UUID.fromString(declinedOffer), pendingStore.load()!!.offerId)
        assertEquals(DriverOperation.DECLINE, pendingStore.load()!!.operation)
        control(c, "/recover"); click("Overiť pôvodný príkaz"); click("Overiť pôvodný výsledok čítaním")
        waitText("Server potvrdil DECLINED pre ponuku $declinedOffer", substring = true)
        control(c, "/assert-decline")
        // Another real CASH booking, now only A eligible. Default 20-second response window remains unchanged.
        control(c, "/book"); val acceptedOffer = control(c, "/offer").getString("offerId")
        control(c, "/lose-accept")
        click("Ponuky jázd"); openOffer(acceptedOffer)
        waitText("Prijať túto ponuku"); click("Prijať túto ponuku"); waitText("Potvrdiť prijatie")
        enabled("Áno, prijať ponuku"); compose.onNodeWithText("Áno, prijať ponuku").performClick()
        waitText("Výsledok príkazu nie je potvrdený")
        compose.onNodeWithText("Server potvrdil ASSIGNED").assertDoesNotExist()
        assertEquals(UUID.fromString(acceptedOffer), pendingStore.load()!!.offerId)
        control(c, "/recover"); click("Overiť pôvodný príkaz"); click("Overiť pôvodný výsledok čítaním")
        waitText("Server potvrdil ASSIGNED"); assertNull(pendingStore.load()); control(c, "/assert-accepted")
        click("Zobraziť aktívnu jazdu"); waitText("Aktuálna jazda:", substring = true)
        compose.onNodeWithText("START").assertDoesNotExist()
        click("Dostupnosť"); waitText("Prejsť OFFLINE")
        compose.waitUntil(10000) { compose.onAllNodes(hasText("Prejsť OFFLINE") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        click("Prejsť OFFLINE"); waitText("Serverová dostupnosť: OFFLINE"); control(c, "/assert-stopped")
        auth.logout(); waitText("Server potvrdil odhlásenie.")
        val result = control(c, "/evidence")
        File(context.noBackupFilesDir, "i21-device-results.json").writeText(result.toString())
    }
    @Test fun preparePendingProcessDeath() = runBlocking {
        assumeTrue("Host I21 process-death gate only", InstrumentationRegistry.getArguments().getString("i21Death") == "yes")
        val c = requireNotNull(fixture()); val auth = (context.applicationContext as TaxidoApplication).auth!!
        withTimeout(10000) { while (auth.state.value.status == SessionStatus.BOOTSTRAPPING) delay(20) }
        if (auth.state.value.status != SessionStatus.AUTHENTICATED || auth.state.value.identity?.email != c.getString("email"))
            auth.login(c.getString("email"), c.getString("password"))
        auth.revalidate(); assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        val profile = eu.taxido.mobile.feature.driver.DriverJson.driver(auth.request("GET", "/api/v1/drivers/me"), auth.state.value.identity!!.accountId)
        EncryptedCommandStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "driver-command.v1")), AndroidSecretKeyProvider("taxido.driver-command.v1"))
            .save(PendingCommand(profile.accountId, profile.driverId, DriverOperation.PRESENCE, Instant.now(), online = !profile.online))
    }
}
