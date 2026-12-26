package eu.taxido.mobile

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.auth.*
import eu.taxido.mobile.core.model.*
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.core.security.*
import eu.taxido.mobile.feature.driver.DriverWorkspace
import eu.taxido.mobile.feature.offers.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.io.File
import kotlinx.coroutines.*

/** Native workspace -> actual ViewModel/commands/repository, scripted AuthApi transport. Not backend E2E. */
class DriverWorkspaceDeviceTest {
    @get:Rule(order = 0) val location = DeviceLocationRule()
    @get:Rule(order = 1) val compose=createAndroidComposeRule<ComponentActivity>()
    private fun waitText(text: String) { compose.waitUntil(30000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
    private fun click(text: String) {
        compose.waitUntil(30000) { compose.onAllNodes(hasText(text) and hasClickAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(text) and hasClickAction()).performClick()
    }
    private fun confirm(action: String, title: String, confirmation: String="Potvrdiť") {
        click(action);waitText(title)
        compose.onNodeWithText("Späť").performClick()
        click(action);waitText(title);click(confirmation)
    }

    @Test fun secondarySectionsUseExistingReadsAndYieldToAnActiveRide() {
        val api = object : ScriptedApi() {
            @Volatile var historyUnavailable = true
            override suspend fun request(method: String, path: String, body: String?, access: String,
                epoch: Long, query: OfferQuery?): String = when {
                path.endsWith("/me/profile") -> profile().replaceFirst("{", """{"displayName":"Testovací vodič",""")
                path.endsWith("/earnings/sandbox") -> {
                    val earning = super.request(method, "$path/$booking", body, access, epoch, query)
                    """{"items":[$earning],"page":0,"size":20,"hasMore":false}"""
                }
                path.endsWith("/bookings/history") -> {
                    if (historyUnavailable) throw AuthException(Failure.NETWORK)
                    val detail = super.request(method, "$path/$booking", body, access, epoch, query)
                    val ride = org.json.JSONObject(detail).getJSONObject("ride")
                    """{"items":[$ride],"page":0,"size":10,"hasMore":false}"""
                }
                else -> super.request(method, path, body, access, epoch, query)
            }
        }
        val day = java.time.LocalDate.now(java.time.ZoneId.of("Europe/Bratislava"))
        val totals = """{"totalCompletedRides":1,"grossRideValue":2.46,"totalPlatformCommission":0.25,"totalDriverEarnings":2.21,"pendingEarnings":0.00,"confirmedEarnings":2.21,"reconciliationRequired":0,"refundedRides":0}"""
        api.earningsSummary = """{"timeZone":"Europe/Bratislava","date":"$day","currency":"EUR","allTime":$totals,"day":$totals}"""
        api.completionPaymentStatus = "CAPTURED"
        val auth = AuthRepository(api, object : SessionStore {
            private var value: StoredRefresh? = null
            override fun load() = value
            override fun save(value: StoredRefresh) { this.value = value }
            override fun clear() { value = null }
        })
        val commands = DriverCommands(object : PendingCommandStore {
            override fun load() = api.pending
            override fun save(value: PendingCommand) { api.pending = value }
            override fun clear() { api.pending = null }
        })
        runBlocking { auth.login(api.identity.email, "test-only") }
        val epoch = auth.state.value.epoch
        compose.setContent {
            eu.taxido.mobile.core.ui.TaxidoTheme {
                DriverWorkspace(auth, api.identity, epoch, commands)
            }
        }
        fun back() = compose.onNodeWithContentDescription("Späť").performClick()
        fun capture(section: String) {
            if (InstrumentationRegistry.getArguments().getString("captureScreenshots") != "true") return
            File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "driver-exp07-$section.png").outputStream().use {
                compose.onNodeWithTag("driver-screen").captureToImage().asAndroidBitmap()
                    .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        waitText("Ste offline")
        for (label in listOf("Jazdiť", "História", "Zárobky", "Účet")) compose.driverTab(label).assertIsDisplayed()
        compose.driverTab("Jazdiť").assertIsSelected()
        for (label in listOf("História jázd", "Moje vozidlo", "Odhlásiť sa")) compose.onNodeWithText(label).assertDoesNotExist()
        capture("navigation")
        compose.openDriverSection("Účet")
        compose.onNodeWithText("Odhlásiť sa").reveal(); compose.onNodeWithText("Pomoc a podpora").performClick()
        compose.onNodeWithText("Kontakt pri jazde").assertIsDisplayed()
        compose.onNodeWithText("Kontaktovať podporu").reveal().assertHasClickAction()
        compose.onNodeWithText(BuildConfig.SUPPORT_EMAIL).assertExists()
        compose.assertNoDriverNavigation()
        back()
        waitText("Testovací vodič")
        compose.onNodeWithText("Schválený vodič").reveal()
        compose.onNodeWithText("Vozidlo schválené").assertExists()
        compose.onNodeWithText("Oprávnenia aplikácie v Androide").assertHasClickAction()
        compose.onNodeWithText("podľa systému", substring = true).assertExists()
        capture("account")
        compose.onNodeWithText("Moje vozidlo").reveal().performClick()
        waitText("Vybrané vozidlo")
        back()
        waitText("Môj účet")
        compose.onNodeWithContentDescription("Späť").assertDoesNotExist()
        compose.openDriverSection("Zárobky")
        waitText("Za celé obdobie")
        compose.onNodeWithTag("earnings-today").assertIsDisplayed()
        capture("earnings")
        compose.onNodeWithText("História jázd").assertDoesNotExist()
        compose.openDriverSection("História")
        waitText("História sa nenačítala")
        api.historyUnavailable = false
        click("Skúsiť znova")
        val ride = compose.onNodeWithTag("history-ride-${api.booking}")
        waitText("Jazda dokončená")
        capture("history")
        ride.performClick()
        waitText("Detail jazdy")
        compose.assertNoDriverNavigation()
        compose.onNodeWithTag("driver-history").performScrollToNode(hasTestTag("history-payment-status"))
        compose.onNodeWithTag("history-payment-status").assertTextEquals("Úhrada potvrdená")
        compose.onNodeWithTag("driver-history").performScrollToIndex(0)
        back()
        ride.assertIsDisplayed()
        compose.onNodeWithContentDescription("Späť").assertDoesNotExist()
        compose.driverTab("História").assertIsSelected()
        compose.openDriverSection("Zárobky")
        compose.waitUntil(30000) { compose.onAllNodes(hasText("Zárobky") and isHeading()).fetchSemanticsNodes().isNotEmpty() }
        compose.driverTab("Zárobky").assertIsSelected()
        api.booking = UUID.randomUUID()
        api.phase = "ASSIGNED"
        // A foreground readiness refresh delivers the existing server assignment.
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        waitText("Na ceste k zákazníkovi")
        compose.assertNoDriverNavigation()
        compose.onNodeWithText("Odhlásiť sa").assertDoesNotExist()
        assertTrue(api.calls.isEmpty())
    }

    @Test fun availabilityWaitsForEachServerResponseAndIncomingOfferOpensFromTheMap() {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.ACCESS_COARSE_LOCATION)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.ACCESS_FINE_LOCATION)
        val bounds = java.time.ZoneId.of("Europe/Bratislava")
        val day = java.time.LocalDate.now(bounds)
        val totals = """{"totalCompletedRides":2,"grossRideValue":20.00,"totalPlatformCommission":1.00,"totalDriverEarnings":19.00,"pendingEarnings":9.00,"confirmedEarnings":10.00,"reconciliationRequired":0,"refundedRides":0}"""
        val api = object : ScriptedApi() {
            // The section pages only need to open here; their content has its own test.
            override suspend fun request(method: String, path: String, body: String?, access: String,
                epoch: Long, query: OfferQuery?): String =
                if (path.endsWith("/bookings/history") || path.endsWith("/earnings/sandbox") || path.endsWith("/me/profile"))
                    throw AuthException(Failure.NETWORK)
                else super.request(method, path, body, access, epoch, query)
        }.apply {
            earningsSummary = """{"timeZone":"Europe/Bratislava","date":"$day","currency":"EUR","allTime":$totals,"day":$totals}"""
        }
        val auth = AuthRepository(api, object : SessionStore {
            private var saved: StoredRefresh? = null
            override fun load() = saved
            override fun save(value: StoredRefresh) { saved = value }
            override fun clear() { saved = null }
        })
        val commands = DriverCommands(object : PendingCommandStore {
            override fun load() = api.pending
            override fun save(value: PendingCommand) { api.pending = value }
            override fun clear() { api.pending = null }
        })
        runBlocking { auth.login(api.identity.email, "test-only") }
        val epoch = auth.state.value.epoch
        var mapsCreated = 0
        var mapsDisposed = 0
        compose.setContent {
            DriverWorkspace(auth, api.identity, epoch, commands) { modifier ->
                DisposableEffect(Unit) { mapsCreated++; onDispose { mapsDisposed++ } }
                Box(modifier)
            }
        }
        fun assertOneMap() = compose.runOnIdle { assertEquals(1 to 0, mapsCreated to mapsDisposed) }
        val action = compose.onNodeWithTag("driver-availability-action")
        val loading = isLoadingButton
        val confirmed = "Dnes potvrdené v testovacej evidencii · " +
            eu.taxido.mobile.feature.earnings.formatEarnings(java.math.BigDecimal("10.00"))
        waitText(confirmed)
        compose.onNodeWithText("Ponuky jázd").assertDoesNotExist()
        try {
            api.presenceGate = CompletableDeferred()
            click("Prejsť online")
            compose.onNodeWithText("Rozumiem, pokračovať ONLINE").assertDoesNotExist()
            compose.waitUntil(10_000) { api.calls.count { it == "PATCH presence" } == 1 }
            compose.onNodeWithText("Pripájame vás").assertIsDisplayed()
            action.assert(loading).assertIsNotEnabled()
            action.performTouchInput { click() }
            assertEquals(1, api.calls.count { it == "PATCH presence" })
            api.presenceGate?.complete(Unit)
            waitText("Ste online")
            compose.onNodeWithText(confirmed).assertDoesNotExist()

            api.presenceGate = CompletableDeferred()
            click("Prejsť offline")
            compose.waitUntil(10_000) { api.calls.count { it == "PATCH presence" } == 2 }
            compose.onNodeWithText("Ste online").assertIsDisplayed()
            action.assert(loading).assertIsNotEnabled()
            action.performTouchInput { click() }
            assertEquals(2, api.calls.count { it == "PATCH presence" })
            api.presenceGate?.complete(Unit)
            waitText("Ste offline")
            compose.onNodeWithText("Rozumiem, pokračovať ONLINE").assertDoesNotExist()
            click("Prejsť online")
            waitText("Ste online")
            assertEquals(3, api.calls.count { it == "PATCH presence" })
            for (section in listOf("História", "Zárobky", "Účet", "Jazdiť")) {
                compose.openDriverSection(section)
                compose.driverTab(section).assertIsDisplayed().assertIsSelected()
                assertOneMap()
            }
            api.offerVisible = true
            waitText("Nová ponuka jazdy")
            compose.onNodeWithText("Nová ponuka jazdy").assertIsDisplayed()
            compose.assertNoDriverNavigation()
            assertOneMap()
            api.closedOffer = "REVOKED"
            waitText("Ponuka bola stiahnutá.")
            compose.onNodeWithText("Prijať jazdu").assertDoesNotExist()
            compose.assertNoDriverNavigation()
            compose.onNodeWithContentDescription("Späť").performClick()
            waitText("Ste online")
            compose.driverTab("Jazdiť").assertIsDisplayed()
            assertTrue(api.calls.none { it.startsWith("POST") })
        } finally {
            api.presenceGate?.complete(Unit)
        }
    }

    @Test fun losingTheOnlineStateWithoutAskingIsExplained() {
        val api = ScriptedApi().apply { online = true }
        val auth = AuthRepository(api, object : SessionStore {
            private var saved: StoredRefresh? = null
            override fun load() = saved
            override fun save(value: StoredRefresh) { saved = value }
            override fun clear() { saved = null }
        })
        val commands = DriverCommands(object : PendingCommandStore {
            override fun load() = api.pending
            override fun save(value: PendingCommand) { api.pending = value }
            override fun clear() { api.pending = null }
        })
        runBlocking { auth.login(api.identity.email, "test-only") }
        val epoch = auth.state.value.epoch
        compose.setContent { DriverWorkspace(auth, api.identity, epoch, commands) }
        waitText("Ste online")
        api.online = false
        waitText("Ste offline")
        waitText("Prijímanie jázd sa skončilo. Skontrolujte polohu a pripojenie a znova prejdite online.")
        assertTrue(api.calls.none { it == "PATCH presence" })
    }

    @Test fun singleTapDeclineWaitsForServerThenReturnsToWaiting() {
        val gate = CompletableDeferred<Unit>()
        val api = ScriptedApi().apply {
            online = true
            declineGate = gate
        }
        val auth = AuthRepository(api, object : SessionStore {
            private var saved: StoredRefresh? = null
            override fun load() = saved
            override fun save(value: StoredRefresh) { saved = value }
            override fun clear() { saved = null }
        })
        val commands = DriverCommands(object : PendingCommandStore {
            override fun load() = api.pending
            override fun save(value: PendingCommand) { api.pending = value }
            override fun clear() { api.pending = null }
        })
        runBlocking { auth.login(api.identity.email, "test-only") }
        val epoch = auth.state.value.epoch
        compose.setContent { DriverWorkspace(auth, api.identity, epoch, commands) }
        waitText("Ste online")
        api.offerVisible = true
        try {
            waitText("Nová ponuka jazdy")
            click("Odmietnuť")
            compose.waitUntil(10_000) { api.calls.count { it == "POST decline" } == 1 }
            compose.onNodeWithText("Potvrdiť").assertDoesNotExist()
            compose.onNodeWithText("Odmietnuť").assertIsNotEnabled()
            compose.onNodeWithText("Ste online").assertDoesNotExist()
            assertEquals(DriverOperation.DECLINE, api.pending?.operation)
            gate.complete(Unit)
            waitText("Ste online")
            compose.onNodeWithText("Prejsť offline").assertIsDisplayed()
            compose.onNodeWithText("Nová ponuka jazdy").assertDoesNotExist()
            assertNull(api.pending)
            assertEquals(listOf("POST decline"), api.calls.filter { it.startsWith("POST") })
        } finally {
            gate.complete(Unit)
        }
    }

    private fun withNavigation(navigation: eu.taxido.mobile.navigation.FakeDriverNavigationEngine, test: (ScriptedApi) -> Unit) {
        val api = ScriptedApi().apply { online = true }
        val auth = AuthRepository(api, object : SessionStore {
            var saved: StoredRefresh? = null
            override fun load() = saved
            override fun save(value: StoredRefresh) { saved = value }
            override fun clear() { saved = null }
        })
        runBlocking { auth.login(api.identity.email, "test-only") }
        val commands = DriverCommands(object : PendingCommandStore {
            override fun load(): PendingCommand? = null
            override fun save(value: PendingCommand) = error("Unexpected command")
            override fun clear() = error("Unexpected command cleanup")
        })
        try {
            compose.setContent {
                val session by auth.state.collectAsState()
                if (session.status == SessionStatus.AUTHENTICATED) key(session.epoch) {
                    DriverWorkspace(auth, requireNotNull(session.identity), session.epoch, commands,
                        navigationEngine = navigation,
                        navigationViewport = { modifier -> androidx.compose.foundation.layout.Box(modifier) })
                }
            }
            waitText("Ste online")
            test(api)
        } finally {
            // Dispose workspace jobs; the rule owns Activity closure.
            compose.activityRule.scenario.onActivity { it.setContent {} }
            compose.waitForIdle()
        }
    }

    @Test fun guidanceReturnsAfterTheBackgroundButNotAfterTheDriverStoppedIt() {
        val engine = eu.taxido.mobile.navigation.FakeDriverNavigationEngine()
        withNavigation(engine) { api ->
            fun background() {
                compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            }
            api.phase = "ASSIGNED"
            waitText("Na ceste k zákazníkovi")
            compose.waitUntil(20000) { engine.requests == 1 }
            background()
            compose.waitUntil(20000) { engine.requests == 2 }
            compose.onNodeWithText("Zastaviť navigáciu").performScrollTo().performClick()
            background()
            waitText("Na ceste k zákazníkovi")
            compose.waitUntil(20000) { compose.onAllNodes(hasText("Navigovať k zákazníkovi") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            Thread.sleep(3000); compose.waitForIdle()
            assertEquals(2, engine.requests)
        }
    }

    @Test fun aRefusedRouteIsNotRequestedAgainAutomatically() {
        val engine = eu.taxido.mobile.navigation.FakeDriverNavigationEngine()
            .apply { routeResult = eu.taxido.mobile.core.navigation.NavigationStatus.NO_ROUTE }
        withNavigation(engine) { api ->
            api.phase = "ASSIGNED"
            waitText("Na ceste k zákazníkovi")
            compose.waitUntil(20000) { engine.requests == 1 }
            Thread.sleep(12000); compose.waitForIdle()
            assertEquals(1, engine.requests)
        }
    }

    // Lifecycle fixtures start ONLINE; LiveDriverDeviceTest covers disclosure, permissions and presence.
    @Test fun normalCompletionShowsOnlyTheServerReceiptForTheCurrentRide() {
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.ACCESS_COARSE_LOCATION)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.ACCESS_FINE_LOCATION)
        val api=ScriptedApi().apply { online = true; arrivalOutcome = "GPS_STALE"; completionPaymentStatus = "AUTHORIZED" }
        val auth=AuthRepository(api,object:SessionStore {
            var value:StoredRefresh?=null
            override fun load()=value
            override fun save(value:StoredRefresh) {this.value=value}
            override fun clear() {value=null}
        })
        runBlocking {auth.login(api.identity.email,"test-only")}
        val commands=DriverCommands(object:PendingCommandStore {
            var value:PendingCommand?=null
            override fun load()=value
            override fun save(value:PendingCommand) {this.value=value}
            override fun clear() {value=null}
        })
        val epoch=auth.state.value.epoch
        compose.setContent {DriverWorkspace(auth,api.identity,epoch,commands)}
        waitText("Ste online")
        compose.openDriverOffersMenu();waitText("Žiadne ponuky")
        api.offerVisible=true;click("Otvoriť ponuku");waitText("Nová ponuka jazdy")
        click("Späť na ponuky");click("Otvoriť ponuku");waitText("Nová ponuka jazdy")
        assertTrue(api.calls.none { it == "POST accept" || it == "POST decline" })
        click("Prijať jazdu");waitText("Na ceste k zákazníkovi")
        waitText("GPS poloha už nie je aktuálna.")
        api.arrivalOutcome = "INSIDE_ZONE"
        compose.onNodeWithText("Obnoviť GPS polohu").reveal().performClick()
        waitText("Poloha pri mieste nástupu je potvrdená.")
        assertTrue(api.arrivalBodies.isEmpty())
        compose.confirmArrival();waitText("Čakáte na zákazníka")
        assertEquals(listOf("""{"mode":"STANDARD"}"""),api.arrivalBodies)
        compose.confirmStart();waitText("Prebieha jazda")
        compose.confirmCompletion();waitText("Jazda dokončená")
        assertEquals("COMPLETED",api.phase);assertEquals(1,api.calls.count {it=="POST complete"})
        waitText("Autorizovaná · úhrada nepotvrdená")
        compose.onNodeWithText("Úhrada potvrdená").assertDoesNotExist()
        api.completionPaymentStatus = "CAPTURED"
        compose.onNodeWithText("Obnoviť úhradu a zárobok").reveal().performClick()
        waitText("Úhrada potvrdená")
        waitText("Zárobok · " + eu.taxido.mobile.feature.earnings.formatEarnings(java.math.BigDecimal("2.21")))
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("captureRide06") == "true") {
            File(context.noBackupFilesDir, "driver-ride-06-completed.png").outputStream().use {
                check(compose.onNodeWithTag("driver-screen").captureToImage().asAndroidBitmap()
                    .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        click("Späť na mapu");waitText("Ste online")
        runBlocking {auth.logout()}
    }
    @Test fun actualWorkspacePreservesServerLifecycleAndProtectedRecoveryReplay() {
        val api=ScriptedApi().apply { online = true; arrivalOutcome = "OUTSIDE_ZONE"; loseArrival = true }
        val auth=AuthRepository(api,object:SessionStore {
            var value:StoredRefresh?=null
            override fun load()=value
            override fun save(value:StoredRefresh) {this.value=value}
            override fun clear() {value=null}
        })
        runBlocking {auth.login(api.identity.email,"test-only")}
        var saved:PendingCommand?=null
        val commands=DriverCommands(object:PendingCommandStore {
            override fun load()=saved
            override fun save(value:PendingCommand) {saved=value}
            override fun clear() {saved=null}
        })
        var generation by mutableIntStateOf(0)
        val epoch=auth.state.value.epoch
        compose.setContent { key(generation) { DriverWorkspace(auth,api.identity,epoch,commands) } }
        waitText("Ste online")
        assertTrue(api.online)
        api.offerVisible=true;waitText("Nová ponuka jazdy")
        click("Prijať jazdu");waitText("Na ceste k zákazníkovi")
        assertEquals(1,api.calls.count {it=="POST accept"})
        // Replace the host composition: a new real ViewModel restores through the same repository/store.
        compose.runOnIdle {generation++};waitText("Na ceste k zákazníkovi")
        compose.confirmArrival();waitText("Čakáte na zákazníka")
        assertEquals("ARRIVED",api.phase)
        assertEquals(listOf("""{"mode":"MANUAL"}"""),api.arrivalBodies)
        compose.runOnIdle { generation++ }; waitText("Čakáte na zákazníka")
        compose.confirmStart();waitText("Prebieha jazda")
        assertEquals("IN_PROGRESS",api.phase)
        compose.runOnIdle { generation++ }; waitText("Prebieha jazda")
        api.loseComplete=true
        compose.confirmCompletion()
        waitText("Overiť poslednú zmenu")
        assertEquals(DriverOperation.COMPLETE,saved!!.operation)
        assertEquals(1,api.calls.count {it=="POST complete"})
        compose.runOnIdle {generation++};waitText("Overiť poslednú zmenu")
        assertEquals(1,api.calls.count {it=="POST complete"})
        click("Overiť poslednú zmenu");waitText("Poslednú zmenu zatiaľ nevieme potvrdiť.")
        compose.onNodeWithText("Zopakovať zmenu").performScrollTo().performClick()
        compose.onNodeWithText("Áno, zopakovať zmenu").performScrollTo().performClick()
        waitText("Potvrdený výsledok")
        assertNull(saved);assertEquals(2,api.calls.count {it=="POST complete"})
        compose.onNodeWithText("Zobraziť aktívnu jazdu").performScrollTo().performClick()
        waitText("Ste online") // The recreated navigation had no current ride identity; no invented receipt screen.
        assertEquals(1,api.calls.count {it=="POST arrive"});assertEquals(1,api.calls.count {it=="POST start"})
        runBlocking {auth.logout()};assertEquals(SessionStatus.ANONYMOUS,auth.state.value.status)
    }

    @Test fun readRecoveryUsesServerPhaseAndNeverReplaysAJourneyCommand() {
        val api = ScriptedApi().apply { online = true }
        val auth = AuthRepository(api, object : SessionStore {
            private var saved: StoredRefresh? = null
            override fun load() = saved
            override fun save(value: StoredRefresh) { saved = value }
            override fun clear() { saved = null }
        })
        val commands = DriverCommands(object : PendingCommandStore {
            override fun load() = api.pending
            override fun save(value: PendingCommand) { api.pending = value }
            override fun clear() { api.pending = null }
        })
        runBlocking { auth.login(api.identity.email, "test-only") }
        val epoch = auth.state.value.epoch
        compose.setContent { eu.taxido.mobile.core.ui.TaxidoTheme { DriverWorkspace(auth, api.identity, epoch, commands) } }
        fun resume() {
            compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        }
        fun capture(section: String) {
            if (InstrumentationRegistry.getArguments().getString("captureExp08") != "true") return
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            File(context.noBackupFilesDir, "driver-exp08-$section.png").outputStream().use {
                compose.onNodeWithTag("driver-screen").captureToImage().asAndroidBitmap()
                    .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }

        waitText("Ste online")
        api.activeReadFailure = Failure.NETWORK
        resume()
        waitText("Bez pripojenia. Stav overíme po obnovení spojenia.")
        waitText("Pripojenie prerušené")
        compose.onNodeWithText("Prejsť offline").assertDoesNotExist()
        capture("online-offline")
        click("Obnoviť stav")
        compose.onNodeWithText("Obnoviť stav").assertIsEnabled()

        api.phase = "ARRIVED"
        api.activeReadFailure = null
        click("Obnoviť stav")
        waitText("Čakáte na zákazníka")
        api.activeReadFailure = Failure.UNAVAILABLE
        resume()
        waitText("Služba je dočasne nedostupná. Stav skúsime overiť znova.")
        compose.onNodeWithText("Začať jazdu").assertIsNotEnabled()
        compose.onNodeWithText("Posledné overené údaje jazdy").assertExists()
        capture("ride-server-unavailable")

        api.phase = "IN_PROGRESS"
        api.activeReadFailure = null
        compose.onNodeWithText("Obnoviť stav").reveal().performClick()
        waitText("Prebieha jazda")
        compose.onNodeWithText("Začať jazdu").assertDoesNotExist()
        api.phase = ""
        resume()
        waitText("Jazda už nie je aktívna")
        compose.onNodeWithText("Jazda dokončená").assertDoesNotExist()
        compose.onNodeWithTag("completion-earning").assertDoesNotExist()
        assertNull(api.pending)
        assertTrue(api.calls.isEmpty())
    }

    internal open class ScriptedApi:AuthApi {
        val account=UUID.randomUUID();val driver=UUID.randomUUID();val vehicle=UUID.randomUUID()
        @Volatile var offer=UUID.randomUUID()
        @Volatile var booking=UUID.randomUUID()
        @Volatile var identity=Identity(account,"workspace@example.test",setOf(Role.DRIVER))
        val time=Instant.now().truncatedTo(ChronoUnit.MICROS)
        val calls=CopyOnWriteArrayList<String>()
        @Volatile var online=false
        @Volatile var offerVisible=false
        @Volatile var phase=""
        @Volatile var arrivalOutcome: String? = null
        @Volatile var loseArrival = false
        val arrivalBodies = CopyOnWriteArrayList<String>()
        @Volatile var loseComplete=false
        @Volatile var activeReadFailure: Failure? = null
        @Volatile var closedOffer: String? = null
        @Volatile var presenceGate: CompletableDeferred<Unit>? = null
        @Volatile var earningsSummary: String? = null
        @Volatile var completionPaymentStatus: String? = null
        @Volatile var pending: PendingCommand? = null
        val profileReads = AtomicInteger()
        @Volatile var declineGate: CompletableDeferred<Unit>? = null
        fun tokens()=Tokens("a".repeat(43),time.plusSeconds(900),"r".repeat(43),time.plusSeconds(86400))
        override suspend fun login(email:String,password:String,epoch:Long)=tokens()
        override suspend fun refresh(token: String, attempt: String, epoch: Long)=tokens()
        override suspend fun me(access:String,epoch:Long)=identity
        override suspend fun logout(refresh:String,epoch:Long) {}
        override fun cancelBefore(epoch:Long) {}
        fun profile()="""{"driverId":"$driver","accountId":"${identity.accountId}","approvalStatus":"APPROVED","online":$online,"approvedAt":"$time","createdAt":"$time","updatedAt":"$time"}"""
        fun car()="""{"vehicleId":"$vehicle","registrationNumber":"TEST01","brand":"Test","model":"Native","passengerCapacity":4,"category":"ECONOMY","approvalStatus":"APPROVED","active":true,"createdAt":"$time","updatedAt":"$time"}"""
        fun offered()="""{"offerId":"$offer","bookingId":"$booking","vehicleId":"$vehicle","status":"${if(phase.isEmpty()) "OFFERED" else "ACCEPTED"}","effectiveStatus":"${if(phase.isEmpty()) "OFFERED" else "ACCEPTED"}","actionable":${phase.isEmpty()},"createdAt":"$time","expiresAt":"${time.plusSeconds(300)}","respondedAt":${if(phase.isEmpty()) "null" else "\"$time\""},"reasonCode":null,"unavailabilityReason":null,"vehicleCategory":"ECONOMY","routePrecision":"APPROXIMATE_0_01_DEGREE","routePreview":[{"position":0,"kind":"PICKUP","latitude":48.12,"longitude":17.12},{"position":1,"kind":"DROPOFF","latitude":48.4,"longitude":17.4}]}"""
        fun ride(): String {
            val arrival=arrivalOutcome?.takeIf { phase=="ASSIGNED" }?.let { ""","arrival":{"outcome":"$it","radiusMeters":100}""" }.orEmpty()
            return """{"bookingId":"$booking","status":"$phase","arrivedAt":${if(phase=="ASSIGNED") "null" else "\"$time\""},"startedAt":${if(phase=="IN_PROGRESS") "\"$time\"" else "null"},"driverId":"$driver","vehicleId":"$vehicle","stops":[{"position":0,"kind":"PICKUP","latitude":48.123456,"longitude":17.123456},{"position":1,"kind":"DROPOFF","latitude":48.4,"longitude":17.4}]$arrival}"""
        }
        private suspend fun activeBooking(): String? {
            activeReadFailure?.let { throw AuthException(it) }
            return if(phase in setOf("ASSIGNED","ARRIVED","IN_PROGRESS")) ride() else null
        }
        private fun offerDetailBody(): String {
            val closed = closedOffer
            if (closed == "NOT_FOUND") throw AuthException(Failure.NOT_FOUND)
            return if (closed == null) offered() else offered()
                .replace(Regex("\"status\":\"(ACCEPTED|OFFERED)\""), "\"status\":\"$closed\"")
                .replace(Regex("\"effectiveStatus\":\"(ACCEPTED|OFFERED)\""), "\"effectiveStatus\":\"$closed\"")
                .replace("\"actionable\":true", "\"actionable\":false")
                .replace("\"respondedAt\":${if(phase.isEmpty()) "null" else "\"$time\""}",
                    "\"respondedAt\":${if (closed == "DECLINED") "\"$time\"" else "null"}")
                .replace("\"reasonCode\":null", "\"reasonCode\":\"${if(closed == "EXPIRED") "OFFER_TTL_ELAPSED" else "BOOKING_NOT_READY"}\"")
        }

        override suspend fun request(method:String,path:String,body:String?,access:String,epoch:Long,query:OfferQuery?):String {
            val op=path.substringAfterLast('/')
            if (path.endsWith("/location") && method == "PUT") {
                // The background position upload of the ready phone; not a driver command.
                val observed = java.time.Instant.parse(org.json.JSONObject(requireNotNull(body)).getString("observedAt"))
                val owner = if ("/bookings/" in path) "" else "\"driverId\":\"$driver\","
                return "{$owner\"observedAt\":\"$observed\",\"receivedAt\":\"$observed\",\"expiresAt\":\"${observed.plusSeconds(30)}\"}"
            }
            // Live customer sharing is covered by its own tests; here the server simply does not grant it.
            if ("/tracking-grant" in path) throw AuthException(Failure.UNAVAILABLE)
            if(method!="GET") calls.add("$method $op")
            if(method=="PATCH") {
                presenceGate?.await()
                online=body!!.contains("true");return profile()
            }
            if(method=="POST") return when(op) {
                "accept" -> {phase="ASSIGNED";"""{"bookingId":"$booking","acceptedOfferId":"$offer","status":"ASSIGNED","driverId":"$driver","vehicleId":"$vehicle","confirmedAt":"$time"}"""}
                "decline" -> { declineGate?.await(); closedOffer = "DECLINED"; offerDetailBody() }
                "arrive" -> {
                    arrivalBodies.add(requireNotNull(body))
                    phase="ARRIVED"
                    if (loseArrival) {loseArrival=false;throw AuthException(Failure.NETWORK)}
                    ride()
                }
                "start" -> {phase="IN_PROGRESS";ride()}
                "complete" -> {phase="COMPLETED";if(loseComplete) {loseComplete=false;throw AuthException(Failure.NETWORK)};"""{"bookingId":"$booking","status":"COMPLETED","arrivedAt":"$time","startedAt":"$time","completedAt":"$time","driverId":"$driver","vehicleId":"$vehicle","completed":true}"""}
                else -> error("Unexpected test command")
            }
            return when {
                path.endsWith("/earnings/sandbox/summary") -> earningsSummary ?: throw AuthException(Failure.NOT_FOUND)
                path.endsWith("/readiness") -> {
                    profileReads.incrementAndGet()
                    val active = activeBooking() ?: "null"
                    """{"profile":${profile()},"activeVehicle":${car()},"activeBooking":$active}"""
                }
                path.endsWith("/me") -> {
                    profileReads.incrementAndGet()
                    profile()
                }
                path.endsWith("/vehicles") -> """[{"assignmentId":"$offer","vehicle":${car()},"assignedAt":"$time","endedAt":null}]"""
                path.endsWith("/active-vehicle") -> car()
                path.endsWith("/active-booking") -> activeBooking() ?: throw AuthException(Failure.NOT_FOUND)
                path.endsWith("/customer-contact") -> """{"bookingId":"$booking","customer":{"name":"Test customer","phoneNumber":"+421900000000"}}"""
                path.endsWith("/bookings/history/$booking") -> {
                    val status = completionPaymentStatus ?: throw AuthException(Failure.NOT_FOUND)
                    """{"ride":{"bookingId":"$booking","status":"COMPLETED","createdAt":"$time","arrivedAt":"$time","startedAt":"$time","endedAt":"$time","vehicleCategory":"ECONOMY","grossTotal":2.46,"currency":"EUR"},"vehicle":null,"payment":{"status":"$status","mode":"GOPAY","environment":"SANDBOX","reconciliation":null}}"""
                }
                path.endsWith("/earnings/sandbox/$booking") -> {
                    if (completionPaymentStatus != "CAPTURED") throw AuthException(Failure.NOT_FOUND)
                    """{"bookingId":"$booking","completedAt":"$time","grossAmount":2.46,"platformCommission":0.25,"driverEarning":2.21,"adjustment":0.00,"netDriverEarning":2.21,"currency":"EUR","environment":"SANDBOX","policyVersion":1,"commissionRate":0.10000000,"commissionBasis":"GROSS_TOTAL","rounding":"HALF_UP","paymentStatus":"CAPTURED","status":"CONFIRMED"}"""
                }
                path.endsWith("/offers") -> """{"items":[${if (offerVisible && closedOffer != "NOT_FOUND") offerDetailBody() else ""}],"page":0,"size":20,"hasNext":false}"""
                path.endsWith("/$offer") -> {
                    calls.add("GET offer")
                    offerDetailBody()
                }
                path.endsWith("/driver-registration") ->
                    """{"email":"driver@example.test","firstName":"Test","lastName":"Driver","phone":"+421900000000","termsAccepted":true,"files":{},"completed":true}"""
                else -> error("Unexpected test read")
            }
        }
    }
}
