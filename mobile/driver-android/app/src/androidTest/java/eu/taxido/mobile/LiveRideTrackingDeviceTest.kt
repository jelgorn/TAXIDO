package eu.taxido.mobile

import android.Manifest
import android.app.NotificationManager
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import eu.taxido.mobile.core.ui.design.TaxidoDesignTheme
import eu.taxido.mobile.feature.ride.RideSharingPanel
import eu.taxido.mobile.feature.ride.ActiveRide
import eu.taxido.mobile.feature.ride.RideStatus
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.*
import eu.taxido.mobile.core.auth.*
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.core.security.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Real Android HTTP adapter + existing FGS; only the GPS source is test-injected; sharing uses the Compose button and real Activity launcher. */
class LiveRideTrackingDeviceTest {
    @get:Rule(order = 0) val privacy = RidePrivacyRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    @Test fun springCustomerSnapshotRefreshContinuityLostResponseAndAuthorization() = runBlocking {
        val i = InstrumentationRegistry.getInstrumentation(); val context = i.targetContext
        val file = File(context.noBackupFilesDir, "i26-int01-fixture.json")
        assumeTrue("Explicit isolated I26 fixture required", file.isFile)
        val fixture = JSONObject(file.readText())
        require(fixture.getString("email").endsWith("@example.test"))
        fun control(path: String): JSONObject {
            privacy.stage = "i26-control-$path"
            val connection = URL("http://127.0.0.1:18131/i26/$path").openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"; connection.connectTimeout = 2000; connection.readTimeout = 20000
                connection.setRequestProperty("Authorization", "Bearer " + fixture.getString("controlKey"))
                check(connection.responseCode == 200) { "I26 isolated control failed" }
                return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            } finally { connection.disconnect() }
        }
        val clock = AndroidLocationClock()
        val events = MutableSharedFlow<LocationEvent>()
        var listeners = 0; var maxListeners = 0; var flights = 0; var maxFlights = 0; var sent = 0
        val source = object : ForegroundLocationSource {
            override fun events() = flow {
                listeners++; maxListeners = maxOf(maxListeners, listeners)
                try { emitAll(events) } finally { listeners-- }
            }
        }
        val transport = MobileHttpApi("http://127.0.0.1:18130", true)
        val api = object : AuthApi by transport {
            override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?): String {
                val tracking = method == "PUT" && path.contains("/bookings/") && path.endsWith("/location")
                if (tracking) { sent++; flights++; maxFlights = maxOf(maxFlights, flights) }
                try { return transport.request(method, path, body, access, epoch, query) }
                finally { if (tracking) flights-- }
            }
        }
        val auth = AuthRepository(api, object : SessionStore {
            var value: StoredRefresh? = null
            override fun load() = value
            override fun save(value: StoredRefresh) { this.value = value }
            override fun clear() { value = null }
        })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        suspend fun main(block: suspend () -> Unit) = withContext(Dispatchers.Main.immediate) { block() }
        suspend fun waitFor(predicate: () -> Boolean) = withTimeout(15_000) { while (!withContext(Dispatchers.Main.immediate) { predicate() }) delay(20) }
        fun sample(step: Int = 0) = LocationSample(48.123456 + step * 0.001, 17.123456, 5.0, clock.now(), clock.elapsedNanos())
        suspend fun emit(step: Int = 0) = main { events.emit(LocationEvent.Sample(sample(step))) }
        val commands = DriverCommands(object : PendingCommandStore {
            override fun load(): PendingCommand? = null
            override fun save(value: PendingCommand) = error("I26 harness does not replay business commands")
            override fun clear() {}
        })
        var shift: DriverShift? = null
        try {
            privacy.stage = "i26-real-login-accept"
            for (permission in listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS))
                i.uiAutomation.grantRuntimePermission(context.packageName, permission)
            compose.activityRule.scenario.recreate()
            main { compose.activity.setContent { Text("I26 test-only integration harness") } }
            auth.login(fixture.getString("email"), fixture.getString("password")); assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
            val repo = DriverRepository(auth, auth.state.value.identity!!, auth.state.value.epoch)
            var booking = control("book")
            fun intent(operation: DriverOperation) = PendingCommand(repo.identity.accountId, UUID.fromString(booking.getString("driverId")), operation, clock.now(),
                if (operation == DriverOperation.ACCEPT) UUID.fromString(booking.getString("offerId")) else null,
                UUID.fromString(booking.getString("bookingId")), UUID.fromString(booking.getString("vehicleId")))
            repo.accept(intent(DriverOperation.ACCEPT))
            val driver = UUID.fromString(booking.getString("driverId"))
            assertTrue(repo.trackingActive(driver)?.bookingId == UUID.fromString(booking.getString("bookingId")))
            val enabled = DriverShift(repo, source, clock, commands, scope, { DriverLocationService.problem(context) }, rideTrackingEnabled = true)
            shift = enabled
            main {
                val disabled = DriverShift(repo, source, clock, commands, scope)
                disabled.configureUi(DriverState(), true, true, false); assertFalse(disabled.requestRideStart(true, true, UUID.fromString(booking.getString("bookingId")))); disabled.close()
                enabled.configureUi(DriverState(), true, true, false)
                val app = context.applicationContext as TaxidoApplication; app.currentShift?.close()
                TaxidoApplication::class.java.getDeclaredField("currentShift").apply { isAccessible = true }.set(app, enabled)
            }
            suspend fun webCheckpoint(stage: String) {
                if (InstrumentationRegistry.getArguments().getString("i26WebGate") != "yes") return
                File(context.noBackupFilesDir, "i26-web-stage.json").writeText(JSONObject(mapOf(
                    "stage" to stage, "bookingId" to booking.getString("bookingId"))).toString())
                val resume = File(context.noBackupFilesDir, "i26-web-continue-$stage")
                withTimeout(90_000) { while (!resume.isFile) delay(100) }
                resume.delete()
            }
            suspend fun start() {
                val result = CompletableDeferred<Boolean>()
                val displayedBooking = UUID.fromString(booking.getString("bookingId"))
                main {
                    val display = DriverState(section = DriverSection.ACTIVE, profile = repo.profile(), fresh = true, rideFresh = true,
                        ride = ActiveRide(displayedBooking, RideStatus.ASSIGNED, null, null, driver,
                            UUID.fromString(booking.getString("vehicleId")), emptyList()))
                    enabled.configureUi(display, true, true, false)
                    compose.activity.setContent { TaxidoDesignTheme {
                        val service by enabled.state.collectAsState()
                        val tracking by enabled.location.rideState.collectAsState()
                        RideSharingPanel(display, service, tracking, false, true, {
                            scope.launch { result.complete(DriverLocationService.startRide(compose.activity, enabled, displayedBooking)) }
                        }, { enabled.stop() })
                    } }
                }
                compose.onNodeWithTag("ride-sharing-start").performClick()
                assertTrue(withTimeout(15_000) { result.await() })
            }
            webCheckpoint("before")
            start(); waitFor { listeners == 1 }; assertEquals(0, sent)
            val fgsStarted = clock.elapsedNanos()
            control("reset-budget"); emit(); waitFor { enabled.location.counters.acceptedUploads == 1L }
            control("point"); control("duplicate-order-limit"); webCheckpoint("first")
            repo.rideCommand(intent(DriverOperation.ARRIVE)); main { enabled.observeActive(repo.profile(), repo.trackingActive(driver)) }
            val notifications = context.getSystemService(NotificationManager::class.java)
            val promotion = notifications.activeNotifications.single { it.id == DriverLocationService.NOTIFICATION }.postTime
            privacy.stage = "i26-real-put401-refresh-held"
            control("expire-access"); delay(15_100)
            val old = sample(); val revision = auth.state.value.revision
            emit(1); waitFor { auth.state.value.status == SessionStatus.REFRESHING && listeners == 0 }
            control("refresh-held"); assertTrue(enabled.state.value.active); assertNull(enabled.location.rideState.value.receipt)
            val before = sent; emit(9); delay(100); assertEquals(before, sent)
            control("release-refresh")
            waitFor { auth.state.value.revision > revision && enabled.state.value.status == ShiftStatus.RUNNING && listeners == 1 }
            assertEquals(promotion, notifications.activeNotifications.single { it.id == DriverLocationService.NOTIFICATION }.postTime)
            main { events.emit(LocationEvent.Sample(old)) }; delay(100); assertEquals(before, sent)
            emit(1); waitFor { enabled.location.counters.acceptedUploads == 2L }; control("point"); webCheckpoint("second")
            privacy.stage = "i26-real-start-lost-put"
            repo.rideCommand(intent(DriverOperation.START)); main { enabled.observeActive(repo.profile(), repo.trackingActive(driver)) }
            control("lose-put"); delay(15_100); emit(2)
            waitFor { enabled.location.counters.networkFailures >= 1 && flights == 0 }
            assertNull(enabled.location.rideState.value.receipt); assertEquals(2L, enabled.location.counters.acceptedUploads)
            control("point") // Server committed the point whose response was lost.
            val lostSent = sent; emit(8); delay(100); assertEquals(lostSent, sent)
            delay(10_200); emit(3); delay(300); assertEquals(lostSent, sent) // Recovery read discards this measurement.
            emit(3); waitFor { enabled.location.counters.acceptedUploads == 3L }; control("point")
            privacy.stage = "i26-stop-complete-next-booking"
            val fgsNanos = clock.elapsedNanos() - fgsStarted
            main { enabled.stop() }; waitFor { listeners == 0 && notifications.activeNotifications.none { it.id == DriverLocationService.NOTIFICATION } }
            control("point") // Local STOP leaves the last point available until original expiry.
            val stoppedSent = sent
            webCheckpoint("stopped")
            assertEquals(stoppedSent, sent)
            repo.complete(intent(DriverOperation.COMPLETE)); control("terminal"); webCheckpoint("completed")
            booking = control("book"); repo.accept(intent(DriverOperation.ACCEPT)); control("no-point")
            assertEquals(0, listeners); start(); waitFor { listeners == 1 }
            val previous = sent; main { events.emit(LocationEvent.Sample(old)) }; delay(100); assertEquals(previous, sent)
            emit(4); waitFor { enabled.location.counters.acceptedUploads == 4L }; control("point")
            if (InstrumentationRegistry.getArguments().getString("i26LiveProcessDeath") == "yes") {
                File(context.noBackupFilesDir, "i26-int01-live-kill-ready").writeText("READY")
                delay(120_000)
                error("Host did not terminate the live ride tracking process")
            }
            privacy.stage = "i26-logout-source-revocation-account-change-abort"
            auth.logout(); waitFor { !enabled.state.value.active && listeners == 0 }; control("revoked")
            auth.login(fixture.getString("otherEmail"), fixture.getString("password")); emit(5); delay(100); assertEquals(previous + 1, sent)
            control("abort")
            val server = control("results")
            assertEquals(0, server.getInt("trackingProviderCalls")); assertEquals(1, server.getInt("refreshes")); assertEquals(1, server.getInt("lostPuts"))
            assertEquals(5, server.getInt("businessPosts")); assertEquals(1, maxListeners); assertEquals(1, maxFlights)
            File(context.noBackupFilesDir, "i26-int01-android-results.json").writeText(JSONObject(mapOf(
                "result" to "PASS", "api" to android.os.Build.VERSION.SDK_INT, "sentPuts" to sent,
                "acceptedReceipts" to enabled.location.counters.acceptedUploads, "samples" to enabled.location.counters.samples,
                "networkFailures" to enabled.location.counters.networkFailures, "backoffs" to enabled.location.counters.backoffs,
                "httpRequests" to enabled.location.counters.httpRequests, "sourceActivations" to enabled.location.counters.activations,
                "sourceDeactivations" to enabled.location.counters.deactivations, "maxListeners" to maxListeners,
                "maxFlights" to maxFlights, "firstFgsNanos" to fgsNanos, "sourceActiveNanos" to enabled.location.counters.activeNanos, "existingFgsRefreshContinuity" to true, "server" to server)).toString())
        } finally { main { shift?.close(); scope.cancel() } }
    }
}
