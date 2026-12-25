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
import android.content.ContextWrapper
import android.content.Intent
import eu.taxido.mobile.core.push.*
import eu.taxido.mobile.core.push.PushOpenInbox.Admission.*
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
                DriverWorkspace(auth, api.identity, epoch, commands, push = null)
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
            DriverWorkspace(auth, api.identity, epoch, commands, push = null) { modifier ->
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
        compose.setContent { DriverWorkspace(auth, api.identity, epoch, commands, push = null) }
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
        compose.setContent { DriverWorkspace(auth, api.identity, epoch, commands, push = null) }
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

    private fun withPushWorkspace(navigation: eu.taxido.mobile.navigation.FakeDriverNavigationEngine? = null,
        test: (ScriptedApi, AuthRepository, AndroidPush, UUID) -> Unit) {
        val api = ScriptedApi().apply { online = true }
        val auth = AuthRepository(api, object : SessionStore {
            var saved: StoredRefresh? = null
            override fun load() = saved
            override fun save(value: StoredRefresh) { saved = value }
            override fun clear() { saved = null }
        })
        runBlocking { auth.login(api.identity.email, "test-only") }
        check(listOf(BuildConfig.PUSH_APPID, BuildConfig.PUSH_APIKEY, BuildConfig.PUSH_PROJECTID, BuildConfig.PUSH_SENDERID).any { it.isBlank() })
        val dir = File(compose.activity.cacheDir, "fix03b-push-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(compose.activity) { override fun getNoBackupFilesDir() = dir }
        val store = EncryptedPushStore(AndroidAtomicBlob(File(dir, "push.v1")), AndroidSecretKeyProvider("taxido.push.v1"))
        val binding = PushBinding(UUID.randomUUID(), api.account, UUID.randomUUID())
        store.save(binding)
        val push = AndroidPush(context, auth, MobileHttpApi("http://127.0.0.1:1", true))
        val commands = DriverCommands(object : PendingCommandStore {
            override fun load(): PendingCommand? = api.pending
            override fun save(value: PendingCommand) {
                check(api.losePresence && value.operation == DriverOperation.PRESENCE)
                api.pending = value
            }
            override fun clear() = error("Unexpected command cleanup")
        })
        try {
            compose.setContent {
                val session by auth.state.collectAsState()
                if (session.status == SessionStatus.AUTHENTICATED) key(session.epoch) {
                    DriverWorkspace(auth, requireNotNull(session.identity), session.epoch, commands, push = push,
                        navigationEngine = navigation,
                        navigationViewport = navigation?.let { { modifier -> androidx.compose.foundation.layout.Box(modifier) } })
                }
            }
            waitText("Ste online")
            test(api, auth, push, requireNotNull(binding.contextId))
        } finally {
            auth.revokeDevice = null
            api.meGate?.complete(Unit)
            api.activeReadGate?.complete(Unit)
            // Dispose workspace jobs before deleting fixture storage; the rule owns Activity closure.
            compose.activityRule.scenario.onActivity { it.setContent {} }
            compose.waitForIdle()
            dir.listFiles()?.forEach { it.delete() }; dir.delete()
        }
    }
    private fun tapIntent(api: ScriptedApi, context: UUID): Intent {
        val event = UUID.randomUUID()
        return Intent().setAction("${AndroidPush.TAP}:$event")
            .putExtra("eventId", event.toString()).putExtra("offerId", api.offer.toString())
            .putExtra("contextId", context.toString()).putExtra("expiresAt", api.time.plusSeconds(300).toString())
    }
    @Test fun fullNotificationLedgerReportsCapacityWithoutStartingVerification() = withPushWorkspace { api, _, push, context ->
        val first = tapIntent(api, context)
        val before = api.meReads.get()
        compose.runOnIdle {
            repeat(64) { i ->
                assertEquals(ADMITTED, push.open(if (i == 0) Intent(first) else tapIntent(api, context)))
                push.consumed(requireNotNull(push.tap.value))
            }
            assertEquals(DUPLICATE, push.open(Intent(first)))
            assertEquals(CAPACITY_FULL, push.open(tapIntent(api, context)))
            assertNull(push.open(tapIntent(api, context).putExtra("expiresAt", "invalid")))
            assertNull(push.open(tapIntent(api, context).apply { removeExtra("expiresAt") }))
            assertNull(push.tap.value)
        }
        compose.waitForIdle()
        assertEquals(before, api.meReads.get())
        assertTrue(api.calls.isEmpty())
        compose.onNodeWithText("Ste online").assertIsDisplayed()
        compose.openDriverOffersMenu()
        waitText("Žiadne ponuky")
    }
    @Test fun slowTapVerificationSurvivesTwoOrdinaryPolls() = withPushWorkspace { api, _, push, context ->
        val gate = CompletableDeferred<Unit>().also { api.meGate = it }
        val before = api.meReads.get()
        compose.runOnIdle { push.open(tapIntent(api, context)) }
        compose.waitUntil(10000) { api.meReads.get() > before }
        repeat(2) {
            val poll = CompletableDeferred<Unit>().also { api.activeReadGate = it }
            compose.waitUntil(10000) { api.waitingForActive }
            compose.waitForIdle()
            poll.complete(Unit)
            compose.waitUntil(10000) { !api.waitingForActive }
            compose.waitForIdle()
        }
        assertEquals("Polls must not restart the tap's /me", before + 1, api.meReads.get())
        assertNotNull(push.tap.value)
        gate.complete(Unit)
        waitText("Nová ponuka jazdy")
        compose.waitUntil(10000) { push.tap.value == null }
        assertEquals(1, api.calls.count { it == "GET offer" })
        assertTrue(api.calls.all { it.startsWith("GET") })
    }
    @Test fun deferredTapCannotBeAdoptedByANewerAuthenticatedEpoch() = checkEpochChange(false)
    @Test fun deferredTapCannotBeAdoptedByAnotherAccount() = checkEpochChange(true)

    @Test fun identicalIntentCannotBeReadmittedAfterAnEpochChange() = withPushWorkspace { api, auth, push, context ->
        val epoch = auth.state.value.epoch
        val original = tapIntent(api, context)
        val copy = Intent(original)
        val copyAfterLogin = Intent(original)
        val eventId = original.getStringExtra("eventId")
        val gate = CompletableDeferred<Unit>().also { api.meGate = it }
        val before = api.meReads.get()
        compose.runOnIdle {
            push.open(original)
            assertEquals(eventId, push.tap.value?.signal?.eventId.toString())
            assertEquals(epoch, push.tap.value?.epoch)
        }
        compose.waitUntil(10000) { api.meReads.get() > before }
        api.meGate = null
        api.identity = api.identity.copy(roles = setOf(Role.DRIVER, Role.CUSTOMER))
        runBlocking { auth.revalidate() }
        assertTrue(auth.state.value.epoch > epoch)
        gate.complete(Unit)
        compose.waitUntil(10000) { push.tap.value == null }
        waitText("Ste online")
        val after = api.meReads.get()
        compose.runOnIdle {
            assertEquals(eventId, copy.getStringExtra("eventId"))
            assertEquals(context.toString(), copy.getStringExtra("contextId"))
            push.open(copy)
            assertNull("The same notification must not be readmitted in E2", push.tap.value)
        }
        compose.waitForIdle()
        assertEquals(after, api.meReads.get())
        assertFalse(api.calls.contains("GET offer"))
        compose.runOnIdle { push.open(tapIntent(api, context)) }
        waitText("Nová ponuka jazdy")
        assertEquals(1, api.calls.count { it == "GET offer" })
        // Keep the old registration in this fixture to exercise the ledger independently of revocation.
        auth.revokeDevice = null
        runBlocking { auth.logout(); auth.login(api.identity.email, "test-only") }
        waitText("Ste online")
        val afterLogin = api.meReads.get()
        val offerReads = api.calls.count { it == "GET offer" }
        compose.runOnIdle {
            push.open(copyAfterLogin)
            assertNull(push.tap.value)
        }
        compose.waitForIdle()
        assertEquals(afterLogin, api.meReads.get())
        assertEquals(offerReads, api.calls.count { it == "GET offer" })
    }

    @Test fun tapFromThePreviousRideSectionStartsOneReadSequence() = withPushWorkspace { api, _, push, context ->
        api.phase = "ASSIGNED"
        waitText("Na ceste k zákazníkovi")
        compose.waitUntil(10000) { compose.onAllNodes(hasTestTag("arrival-confirmation") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        api.phase = ""
        // The tap arrives while the driver is still on the previous ride's page.
        waitText("Jazda už nie je aktívna")
        val me = CompletableDeferred<Unit>().also { api.meGate = it }
        val beforeMe = api.meReads.get()
        compose.runOnIdle { push.open(tapIntent(api, context)) }
        compose.waitUntil(10000) { api.meReads.get() > beforeMe }
        val profile = CompletableDeferred<Unit>().also { api.profileGate = it }
        try {
            val beforeProfile = api.profileReads.get()
            me.complete(Unit)
            compose.waitUntil(10000) { api.profileReads.get() > beforeProfile }
            compose.waitForIdle()
            assertEquals("One profile GET when selecting the offer from ACTIVE", beforeProfile + 1, api.profileReads.get())
            profile.complete(Unit)
            waitText("Nová ponuka jazdy")
            // Opening an offer before the position is confirmed re-reads its detail once after recovery (by design).
            assertEquals(1, api.calls.count { it == "GET offer" } - api.locationRecoveryReads.get())
            assertTrue(api.locationRecoveryReads.get() <= 1)
            assertTrue(api.calls.all { it.startsWith("GET") })
        } finally { profile.complete(Unit) }
    }

    @Test fun guidanceReturnsAfterTheBackgroundButNotAfterTheDriverStoppedIt() {
        val engine = eu.taxido.mobile.navigation.FakeDriverNavigationEngine()
        withPushWorkspace(engine) { api, _, _, _ ->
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
        withPushWorkspace(engine) { api, _, _, _ ->
            api.phase = "ASSIGNED"
            waitText("Na ceste k zákazníkovi")
            compose.waitUntil(20000) { engine.requests == 1 }
            Thread.sleep(12000); compose.waitForIdle()
            assertEquals(1, engine.requests)
        }
    }

    private fun checkEpochChange(switchAccount: Boolean) = withPushWorkspace { api, auth, push, context ->
        val epoch = auth.state.value.epoch
        val gate = CompletableDeferred<Unit>().also { api.meGate = it }
        val before = api.meReads.get()
        compose.runOnIdle { push.open(tapIntent(api, context)) }
        compose.waitUntil(10000) { api.meReads.get() > before }
        api.meGate = null
        api.identity = if (switchAccount) api.identity.copy(accountId = UUID.randomUUID())
            else api.identity.copy(roles = setOf(Role.DRIVER, Role.CUSTOMER))
        runBlocking { auth.revalidate() }
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        assertTrue(auth.state.value.epoch > epoch)
        gate.complete(Unit)
        compose.waitUntil(10000) { push.tap.value == null }
        compose.onNodeWithText("Nová ponuka jazdy").assertDoesNotExist()
        assertFalse(api.calls.contains("GET offer"))
        compose.runOnIdle { push.open(tapIntent(api, context)) }
        if (switchAccount) assertNull(push.tap.value) else waitText("Nová ponuka jazdy")
        assertTrue(api.calls.all { it.startsWith("GET") })
    }
    @Test fun supersededVerificationCannotOpenAnOfferAfterTheNewerTap() = withPushWorkspace { api, _, push, context ->
        val gate = CompletableDeferred<Unit>().also { api.meGate = it }
        val before = api.meReads.get()
        compose.runOnIdle { push.open(tapIntent(api, context)) }
        compose.waitUntil(10000) { api.meReads.get() > before }
        api.meGate = null
        compose.runOnIdle { push.open(tapIntent(api, context)) }
        waitText("Nová ponuka jazdy")
        compose.waitUntil(10000) { push.tap.value == null }
        gate.complete(Unit)
        compose.waitForIdle()
        assertEquals(before + 2, api.meReads.get())
        assertEquals(1, api.calls.count { it == "GET offer" })
        assertTrue(api.calls.all { it.startsWith("GET") })
    }
    @Test fun aRideDiscoveredWhileMeIsSuspendedWinsOverTheTap() = withPushWorkspace { api, _, push, context ->
        val gate = CompletableDeferred<Unit>().also { api.meGate = it }
        val before = api.meReads.get()
        compose.runOnIdle { push.open(tapIntent(api, context)) }
        compose.waitUntil(10000) { api.meReads.get() > before }
        api.phase = "ARRIVED"
        waitText("Čakáte na zákazníka")
        gate.complete(Unit)
        compose.waitUntil(10000) { push.tap.value == null }
        compose.onNodeWithText("Nová ponuka jazdy").assertDoesNotExist()
        compose.onNodeWithText("Začať jazdu").assertIsEnabled()
        assertTrue(api.calls.isEmpty())
    }
    @Test fun anUncertainPresenceCommandBlocksATapAlreadyBeingVerified() = withPushWorkspace { api, _, push, context ->
        val gate = CompletableDeferred<Unit>().also { api.meGate = it }
        val before = api.meReads.get()
        compose.runOnIdle { push.open(tapIntent(api, context)) }
        compose.waitUntil(10000) { api.meReads.get() > before }
        api.losePresence = true
        click("Prejsť offline")
        waitText("Overiť poslednú zmenu")
        gate.complete(Unit)
        compose.waitUntil(10000) { push.tap.value == null }
        compose.onNodeWithText("Nová ponuka jazdy").assertDoesNotExist()
        assertEquals(DriverOperation.PRESENCE, api.pending?.operation)
        assertEquals(listOf("PATCH presence"), api.calls.toList())
    }
    @Test fun unavailableAndExpiredOffersReturnToTheListAfterVerification() = withPushWorkspace { api, _, push, context ->
        for (status in listOf("EXPIRED", "REVOKED", "NOT_FOUND")) {
            api.offer = UUID.randomUUID()
            val gate = CompletableDeferred<Unit>().also { api.meGate = it }
            val before = api.meReads.get()
            val reads = api.calls.count { it == "GET offer" }
            compose.runOnIdle { push.open(tapIntent(api, context)) }
            compose.waitUntil(10000) { api.meReads.get() > before }
            api.closedOffer = status
            gate.complete(Unit)
            waitText(when (status) {
                "EXPIRED" -> "Čas na prijatie ponuky uplynul."
                "REVOKED" -> "Ponuka bola stiahnutá."
                else -> "Žiadne ponuky"
            })
            compose.onNodeWithText("Prijať jazdu").assertDoesNotExist()
            assertEquals(reads + 1, api.calls.count { it == "GET offer" })
        }
        assertTrue(api.calls.all { it.startsWith("GET") })
    }
    @Test fun failedMeDoesNotRouteAnOffer() = withPushWorkspace { api, auth, push, context ->
        val before = auth.state.value
        val reads = api.meReads.get()
        api.meFailure = Failure.NETWORK
        compose.runOnIdle { push.open(tapIntent(api, context)) }
        compose.waitUntil(10000) { api.meReads.get() > reads && push.tap.value == null }
        assertEquals(before, auth.state.value)
        compose.onNodeWithText("Ste online").assertIsDisplayed()
        compose.onNodeWithText("Nová ponuka jazdy").assertDoesNotExist()
        assertTrue(api.calls.isEmpty())
    }
    @Test fun failedActiveReadSettlesTheTapWithoutOpeningAnOffer() = withPushWorkspace { api, _, push, context ->
        val gate = CompletableDeferred<Unit>().also { api.activeReadGate = it }
        compose.waitUntil(10000) { api.waitingForActive }
        val before = api.meReads.get()
        compose.runOnIdle { push.open(tapIntent(api, context)) }
        assertNotNull(push.tap.value)
        api.activeReadFailure = Failure.NETWORK
        gate.complete(Unit)
        waitText("Obnoviť stav")
        compose.onNodeWithTag("driver-availability-action").assertTextEquals("Obnoviť stav").assertIsEnabled()
        compose.waitUntil(10000) { push.tap.value == null }
        assertEquals(before, api.meReads.get())
        assertTrue(api.calls.isEmpty())
    }
    @Test fun restoringTheSessionDoesNotRebindThePreviousTap() = withPushWorkspace { api, auth, push, context ->
        val epoch = auth.state.value.epoch
        val oldRead = CompletableDeferred<Unit>().also { api.meGate = it }
        val before = api.meReads.get()
        compose.runOnIdle { push.open(tapIntent(api, context)) }
        compose.waitUntil(10000) { api.meReads.get() > before }
        val restoreRead = CompletableDeferred<Unit>().also { api.meGate = it }
        val scope = CoroutineScope(Dispatchers.Default)
        val bootstrap = scope.launch { auth.bootstrap() }
        try {
            compose.waitUntil(10000) { auth.state.value.status == SessionStatus.REFRESHING && api.meReads.get() > before + 1 }
            assertTrue(auth.state.value.epoch > epoch)
            compose.runOnIdle { push.open(tapIntent(api, context)) }
            compose.waitUntil(10000) { push.tap.value == null }
            oldRead.complete(Unit)
            restoreRead.complete(Unit)
            runBlocking { bootstrap.join() }
            waitText("Ste online")
            assertTrue(api.calls.isEmpty())
            compose.runOnIdle { push.open(tapIntent(api, context)) }
            waitText("Nová ponuka jazdy")
            assertTrue(api.calls.all { it.startsWith("GET") })
        } finally {
            oldRead.complete(Unit); restoreRead.complete(Unit); scope.cancel()
        }
    }
    @Test fun syntheticNotificationTapsKeepEveryActiveRideControlAndDeferAnUnfinishedRead() {
        val api = ScriptedApi().apply { online = true; phase = "ASSIGNED" }
        val auth = AuthRepository(api, object : SessionStore {
            var value: StoredRefresh? = null
            override fun load() = value
            override fun save(value: StoredRefresh) { this.value = value }
            override fun clear() { value = null }
        })
        runBlocking { auth.login(api.identity.email, "test-only") }
        // Real push parsing/ownership, isolated encrypted storage; no receive/register/live Firebase.
        check(listOf(BuildConfig.PUSH_APPID, BuildConfig.PUSH_APIKEY, BuildConfig.PUSH_PROJECTID, BuildConfig.PUSH_SENDERID).any { it.isBlank() })
        val dir = File(compose.activity.cacheDir, "fix03-push-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(compose.activity) { override fun getNoBackupFilesDir() = dir }
        val pushStore = EncryptedPushStore(AndroidAtomicBlob(File(dir, "push.v1")), AndroidSecretKeyProvider("taxido.push.v1"))
        val binding = PushBinding(UUID.randomUUID(), api.account, UUID.randomUUID())
        pushStore.save(binding)
        val push = AndroidPush(context, auth, MobileHttpApi("http://127.0.0.1:1", true))
        val commands = DriverCommands(object : PendingCommandStore {
            var saved: PendingCommand? = null
            override fun load() = saved
            override fun save(value: PendingCommand) {
                check(value.operation == DriverOperation.COMPLETE) { "Only explicit completion is allowed in this test" }
                saved = value
            }
            override fun clear() { saved = null }
        })
        fun tap(contextId: UUID = binding.contextId!!): PushSignal {
            val signal = PushSignal(UUID.randomUUID(), api.offer, contextId, api.time.plusSeconds(300))
            compose.runOnIdle { push.open(Intent().setAction("${AndroidPush.TAP}:${signal.eventId}")
                .putExtra("eventId", signal.eventId.toString()).putExtra("offerId", signal.offerId.toString())
                .putExtra("contextId", signal.contextId.toString()).putExtra("expiresAt", signal.expiresAt.toString())) }
            return signal
        }
        var generation by mutableIntStateOf(0)
        val epoch = auth.state.value.epoch
        try {
            compose.setContent { key(generation) { DriverWorkspace(auth, api.identity, epoch, commands, push = push) } }
            for ((phase, heading, action) in listOf(Triple("ASSIGNED", "Na ceste k zákazníkovi", "Potvrdiť manuálny príchod"),
                Triple("ARRIVED", "Čakáte na zákazníka", "Začať jazdu"), Triple("IN_PROGRESS", "Prebieha jazda", "Dokončiť jazdu"))) {
                api.phase = phase
                compose.runOnIdle { generation++ }
                waitText(heading)
                compose.waitUntil(30000) { compose.onAllNodes(hasText(action) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                repeat(2) { tap(); compose.waitUntil(10000) { push.tap.value == null } }
                compose.onNodeWithText(heading).assertIsDisplayed()
                compose.onNodeWithText(action).assertIsEnabled()
                compose.onNodeWithText("Nová ponuka jazdy").assertDoesNotExist()
                // Back cannot expose the tapped offer; the same active booking still wins.
                compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
                compose.onNodeWithText(heading).assertIsDisplayed()
            }
            val contextId = requireNotNull(binding.contextId)
            val admitted = tapIntent(api, contextId)
            val expires = Instant.now().minusSeconds(480)
            val pruned = tapIntent(api, contextId).putExtra("expiresAt", expires.toString())
            compose.runOnIdle {
                assertEquals(ADMITTED, push.open(Intent(admitted)))
                assertNotNull(push.tap.value)
            }
            compose.waitUntil(10000) { push.tap.value == null }
            compose.runOnIdle { assertEquals(ADMITTED, push.open(Intent(pruned))) }
            compose.waitUntil(10000) { push.tap.value == null }
            val pruneAt = expires.plusSeconds(600)
            val future = PushSignal(UUID.randomUUID(), api.offer, contextId, pruneAt.plusSeconds(20))
            compose.runOnIdle {
                // Exercise the real persisted file at an injected time without changing Android's clock.
                val reopened = PushOpenInbox(AndroidAtomicBlob(File(dir, "push-open.v1")))
                assertEquals(ADMITTED, reopened.admit(future, pruneAt))
            }
            compose.activityRule.scenario.recreate()
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent { key(generation) { DriverWorkspace(auth, api.identity, epoch, commands, push = push) } }
            }
            waitText("Prebieha jazda")
            compose.runOnIdle {
                assertEquals(DUPLICATE, push.open(Intent(admitted)))
                assertEquals(OUTSIDE_WINDOW, push.open(Intent(pruned)))
                assertNull(push.tap.value)
            }
            tap(); compose.waitUntil(10000) { push.tap.value == null }
            compose.onNodeWithText("Dokončiť jazdu").assertIsEnabled()
            api.activeReadGate = CompletableDeferred()
            compose.waitUntil(15000) { api.waitingForActive }
            tap(); compose.waitUntil(10000) { push.tap.value == null }
            compose.onNodeWithText("Prebieha jazda").assertIsDisplayed()
            api.activeReadGate!!.complete(Unit)
            compose.waitUntil(10000) { !api.waitingForActive }
            api.activeReadGate = CompletableDeferred()
            compose.runOnIdle {
                // A remount alone keeps the shift's still-valid read. Replace that owner so the new screen starts cold.
                (compose.activity.application as eu.taxido.mobile.app.TaxidoApplication).driverShift(
                    eu.taxido.mobile.feature.driver.DriverRepository(auth, api.identity, epoch + 1, android.os.SystemClock::elapsedRealtimeNanos))
                generation++
            }
            compose.waitUntil(10000) { api.waitingForActive }
            val deferredTap = tap()
            compose.waitForIdle(); assertEquals(deferredTap, push.tap.value?.signal)
            compose.onNodeWithText("Nová ponuka jazdy").assertDoesNotExist()
            api.activeReadGate!!.complete(Unit)
            waitText("Prebieha jazda"); compose.waitUntil(10000) { push.tap.value == null }
            compose.onNodeWithText("Dokončiť jazdu").assertIsEnabled()
            assertTrue(api.calls.none { it.startsWith("POST") || it.startsWith("PATCH") })
            tap(UUID.randomUUID()); assertNull(push.tap.value)
            compose.confirmCompletion(); waitText("Jazda dokončená")
            // Historical notification after completion is read through the repository, never accepted.
            for (closed in listOf("EXPIRED", "REVOKED")) {
                api.closedOffer = closed
                val reads = api.calls.count { it == "GET offer" }
                tap(); waitText("Žiadne ponuky")
                compose.waitUntil(10000) { api.calls.count { it == "GET offer" } > reads && push.tap.value == null }
                compose.onNodeWithText("Prijať jazdu").assertDoesNotExist()
            }
            // A closed offer never reopens; the next one has its own identity.
            api.offer = UUID.randomUUID(); api.closedOffer = null; api.phase = ""
            tap(); waitText("Nová ponuka jazdy")
            // Accepting waits for a fresh position confirmed after the finished ride.
            compose.waitUntil(15_000) { compose.onAllNodes(hasText("Prijať jazdu") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            repeat(2) { tap(); compose.waitUntil(10000) { push.tap.value == null } }
            click("Späť na ponuky"); waitText("Žiadne ponuky")
            assertEquals(1, api.calls.count { it == "POST complete" })
            assertTrue(api.calls.none { it == "POST accept" || it == "POST decline" || it.startsWith("PATCH") })
            pushStore.save(PushBinding(binding.installationId))
            runBlocking { auth.logout() }
            tap(); assertNull(push.tap.value)
        } finally {
            auth.revokeDevice = null
            api.activeReadGate?.complete(Unit)
            // Dispose workspace jobs before deleting fixture storage; the rule owns Activity closure.
            compose.activityRule.scenario.onActivity { it.setContent {} }
            compose.waitForIdle()
            dir.listFiles()?.forEach { it.delete() }; dir.delete()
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
        @Volatile var activeReadGate: CompletableDeferred<Unit>? = null
        @Volatile var waitingForActive=false
        @Volatile var activeReadFailure: Failure? = null
        @Volatile var closedOffer: String? = null
        @Volatile var meGate: CompletableDeferred<Unit>? = null
        @Volatile var meFailure: Failure? = null
        @Volatile var losePresence = false
        @Volatile var presenceGate: CompletableDeferred<Unit>? = null
        @Volatile var earningsSummary: String? = null
        @Volatile var completionPaymentStatus: String? = null
        @Volatile var pending: PendingCommand? = null
        val meReads = AtomicInteger()
        val profileReads = AtomicInteger()
        val locationRecoveryReads = AtomicInteger()
        @Volatile var profileGate: CompletableDeferred<Unit>? = null
        @Volatile var declineGate: CompletableDeferred<Unit>? = null
        fun tokens()=Tokens("a".repeat(43),time.plusSeconds(900),"r".repeat(43),time.plusSeconds(86400))
        override suspend fun login(email:String,password:String,epoch:Long)=tokens()
        override suspend fun refresh(token:String,epoch:Long)=tokens()
        override suspend fun me(access:String,epoch:Long): Identity {
            val gate = meGate
            meReads.incrementAndGet()
            gate?.await()
            meFailure?.let { throw AuthException(it) }
            return identity
        }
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
            activeReadGate?.let { waitingForActive=true;try { it.await() } finally { waitingForActive=false } }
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
                if (losePresence) throw AuthException(Failure.NETWORK)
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
                    profileGate?.await()
                    val active = activeBooking() ?: "null"
                    """{"profile":${profile()},"activeVehicle":${car()},"activeBooking":$active}"""
                }
                path.endsWith("/me") -> {
                    profileReads.incrementAndGet()
                    profileGate?.await()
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
                    if (Throwable().stackTrace.any { "recoverOfferLocation" in it.className + it.methodName }) locationRecoveryReads.incrementAndGet()
                    offerDetailBody()
                }
                path.endsWith("/driver-registration") ->
                    """{"email":"driver@example.test","firstName":"Test","lastName":"Driver","phone":"+421900000000","termsAccepted":true,"files":{},"completed":true}"""
                else -> error("Unexpected test read")
            }
        }
    }
}
