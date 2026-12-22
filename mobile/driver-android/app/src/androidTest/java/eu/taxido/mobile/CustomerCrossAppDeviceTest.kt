package eu.taxido.mobile

import android.Manifest
import android.app.NotificationManager
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.push.EncryptedPushStore
import eu.taxido.mobile.core.push.PushRegistration
import eu.taxido.mobile.core.security.*
import eu.taxido.mobile.core.location.LocationStatus
import eu.taxido.mobile.core.location.DriverLocationService
import eu.taxido.mobile.core.location.TrackingPurpose
import eu.taxido.mobile.feature.earnings.formatEarnings
import java.io.File
import java.math.BigDecimal
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Two APKs, real AD03 and MD02; no navigation fake or business shortcuts. */
class CustomerCrossAppDeviceTest : ActiveRideDeviceSupport() {
    private val tracking get() = InstrumentationRegistry.getArguments().getString("demo03") == "yes"
    private val rideHistory get() = InstrumentationRegistry.getArguments().getString("demo04History") == "yes"
    private val customerRoutes get() = InstrumentationRegistry.getArguments().getString("demo06Routes") == "yes"
    private val earnings get() = InstrumentationRegistry.getArguments().getString("demo04Earnings") == "yes"
    private val customerDetail get() = InstrumentationRegistry.getArguments().getString("demo05Detail") == "yes"
    private suspend fun awaitState(c: JSONObject, predicate: (JSONObject) -> Boolean) {
        withTimeout(180000) { while (!predicate(control(c, "/c/state"))) delay(200) }
    }
    private suspend fun observed(c: JSONObject, status: String) = awaitState(c) {
        val states = it.getJSONArray("observed"); (0 until states.length()).any { index -> states.getString(index) == status }
    }
    private suspend fun tracked(c: JSONObject, status: String) = awaitState(c) {
        val marks = it.getJSONArray("trackingMarks")
        (0 until marks.length()).any { index -> marks.getString(index) == status }
    }
    private fun currentPhase(id: String, status: String) {
        // The opted-in scenario verifies the authoritative phase through Customer's observed
        // Booking. Avoid a separate Driver auth read racing the shift's own verification.
        if (!tracking && !rideHistory) current(id, status)
        else waitText(when (status) {
            "ASSIGNED" -> "Na ceste k zákazníkovi"
            "ARRIVED" -> "Čakáte na zákazníka"
            else -> "Prebieha jazda"
        })
    }
    private fun assertSingleTrackingOwner(purpose: TrackingPurpose) {
        val app = context.applicationContext as TaxidoApplication
        val manager = context.getSystemService(NotificationManager::class.java)
        compose.waitUntil(25_000) {
            val shift = app.currentShift ?: return@waitUntil false
            val counters = shift.location.counters
            shift.state.value.active && shift.purpose == purpose && counters.activations - counters.deactivations == 1L &&
                manager.activeNotifications.count { it.id == DriverLocationService.NOTIFICATION } == 1
        }
    }
    private suspend fun offer(c: JSONObject, notification: Boolean = true): String {
        val info = control(c, "/c/push"); val data = info.getJSONObject("payload").let { json -> json.keys().asSequence().associateWith { json.getString(it) } }
        if (!notification) {
            val offerId = data.getValue("offerId")
            if (compose.onAllNodesWithText("Nová ponuka jazdy").fetchSemanticsNodes().isEmpty()) compose.openDriverOffersMenu()
            openOffer(offerId); waitText("Prijať jazdu")
            return info.getString("bookingId")
        }
        val app = context.applicationContext as TaxidoApplication
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        app.push!!.receive(data)
        val manager = context.getSystemService(NotificationManager::class.java)
        withTimeout(10000) { while (manager.activeNotifications.none { it.tag == data.getValue("eventId") }) delay(20) }
        val notification = manager.activeNotifications.single { it.tag == data.getValue("eventId") }
        notification.notification.contentIntent.send(); waitText("Prijať jazdu")
        return info.getString("bookingId")
    }
    private fun confirmRideAction(action: String, dialog: String, confirmation: String = "Potvrdiť") {
        click(action, false); waitText(dialog); click(confirmation, false)
    }
    private fun awaitFreshLocation() {
        val app = context.applicationContext as TaxidoApplication
        compose.waitUntil(30000) { app.currentShift?.location?.state?.value?.status == LocationStatus.CONFIRMED }
    }
    private fun clickHistoryIcon(label: String) {
        val icon = hasContentDescription(label) and hasClickAction()
        compose.waitUntil(15_000) { compose.onAllNodes(icon and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(icon).reveal().performClick()
    }
    private fun backFromHistory() {
        compose.onNodeWithTag("driver-history").performScrollToIndex(0)
        clickHistoryIcon("Späť")
    }
    private fun returnHomeFromHistoryDetail() {
        backFromHistory()
        compose.openDriverSection("Jazdiť")
    }
    private fun openHistory() {
        compose.openDriverSection("História")
        waitText("História jázd")
    }
    private fun historyDetail(booking: String, payment: String) {
        val tag = "history-ride-$booking"
        compose.waitUntil(25_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).reveal().performClick()
        waitText("Detail jazdy")
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("history-payment-status").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("driver-history").performScrollToNode(hasTestTag("history-detail-$booking"))
        compose.onNodeWithTag("history-detail-$booking").assertIsDisplayed()
        compose.onNodeWithTag("history-fare").reveal().assertTextEquals("Cena jazdy · ${formatEarnings(BigDecimal("2.46"))}")
        compose.onNodeWithTag("history-payment-status").reveal().assertTextEquals(payment)
    }
    private fun assertEarning(status: String) {
        compose.onNodeWithTag("driver-history").performScrollToIndex(2)
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("sandbox-entry-status").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasAnyAncestor(hasTestTag("sandbox-commission")) and hasText(formatEarnings(BigDecimal("0.25")))).reveal()
        compose.onNode(hasAnyAncestor(hasTestTag("sandbox-earning-value")) and hasText(formatEarnings(BigDecimal("2.21")))).reveal()
        compose.onNodeWithTag("sandbox-entry-status").reveal().assertTextEquals(status)
    }
    private suspend fun awaitTermination(c: JSONObject, predicate: (JSONObject) -> Boolean) {
        withTimeout(150_000) {
            while (!predicate(control(c, "/c/termination/state"))) delay(250)
        }
    }
    private fun acceptTerminationOffer(c: JSONObject): String {
        val offer = control(c, "/c/termination/offer")
        if (compose.onAllNodesWithText("Nová ponuka jazdy").fetchSemanticsNodes().isEmpty()) compose.openDriverOffersMenu()
        openOffer(offer.getString("offerId"))
        click("Prijať jazdu", false)
        waitText("Na ceste k zákazníkovi")
        return offer.getString("bookingId")
    }
    private fun confirmAbort() {
        click("Zrušiť jazdu")
        waitText("Zrušiť jazdu?")
        compose.onNode(hasText("Potvrdiť zrušenie") and hasClickAction()).assertIsNotEnabled()
        click("Porucha vozidla")
        click("Potvrdiť zrušenie")
    }
    @Test fun driverAbortsAssignedAndLosesArrivedResponse() = runBlocking<Unit> {
        val c = fixture()
        privacy.stage = "demo07-driver-sign-in"
        waitText("Prihlásenie vodiča")
        compose.onNode(hasSetTextAction() and hasContentDescription("E-mail")).performTextReplacement(c.getString("email"))
        compose.onNode(hasSetTextAction() and hasContentDescription("Heslo")).performTextReplacement(c.getString("password"))
        click("Prihlásiť sa")
        waitText("Ste offline")
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        consent(shareWithCustomer = true)
        waitText("Ste online")
        awaitFreshLocation()
        awaitTermination(c) { it.getInt("count") == 2 }
        privacy.stage = "demo07-assigned-abort"
        acceptTerminationOffer(c)
        confirmAbort()
        privacy.stage = "demo07-assigned-abort-receipt"
        waitText("Zrušenie potvrdené")
        noActive()
        click("Späť na mapu", false)
        waitText("Ste online")
        privacy.stage = "demo07-dispatch-owner-resumes"
        assertSingleTrackingOwner(TrackingPurpose.DISPATCH)
        awaitTermination(c) { it.getInt("count") == 3 }
        privacy.stage = "demo07-arrived-abort"
        val id = acceptTerminationOffer(c)
        compose.confirmArrival()
        waitText("Čakáte na zákazníka")
        privacy.stage = "demo07-ride-tracking-owner"
        assertSingleTrackingOwner(TrackingPurpose.ACTIVE_RIDE)
        awaitTermination(c) { it.getBoolean("trackingObserved") }
        confirmAbort()
        privacy.stage = "demo07-uncertain-abort-stays-durable"
        awaitTermination(c) { it.getBoolean("dropped") }
        recovery()
        val pending = requireNotNull(pendingStore().load())
        assertEquals("ABORT", pending.operation.name)
        assertEquals("VEHICLE_BREAKDOWN", pending.abortReason?.name)
        assertEquals(id, pending.bookingId.toString())
        saveProcessContext("demo07-driver-pending.json", pending)
    }
    @Test fun driverRecoversOriginalAbortAfterProcessDeathAndCompletesNextRide() = runBlocking<Unit> {
        val c = fixture()
        privacy.stage = "demo07-driver-process-recovery"
        val saved = JSONObject(File(context.noBackupFilesDir, "demo07-driver-pending.json").readText())
        assertNotEquals(saved.getInt("phaseAPid"), android.os.Process.myPid())
        assertEquals(saved.getString("ciphertextSha256"), commandHash())
        assertEquals(saved.getString("bookingId"), pendingStore().load()?.bookingId.toString())
        control(c, "/c/termination/reveal")
        waitText("Zrušenie potvrdené")
        assertNull(pendingStore().load())
        noActive()
        click("Späť na mapu", false)
        waitText("Ste online")
        consent(shareWithCustomer = true)
        awaitFreshLocation()
        control(c, "/c/termination/recovered")
        awaitTermination(c) { it.getInt("count") == 4 }
        privacy.stage = "demo07-next-independent-driver-ride"
        val next = acceptTerminationOffer(c)
        assertNotEquals(saved.getString("bookingId"), next)
        compose.confirmArrival()
        waitText("Čakáte na zákazníka")
        compose.confirmStart()
        waitText("Prebieha jazda")
        absent("Zrušiť jazdu")
        compose.confirmCompletion()
        waitText("Jazda dokončená")
        File(context.noBackupFilesDir, "demo07-driver-pending.json").delete()
        File(context.noBackupFilesDir, "i25-c-driver-results.json").writeText(
            "{\"status\":\"PASS\",\"assignedAbort\":true,\"arrivedAbort\":true,\"originalCommandRecoveredAfterProcessDeath\":true,\"nextRideCompleted\":true}")
    }
    @Test fun realCustomerAndroidToDriverAndroidLifecycleAndCancelRace() = runBlocking<Unit> {
        check(InstrumentationRegistry.getArguments().getString("i25C") == "yes")
        val c = fixture(); privacy.stage = "i25-c-wait-customer-booking"
        val gpsOutage = InstrumentationRegistry.getArguments().getString("taxidoGpsOutage") == "yes"
        // The outage scenario books only after GPS recovered: an offer expiring in the gap is not repeated.
        if (!gpsOutage) awaitState(c) { it.getBoolean("booked") }
        privacy.stage = "i25-c-driver-login"
        waitText("Prihlásenie vodiča")
        compose.onNode(hasSetTextAction() and hasContentDescription("E-mail")).performTextReplacement(c.getString("email"))
        compose.onNode(hasSetTextAction() and hasContentDescription("Heslo")).performTextReplacement(c.getString("password"))
        click("Prihlásiť sa"); waitText("Ste offline")
        assertEquals(c.getString("email"), auth.state.value.identity?.email)
        if (customerRoutes) {
            privacy.stage = "demo06-driver-own-profile"
            compose.openDriverSection("Účet")
            waitText("Testovací vodič A")
            waitText("Hodnotení 0")
            compose.waitUntil(20_000) {
                compose.onAllNodesWithContentDescription("Profilová fotografia vodiča").fetchSemanticsNodes().isNotEmpty()
            }
            compose.openDriverSection("Jazdiť")
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (permission in listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS))
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        compose.activityRule.scenario.recreate(); waitText("Ste offline")
        // Register before GPS makes the driver eligible: the worker snapshots push targets at offer creation.
        val registry = PushRegistration(auth, EncryptedPushStore(AndroidAtomicBlob(File(context.noBackupFilesDir, "push.v1")),
            AndroidSecretKeyProvider("taxido.push.v1")), BuildConfig.APPLICATION_ID, "test")
        registry.synchronize("c" + "d".repeat(21), true)
        if (tracking) assertTrue(BuildConfig.RIDE_TRACKING_ENABLED)
        consent(shareWithCustomer = tracking || customerDetail); waitText("Ste online"); awaitFreshLocation()
        var gpsExpiredAfterMillis = 0L
        if (gpsOutage) {
            // Longer than the server's 30 s freshness: the Driver stays online and recovers by itself.
            val shift = (context.applicationContext as TaxidoApplication).currentShift!!
            val paused = android.os.SystemClock.elapsedRealtime()
            val hadReceipt = shift.location.state.value.receipt != null
            control(c, "/c/gps/pause")
            compose.waitUntil(45_000) { shift.location.state.value.receipt == null }
            gpsExpiredAfterMillis = android.os.SystemClock.elapsedRealtime() - paused
            // Written before the checks and kept apart from the results file, which the restarted run overwrites.
            File(context.noBackupFilesDir, "gps-outage.json").writeText(JSONObject()
                .put("hadReceipt", hadReceipt).put("expiredAfterMillis", gpsExpiredAfterMillis)
                .put("locationStatus", shift.location.state.value.status.name)
                .put("shiftStatus", shift.state.value.status.name).put("shiftActive", shift.state.value.active).toString())
            assertTrue("receipt must survive a short gap", gpsExpiredAfterMillis >= 15_000)
            assertTrue(shift.state.value.active)
            control(c, "/c/gps/resume"); awaitFreshLocation()
        }
        control(c, "/assert-location"); control(c, "/c/ready")
        awaitState(c) { it.getBoolean("booked") }; observed(c, "SEARCHING")
        privacy.stage = "i25-c-driver-accept"
        val booking = offer(c)
        val offerExit = InstrumentationRegistry.getArguments().getString("i25COfferExit")
        if (offerExit != null) {
            require(offerExit in setOf("decline", "expiry"))
            control(c, "/c/offer-exit/next")
            if (offerExit == "decline") click("Odmietnuť", false)
            control(c, "/c/offer-exit/$offerExit")
            compose.waitUntil(25_000) {
                compose.onAllNodes(hasText("Prijať jazdu") and isEnabled()).fetchSemanticsNodes().isEmpty() &&
                    compose.onAllNodes(hasText("Odmietnuť") and isEnabled()).fetchSemanticsNodes().isEmpty()
            }
            assertNull(pendingStore().load())
            absent("Na ceste k zákazníkovi")
            File(context.noBackupFilesDir, "i25-c-driver-results.json").writeText(
                JSONObject().put("status", "PASS").put("offerExit", offerExit).toString())
            return@runBlocking
        }
        if (customerRoutes) {
            compose.onNodeWithText("Testovacia ulica", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Cena zákazníka", substring = true).assertDoesNotExist()
        }
        if (gpsOutage) {
            // A short gap during the open offer keeps the confirmed position usable for ACCEPT.
            control(c, "/c/gps/pause")
            delay(5_000)
        }
        click("Prijať jazdu", false); currentPhase(booking, "ASSIGNED")
        if (gpsOutage) control(c, "/c/gps/resume")
        observed(c, "ASSIGNED")
        val app = context.applicationContext as TaxidoApplication
        assertTrue(app.currentShift!!.state.value.active)
        if (tracking) {
            privacy.stage = "demo03-driver-assigned"
            assertSingleTrackingOwner(TrackingPurpose.ACTIVE_RIDE)
            tracked(c, "RESTORED")
            assertSingleTrackingOwner(TrackingPurpose.ACTIVE_RIDE)
        }
        privacy.stage = "i25-c-driver-arrive"
        compose.confirmArrival(); currentPhase(booking, "ARRIVED"); observed(c, "ARRIVED")
        if (tracking) tracked(c, "RECOVERED")
        privacy.stage = "i25-c-driver-start"
        compose.confirmStart(); currentPhase(booking, "IN_PROGRESS"); observed(c, "IN_PROGRESS")
        if (customerRoutes) {
            privacy.stage = "demo06-driver-addresses-and-trip"
            // An A-to-B ride shows the Driver the two confirmed points; the Customer's own address text never leaves their device.
            waitText("48.4°, 17.4°")
            click("Podrobnosti")
            waitText("48.123456°, 17.123456°")
            waitText("Odhad jazdy · 2 km · 1 min")
            compose.onNodeWithText("Testovacia ulica", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Cena zákazníka", substring = true).assertDoesNotExist()
        }
        if (tracking) tracked(c, "SWITCHED")
        privacy.stage = "i25-c-driver-complete"
        compose.confirmCompletion(); waitText("Jazda dokončená"); observed(c, "COMPLETED")
        if (InstrumentationRegistry.getArguments().getString("demo08Push") == "yes") {
            val payload = control(c, "/c/demo08/payload/DRIVER_RIDE_COMPLETED/$booking").getJSONObject("payload")
            val manager = context.getSystemService(NotificationManager::class.java)
            val pushAlerts = manager.activeNotifications.count { it.notification.channelId == eu.taxido.mobile.core.push.AndroidPush.CHANNEL }
            val activations = app.currentShift!!.location.counters.activations
            app.push!!.receive(payload.keys().asSequence().associateWith(payload::getString))
            assertEquals(pushAlerts, manager.activeNotifications.count { it.notification.channelId == eu.taxido.mobile.core.push.AndroidPush.CHANNEL })
            assertEquals(activations, app.currentShift!!.location.counters.activations)
        }
        if (rideHistory) {
            if (earnings) {
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("completion-earning").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("completion-earning").reveal().assertTextEquals("Zárobok · ${formatEarnings(BigDecimal("2.21"))}")
                compose.onNodeWithTag("completion-commission").assertDoesNotExist()
            }
            privacy.stage = "demo04-pending-history"
            if (compose.onAllNodesWithText("Späť na mapu").fetchSemanticsNodes().isNotEmpty()) click("Späť na mapu", false)
            openHistory()
            privacy.stage = "demo04-pending-history-detail"
            historyDetail(booking, "Autorizovaná · úhrada nepotvrdená")
            if (earnings) {
                privacy.stage = "demo04-sandbox-pending-amounts"
                assertEarning("Čaká na potvrdenie")
                control(c, "/c/driver-history/pending")
            } else {
                control(c, "/c/driver-history/capture")
                privacy.stage = "demo04-captured-history"
                backFromHistory(); historyDetail(booking, "Úhrada potvrdená")
            }
            File(context.noBackupFilesDir, "i25-c-driver-history.json").writeText(JSONObject()
                .put("pid", android.os.Process.myPid()).put("bookingId", booking).toString())
            return@runBlocking
        }
        control(c, "/c/assert-main")
        awaitState(c) { it.getBoolean("history") }
        privacy.stage = "i25-c-driver-race-shift"
        click("Späť na mapu", false); consent(); waitText("Ste online"); awaitFreshLocation()
        if (tracking) assertSingleTrackingOwner(TrackingPurpose.DISPATCH)
        control(c, "/c/race-shift-ready"); awaitState(c) { it.getBoolean("raceBooked") }
        privacy.stage = "i25-c-driver-race-accept"
        if (tracking) {
            val second = offer(c, notification = false)
            click("Prijať jazdu", false); currentPhase(second, "ASSIGNED")
            tracked(c, "SECOND"); assertSingleTrackingOwner(TrackingPurpose.ACTIVE_RIDE)
            compose.confirmArrival(); currentPhase(second, "ARRIVED")
            compose.confirmStart(); currentPhase(second, "IN_PROGRESS")
            compose.confirmCompletion(); waitText("Jazda dokončená")
            tracked(c, "TERMINAL")
            click("Späť na mapu", false); awaitFreshLocation(); assertSingleTrackingOwner(TrackingPurpose.DISPATCH)
            val shift = requireNotNull(app.currentShift)
            val counters = shift.location.counters
            val manager = context.getSystemService(NotificationManager::class.java)
            // Automatic tracking has no stop action in the notification; going offline ends the service.
            assertNull(manager.activeNotifications.single { it.id == DriverLocationService.NOTIFICATION }.notification.actions)
            click("Prejsť offline", false)
            compose.waitUntil(15_000) {
                !shift.state.value.active && manager.activeNotifications.none { it.id == DriverLocationService.NOTIFICATION } &&
                    counters.activations == counters.deactivations
            }
            val results = JSONObject().put("status", "PASS").put("rideSamples", counters.samples)
                .put("rideAcceptedByClient", counters.acceptedUploads).put("stationaryFiltered", counters.stationary)
                .put("throttled", counters.throttled).put("invalid", counters.invalid)
                .put("gpsActivations", counters.activations).put("gpsDeactivations", counters.deactivations)
                .put("activeSubscriptionsAtCheckpoints", 1).put("foregroundNotificationsAtCheckpoints", 1)
                .put("zeroAfterExplicitStop", true).put("returnedToDispatchAfterBothRides", true)
            File(context.noBackupFilesDir, "i25-c-driver-results.json").writeText(results.toString())
            return@runBlocking
        }
        val raceBooking = offer(c, notification = false); control(c, "/c/race-driver-ready")
        awaitState(c) { it.getBoolean("raceCustomerReady") }; click("Prijať jazdu", false)
        var outcome: JSONObject
        withTimeout(45000) { do { delay(200); outcome = control(c, "/c/race-result") } while (!outcome.getBoolean("done")) }
        control(c, "/c/assert-race")
        val result = control(c, "/c/race-result")
        if (result.getString("status") == "ASSIGNED") {
            current(raceBooking, "ASSIGNED")
            // Let Customer verify the race result before releasing its real reservation through Driver UI.
            awaitState(c) { it.optBoolean("raceCustomerObserved", false) }
            compose.confirmArrival(); current(raceBooking, "ARRIVED")
            compose.confirmStart(); current(raceBooking, "IN_PROGRESS")
            compose.confirmCompletion(); waitText("Jazda dokončená")
        } else if (InstrumentationRegistry.getArguments().getString("demo08Push") == "yes") {
            privacy.stage = "demo08-driver-withdrawal"
            val event = control(c, "/c/demo08/withdrawal")
            val withdrawn = event.getJSONObject("withdrawn")
            val before = event.getJSONObject("before")
            val manager = context.getSystemService(NotificationManager::class.java)
            app.push!!.receive(withdrawn.keys().asSequence().associateWith(withdrawn::getString))
            app.push!!.receive(before.keys().asSequence().associateWith(before::getString))
            assertTrue(manager.activeNotifications.none { it.tag == before.getString("eventId") })
        }
        File(context.noBackupFilesDir, "i25-c-driver-results.json").writeText("{\"status\":\"PASS\",\"realDriverUiAcceptArriveStartComplete\":true,\"realMd02Gps\":true,\"localPushContract\":true,\"realAndroidCancelAcceptRace\":true,\"googleInitialized\":false,\"gpsOutage\":$gpsOutage,\"gpsExpiredAfterMillis\":$gpsExpiredAfterMillis}")
    }
    @Test fun historySurvivesDriverProcessDeathAndShowsTheSecondRide() = runBlocking<Unit> {
        org.junit.Assume.assumeTrue(rideHistory)
        val c = fixture()
        val before = JSONObject(File(context.noBackupFilesDir, "i25-c-driver-history.json").readText())
        assertNotEquals(before.getInt("pid"), android.os.Process.myPid())
        val first = before.getString("bookingId")
        privacy.stage = "demo04-driver-restart"
        openHistory()
        if (earnings && !customerDetail) {
            historyDetail(first, "Autorizovaná · úhrada nepotvrdená")
            assertEarning("Čaká na potvrdenie")
            control(c, "/c/driver-history/capture")
            backFromHistory()
        }
        historyDetail(first, "Úhrada potvrdená")
        if (earnings) assertEarning("Potvrdené")
        control(c, "/c/driver-history/reloaded")
        privacy.stage = "demo04-driver-return-from-history"
        returnHomeFromHistoryDetail()
        awaitState(c) { it.getBoolean("history") }
        if (customerDetail) {
            privacy.stage = "demo05-driver-read-reassignment"
            refresh()
            privacy.stage = "demo05-driver-reassignment-offline"
            waitText("Ste offline")
            // The redesigned Driver shows the assigned vehicle in the account, not on the offline home.
            privacy.stage = "demo05-driver-reassignment-account"; compose.openDriverSection("Účet")
            privacy.stage = "demo05-driver-reassignment-plate"; waitText("I22NEW05", substring = true)
            privacy.stage = "demo05-driver-reassignment-home"; compose.openDriverSection("Jazdiť"); waitText("Ste offline")
        }
        privacy.stage = "demo04-driver-restart-shift"
        consent(); waitText("Ste online"); awaitFreshLocation()
        control(c, "/c/race-shift-ready"); awaitState(c) { it.getBoolean("raceBooked") }
        privacy.stage = "demo04-second-driver-ride"
        val second = offer(c, notification = false); click("Prijať jazdu", false)
        currentPhase(second, "ASSIGNED")
        compose.confirmArrival(); currentPhase(second, "ARRIVED")
        compose.confirmStart(); currentPhase(second, "IN_PROGRESS")
        compose.confirmCompletion(); waitText("Jazda dokončená")
        privacy.stage = "demo04-second-history"
        click("Späť na mapu", false); openHistory()
        historyDetail(second, "Autorizovaná · úhrada nepotvrdená")
        backFromHistory()
        compose.onNodeWithTag("history-ride-$first").assertHasClickAction()
        control(c, "/c/driver-history/second")
        historyDetail(second, "Úhrada potvrdená")
        if (earnings) assertEarning("Potvrdené")
        privacy.stage = "demo04-driver-owner-switch"
        returnHomeFromHistoryDetail()
        compose.openDriverSection("Účet"); click("Odhlásiť sa")
        waitText("Prihlásenie vodiča")
        compose.onNode(hasSetTextAction() and hasContentDescription("E-mail")).performTextReplacement(c.getString("otherEmail"))
        compose.onNode(hasSetTextAction() and hasContentDescription("Heslo")).performTextReplacement(c.getString("password"))
        click("Prihlásiť sa"); waitText("Ste offline")
        openHistory(); waitText("Zatiaľ žiadne jazdy")
        compose.onNodeWithTag("history-ride-$first").assertDoesNotExist()
        compose.onNodeWithTag("history-ride-$second").assertDoesNotExist()
        if (earnings) {
            // History is a main section without a back arrow; the other owner's earnings have their own tab.
            compose.openDriverSection("Zárobky")
            waitText("Zatiaľ bez zárobkov")
            compose.onNodeWithTag("earnings-list").performScrollToNode(hasText("Zatiaľ bez zárobkov"))
            compose.onNodeWithText("Zatiaľ bez zárobkov").assertIsDisplayed()
            compose.onNodeWithTag("earnings-entry").assertDoesNotExist()
        }
        File(context.noBackupFilesDir, "i25-c-driver-results.json").writeText(
            "{\"status\":\"PASS\",\"driverHistoryRestart\":true,\"twoCompletedRides\":true,\"pendingThenCaptured\":true,\"ownerSwitchClearedHistory\":true}")
    }
}
