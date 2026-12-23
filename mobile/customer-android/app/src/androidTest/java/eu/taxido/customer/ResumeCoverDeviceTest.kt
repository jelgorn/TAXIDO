package eu.taxido.customer

import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.app.*
import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.model.*
import eu.taxido.customer.core.ui.LocalContentShown
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** What an owner's screen exposes while the shell covers it. Synthetic content only. */
class ResumeCoverDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val identity = Identity(java.util.UUID.fromString("23e4567e-e89b-12d3-a456-426614174000"), "synthetic@example.test", setOf(Role.CUSTOMER))
    private fun signedIn(epoch: Long = 10) = SessionState(SessionStatus.AUTHENTICATED, identity, epoch)
    private val session = mutableStateOf(signedIn())
    private val away = mutableStateOf(false)
    private val shell = CustomerShellViewModel()
    private val field = FocusRequester()
    private lateinit var back: OnBackPressedDispatcher
    private lateinit var content: Lifecycle
    private var composed = 0
    private var disposed = 0
    private var clicks = 0
    private var contentBacks = 0
    private var hostBacks = 0
    private var focused = false
    private var shown = true
    private var typed = ""
    private lateinit var native: TextView

    private val coveredStates = listOf(
        "away" to { away.value = true },
        "revalidating" to { session.value = SessionState(SessionStatus.REVALIDATING, epoch = 10) },
        "refreshing" to { session.value = SessionState(SessionStatus.REFRESHING, epoch = 10) },
        "unavailable" to { session.value = SessionState(SessionStatus.UNAVAILABLE, epoch = 10) },
    )

    private fun uncover() = compose.runOnIdle { session.value = signedIn(); away.value = false }

    private fun open() {
        compose.setContent {
            val dispatcher = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            SideEffect { back = dispatcher }
            BackHandler { hostBacks++ }
            val navigation by shell.navigation.collectAsState()
            TaxidoDesignTheme {
                CustomerAppShell(session.value, navigation, shell,
                    {}, {}, {}, home = {}, route = {}, account = {}, away = away.value, profile = { Secret() })
            }
        }
        compose.runOnIdle { shell.open(CustomerDestination.PROFILE) }
        compose.waitForIdle()
    }

    @Composable private fun Secret() {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val visible = LocalContentShown.current
        SideEffect { content = lifecycle; shown = visible }
        DisposableEffect(Unit) { composed++; onDispose { disposed++ } }
        BackHandler { contentBacks++ }
        var entry by remember { mutableStateOf("") }
        SideEffect { typed = entry }
        Column(Modifier.fillMaxSize().background(Color.Red)) {
            Button({ clicks++ }, Modifier.testTag("secret-action")) { Text("Súkromná akcia") }
            OutlinedTextField(entry, { entry = it }, Modifier.testTag("secret-field").focusRequester(field).onFocusChanged { focused = it.isFocused })
            AndroidView({ TextView(it).apply { text = "Súkromný natívny text"; native = this } }, Modifier.fillMaxWidth().height(48.dp))
        }
    }

    /** A hosted view (the map) is hit by the view system on its own, so it must not have a place on screen at all. */
    private fun nativeOnScreen() = compose.runOnIdle { native.isAttachedToWindow && native.getGlobalVisibleRect(android.graphics.Rect()) }

    private fun redPixels(): Int {
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        var count = 0
        for (x in 0 until pixels.width step 8) for (y in 0 until pixels.height step 8) if (pixels[x, y] == Color.Red) count++
        return count
    }

    /** The tree an accessibility service reads, including hosted Android views. */
    private fun accessibilityTexts(): List<String> {
        val texts = mutableListOf<String>()
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null) return
            node.text?.let { texts += it.toString() }
            node.contentDescription?.let { texts += it.toString() }
            for (index in 0 until node.childCount) visit(node.getChild(index))
        }
        InstrumentationRegistry.getInstrumentation().uiAutomation.apply { waitForIdle(300, 5_000); visit(rootInActiveWindow) }
        return texts
    }

    @Test fun coveredScreenIsNeitherDrawnNorExposedNorReachableAndStaysComposed() {
        open()
        assertTrue("content is drawn before the check", redPixels() > 0)
        assertTrue(nativeOnScreen())
        assertTrue(accessibilityTexts().containsAll(listOf("Súkromná akcia", "Súkromný natívny text")))
        val button = compose.onNodeWithTag("secret-action").fetchSemanticsNode().boundsInRoot.center
        compose.onNodeWithTag("secret-field").performClick().performTextInput("adresa")
        compose.runOnIdle { assertTrue(focused); assertEquals("adresa", typed) }

        for ((name, cover) in coveredStates) {
            compose.runOnIdle { cover() }
            compose.waitForIdle()
            assertEquals("$name draws content", 0, redPixels())
            assertFalse("$name keeps the native view on screen", nativeOnScreen())
            for (tag in listOf("secret-action", "secret-field", "customer-section-content")) {
                compose.onNodeWithTag(tag).assertDoesNotExist()
            }
            compose.onNodeWithText("Súkromná akcia").assertDoesNotExist()
            compose.onNodeWithText("adresa", substring = true).assertDoesNotExist()
            val exposed = accessibilityTexts()
            assertTrue("$name exposes $exposed", exposed.none { it.startsWith("Súkromn") || it == "adresa" })
            // Touch at the old place of the action, a programmatic focus request and hardware keys all miss it.
            val before = clicks
            compose.onRoot().performTouchInput { click(Offset(button.x, button.y)) }
            compose.runOnIdle { assertEquals("$name touch", before, clicks) }
            compose.runOnIdle { runCatching { field.requestFocus() } }
            compose.runOnIdle { assertFalse("$name focus", focused); assertFalse("$name shown", shown) }
            @OptIn(ExperimentalTestApi::class)
            compose.onRoot().performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Tab); pressKey(androidx.compose.ui.input.key.Key.Enter) }
            compose.runOnIdle { assertEquals("$name keys", before, clicks); assertFalse(focused) }
            // A paused activity receives no Back from the system; the check is what must keep it from the screen.
            if (name != "away") compose.runOnIdle { back.onBackPressed() }
            compose.runOnIdle {
                assertEquals("$name back reached the screen", 0, contentBacks)
                assertEquals("$name back moved the shell", CustomerDestination.PROFILE, shell.navigation.value.destination)
                assertEquals(if (name == "away") Lifecycle.State.STARTED else Lifecycle.State.CREATED, content.currentState)
                assertEquals("$name removed the screen", 0, disposed)
            }

            uncover()
            compose.waitForIdle()
            compose.runOnIdle { assertEquals(Lifecycle.State.RESUMED, content.currentState); assertTrue(shown); assertEquals("adresa", typed) }
            compose.onNodeWithTag("secret-action").assertIsDisplayed()
            assertTrue("$name stays hidden after the check", redPixels() > 0)
            assertTrue("$name native view did not return", nativeOnScreen())
        }
        compose.runOnIdle { assertEquals(1, composed); assertEquals(0, disposed); assertTrue("host back was reachable while covered", hostBacks > 0) }
        compose.onNodeWithTag("secret-action").performClick()
        compose.runOnIdle { back.onBackPressed() }
        compose.runOnIdle { assertEquals(1, contentBacks) }
    }

    @Test fun anotherOwnerOrLostAccessDropsTheCoveredScreen() {
        open()
        compose.onNodeWithTag("secret-field").performTextInput("adresa")
        // The check can find another account: a new epoch must not inherit anything from the covered screen.
        compose.runOnIdle { session.value = SessionState(SessionStatus.REVALIDATING, epoch = 10) }
        compose.runOnIdle { session.value = signedIn(epoch = 11) }
        compose.runOnIdle { shell.open(CustomerDestination.PROFILE) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, disposed); assertEquals(2, composed); assertEquals("", typed) }
        for (status in listOf(SessionStatus.SESSION_EXPIRED, SessionStatus.ROTATION_UNCERTAIN, SessionStatus.LOGGING_OUT,
            SessionStatus.LOGOUT_UNCONFIRMED, SessionStatus.ROLE_DENIED, SessionStatus.ANONYMOUS)) {
            compose.runOnIdle { session.value = signedIn(epoch = 11) }
            compose.runOnIdle { shell.open(CustomerDestination.PROFILE) }
            compose.waitForIdle()
            compose.runOnIdle { assertEquals(composed - 1, disposed); session.value = SessionState(status, epoch = 12) }
            compose.waitForIdle()
            compose.runOnIdle { assertEquals("$status keeps the screen", composed, disposed) }
        }
    }
}
