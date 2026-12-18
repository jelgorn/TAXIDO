package eu.taxido.mobile

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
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
    private fun withPushWorkspace(test: (ScriptedApi, AuthRepository, AndroidPush, UUID) -> Unit) {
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
                    DriverWorkspace(auth, requireNotNull(session.identity), session.epoch, commands, push = push)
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
        click("Ponuky jázd")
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
        compose.waitUntil(10000) { compose.onAllNodes(hasText("Potvrdiť príchod") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        api.phase = ""
        waitText("Ste online")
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
            assertEquals(1, api.calls.count { it == "GET offer" })
            assertTrue(api.calls.all { it.startsWith("GET") })
        } finally { profile.complete(Unit) }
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
        waitText("Ste na mieste")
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
        waitText("Overiť pôvodný príkaz")
        gate.complete(Unit)
        compose.waitUntil(10000) { push.tap.value == null }
        compose.onNodeWithText("Nová ponuka jazdy").assertDoesNotExist()
        assertEquals(DriverOperation.PRESENCE, api.pending?.operation)
        assertEquals(listOf("PATCH presence"), api.calls.toList())
    }
    @Test fun unavailableAndExpiredOffersReturnToTheListAfterVerification() = withPushWorkspace { api, _, push, context ->
        for (status in listOf("EXPIRED", "NOT_FOUND")) {
            val gate = CompletableDeferred<Unit>().also { api.meGate = it }
            val before = api.meReads.get()
            val reads = api.calls.count { it == "GET offer" }
            compose.runOnIdle { push.open(tapIntent(api, context)) }
            compose.waitUntil(10000) { api.meReads.get() > before }
            api.closedOffer = status
            gate.complete(Unit)
            waitText(if (status == "NOT_FOUND") "Požadovaný záznam nie je dostupný." else "Žiadne ponuky")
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
        waitText("Obnoviť pripojenie")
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
            for ((phase, heading, action) in listOf(Triple("ASSIGNED", "Na ceste k zákazníkovi", "Potvrdiť príchod"),
                Triple("ARRIVED", "Ste na mieste", "Začať jazdu"), Triple("IN_PROGRESS", "Prebieha jazda", "Dokončiť jazdu"))) {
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
            compose.runOnIdle { generation++ }
            compose.waitUntil(10000) { api.waitingForActive }
            val deferredTap = tap()
            compose.waitForIdle(); assertEquals(deferredTap, push.tap.value?.signal)
            compose.onNodeWithText("Nová ponuka jazdy").assertDoesNotExist()
            api.activeReadGate!!.complete(Unit)
            waitText("Prebieha jazda"); compose.waitUntil(10000) { push.tap.value == null }
            compose.onNodeWithText("Dokončiť jazdu").assertIsEnabled()
            assertTrue(api.calls.none { it.startsWith("POST") || it.startsWith("PATCH") })
            tap(UUID.randomUUID()); assertNull(push.tap.value)
            confirm("Dokončiť jazdu", "Dokončiť jazdu?", "Potvrdiť dokončenie"); waitText("Jazda dokončená")
            // Historical notification after completion is read through the repository, never accepted.
            for (closed in listOf("EXPIRED", "REVOKED")) {
                api.closedOffer = closed
                val reads = api.calls.count { it == "GET offer" }
                tap(); waitText("Žiadne ponuky")
                compose.waitUntil(10000) { api.calls.count { it == "GET offer" } > reads && push.tap.value == null }
                compose.onNodeWithText("Prijať jazdu").assertDoesNotExist()
            }
            api.closedOffer = null; api.phase = ""
            tap(); waitText("Nová ponuka jazdy")
            compose.onNodeWithText("Prijať jazdu").assertIsEnabled()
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
        val api=ScriptedApi().apply { online = true; arrivalOutcome = "INSIDE_ZONE" }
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
        click("Ponuky jázd");waitText("Žiadne ponuky")
        api.offerVisible=true;click("Otvoriť ponuku");waitText("Nová ponuka jazdy")
        click("Späť na ponuky");click("Otvoriť ponuku");waitText("Nová ponuka jazdy")
        assertTrue(api.calls.none { it == "POST accept" || it == "POST decline" })
        confirm("Prijať jazdu","Prijať jazdu?");waitText("Na ceste k zákazníkovi")
        compose.confirmArrival();waitText("Ste na mieste")
        assertEquals(listOf("""{"mode":"STANDARD"}"""),api.arrivalBodies)
        confirm("Začať jazdu","Začať jazdu?");waitText("Prebieha jazda")
        confirm("Dokončiť jazdu","Dokončiť jazdu?","Potvrdiť dokončenie");waitText("Jazda dokončená")
        assertEquals("COMPLETED",api.phase);assertEquals(1,api.calls.count {it=="POST complete"})
        click("Späť na mapu");waitText("Ste online")
        runBlocking {auth.logout()}
    }
    @Test fun actualWorkspaceKeepsConfirmationsAndServerDrivenLifecycleIncludingUncertainReplay() {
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
        confirm("Prijať jazdu","Prijať jazdu?");waitText("Na ceste k zákazníkovi")
        assertEquals(1,api.calls.count {it=="POST accept"})
        // Replace the host composition: a new real ViewModel restores through the same repository/store.
        compose.runOnIdle {generation++};waitText("Na ceste k zákazníkovi")
        compose.confirmArrival();waitText("Ste na mieste")
        assertEquals("ARRIVED",api.phase)
        assertEquals(listOf("""{"mode":"MANUAL"}"""),api.arrivalBodies)
        confirm("Začať jazdu","Začať jazdu?");waitText("Prebieha jazda")
        assertEquals("IN_PROGRESS",api.phase)
        api.loseComplete=true
        confirm("Dokončiť jazdu","Dokončiť jazdu?","Potvrdiť dokončenie")
        waitText("Overiť pôvodný príkaz")
        assertEquals(DriverOperation.COMPLETE,saved!!.operation)
        assertEquals(1,api.calls.count {it=="POST complete"})
        compose.runOnIdle {generation++};waitText("Overiť pôvodný príkaz")
        assertEquals(1,api.calls.count {it=="POST complete"})
        click("Overiť pôvodný príkaz");waitText("Výsledok posledného príkazu zatiaľ nevieme potvrdiť.")
        compose.onNodeWithText("Zopakovať pôvodný príkaz").performScrollTo().performClick()
        compose.onNodeWithText("Áno, zopakovať pôvodný príkaz").performScrollTo().performClick()
        waitText("Potvrdený výsledok")
        assertNull(saved);assertEquals(2,api.calls.count {it=="POST complete"})
        compose.onNodeWithText("Zobraziť aktívnu jazdu").performScrollTo().performClick()
        waitText("Ste online") // The recreated navigation had no current ride identity; no invented receipt screen.
        assertEquals(1,api.calls.count {it=="POST arrive"});assertEquals(1,api.calls.count {it=="POST start"})
        runBlocking {auth.logout()};assertEquals(SessionStatus.ANONYMOUS,auth.state.value.status)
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
        @Volatile var pending: PendingCommand? = null
        val meReads = AtomicInteger()
        val profileReads = AtomicInteger()
        @Volatile var profileGate: CompletableDeferred<Unit>? = null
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
        override suspend fun request(method:String,path:String,body:String?,access:String,epoch:Long,query:OfferQuery?):String {
            val op=path.substringAfterLast('/')
            if(method!="GET") calls.add("$method $op")
            if(method=="PATCH") {
                if (losePresence) throw AuthException(Failure.NETWORK)
                online=body!!.contains("true");return profile()
            }
            if(method=="POST") return when(op) {
                "accept" -> {phase="ASSIGNED";"""{"bookingId":"$booking","acceptedOfferId":"$offer","status":"ASSIGNED","driverId":"$driver","vehicleId":"$vehicle","confirmedAt":"$time"}"""}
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
                path.endsWith("/bookings/history/$booking") || path.endsWith("/earnings/sandbox/$booking") ->
                    throw AuthException(Failure.NOT_FOUND)
                path.endsWith("/offers") -> """{"items":[${if(offerVisible) offered() else ""}],"page":0,"size":20,"hasNext":false}"""
                path.endsWith("/$offer") -> {
                    calls.add("GET offer")
                    val closed = closedOffer
                    if (closed == "NOT_FOUND") throw AuthException(Failure.NOT_FOUND)
                    if (closed == null) offered() else offered()
                        .replace(Regex("\"status\":\"(ACCEPTED|OFFERED)\""), "\"status\":\"$closed\"")
                        .replace(Regex("\"effectiveStatus\":\"(ACCEPTED|OFFERED)\""), "\"effectiveStatus\":\"$closed\"")
                        .replace("\"actionable\":true", "\"actionable\":false")
                        .replace("\"respondedAt\":\"$time\"", "\"respondedAt\":null")
                        .replace("\"reasonCode\":null", "\"reasonCode\":\"${if(closed == "EXPIRED") "OFFER_TTL_ELAPSED" else "BOOKING_NOT_READY"}\"")
                }
                else -> error("Unexpected test read")
            }
        }
    }
}
