package eu.taxido.mobile

import android.Manifest
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.location.LocationStatus
import eu.taxido.mobile.feature.driver.DriverRepository
import java.io.File
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Consecutive rides of one Driver against the paired synthetic runner (--series).
 * Between rides the test never enables location, goes online or reloads the app by itself.
 */
class RecoverySeriesDeviceTest : ActiveRideDeviceSupport() {
    private val rides = JSONObject()
    private val app get() = context.applicationContext as TaxidoApplication
    private fun now() = android.os.SystemClock.elapsedRealtime()

    private fun requireSeries() =
        assumeTrue(InstrumentationRegistry.getArguments().getString("taxidoSeries") == "yes")

    /** Opt-in gallery of synthetic data, rendered in-process. */
    private fun shot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("seriesGallery") != "yes") return
        compose.waitForIdle()
        File(context.noBackupFilesDir, "series-shot-$name.png").outputStream().use {
            assertTrue(compose.onNodeWithTag("driver-screen").captureToImage().asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun record(ride: Int, key: String, value: Any) {
        val entry = rides.optJSONObject("$ride") ?: JSONObject().also { rides.put("$ride", it) }
        entry.put(key, value)
        // Written after every fact so that a failed attempt still leaves its trace.
        File(context.noBackupFilesDir, "series-progress-${android.os.Process.myPid()}.json").writeText(rides.toString())
    }

    /**
     * The durable intent, read through the app's own command serialization: (stored operation or null), or null while
     * a command holds the store or the session is not settled. A direct read of the file while the app rewrites the
     * intent races android.util.AtomicFile (openRead discards the in-progress ".new" file) and fails that write as STORAGE.
     */
    private fun idleStored(): Pair<Boolean, String?>? {
        val session = auth.state.value
        val identity = session.identity?.takeIf { session.status == SessionStatus.AUTHENTICATED } ?: return null
        var operation: String? = null
        val idle = runCatching {
            runBlocking { app.driverCommands.pendingIfIdle(DriverRepository(auth, identity, session.epoch)) { operation = it.operation.name } }
        }.getOrNull() ?: return null
        return idle to operation
    }
    private fun storedOperation(timeout: Long = 30_000): String? {
        var stored: Pair<Boolean, String?>? = null
        compose.waitUntil(timeout) { idleStored().also { stored = it } != null }
        return stored!!.second
    }
    private fun awaitStored(operation: String?, timeout: Long = 30_000) =
        compose.waitUntil(timeout) { idleStored()?.let { it.second == operation } == true }

    private fun await(c: JSONObject, millis: Long = 120_000, predicate: (JSONObject) -> Boolean) = runBlocking {
        withTimeout(millis) { while (!predicate(control(c, "/c/series/state"))) delay(200) }
    }

    private fun awaitLocation(millis: Long = 90_000): Long {
        val started = now()
        compose.waitUntil(millis) { app.currentShift?.location?.state?.value?.status == LocationStatus.CONFIRMED }
        return now() - started
    }

    private fun awaitSlider(tag: String, millis: Long = 90_000): Long {
        val started = now()
        compose.waitUntil(millis) {
            compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        return now() - started
    }

    private fun deviceNetwork(enabled: Boolean) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val verb = if (enabled) "enable" else "disable"
        for (radio in listOf("wifi", "data")) automation.executeShellCommand("svc $radio $verb").close()
    }

    private fun awaitValidatedNetwork(since: Long): Long {
        val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
        runBlocking {
            withTimeout(60_000) {
                while (manager.getNetworkCapabilities(manager.activeNetwork)
                        ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) != true) delay(100)
            }
        }
        return now() - since
    }

    private fun activations() = app.currentShift!!.location.counters.activations

    /** Back on the waiting screen with a server-confirmed position, without any driver action. */
    private fun waiting(c: JSONObject, ride: Int) {
        privacy.stage = "series-$ride-waiting"
        waitText("Ste online", timeout = 90_000)
        record(ride, "positionConfirmedAfterMillis", awaitLocation())
        assertNull(storedOperation())
        if (ride == 1) shot("01-waiting")
        if (ride == 2) shot("05-waiting-again")
        if (ride == 6) shot("07-connection-restored")
        control(c, "/c/series/ready/$ride")
    }

    private fun accept(c: JSONObject, ride: Int, holdGps: Boolean = false): String {
        privacy.stage = "series-$ride-offer"
        await(c) { it.getInt("booked") >= ride }
        val offer = control(c, "/c/series/offer")
        val presented = runCatching {
            compose.waitUntil(8_000) { compose.onAllNodesWithText("Nová ponuka jazdy").fetchSemanticsNodes().isNotEmpty() }
        }.isSuccess
        record(ride, "offerPresentedByItself", presented)
        if (!presented) {
            compose.openDriverOffersMenu(); openOffer(offer.getString("offerId"))
        }
        if (ride == 1) shot("02-offer")
        if (ride == 2) shot("06-next-offer")
        if (ride == 11) shot("09-offer-after-replacement")
        if (holdGps) {
            control(c, "/c/gps/pause"); runBlocking { delay(5_000) }
        }
        click("Prijať jazdu", false)
        waitText("Na ceste k zákazníkovi")
        if (holdGps) control(c, "/c/gps/resume")
        return offer.getString("bookingId")
    }

    private fun drive(ride: Int) {
        privacy.stage = "series-$ride-arrive"
        record(ride, "arriveEnabledAfterMillis", awaitSlider("arrival-confirmation"))
        compose.confirmArrival()
        // Product flow: without a usable server position the geofence arrival is refused
        // and the driver is offered the explicit manual arrival instead.
        compose.waitUntil(25_000) {
            compose.onAllNodesWithText("Čakáte na zákazníka").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("Potvrdiť manuálny príchod").fetchSemanticsNodes().isNotEmpty()
        }
        val manual = compose.onAllNodesWithText("Čakáte na zákazníka").fetchSemanticsNodes().isEmpty()
        record(ride, "arrivedManually", manual)
        if (manual) {
            assertNull(storedOperation())
            awaitSlider("arrival-confirmation"); compose.confirmArrival()
        }
        waitText("Čakáte na zákazníka")
        privacy.stage = "series-$ride-start"
        record(ride, "startEnabledAfterMillis", awaitSlider("start-confirmation"))
        compose.confirmStart(); waitText("Prebieha jazda")
        if (ride == 1) shot("03-active-ride")
    }

    private fun finish(c: JSONObject, ride: Int) {
        privacy.stage = "series-$ride-completed"
        waitText("Jazda dokončená")
        if (ride == 1) shot("04-completed")
        click("Späť na mapu", false)
        control(c, "/c/series/verify/$ride")
        record(ride, "serverVerified", true)
    }

    private fun complete(c: JSONObject, ride: Int) {
        privacy.stage = "series-$ride-complete"
        record(ride, "completeEnabledAfterMillis", awaitSlider("complete-confirmation"))
        compose.confirmCompletion()
        finish(c, ride)
    }

    @Test fun completesConsecutiveRidesWithoutRestart() {
        requireSeries()
        val c = fixture()
        privacy.stage = "series-sign-in"
        waitText("Prihlásenie vodiča")
        compose.onNode(hasSetTextAction() and hasContentDescription("E-mail")).performTextReplacement(c.getString("email"))
        compose.onNode(hasSetTextAction() and hasContentDescription("Heslo")).performTextReplacement(c.getString("password"))
        click("Prihlásiť sa"); waitText("Ste offline")
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS)) automation.grantRuntimePermission(context.packageName, permission)
        compose.activityRule.scenario.recreate(); waitText("Ste offline")
        // The only explicit shift activation of this process.
        consent(); waitText("Ste online"); awaitLocation()
        val pid = android.os.Process.myPid()

        for (ride in 1..5) {
            waiting(c, ride); record(ride, "scenario", "clean")
            accept(c, ride); drive(ride); complete(c, ride)
            record(ride, "providerActivations", activations())
        }

        // Ride 6: network lost while waiting (the device and the relay) and again during the ride (relay only).
        record(6, "scenario", "network")
        waitText("Ste online")
        control(c, "/c/series/fault/offline"); deviceNetwork(false); runBlocking { delay(35_000) }
        absent("Prihlásenie vodiča"); absent("Ste offline")
        control(c, "/c/series/fault/online")
        val restored = now()
        deviceNetwork(true)
        record(6, "deviceNetworkValidatedAfterMillis", awaitValidatedNetwork(restored))
        waiting(c, 6); record(6, "waitingRestoredAfterMillis", now() - restored)
        record(6, "firstReadAfterRestoreMillis", control(c, "/c/series/state").getLong("firstReadAfterOnlineMillis"))
        accept(c, 6); drive(6)
        control(c, "/c/series/fault/offline"); runBlocking { delay(35_000) }
        absent("Prihlásenie vodiča"); absent("Ste offline"); absent("Jazda dokončená")
        waitText("Prebieha jazda", substring = true)
        shot("06b-connection-lost-during-ride")
        control(c, "/c/series/fault/online")
        // No platform signal here: the action returns when the read backoff expires.
        complete(c, 6)
        record(6, "rideFirstReadAfterRelayRestoreMillis", control(c, "/c/series/state").getLong("firstReadAfterOnlineMillis"))

        // Ride 7: GPS lost beyond the 30 s freshness while waiting and briefly during the open offer.
        record(7, "scenario", "gps")
        waitText("Ste online"); awaitLocation()
        control(c, "/c/gps/pause")
        val paused = now()
        compose.waitUntil(60_000) { app.currentShift!!.location.state.value.receipt == null }
        record(7, "receiptExpiredAfterMillis", now() - paused)
        assertTrue(app.currentShift!!.state.value.active)
        control(c, "/c/gps/resume")
        waiting(c, 7); accept(c, 7, holdGps = true); drive(7); complete(c, 7)

        // Ride 8: the server commits COMPLETE and the reply is lost.
        record(8, "scenario", "lostCompleteReply")
        waiting(c, 8); accept(c, 8); drive(8)
        control(c, "/c/series/fault/lose-complete")
        privacy.stage = "series-8-complete"
        awaitSlider("complete-confirmation"); compose.confirmCompletion()
        // No tap: the ride's history confirms the commit and the app closes the command by itself.
        finish(c, 8)
        assertNull(storedOperation())
        record(8, "resolvedByItself", true)

        // Ride 9: a clean ride right after the recovery, before the process is replaced.
        record(9, "scenario", "cleanAfterFaults")
        waiting(c, 9); accept(c, 9); drive(9); complete(c, 9)

        // Ride 10 stays in progress: the runner replaces this process.
        record(10, "scenario", "processReplacement")
        waiting(c, 10)
        val booking = accept(c, 10); drive(10)
        assertEquals(pid, android.os.Process.myPid())
        File(context.noBackupFilesDir, "series-replacement.json").writeText(
            JSONObject().put("pid", pid).put("bookingId", booking).put("rides", rides).toString())
    }

    @Test fun restoresTheRideAfterProcessReplacementAndTakesTheNext() {
        requireSeries()
        val c = fixture()
        val saved = JSONObject(File(context.noBackupFilesDir, "series-replacement.json").readText())
        assertNotEquals(saved.getInt("pid"), android.os.Process.myPid())
        val before = saved.getJSONObject("rides")
        before.keys().forEach { rides.put(it, before.get(it)) }
        privacy.stage = "series-10-restored"
        val started = now()
        waitText("Prebieha jazda", substring = true, timeout = 60_000)
        record(10, "rideRestoredAfterMillis", now() - started)
        shot("08-ride-restored-after-process-replacement")
        assertNull(storedOperation())
        // After a process death the visible app resumes location sharing by itself, without any tap.
        privacy.stage = "series-10-resume"
        compose.waitUntil(30_000) { app.currentShift?.state?.value?.status == eu.taxido.mobile.core.location.ShiftStatus.RUNNING }
        record(10, "locationResumedByItself", true)
        complete(c, 10)
        record(11, "scenario", "cleanAfterReplacement")
        for (ride in 11..20) { waiting(c, ride); accept(c, ride); drive(ride); complete(c, ride) }
        File(context.noBackupFilesDir, "i25-c-driver-results.json").writeText(
            JSONObject().put("status", "PASS").put("consecutiveRidesInFirstProcess", 9).put("rides", rides).toString())
        File(context.noBackupFilesDir, "series-replacement.json").delete()
    }

    // ---- Driver-only COMPLETE recovery (run_complete_recovery_device.py); the fixture books every ride. ----

    private fun focusedRides(): Int {
        val rides = InstrumentationRegistry.getArguments().getString("taxidoCompleteRecovery")?.toIntOrNull()
        assumeTrue(rides != null && rides in 1..9)
        return rides!!
    }

    /** Fault of a lost COMPLETE ride: every fourth request never reaches Spring, the others lose only the reply. */
    private fun completeFault(ride: Int) = if (ride % 4 == 0) "drop-complete-request" else "lose-complete"

    /**
     * The transport and GPS history that preceded the failing paired series ride 8: ride 1 of every three loses the
     * network while waiting (device and relay) and the relay again during the ride; ride 2 loses GPS beyond its freshness.
     */
    private fun precondition(ride: Int) = when (ride % 3) { 1 -> "network"; 2 -> "gps"; else -> "none" }

    /**
     * Drives one booked ride into a COMPLETE fault. A lost reply must resolve by itself; a request that never
     * reached Spring stays stored for the driver's retry.
     */
    private fun completeWithUnknownOutcome(c: JSONObject, ride: Int, fault: String, history: String = "none") {
        record(ride, "scenario", "$history+$fault")
        privacy.stage = "focused-$ride-prepare-$history"
        when (history) {
            "network" -> {
                waitText("Ste online")
                control(c, "/c/series/fault/offline"); deviceNetwork(false); runBlocking { delay(35_000) }
                absent("Prihlásenie vodiča"); absent("Ste offline")
                control(c, "/c/series/fault/online")
                val restored = now()
                deviceNetwork(true)
                record(ride, "deviceNetworkValidatedAfterMillis", awaitValidatedNetwork(restored))
                waiting(c, ride); control(c, "/c/series/book"); accept(c, ride); drive(ride)
                control(c, "/c/series/fault/offline"); runBlocking { delay(35_000) }
                absent("Prihlásenie vodiča"); absent("Ste offline"); absent("Jazda dokončená")
                waitText("Prebieha jazda", substring = true)
                control(c, "/c/series/fault/online")
            }
            "gps" -> {
                privacy.stage = "focused-$ride-gps-online"
                waitText("Ste online")
                privacy.stage = "focused-$ride-gps-position"
                awaitLocation()
                control(c, "/c/gps/pause")
                privacy.stage = "focused-$ride-gps-expiry"
                compose.waitUntil(60_000) { app.currentShift!!.location.state.value.receipt == null }
                control(c, "/c/gps/resume")
                waiting(c, ride); control(c, "/c/series/book"); accept(c, ride, holdGps = true); drive(ride)
            }
            else -> { waiting(c, ride); control(c, "/c/series/book"); accept(c, ride); drive(ride) }
        }
        control(c, "/c/series/fault/$fault")
        privacy.stage = "focused-$ride-complete"
        // After a relay-only outage the action returns when the read backoff expires.
        record(ride, "completeEnabledAfterMillis", awaitSlider("complete-confirmation"))
        compose.confirmCompletion()
        if (fault == "lose-complete") return
        awaitStored("COMPLETE")
        absent("Jazda dokončená")
    }

    private fun uiState(): eu.taxido.mobile.feature.driver.DriverState {
        val shift = app.currentShift!!
        return shift.javaClass.getDeclaredField("ui").apply { isAccessible = true }.get(shift) as eu.taxido.mobile.feature.driver.DriverState
    }

    /**
     * The confirmed explicit retry must reach the server and resolve the stored intent.
     * A failed first attempt is recorded and fails the test; one further attempt only adds evidence.
     */
    private fun retryStoredComplete(c: JSONObject, ride: Int, expireAccess: Boolean = false): Boolean {
        privacy.stage = "focused-$ride-recovery"
        recovery()
        // The driver is not returned to dispatch while the original COMPLETE is unresolved.
        absent("Ste online")
        assertEquals("COMPLETE", storedOperation())
        var attempts = 0
        var resolved = false
        while (!resolved && attempts < 2) {
            attempts++
            val offered = runCatching {
                compose.waitUntil(60_000) {
                    compose.onAllNodes(hasText("Zopakovať zmenu") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
            }
            if (offered.isFailure) {
                // Which of the reasons hid or disabled the retry, without any ride or account data.
                fun nodes(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().size
                record(ride, "retryUnavailable", "status=${nodes(hasTestTag("recovery-status"))} " +
                    "retry=${nodes(hasText("Zopakovať zmenu"))} verify=${nodes(hasText("Overiť výsledok") and isEnabled())} " +
                    "failure=${uiState().failure?.name} busy=${uiState().busy} " +
                    "pending=${idleStored()?.let { it.second ?: "none" } ?: "busy"}")
                offered.getOrThrow()
            }
            eu.taxido.mobile.feature.offers.CommandDiagnostics.record("test.retryClick ride=$ride attempt=$attempts")
            val posts = control(c, "/c/series/state").getString("completePosts")
            click("Zopakovať zmenu")
            // The 15-minute access token can expire at any moment of the recovery; here, just before the confirmation.
            if (expireAccess && attempts == 1) { control(c, "/c/series/fault/expire-driver-access"); record(ride, "accessExpiredBeforeRetry", true) }
            click("Áno, zopakovať zmenu", false)
            resolved = runCatching {
                awaitStored(null)
            }.isSuccess
            val trace = org.json.JSONArray(eu.taxido.mobile.feature.offers.CommandDiagnostics.snapshot().takeLast(60))
            record(ride, "attempt$attempts", JSONObject().put("resolved", resolved).put("postsBefore", posts)
                .put("postsAfter", control(c, "/c/series/state").getString("completePosts")).put("trace", trace).apply {
                    if (!resolved) uiState().let { put("busy", it.busy).put("refreshing", it.refreshing).put("failure", it.failure?.name)
                        .put("dialog", compose.onAllNodes(hasTestTag("recovery-retry-confirmation")).fetchSemanticsNodes().size) }
                })
        }
        record(ride, "retryAttempts", attempts)
        assertTrue("Stored COMPLETE was not resolved by two explicit retries", resolved)
        click("Zobraziť aktívnu jazdu")
        finish(c, ride) // The confirmed completion stays on screen until the driver returns to the map.
        return attempts == 1
    }

    @Test fun retriesUnknownCompleteOutcomesInOneProcess() {
        val count = focusedRides()
        val c = fixture()
        privacy.stage = "focused-sign-in"
        waitText("Prihlásenie vodiča")
        compose.onNode(hasSetTextAction() and hasContentDescription("E-mail")).performTextReplacement(c.getString("email"))
        compose.onNode(hasSetTextAction() and hasContentDescription("Heslo")).performTextReplacement(c.getString("password"))
        click("Prihlásiť sa"); waitText("Ste offline")
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS)) automation.grantRuntimePermission(context.packageName, permission)
        compose.activityRule.scenario.recreate(); waitText("Ste offline")
        consent(); waitText("Ste online"); awaitLocation()
        val pid = android.os.Process.myPid()
        val firstAttempt = mutableListOf<Boolean>()
        for (ride in 1..count) {
            val fault = completeFault(ride)
            completeWithUnknownOutcome(c, ride, fault, precondition(ride))
            if (fault == "lose-complete") { finish(c, ride); assertNull(storedOperation()) }
            else firstAttempt += retryStoredComplete(c, ride, expireAccess = ride % 3 == 0)
        }
        // The next undelivered request stays stored: the runner replaces this process.
        completeWithUnknownOutcome(c, count + 1, "drop-complete-request")
        assertEquals(pid, android.os.Process.myPid())
        File(context.noBackupFilesDir, "complete-recovery-replacement.json").writeText(JSONObject().put("pid", pid)
            .put("completePosts", control(c, "/c/series/state").getString("completePosts")).put("rides", rides).toString())
        assertTrue("An explicit retry needed more than one confirmation: ${firstAttempt.count { !it }} of $count", firstAttempt.all { it })
    }

    @Test fun retriesStoredCompleteAfterProcessDeathAndReturnsOnline() {
        val count = focusedRides()
        val c = fixture()
        val saved = JSONObject(File(context.noBackupFilesDir, "complete-recovery-replacement.json").readText())
        assertNotEquals(saved.getInt("pid"), android.os.Process.myPid())
        val before = saved.getJSONObject("rides")
        before.keys().forEach { rides.put(it, before.get(it)) }
        val ride = count + 1
        privacy.stage = "focused-$ride-restored"
        // The encrypted intent survived the process; no automatic replay happened before the driver's decision.
        assertEquals("COMPLETE", storedOperation())
        compose.waitUntil(60_000) {
            compose.onAllNodesWithTag("recovery-status").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("Overiť poslednú zmenu").fetchSemanticsNodes().isNotEmpty()
        }
        // Restoring read the state only: no COMPLETE was replayed before the driver confirmed the retry.
        assertEquals(saved.getString("completePosts"), control(c, "/c/series/state").getString("completePosts"))
        val first = retryStoredComplete(c, ride)
        // After a process death the visible app resumes location sharing by itself, without any tap.
        privacy.stage = "focused-${ride + 1}-resume"
        compose.waitUntil(30_000) { app.currentShift?.state?.value?.status == eu.taxido.mobile.core.location.ShiftStatus.RUNNING }
        record(ride + 1, "shiftResumedByItself", true)
        record(ride + 1, "scenario", "cleanAfterReplacement")
        waiting(c, ride + 1); control(c, "/c/series/book"); accept(c, ride + 1); drive(ride + 1); complete(c, ride + 1)
        File(context.noBackupFilesDir, "complete-recovery-results.json").writeText(
            JSONObject().put("status", if (first) "PASS" else "FAIL").put("rides", rides).toString())
        File(context.noBackupFilesDir, "complete-recovery-replacement.json").delete()
        assertTrue("The restored COMPLETE needed more than one explicit retry", first)
    }
}
