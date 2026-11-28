package eu.taxido.mobile

import android.Manifest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.MainActivity
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.security.*
import eu.taxido.mobile.feature.driver.DriverRepository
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
    private fun openOffer(id: String) {
        val row = hasTestTag("offer-open-$id") and isEnabled()
        compose.waitUntil(25000) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(row).reveal().performClick()
        waitText("Nová ponuka jazdy")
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
        val credentials = fixture()
        assumeTrue("I21 isolated device fixture required", credentials != null)
        val c = requireNotNull(credentials)
        val auth = (context.applicationContext as TaxidoApplication).auth!!
        withTimeout(10000) { while (auth.state.value.status == SessionStatus.BOOTSTRAPPING) delay(20) }
        for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS)) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        }
        auth.login(c.getString("email"), c.getString("password"))
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        waitText("Ste offline")
        control(c, "/suspend")
        waitText("Účet je pozastavený.")
        compose.onNodeWithText("Prejsť online").assertIsNotEnabled()
        control(c, "/approve")
        compose.waitUntil(15000) { compose.onAllNodes(hasText("Prejsť online") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        activateTestShift(compose) { press("Prejsť online") }
        waitText("Ste online")
        control(c, "/assert-location")

        compose.onNodeWithContentDescription("Otvoriť menu").performClick()
        press("Môj profil")
        press("Poloha a upozornenia")
        press("Zastaviť zdieľanie")
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        control(c, "/assert-paused")
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        control(c, "/assert-expired")
        activateTestShift(compose) { press("Začať ONLINE službu") }
        control(c, "/assert-location")
        compose.onNodeWithContentDescription("Späť").performClick()
        compose.onNodeWithContentDescription("Späť").performClick()

        press("Ponuky jázd")
        control(c, "/book")
        val expiredOffer = control(c, "/offer").getString("offerId")
        control(c, "/assert-offer-expired")
        waitText("Vypršala · Platnosť do", substring = true)
        compose.onNodeWithTag("offer-open-$expiredOffer").assertIsNotEnabled()

        control(c, "/book")
        val declinedOffer = control(c, "/offer").getString("offerId")
        control(c, "/enable-next")
        control(c, "/lose-decline")
        val snapshot = eu.taxido.mobile.feature.driver.DriverRepository(auth, auth.state.value.identity!!, auth.state.value.epoch).offers(0)
        assertTrue(snapshot.items.any { it.offerId.toString() == declinedOffer })
        openOffer(declinedOffer)
        confirm("Odmietnuť", "Odmietnuť ponuku?")
        waitText("Overiť pôvodný príkaz")
        val pendingStore = EncryptedCommandStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "driver-command.v1")),
            AndroidSecretKeyProvider("taxido.driver-command.v1"))
        assertEquals(UUID.fromString(declinedOffer), pendingStore.load()!!.offerId)
        assertEquals(DriverOperation.DECLINE, pendingStore.load()!!.operation)
        press("Overiť pôvodný príkaz")
        control(c, "/recover")
        waitText("Server potvrdil odmietnutie ponuky $declinedOffer.")
        assertNull(pendingStore.load())
        control(c, "/assert-decline")
        press("Späť")
        press("Ponuky jázd")

        control(c, "/book")
        val acceptedOffer = control(c, "/offer").getString("offerId")
        control(c, "/lose-accept")
        openOffer(acceptedOffer)
        confirm("Prijať jazdu", "Prijať jazdu?")
        waitText("Overiť pôvodný príkaz")
        compose.onNodeWithText("Na ceste k zákazníkovi").assertDoesNotExist()
        assertEquals(UUID.fromString(acceptedOffer), pendingStore.load()!!.offerId)
        control(c, "/recover")
        waitText("Na ceste k zákazníkovi")
        assertNull(pendingStore.load())
        control(c, "/assert-accepted")
        compose.onNodeWithText("Začať jazdu").assertDoesNotExist()
        completeSystemRide(c)
        auth.logout()
        waitText("Server potvrdil odhlásenie.")
        File(context.noBackupFilesDir, "i21-device-results.json").writeText(control(c, "/evidence").toString())
    }
    private fun press(label: String) {
        enabled(label)
        compose.onNode(hasText(label) and hasClickAction()).reveal().performClick()
    }
    private fun confirm(action: String, title: String, confirmation: String = "Potvrdiť") {
        press(action)
        waitText(title)
        press(confirmation)
    }
    @Test fun redesignedWorkspaceCompletesSystemOfferOnIsolatedBackend() = runBlocking<Unit> {
        val mode = InstrumentationRegistry.getArguments().getString("drvFinishE2e")
        assumeTrue("Isolated Driver E2E only", mode == "yes" || mode == "lose-accept")
        val c = requireNotNull(fixture()) { "Isolated I21 fixture required" }
        for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS)) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        }
        waitText("Prihlásenie vodiča")
        compose.onAllNodes(hasSetTextAction())[0].reveal().performTextReplacement(c.getString("email"))
        compose.onAllNodes(hasSetTextAction())[1].reveal().performTextReplacement(c.getString("password"))
        press("Prihlásiť sa")
        waitText("Ste offline")
        activateTestShift(compose) { press("Prejsť online") }
        waitText("Ste online")
        control(c, "/assert-location")
        press("Ponuky jázd")
        control(c, "/book")
        val offer = UUID.fromString(control(c, "/offer").getString("offerId"))
        if (mode == "lose-accept") control(c, "/lose-accept")
        press("Otvoriť ponuku")
        waitText("Nová ponuka jazdy")
        confirm("Prijať jazdu", "Prijať jazdu?")
        if (mode == "lose-accept") {
            waitText("Overiť pôvodný príkaz")
            val pending = EncryptedCommandStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "driver-command.v1")),
                AndroidSecretKeyProvider("taxido.driver-command.v1")).load()
            assertEquals(offer, pending?.offerId)
            assertEquals(DriverOperation.ACCEPT, pending?.operation)
            compose.onNodeWithText("Na ceste k zákazníkovi").assertDoesNotExist()
            File(context.noBackupFilesDir, "drv-finish-pid").writeText(android.os.Process.myPid().toString())
            return@runBlocking
        }
        waitText("Na ceste k zákazníkovi")
        compose.activityRule.scenario.recreate()
        completeSystemRide(c)
    }
    @Test fun restoredProcessCompletesAssignedSystemRideWithoutReplay() = runBlocking<Unit> {
        assumeTrue("Host process restart required", InstrumentationRegistry.getArguments().getString("drvFinishE2e") == "restore")
        val c = requireNotNull(fixture()) { "Isolated I21 fixture required" }
        val previousProcess = File(context.noBackupFilesDir, "drv-finish-pid")
        assertNotEquals(previousProcess.readText().toInt(), android.os.Process.myPid())
        completeSystemRide(c)
        val transport = control(c, "/transport")
        assertEquals(1, transport.getInt("dropped"))
        val commands = transport.getJSONArray("commands")
        assertEquals(1, commands.length())
        assertEquals("accept:200", commands.getString(0))
        assertTrue(previousProcess.delete())
    }
    private fun awaitFullAppPhase(c: JSONObject, phase: String) {
        val deadline = android.os.SystemClock.elapsedRealtime() + 120_000
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (control(c, "/fullapp/state").getString("phase") == phase) return
            Thread.sleep(150)
        }
        error("Browser did not confirm shared phase $phase")
    }
    @Test fun fullAppBrowserBookingAcceptsWithResponseLoss() = runBlocking<Unit> {
        assumeTrue("Shared controlled CARD fixture required", InstrumentationRegistry.getArguments().getString("fullAppE2e") == "yes")
        val c = requireNotNull(fixture())
        assertEquals("TEST_CLASSPATH_ONLY_NO_HOSTED_CHECKOUT", c.getString("controlledCard"))
        for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.POST_NOTIFICATIONS))
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        waitText("Prihlásenie vodiča")
        compose.onAllNodes(hasSetTextAction())[0].reveal().performTextReplacement(c.getString("email"))
        compose.onAllNodes(hasSetTextAction())[1].reveal().performTextReplacement(c.getString("password"))
        press("Prihlásiť sa"); waitText("Ste offline")
        activateTestShift(compose) { press("Prejsť online") }; waitText("Ste online")
        control(c, "/assert-location"); press("Ponuky jázd"); control(c, "/fullapp/driver-ready")
        awaitFullAppPhase(c, "BOOKING_SEEN")
        val offer = UUID.fromString(control(c, "/offer").getString("offerId"))
        control(c, "/lose-accept"); press("Otvoriť ponuku"); waitText("Nová ponuka jazdy")
        confirm("Prijať jazdu", "Prijať jazdu?"); waitText("Overiť pôvodný príkaz")
        val pending = EncryptedCommandStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "driver-command.v1")), AndroidSecretKeyProvider("taxido.driver-command.v1")).load()
        assertEquals(offer, pending?.offerId); assertEquals(DriverOperation.ACCEPT, pending?.operation)
        File(context.noBackupFilesDir, "full-app-first-pid").writeText(android.os.Process.myPid().toString())
    }
    @Test fun fullAppRestoredProcessCompletesBrowserRide() = runBlocking<Unit> {
        assumeTrue("Shared controlled CARD fixture required", InstrumentationRegistry.getArguments().getString("fullAppE2e") == "yes")
        val c = requireNotNull(fixture())
        assertNotEquals(File(context.noBackupFilesDir, "full-app-first-pid").readText().toInt(), android.os.Process.myPid())
        completeSystemRide(c, fullApp = true)
        assertEquals(4, control(c, "/transport").getJSONArray("commands").length())
    }
    private fun completeSystemRide(c: JSONObject, fullApp: Boolean = false) {
        waitText("Na ceste k zákazníkovi")
        if (fullApp) { awaitFullAppPhase(c, "ASSIGNED_SEEN"); control(c, "/assert-accepted") }
        control(c, "/assert-invalid-start")
        confirm("Som na mieste", "Som na mieste?")
        waitText("Ste na mieste")
        control(c, "/assert-arrived")
        if (fullApp) awaitFullAppPhase(c, "ARRIVED_SEEN")
        confirm("Začať jazdu", "Začať jazdu?")
        waitText("Prebieha jazda")
        control(c, "/assert-started")
        if (fullApp) awaitFullAppPhase(c, "STARTED_SEEN")
        if (fullApp && c.has("route")) awaitFullAppPhase(c, "SIMULATED_MOTION_DONE")
        confirm("Dokončiť jazdu", "Dokončiť jazdu?", "Potvrdiť dokončenie")
        waitText("Jazda dokončená")
        control(c, "/assert-completed")
        if (fullApp) awaitFullAppPhase(c, "HISTORY_SEEN")
        press("Späť na mapu")
        waitText("Ste online")
        press("Prejsť offline")
        waitText("Ste offline")
        control(c, "/assert-stopped")
        if (fullApp) control(c, "/fullapp/driver-finished")
    }

    private fun demoFixture(): JSONObject {
        assertEquals("yes", InstrumentationRegistry.getArguments().getString("demo01"))
        return JSONObject(File(context.noBackupFilesDir, "demo01-test-fixture.json").readText())
    }

    private fun demo(fixture: JSONObject, path: String): JSONObject {
        val connection = URL("http://127.0.0.1:18131/demo01/$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 2000
            connection.readTimeout = 5000
            connection.setRequestProperty("X-Fixture-Key", fixture.getString("controlKey"))
            assertEquals("Protected DEMO-01 control failed", 200, connection.responseCode)
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally { connection.disconnect() }
    }

    private fun demoPhase(fixture: JSONObject, method: String, phase: String): String {
        val deadline = android.os.SystemClock.elapsedRealtime() + 85_000
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val id = demo(fixture, "phase/$method/$phase").optString("id")
            if (id.isNotEmpty()) return UUID.fromString(id).toString()
            Thread.sleep(150)
        }
        error("DEMO-01 phase timed out: $method/$phase")
    }

    private fun demoEarnings() {
        waitText("Ste offline")
        compose.onNodeWithContentDescription("Otvoriť menu").performClick()
        press("Zárobky")
        waitText("Celé obdobie")
    }

    private fun demoAmount(tag: String, value: java.math.BigDecimal) {
        if (tag != "earnings-total" && compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithTag("earnings-list").performScrollToNode(hasText("Rozpis zárobkov"))
            compose.onNodeWithText("Rozpis zárobkov").performClick()
        }
        val amount = eu.taxido.mobile.feature.earnings.formatEarnings(value)
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasTestTag(tag))
        val target = hasText(amount) and hasAnyAncestor(hasTestTag(tag))
        compose.waitUntil(20_000) { compose.onAllNodes(target).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(target).assertIsDisplayed()
    }

    private fun demoRow(method: String, status: String, amount: java.math.BigDecimal) {
        val payment = if (method == "CASH") "Hotovosť" else "Karta"
        val row = hasTestTag("earnings-entry") and hasAnyDescendant(hasText(payment)) and
            hasAnyDescendant(hasText(status)) and hasAnyDescendant(hasText(eu.taxido.mobile.feature.earnings.formatEarnings(amount)))
        compose.onNodeWithTag("earnings-list").performScrollToNode(row)
        compose.onNode(row).assertIsDisplayed()
    }

    private fun refreshDemoEarnings() {
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasText("Obnoviť zárobky"))
        press("Obnoviť zárobky")
        waitText("Celé obdobie")
    }

    @Test fun browserBookingsCompleteAndSettleInActualDriverWorkspace() = runBlocking<Unit> {
        assumeTrue("Isolated DEMO-01 only", InstrumentationRegistry.getArguments().getString("demo01") == "yes")
        val fixture = demoFixture()
        for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        }
        waitText("Prihlásenie vodiča")
        compose.onAllNodes(hasSetTextAction())[0].reveal().performTextReplacement(fixture.getString("email"))
        compose.onAllNodes(hasSetTextAction())[1].reveal().performTextReplacement(fixture.getString("password"))
        press("Prihlásiť sa")
        val auth = (context.applicationContext as TaxidoApplication).auth!!
        var confirmed = java.math.BigDecimal.ZERO
        for (method in listOf("CASH", "CARD")) {
            waitText("Ste offline")
            val account = requireNotNull(auth.state.value.identity).accountId
            demo(fixture, "phase/$method/offline/$account")
            val booking = demoPhase(fixture, method, "booking")
            activateTestShift(compose) { press("Prejsť online") }
            // Automatic dispatch may already have opened the offer screen after the cached setup.
            assertTrue(DriverRepository(auth, requireNotNull(auth.state.value.identity), auth.state.value.epoch).profile()?.online == true)
            val offer = demoPhase(fixture, method, "offer")
            if (compose.onAllNodesWithText("Nová ponuka jazdy").fetchSemanticsNodes().isEmpty()) {
                press("Ponuky jázd")
                openOffer(offer)
            }
            confirm("Prijať jazdu", "Prijať jazdu?")
            waitText("Na ceste k zákazníkovi")
            assertEquals(booking, demoPhase(fixture, method, "assigned"))
            confirm("Som na mieste", "Som na mieste?")
            waitText("Ste na mieste")
            assertEquals(booking, demoPhase(fixture, method, "arrived"))
            confirm("Začať jazdu", "Začať jazdu?")
            waitText("Prebieha jazda")
            assertEquals(booking, demoPhase(fixture, method, "started"))
            confirm("Dokončiť jazdu", "Dokončiť jazdu?", "Potvrdiť dokončenie")
            if (method == "CARD") {
                val store = EncryptedCommandStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "driver-command.v1")),
                    AndroidSecretKeyProvider("taxido.driver-command.v1"))
                waitText("Overiť pôvodný príkaz")
                assertEquals(DriverOperation.COMPLETE, store.load()?.operation)
                assertEquals(UUID.fromString(booking), store.load()?.bookingId)
                compose.onNodeWithText("Jazda dokončená").assertDoesNotExist()
                val incomplete = demo(fixture, "ride/$booking")
                assertEquals("IN_PROGRESS", incomplete.getString("status"))
                assertEquals(0, incomplete.getInt("earnings"))
                press("Overiť pôvodný príkaz")
                press("Overiť výsledok")
                confirm("Zopakovať pôvodný príkaz", "Zopakovať pôvodný príkaz?", "Áno, zopakovať pôvodný príkaz")
                waitText("Jazda dokončená")
                assertNull(store.load())
                compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            } else {
                waitText("Jazda dokončená")
                press("Späť na mapu")
            }
            waitText("Ste online")
            press("Prejsť offline")
            demoEarnings()
            val amount = demo(fixture, "ride/$booking").getString("driver_share").toBigDecimal()
            demoAmount("earnings-pending", amount)
            demoRow(method, "Čaká na potvrdenie", amount)
            demo(fixture, "phase/$method/pending/$booking")
            if (method == "CARD") {
                assertEquals(booking, demoPhase(fixture, method, "unknown"))
                refreshDemoEarnings()
                demoAmount("earnings-pending", amount)
                demoRow(method, "Čaká na potvrdenie", amount)
                demo(fixture, "phase/$method/unknown-checked/$booking")
            }
            assertEquals(booking, demoPhase(fixture, method, "confirmed"))
            refreshDemoEarnings()
            confirmed += amount
            demoAmount("earnings-confirmed", confirmed)
            demoRow(method, "Potvrdené v DEMO", amount)
            compose.onNodeWithTag("earnings-list").performScrollToIndex(0)
            compose.onNodeWithContentDescription("Späť").performClick()
            demo(fixture, "phase/$method/android-confirmed/$booking")
        }
    }

    @Test fun fullDemoRestartAndForeignDriverIsolation() = runBlocking<Unit> {
        assumeTrue("Isolated DEMO-01 only", InstrumentationRegistry.getArguments().getString("demo01") == "yes")
        val fixture = demoFixture()
        val auth = (context.applicationContext as TaxidoApplication).auth!!
        demoEarnings()
        val rides = listOf("CASH", "CARD").associateWith { method ->
            val booking = demoPhase(fixture, method, "confirmed")
            demo(fixture, "ride/$booking").getString("driver_share").toBigDecimal()
        }
        demoAmount("earnings-confirmed", rides.values.reduce(java.math.BigDecimal::add))
        for ((method, amount) in rides) demoRow(method, "Potvrdené v DEMO", amount)
        auth.logout()
        waitText("Prihlásenie vodiča")
        compose.onNodeWithTag("earnings-list").assertDoesNotExist()
        auth.login(fixture.getString("otherEmail"), fixture.getString("password"))
        demoEarnings()
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasText("Zatiaľ bez záznamov"))
        compose.onNodeWithText("Zatiaľ bez záznamov").assertIsDisplayed()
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
