package eu.taxido.customer

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.app.MainActivity
import eu.taxido.customer.app.CustomerApplication
import eu.taxido.customer.feature.booking.BookingViewModel
import eu.taxido.customer.feature.booking.RideViewModel
import eu.taxido.customer.feature.booking.TrackingStatus
import eu.taxido.customer.feature.route.RouteViewModel
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CrossAppE2eDeviceTest {
    @get:Rule(order = 0) val privacy = CustomerPrivacyRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val tracking get() = InstrumentationRegistry.getArguments().getString("demo03") == "yes"
    private val recovery get() = InstrumentationRegistry.getArguments().getString("demo09Recovery") == "yes"
    private val rideHistory get() = InstrumentationRegistry.getArguments().getString("demo04History") == "yes"
    private val earnings get() = InstrumentationRegistry.getArguments().getString("demo04Earnings") == "yes"
    private val customerDetail get() = InstrumentationRegistry.getArguments().getString("demo05Detail") == "yes"
    private val customerRoutes get() = InstrumentationRegistry.getArguments().getString("demo06Routes") == "yes"
    private val pushDemo get() = InstrumentationRegistry.getArguments().getString("demo08Push") == "yes"
    private var lastRouteQuote = ""
    private val rides get() = ViewModelProvider(compose.activity)[RideViewModel::class.java]
    private fun waitHome() { compose.waitUntil(30000) { compose.onAllNodesWithTag("customer-home-search").fetchSemanticsNodes().isNotEmpty() } }
    private fun config(): JSONObject {
        check(InstrumentationRegistry.getArguments().getString("i25C") == "yes")
        return JSONObject(File(context.noBackupFilesDir, "i25-c-fixture.json").readText())
    }
    private fun control(path: String): JSONObject {
        val call = URI("http://127.0.0.1:18141$path").toURL().openConnection() as HttpURLConnection
        try { call.requestMethod = "POST"; call.setRequestProperty("Authorization", "Bearer " + config().getString("controlKey"))
            call.connectTimeout = 3000; call.readTimeout = 20000; check(call.responseCode == 200) { "I25-C invariant failed" }
            return JSONObject(call.inputStream.bufferedReader().use { it.readText() })
        } finally { call.disconnect() }
    }
    private val customerApp get() = context.applicationContext as CustomerApplication
    private val notifications get() = context.getSystemService(android.app.NotificationManager::class.java)
    private fun pushPayload(type: String, booking: String): Map<String, String> {
        val payload = control("/c/demo08/payload/$type/$booking").getJSONObject("payload")
        return payload.keys().asSequence().associateWith(payload::getString)
    }
    private fun rideNotification(booking: String): android.app.Notification =
        notifications.activeNotifications.single { it.tag == booking &&
            it.notification.channelId == eu.taxido.customer.core.push.AndroidPush.CHANNEL }.notification
    private suspend fun injectRidePush(payload: Map<String, String>) {
        val booking = payload.getValue("bookingId")
        requireNotNull(customerApp.push).receive(payload)
        withTimeout(10_000) { while (notifications.activeNotifications.none { it.tag == booking }) delay(25) }
        val notification = rideNotification(booking)
        assertEquals("Aktualizácia jazdy", notification.extras.getString(android.app.Notification.EXTRA_TITLE))
        assertEquals(android.app.Notification.VISIBILITY_PRIVATE, notification.visibility)
        assertTrue(notification.actions.isNullOrEmpty())
    }
    private suspend fun pushBinding(available: (JSONObject) -> Boolean): JSONObject {
        return withTimeout(15_000) {
            var current = control("/c/demo08/binding")
            while (!available(current)) { delay(50); current = control("/c/demo08/binding") }
            current
        }
    }
    private suspend fun verifyPushIsolation(first: String, race: String, cancelled: Boolean) {
        val appPush = requireNotNull(customerApp.push)
        val auth = requireNotNull(customerApp.auth)
        if (cancelled) {
            privacy.stage = "demo08-cancelled-notification"
            injectRidePush(pushPayload("CANCELLED", race))
            privacy.stage = "demo08-voided-notification"
            injectRidePush(pushPayload("VOIDED", race))
        }
        val delayed = pushPayload("CAPTURED", first) + mapOf("bookingId" to java.util.UUID.randomUUID().toString(),
            "eventId" to java.util.UUID.randomUUID().toString())
        privacy.stage = "demo08-rotation"
        val before = pushBinding { it.optBoolean("allowed") }.getLong("generation")
        val fid = "d" + "p".repeat(21)
        appPush.registered(fid)
        pushBinding { it.optLong("generation") > before && it.optBoolean("allowed") }
        appPush.receive(delayed)
        assertTrue(notifications.activeNotifications.none { it.tag == delayed.getValue("bookingId") })
        privacy.stage = "demo08-account-switch"
        withContext(Dispatchers.IO) { auth.logout() }
        pushBinding { !it.optBoolean("active") }
        assertTrue(notifications.activeNotifications.none { it.notification.channelId == eu.taxido.customer.core.push.AndroidPush.CHANNEL })
        withContext(Dispatchers.IO) { auth.login(config().getString("foreignCustomerEmail"), config().getString("password")) }
        waitHome()
        appPush.registered(fid)
        pushBinding { it.optBoolean("allowed") && !it.optBoolean("original", true) }
        withTimeout(10_000) { appPush.state.first { it == eu.taxido.customer.core.push.PushRegistration.REGISTERED } }
        appPush.receive(delayed)
        assertTrue(notifications.activeNotifications.none { it.tag == delayed.getValue("bookingId") })
        privacy.stage = "demo08-blocked-channel"
        val channel = eu.taxido.customer.core.push.AndroidPush.CHANNEL
        notifications.createNotificationChannel(android.app.NotificationChannel(channel, "Aktualizácie jázd",
            android.app.NotificationManager.IMPORTANCE_NONE))
        appPush.refresh()
        assertEquals(eu.taxido.customer.core.push.PushPermission.CHANNEL_BLOCKED, appPush.permission.value)
        pushBinding { it.optBoolean("active") && !it.optBoolean("allowed", true) }
        click("Účet"); click("Upozornenia")
        waitText("Kanál Aktualizácie jázd je vypnutý")
    }
    private suspend fun awaitState(predicate: (JSONObject) -> Boolean) {
        withTimeout(180000) { while (!predicate(control("/c/state"))) delay(200) }
    }
    private fun waitText(text: String) {
        privacy.stage = "i25-c-wait-" + text
        compose.waitUntil(45000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun waitVehicle(plate: String) {
        privacy.stage = "i25-c-wait-vehicle"
        compose.waitUntil(45000) { compose.onAllNodesWithContentDescription("EČV $plate").fetchSemanticsNodes().isNotEmpty() }
    }
    private fun click(text: String, invokeSemantics: Boolean = false) {
        privacy.stage = "i25-c-click-" + text
        val action = (hasText(text) or hasContentDescription(text)) and hasClickAction() and isEnabled()
        compose.waitUntil(10000) { compose.onAllNodes(action).fetchSemanticsNodes().isNotEmpty() }
        val node = compose.onNode(action)
        if (invokeSemantics) node.performSemanticsAction(SemanticsActions.OnClick)
        else node.scrollToVisible().performClick()
    }
    private fun fill(label: String, text: String) = compose.onNode(hasSetTextAction() and hasText(label)).scrollToVisible().performTextReplacement(text)
    private fun waitPoint(id: String, latitude: Double, status: TrackingStatus = TrackingStatus.CONFIRMED) {
        privacy.stage = "demo03-${status.name}"
        compose.waitUntil(65_000) {
            val reading = rides.driverLocation.value
            reading.bookingId?.toString() == id && reading.status == status &&
                reading.point?.let { kotlin.math.abs(it.latitude - latitude) < 0.0002 } == true
        }
        // Synthetic builds have no map key, so the confirmed point is reported without a drawn marker.
        waitText(if (status == TrackingStatus.STALE) "Posledná potvrdená poloha vodiča je staršia a nemusí zodpovedať skutočnej polohe vozidla."
            else "Posledná potvrdená poloha vodiča je známa, mapa ju však teraz nemôže zobraziť.")
    }
    private fun waitRideList() {
        privacy.stage = "i25-c-wait-ride-list"
        compose.waitUntil(30_000) { rides.state.value.let { it.overview && it.loaded && !it.loading } }
    }
    private fun openRide(id: String) {
        click("Moje jazdy"); waitRideList()
        compose.listedRide(hasTestTag("booking-$id")).performScrollTo().performClick()
    }
    private fun saveProcess(id: String) {
        File(context.noBackupFilesDir, "i25-c-prepared.json").writeText(JSONObject().put("pid", android.os.Process.myPid())
            .put("bookingId", id).put("quoteId", lastRouteQuote).toString())
    }
    private fun finishFirstRide() {
        waitText("Jazda dokončená")
        assertNull(rides.driverLocation.value.point)
        control("/c/observed/COMPLETED")
        control("/c/assert-main")
        click("Načítať aktuálny stav"); waitText("Platba bola potvrdená.")
        compose.onNodeWithText("GoPay Sandbox · testovací platobný stav").assertExists()
    }
    private val route get() = ViewModelProvider(compose.activity)[RouteViewModel::class.java]
    private fun foregroundOutage() {
        val scenario = compose.activityRule.scenario
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        control("/c/demo09/fail-me")
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        waitText("Služba je dočasne nedostupná")
        compose.onNodeWithText("Prihlásenie").assertDoesNotExist()
    }
    private fun fixturePoint(target: String, lat: String, lon: String) {
        compose.runOnIdle {
            val model = route
            check(model.state.value.target == target)
            model.point(syntheticPoint(lat, lon))
        }
    }
    private fun create(second: Boolean = false, pickupLatitude: String? = null): String {
        click("Kam cestujete?"); click("Zrušiť vyhľadávanie", invokeSemantics = true)
        click("Nástup", invokeSemantics = true)
        fixturePoint("pickup", pickupLatitude ?: if (customerRoutes && second) "48.145678" else "48.123456", "17.123456")
        click("Cieľ", invokeSemantics = true); fixturePoint("dropoff", "48.4", "17.4")
        if (customerRoutes) compose.runOnIdle {
            val addresses = mapOf("pickup" to "Testovacia ulica nástupu",
                "dropoff" to "Testovacia ulica cieľa")
            val points = route.state.value.draft.entries()
            for (entry in points) {
                route.target(entry.id)
                // The label stays on the device: a quote carries only coordinates and the point's provenance.
                route.point(checkNotNull(entry.point).copy(label = checkNotNull(addresses[entry.id]), source = "MAP"))
            }
        }
        privacy.stage = "i25-c-verify-complete-route"
        compose.runOnIdle { assertNull(route.state.value.draft.error()) }
        click("Pokračovať ku kategórii", invokeSemantics = true)
        privacy.stage = "i25-c-verify-category-step"
        compose.runOnIdle { assertEquals(2, route.state.value.step) }
        waitText("Vybrať Comfort"); click("Vybrať Comfort")
        waitText("Potvrďte svoju jazdu"); waitText("2.46 € s DPH") // the binding offer opens checkout by itself
        if (recovery && !second) {
            val before = route.state.value
            foregroundOutage()
            assertEquals(before.draft, route.state.value.draft)
            assertEquals(before.quote, route.state.value.quote)
            compose.onNodeWithText("Pokračovať k platbe").assertDoesNotExist()
            control("/c/demo09/rate-limit-me")
            click("Skúsiť znova")
            compose.waitUntil(15_000) { customerApp.auth?.state?.value?.failure == eu.taxido.customer.core.network.Failure.RATE_LIMITED }
            assertEquals(before.draft, route.state.value.draft)
            click("Skúsiť znova")
            waitText("2.46 € s DPH")
            assertEquals(before.draft, route.state.value.draft)
            assertEquals(before.quote, route.state.value.quote)
        }
        if (customerRoutes) {
            privacy.stage = "demo06-server-geometry-and-cancel"
            val quote = compose.runOnIdle {
                val value = route.state.value
                val expected = value.draft.entries().map { entry ->
                    val point = checkNotNull(entry.point).coordinates
                    eu.taxido.customer.feature.route.Coordinates.from(
                        point.latitude.setScale(5, java.math.RoundingMode.HALF_UP).toDouble(),
                        point.longitude.setScale(5, java.math.RoundingMode.HALF_UP).toDouble())
                }
                assertEquals(expected, value.quote?.road)
                assertNotNull(value.quote?.availability)
                checkNotNull(value.quote).quoteId
            }
            lastRouteQuote = quote.toString()
            click("Upraviť trasu"); waitText("Potvrdená cena")
            click("Upraviť body trasy")
            compose.onNodeWithTag("route-field-" + route.state.value.target).performClick(); click("Zrušiť vyhľadávanie", invokeSemantics = true)
            click("Pokračovať ku kategórii", invokeSemantics = true)
            waitText("Potvrdená cena")
            compose.runOnIdle { assertEquals(quote, route.state.value.draft.quoteReference) }
            click("Pokračovať"); waitText("2.46 € s DPH")
        }
        waitText("Potvrďte svoju jazdu")
        compose.onNodeWithText("Hotovosť").assertDoesNotExist()
        compose.onNodeWithText("Platba kartou cez GoPay").assertExists()
        // The gateway opens by itself after the intent exists; keep the external browser out of the test, the provider is synthetic.
        val gatewayMonitor = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().addMonitor(
            android.content.IntentFilter(android.content.Intent.ACTION_VIEW).apply { addDataScheme("https"); addDataScheme("http") },
            android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED, null), true)
        click("Pokračovať k platbe")
        val bookings = ViewModelProvider(compose.activity)[BookingViewModel::class.java]
        var intent = ""
        compose.waitUntil(45000) {
            val state = bookings.state.value
            intent = state.pending?.intentId?.toString().orEmpty()
            intent.isNotEmpty() && !state.busy
        }
        if (recovery && !second) {
            val original = requireNotNull(bookings.state.value.pending)
            val owner = requireNotNull(customerApp.auth).state.value
            foregroundOutage()
            assertEquals(original, bookings.state.value.pending)
            compose.onNodeWithText("Otvoriť GoPay").assertDoesNotExist()
            click("Skúsiť znova")
            compose.waitUntil(20_000) {
                val session = customerApp.auth?.state?.value
                session?.identity == owner.identity && session?.epoch == owner.epoch &&
                    !bookings.state.value.busy && bookings.state.value.payment?.id == original.intentId
            }
            assertEquals(original, bookings.state.value.pending)
        }
        // Private test control changes only controlled provider facts; the real worker must verify/bind.
        control("/c/authorize/$intent")
        if (!recovery) click("Načítať stav objednávky")
        var id = ""
        compose.waitUntil(45000) { ViewModelProvider(compose.activity)[BookingViewModel::class.java].state.value.booking != null }
        compose.runOnIdle { id = ViewModelProvider(compose.activity)[BookingViewModel::class.java].state.value.booking!!.id.toString() }
        waitText("Hľadáme dostupného vodiča.") // the confirmed booking continues to the active ride by itself
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().removeMonitor(gatewayMonitor)
        return id
    }
    @Test fun customerCreatesCardAndObservesEveryDriverAndroidTransition() = runBlocking<Unit> {
        val c = config(); waitText("Prihlásenie"); fill("E-mail", c.getString("customerEmail")); fill("Heslo", c.getString("password"))
        click("Prihlásiť sa"); waitHome()
        if (pushDemo || recovery) {
            assertTrue(BuildConfig.CONTROLLED_PUSH)
            click("Účet"); click("Upozornenia")
            waitText("Android vyžaduje povolenie")
            privacy.stage = "demo08-grant-permission"
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
            val push = requireNotNull(customerApp.push)
            push.refresh()
            privacy.stage = "demo08-native-device-registration"
            push.registered("c" + "p".repeat(21))
            control("/c/demo08/customer-ready")
            click("Späť"); click("Domov")
            waitHome()
        }
        // The Driver first lets its GPS expire and recover, then signals ready.
        if (InstrumentationRegistry.getArguments().getString("taxidoGpsOutage") == "yes") awaitState { it.getBoolean("ready") }
        val id = create(); control("/c/adopt/$id"); control("/c/observed/SEARCHING")
        val offerExit = InstrumentationRegistry.getArguments().getString("i25COfferExit")
        if (offerExit != null) {
            require(offerExit in setOf("decline", "expiry"))
            awaitState { it.getBoolean("offerExitVerified") }
            waitText("Hľadáme dostupného vodiča.")
            click("Zrušiť jazdu")
            waitText("Zrušiť hľadanie vodiča?")
            click("Potvrdiť zrušenie")
            waitText("Jazda zrušená")
            control("/c/offer-exit/final")
            File(context.noBackupFilesDir, "i25-c-customer-results.json").writeText(
                JSONObject().put("status", "PASS").put("offerExit", offerExit).toString())
            return@runBlocking
        }
        if (tracking) {
            assertTrue(BuildConfig.RIDE_TRACKING_ENABLED)
            waitText("Vodič prijal jazdu."); control("/c/observed/ASSIGNED")
            waitPoint(id, 48.1235); control("/c/tracking/ASSIGNED")
            waitPoint(id, 48.1235, TrackingStatus.STALE)
            waitText("Platnosť poslednej potvrdenej polohy vodiča vypršala.")
            assertNull(rides.driverLocation.value.point); control("/c/tracking/EXPIRED")
            waitPoint(id, 48.1250); control("/c/tracking/RESTORED")
            waitText("Vodič dorazil."); control("/c/observed/ARRIVED")
            waitPoint(id, 48.1265); control("/c/tracking/ARRIVED")
            waitText("Polohu vodiča sa nepodarilo načítať. Skontrolujte pripojenie.")
            assertNull(rides.driverLocation.value.point); control("/c/tracking/NETWORK")
            waitPoint(id, 48.1265); control("/c/tracking/RECOVERED")
            waitText("Jazda prebieha."); control("/c/observed/IN_PROGRESS")
            waitPoint(id, 48.1280); control("/c/tracking/IN_PROGRESS")
            saveProcess(id)
            return@runBlocking
        }
        var older: Map<String, String>? = null
        for ((status, text) in listOf("ASSIGNED" to "Vodič prijal jazdu.", "ARRIVED" to "Vodič dorazil.", "IN_PROGRESS" to "Jazda prebieha.", "COMPLETED" to "Jazda dokončená")) {
            waitText(text)
            if (status != "COMPLETED") waitVehicle("I22TESTA")
            if (customerDetail && status == "ASSIGNED") {
                privacy.stage = "demo05-active-identity-photo-tracking"
                waitText("Testovací vodič A"); waitText("Modrá · Comfort")
                compose.waitUntil(25_000) { compose.onAllNodesWithContentDescription("Fotografia vodiča").fetchSemanticsNodes().isNotEmpty() }
                waitPoint(id, 48.1235)
            }
            if (customerDetail && (status == "ARRIVED" || status == "IN_PROGRESS")) {
                // The Driver's automatic tracking keeps a fresh, server-confirmed point through the whole ride.
                privacy.stage = "demo05-active-tracking-$status"
                waitPoint(id, 48.1235)
            }
            if (pushDemo) {
                privacy.stage = "demo08-customer-$status"
                val payload = pushPayload(status, id)
                if (status == "ASSIGNED") {
                    click("Späť"); click("Domov")
                    compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                    injectRidePush(payload)
                    rideNotification(id).contentIntent.send()
                    waitText(text)
                    assertEquals(id, rides.state.value.detail?.id.toString())
                } else injectRidePush(payload)
                val current = rideNotification(id).contentIntent
                requireNotNull(customerApp.push).receive(payload)
                older?.let { requireNotNull(customerApp.push).receive(it + ("eventId" to java.util.UUID.randomUUID().toString())) }
                assertEquals(current, rideNotification(id).contentIntent)
                older = payload
            }
            control("/c/observed/$status")
        }
        if (earnings) {
            awaitState { it.getBoolean("historyPending") }
            if (customerDetail) {
                privacy.stage = "demo05-pending-capture-rating"
                waitText("Jazda je dokončená. Suma je rezervovaná, úhrada zatiaľ nie je potvrdená.")
                compose.onNodeWithText("Platba bola potvrdená.").assertDoesNotExist()
                control("/c/driver-history/capture")
                click("Načítať aktuálny stav"); waitText("Platba bola potvrdená.")
                click("Preskočiť"); click("Ohodnotiť jazdu")
                compose.onNodeWithContentDescription("4 z 5 hviezdičiek").performScrollTo().performClick()
                click("Potvrdiť hodnotenie")
                waitText("Uložené hodnotenie · 4 z 5")
                compose.onNodeWithText("Potvrdiť hodnotenie").assertDoesNotExist()
                control("/c/detail-rated")
                click("Pomoc a podpora"); waitText("Čo ak sa preruší pripojenie?")
                compose.onNodeWithContentDescription("Späť").performClick()
                waitText("Uložené hodnotenie · 4 z 5")
            }
            saveProcess(id)
            return@runBlocking
        }
        if (rideHistory) awaitState { it.getBoolean("historyCaptured") }
        control("/c/assert-main")
        click("Načítať aktuálny stav"); waitText("Platba bola potvrdená.")
        compose.onNodeWithText("GoPay Sandbox · testovací platobný stav").assertExists()
        saveProcess(id)
        if (pushDemo) {
            val capture = pushPayload("CAPTURED", id)
            privacy.stage = "demo08-capture-notification"
            injectRidePush(capture)
            File(context.noBackupFilesDir, "demo08-tap.json").writeText(JSONObject(capture).toString())
        }
    }
    /** One Customer process per ride of the paired --series run. */
    @Test fun booksOneRideOfTheDriverSeries() = runBlocking<Unit> {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("taxidoSeries") == "yes")
        val ride = InstrumentationRegistry.getArguments().getString("seriesRide")!!.toInt()
        val c = config()
        if (ride == 1) {
            waitText("Prihlásenie"); fill("E-mail", c.getString("customerEmail")); fill("Heslo", c.getString("password"))
            click("Prihlásiť sa")
        }
        try { waitHome() } catch (failure: Throwable) {
            // Only enum names, so that a failed start can be told apart without leaking data.
            val session = customerApp.auth?.state?.value
            File(context.noBackupFilesDir, "series-customer-state.json").writeText(JSONObject().put("ride", ride)
                .put("session", session?.status?.name).put("failure", session?.failure?.name)
                .put("destination", ViewModelProvider(compose.activity)[eu.taxido.customer.app.CustomerShellViewModel::class.java]
                    .navigation.value.destination.name).toString())
            throw failure
        }
        withTimeout(240_000) { while (control("/c/series/state").getInt("ready") < ride) delay(250) }
        val id = create(); control("/c/series/adopt/$id")
        withTimeout(240_000) { while (control("/c/series/state").getInt("verified") < ride) delay(500) }
        if (compose.onAllNodesWithText("Jazda dokončená").fetchSemanticsNodes().isEmpty()) click("Načítať aktuálny stav")
        waitText("Jazda dokončená")
        if (compose.onAllNodesWithText("Platba bola potvrdená.").fetchSemanticsNodes().isEmpty()) click("Načítať aktuálny stav")
        waitText("Platba bola potvrdená.")
    }
    @Test fun finishesActiveTrackingAfterProcessDeath() = runBlocking<Unit> {
        org.junit.Assume.assumeTrue(tracking)
        val c = config()
        val before = JSONObject(File(context.noBackupFilesDir, "i25-c-prepared.json").readText())
        assertNotEquals(before.getInt("pid"), android.os.Process.myPid())
        val id = before.getString("bookingId")
        waitHome(); assertNull(rides.driverLocation.value.point)
        openRide(id); waitText("Jazda prebieha."); waitPoint(id, 48.1280)
        control("/c/tracking/RESTARTED")
        val auth = (context.applicationContext as CustomerApplication).auth!!
        withContext(Dispatchers.IO) { auth.logout() }
        waitText("Prihlásenie"); assertNull(rides.driverLocation.value.point)
        withContext(Dispatchers.IO) { auth.login(c.getString("foreignCustomerEmail"), c.getString("password")) }
        waitHome(); assertNull(rides.driverLocation.value.point)
        click("Moje jazdy"); waitRideList(); assertFalse(id in compose.listedRides())
        withContext(Dispatchers.IO) {
            auth.logout()
            auth.login(c.getString("customerEmail"), c.getString("password"))
        }
        waitHome(); assertNull(rides.driverLocation.value.point)
        if (recovery) {
            privacy.stage = "demo09-register-original-owner-again"
            requireNotNull(customerApp.push).registered("c" + "p".repeat(21))
            pushBinding { it.optBoolean("active") && it.optBoolean("allowed") }
        }
        openRide(id); waitPoint(id, 48.1280); control("/c/tracking/SWITCHED")
        finishFirstRide(); saveProcess(id)
    }
    @Test fun completedHistoryAfterHostDeathAndRealCancelAcceptRace() = runBlocking<Unit> {
        val c = config(); val before = JSONObject(File(context.noBackupFilesDir, "i25-c-prepared.json").readText())
        assertNotEquals(before.getInt("pid"), android.os.Process.myPid())
        val first = before.getString("bookingId")
        waitHome()
        if (pushDemo) {
            val unknown = pushPayload("CAPTURED", first) + mapOf("bookingId" to java.util.UUID.randomUUID().toString(),
                "eventId" to java.util.UUID.randomUUID().toString())
            privacy.stage = "demo08-post-unowned-ride-notification"
            injectRidePush(unknown)
            val navigation = ViewModelProvider(compose.activity)[eu.taxido.customer.app.CustomerShellViewModel::class.java]
            privacy.stage = "demo08-unowned-ride-tap"
            compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            rideNotification(unknown.getValue("bookingId")).contentIntent.send()
            val ownerRead = async(Dispatchers.IO) {
                runCatching { control("/c/demo08/unowned-read/${unknown.getValue("bookingId")}") }
            }
            compose.waitUntil(20_000) { ownerRead.isCompleted }
            ownerRead.await().getOrThrow()
            waitHome()
            assertEquals(eu.taxido.customer.app.CustomerDestination.HOME, navigation.navigation.value.destination)
        }
        click("Moje jazdy"); waitText("Dokončená"); waitRideList()
        compose.listedRide(hasTestTag("booking-$first")).performScrollTo().performClick(); waitText("Jazda dokončená"); control("/c/history")
        if (recovery) {
            click("Späť"); click("Domov") // a receipt has one way out: back to the list
            privacy.stage = "demo09-captured-payload"
            val payload = pushPayload("CAPTURED", first)
            injectRidePush(payload)
            privacy.stage = "demo09-offline-tap"
            compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            control("/c/demo09/fail-me")
            rideNotification(first).contentIntent.send()
            waitText("Služba je dočasne nedostupná")
            compose.onNodeWithText("Jazda dokončená").assertDoesNotExist()
            click("Skúsiť znova")
            waitText("Jazda dokončená")
            assertEquals(first, rides.state.value.id?.toString())
        }
        if (customerDetail) {
            privacy.stage = "demo05-historical-rating-and-vehicle"
            click("Načítať aktuálny stav")
            waitText("Testovací vodič A"); waitText("EČV I22TESTA"); waitText("Uložené hodnotenie · 4 z 5")
            compose.waitUntil(25_000) { compose.onAllNodesWithContentDescription("Fotografia vodiča").fetchSemanticsNodes().isNotEmpty() }
            privacy.stage = "demo05-customer-account-switch"
            val auth = (context.applicationContext as CustomerApplication).auth!!
            withContext(Dispatchers.IO) { auth.logout() }
            waitText("Prihlásenie")
            assertNull(rides.state.value.detail)
            assertNull(rides.state.value.photo)
            withContext(Dispatchers.IO) { auth.login(c.getString("foreignCustomerEmail"), c.getString("password")) }
            waitHome(); click("Moje jazdy"); waitRideList()
            assertFalse(first in compose.listedRides())
            withContext(Dispatchers.IO) {
                auth.logout()
                auth.login(c.getString("customerEmail"), c.getString("password"))
            }
            waitHome()
            openRide(first)
            waitText("Uložené hodnotenie · 4 z 5")
        }
        click("Späť"); click("Domov"); awaitState { it.getBoolean("raceShiftReady") }
        val race = create(second = true)
        if (customerRoutes) assertNotEquals(before.getString("quoteId"), lastRouteQuote)
        control("/c/race-adopt/$race")
        if (rideHistory) {
            waitText("Jazda dokončená")
            awaitState { it.getBoolean("historySecond") }
            click("Načítať aktuálny stav"); waitText("Platba bola potvrdená.")
            if (customerDetail) {
                waitText("Testovací vodič A po zmene"); waitText("EČV I22NEW05"); waitText("Biela · Comfort")
                compose.onNodeWithText("Uložené hodnotenie · 4 z 5").assertDoesNotExist()
            }
            File(context.noBackupFilesDir, "i25-c-customer-results.json").writeText(
                "{\"status\":\"PASS\",\"controlledCardRides\":2,\"observedTerminalAndCaptured\":true}")
            return@runBlocking
        }
        if (tracking) {
            waitText("Vodič prijal jazdu.")
            assertNull(rides.driverLocation.value.point)
            control("/c/tracking/SECOND_EMPTY")
            waitPoint(race, 48.1295); control("/c/tracking/SECOND")
            waitText("Jazda dokončená"); assertNull(rides.driverLocation.value.point)
            control("/c/tracking/TERMINAL")
            delay(17_000) // One full existing tracking budget, while the terminal detail is still selected.
            assertNull(rides.driverLocation.value.point)
            File(context.noBackupFilesDir, "i25-c-customer-results.json").writeText("{\"status\":\"PASS\",\"trackingUi\":true,\"trackedTwoBookings\":true,\"activeProcessDeathAndAccountSwitch\":true,\"terminalMarkerCleared\":true}")
            return@runBlocking
        }
        click("Zrušiť jazdu"); waitText("Zrušiť hľadanie vodiča?"); control("/c/race-customer-ready")
        awaitState { it.getBoolean("raceDriverReady") }; click("Potvrdiť zrušenie")
        var outcome = control("/c/race-result")
        withTimeout(45000) { while (!outcome.getBoolean("done")) { delay(200); outcome = control("/c/race-result") } }
        val assigned = outcome.getString("status") == "ASSIGNED"
        waitText(if (assigned) "Vodič prijal jazdu." else "Jazda zrušená")
        compose.onNodeWithText("Zrušiť jazdu").assertDoesNotExist(); control("/c/assert-race"); control("/c/race-observed")
        if (pushDemo) verifyPushIsolation(first, race, !assigned)
        File(context.noBackupFilesDir, "i25-c-customer-results.json").writeText(JSONObject()
            .put("status", "PASS").put("controlledCardBooking", true).put("controlledCapturedReceiptObserved", true)
            .put("observedSearchingAssignedArrivedInProgressCompleted", true).put("historyAfterProcessDeath", true)
            .put("nextIndependentCheckout", true).put("realAndroidCancelAcceptRace", true).put("liveProviderCalls", 0)
            .apply { if (pushDemo) put("controlledPushRotationLogoutAccountSwitchAndChannelBlock", true) }.toString())
    }
    @Test fun customerCancelsAndObservesBothDriverAborts() = runBlocking<Unit> {
        val c = config()
        waitText("Prihlásenie")
        fill("E-mail", c.getString("customerEmail"))
        fill("Heslo", c.getString("password"))
        click("Prihlásiť sa")
        waitHome()
        for (index in 0..2) {
            privacy.stage = "demo07-customer-checkout-$index"
            val id = create(pickupLatitude = listOf("48.123456", "48.124567", "48.125678")[index])
            control("/c/termination/adopt/$id")
            if (index == 0) {
                click("Zrušiť jazdu")
                waitText("Zrušiť hľadanie vodiča?")
                click("Potvrdiť zrušenie")
                waitText("Jazda zrušená")
            } else {
                if (index == 2) {
                    waitText("Vodič dorazil.")
                    waitPoint(id, 48.1235)
                    control("/c/termination/tracking")
                }
                waitText("Vodič ukončil jazdu pred jej začatím.")
            }
            waitText("Uvoľnenie rezervovanej sumy ešte čaká")
            assertNull(rides.driverLocation.value.point)
            assertEquals(id, rides.state.value.detail?.id.toString())
            control("/c/termination/verified/$id")
            click("Načítať aktuálny stav")
            waitText("Rezervácia sumy bola uvoľnená")
            click("Hotovo")
            waitHome()
        }
    }
    @Test fun customerBooksIndependentRideAfterAbortRecovery() = runBlocking<Unit> {
        config()
        waitHome()
        withTimeout(150_000) {
            while (!control("/c/termination/state").getBoolean("recovered")) delay(250)
        }
        val id = create()
        control("/c/termination/adopt/$id")
        waitText("Jazda dokončená")
        assertNull(rides.driverLocation.value.point)
        control("/c/termination/verified/$id")
        click("Načítať aktuálny stav")
        waitText("Platba bola potvrdená.")
        File(context.noBackupFilesDir, "i25-c-customer-results.json").writeText(
            "{\"status\":\"PASS\",\"customerCancel\":true,\"driverAbortReceipts\":2,\"terminalMarkerCleared\":true,\"nextCardCaptured\":true}")
    }
}
