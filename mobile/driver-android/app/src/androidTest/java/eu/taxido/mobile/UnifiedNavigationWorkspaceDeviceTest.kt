package eu.taxido.mobile

import android.Manifest
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.ParcelFileDescriptor
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.MainActivity
import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.security.SessionStore
import eu.taxido.mobile.core.security.StoredRefresh
import eu.taxido.mobile.core.navigation.NavigationStatus
import eu.taxido.mobile.core.ui.DriverText
import eu.taxido.mobile.core.ui.TaxidoTheme
import eu.taxido.mobile.feature.driver.DriverWorkspace
import eu.taxido.mobile.feature.offers.DriverCommands
import eu.taxido.mobile.feature.offers.PendingCommand
import eu.taxido.mobile.feature.offers.PendingCommandStore
import eu.taxido.mobile.navigation.FakeDriverNavigationEngine
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class UnifiedNavigationWorkspaceDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun explicitPickupAndJourneyStartShareWorkspaceAndPauseReleasesThePlan() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (permission in listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) {
            instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, permission)
        }
        val api = DriverWorkspaceDeviceTest.ScriptedApi().apply {
            online = true
            phase = "ASSIGNED"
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
        val engine = FakeDriverNavigationEngine()
        fun showWorkspace() {
            compose.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    TaxidoTheme {
                        DriverWorkspace(auth, api.identity, epoch, commands, engine, push = null) { modifier ->
                            DriverText("Syntetický navigačný viewport", modifier = modifier)
                        }
                    }
                }
            }
        }
        fun tap(label: String, scroll: Boolean = true) {
            val control = hasText(label) and hasClickAction() and isEnabled()
            compose.waitUntil(20_000) { compose.onAllNodes(control).fetchSemanticsNodes().isNotEmpty() }
            val node = compose.onNode(control)
            if (scroll) node.performScrollTo()
            node.performClick()
        }
        fun expect(label: String) {
            compose.waitUntil(20_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        }
        showWorkspace()
        expect("Na ceste k zákazníkovi")
        assertEquals(0, engine.requests)
        compose.runOnIdle { engine.initResult = NavigationStatus.PAUSED }
        tap("Navigovať k zákazníkovi")
        expect("Navigácia je pozastavená")
        assertEquals(0, engine.requests)
        compose.onNodeWithTag("arrival-confirmation").reveal().assertIsEnabled()

        compose.runOnIdle { engine.initResult = NavigationStatus.READY }
        val readsBeforeStart = api.profileReads.get()
        tap("Navigovať k zákazníkovi")
        expect("Navigácia prebieha")
        assertTrue(api.profileReads.get() > readsBeforeStart)
        assertEquals(listOf("PICKUP"), engine.plan?.stops?.map { it.kind })
        compose.onAllNodesWithTag("navigation-viewport").assertCountEquals(1)
        val late = requireNotNull(engine.arrival)
        compose.runOnIdle { late(0) }
        expect("Navigačná zastávka dosiahnutá")
        assertTrue(api.calls.none { it.startsWith("POST") })

        api.phase = "ARRIVED"
        expect("Čakáte na zákazníka")
        compose.onNodeWithTag("navigation-viewport").assertDoesNotExist()
        assertNull(engine.plan)
        assertEquals(1, engine.requests)
        compose.confirmStart()
        expect("Prebieha jazda")
        assertEquals(1, engine.requests)

        tap("Navigovať do cieľa")
        expect("Navigácia prebieha")
        assertEquals(listOf("DROPOFF"), engine.plan?.stops?.map { it.kind })
        expect("Dokončiť jazdu")
        compose.onNodeWithText("Dokončiť jazdu").assertIsDisplayed()
        compose.onNodeWithText("GPS služba je zastavená.", substring = true).assertDoesNotExist()
        if (InstrumentationRegistry.getArguments().getString("captureUnifiedNavigation05") == "true") {
            File(instrumentation.targetContext.noBackupFilesDir, "driver-navigation-05-active.png").outputStream().use {
                compose.onNodeWithTag("driver-screen").captureToImage().asAndroidBitmap()
                    .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        compose.runOnIdle { late(0) }
        expect("Navigácia prebieha")
        assertEquals(listOf("POST start"), api.calls.filter { it.startsWith("POST") })

        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertNull(engine.plan)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        expect("Navigovať do cieľa")
        assertEquals(2, engine.requests)
        compose.onNodeWithTag("navigation-viewport").assertDoesNotExist()

        compose.activityRule.scenario.recreate()
        showWorkspace()
        expect("Navigovať do cieľa")
        assertNull(engine.plan)
        assertEquals(2, engine.requests)

        fun shell(command: String) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
                .use { it.readBytes() }
        }
        tap("Navigovať do cieľa")
        expect("Navigácia prebieha")
        try {
            shell("input keyevent KEYCODE_SLEEP")
            compose.waitUntil(10_000) { engine.plan == null }
        } finally {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
        }
        expect("Navigovať do cieľa")
        assertEquals(3, engine.requests)
        compose.onNodeWithTag("navigation-viewport").assertDoesNotExist()

        tap("Navigovať do cieľa")
        expect("Navigácia prebieha")
        compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        try {
            compose.waitUntil(10_000) {
                compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && engine.plan == null
            }
            showWorkspace()
            expect("Navigovať do cieľa")
            assertEquals(4, engine.requests)
            compose.onNodeWithTag("navigation-viewport").assertDoesNotExist()
        } finally {
            compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        }
    }
}
