package eu.taxido.mobile

import android.Manifest
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.location.LocationStatus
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

    /** Opt-in gallery of synthetic data, rendered in-process; the window stays FLAG_SECURE. */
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
        assertNull(pendingStore().load())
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
            assertNull(pendingStore().load())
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
        // This second store instance reads beside the app's writer; a torn read is not an answer yet.
        compose.waitUntil(30_000) { runCatching { pendingStore().load() != null }.getOrDefault(false) }
        absent("Jazda dokončená")
        privacy.stage = "series-8-recovery"
        recovery()
        assertEquals("COMPLETE", pendingStore().load()?.operation?.name)
        val offered = runCatching {
            compose.waitUntil(60_000) {
                compose.onAllNodes(hasText("Zopakovať pôvodný príkaz") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
        }
        if (offered.isFailure) {
            // Which of the reasons hid or disabled the retry, without any ride or account data.
            fun nodes(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().size
            record(8, "retryUnavailable", "status=${nodes(hasTestTag("recovery-status"))} " +
                "retry=${nodes(hasText("Zopakovať pôvodný príkaz"))} verify=${nodes(hasText("Overiť výsledok") and isEnabled())} " +
                "pending=${runCatching { pendingStore().load()?.operation?.name }.getOrDefault("unreadable")}")
            offered.getOrThrow()
        }
        click("Zopakovať pôvodný príkaz"); click("Áno, zopakovať pôvodný príkaz", false)
        val cleared = runCatching { compose.waitUntil(30_000) { runCatching { pendingStore().load() == null }.getOrDefault(false) } }
        if (cleared.isFailure) {
            // Whether the confirmed retry was dropped, rejected or never answered; no ride or account data.
            val shift = app.currentShift!!
            val ui = (shift.javaClass.getDeclaredField("ui").apply { isAccessible = true }.get(shift))
                as eu.taxido.mobile.feature.driver.DriverState
            record(8, "retryNotResolved", "busy=${ui.busy} refreshing=${ui.refreshing} failure=${ui.failure?.name} " +
                "completePosts=${control(c, "/c/series/state").getString("completePosts")} " +
                "dialog=${compose.onAllNodes(hasTestTag("recovery-retry-confirmation")).fetchSemanticsNodes().size}")
            cleared.getOrThrow()
        }
        record(8, "resolvedByExplicitRetry", true)
        click("Zobraziť aktívnu jazdu")
        control(c, "/c/series/verify/8"); record(8, "serverVerified", true)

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
        assertNull(pendingStore().load())
        complete(c, 10)
        // Location sharing is not restored silently after a process death.
        privacy.stage = "series-11-resume"
        val resumedAutomatically = app.currentShift?.state?.value?.active == true
        record(11, "shiftResumedByItself", resumedAutomatically)
        if (!resumedAutomatically) { consent(); }
        record(11, "scenario", "cleanAfterReplacement")
        waiting(c, 11); accept(c, 11); drive(11); complete(c, 11)
        File(context.noBackupFilesDir, "i25-c-driver-results.json").writeText(
            JSONObject().put("status", "PASS").put("consecutiveRidesInFirstProcess", 9).put("rides", rides).toString())
        File(context.noBackupFilesDir, "series-replacement.json").delete()
    }
}
