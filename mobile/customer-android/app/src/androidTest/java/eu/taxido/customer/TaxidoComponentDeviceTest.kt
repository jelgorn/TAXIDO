package eu.taxido.customer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.ui.design.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Synthetic ComponentActivity host only. No MainActivity, repository, GPS or provider. */
class TaxidoComponentDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun keyboardFocusActivationAndBlockedStates() {
        val requester = FocusRequester()
        lateinit var inputMode: InputModeManager
        var count = 0
        var busy by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        compose.setContent { inputMode = LocalInputModeManager.current
            TaxidoDesignTheme { TaxidoSurface {
            TaxidoButton("Pokračovať", { count++ }, Modifier.focusRequester(requester).testTag("action"), loading = busy, enabled = enabled, loadingLabel = "Načítavame ceny…")
        } } }
        compose.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard); requester.requestFocus() }
        compose.onNodeWithText("Pokračovať").assertIsFocused().performKeyInput { pressKey(Key.Enter); pressKey(Key.Spacebar) }
        val idle = compose.onNodeWithTag("action").fetchSemanticsNode().size
        compose.runOnIdle { assertEquals(2, count); busy = true }
        // One natural text replaces the label and the button keeps its size.
        compose.onNodeWithText("Pokračovať").assertDoesNotExist()
        assertEquals(idle, compose.onNodeWithTag("action").fetchSemanticsNode().size)
        compose.onNodeWithText("Načítavame ceny…").assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Načítava sa"))
            .performTouchInput { click() }
        compose.runOnIdle { assertEquals(2, count); busy = false; enabled = false }
        compose.onNodeWithText("Pokračovať").assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { assertEquals(2, count) }
    }

    @Test fun allVariantsHaveMinimumTargetsAndNativeButtonSemantics() {
        var variant by mutableStateOf(TaxidoButtonVariant.PRIMARY)
        var count = 0
        compose.setContent { TaxidoDesignTheme { TaxidoSurface {
            TaxidoButton("Žltučký kôň", { count++ }, variant = variant)
        } } }
        for (value in TaxidoButtonVariant.entries) {
            compose.runOnIdle { variant = value }
            val node = compose.onNodeWithText("Žltučký kôň").assertHasClickAction()
            node.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        }
        compose.runOnIdle { assertEquals(4, count) }
    }

    @Test fun screenshotsLightDarkFontAndInteractionStates() {
        var dark by mutableStateOf(false)
        var scale by mutableFloatStateOf(1f)
        var state by mutableStateOf("default")
        val requester = FocusRequester()
        lateinit var inputMode: InputModeManager
        compose.setContent {
            inputMode = LocalInputModeManager.current
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                TaxidoDesignTheme(dark) {
                    TaxidoSurface(Modifier.fillMaxSize()) {
                        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.lg)) {
                            Text("TAXIDO · DS-01", style = TaxidoType.stepHeading)
                            Text("Izolovaný komponent · " + (if (dark) "dark" else "light") + " · " + state, style = TaxidoType.supporting)
                            Text("Ľúbivé písmo · Ä Č Ď Ĺ Ľ Ň Ô Ŕ Š Ť Ž", style = TaxidoType.body)
                            Text("26,50 €", style = TaxidoType.price)
                            TaxidoButton(if (state == "disabled") "Nedostupné" else "Pokračovať", {},
                                Modifier.focusRequester(requester), enabled = state != "disabled", loading = state == "loading")
                        }
                    }
                }
            }
        }
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val width = (context.resources.displayMetrics.widthPixels / context.resources.displayMetrics.density).toInt()
        assertTrue("Expected 360/384 dp physical viewport", width in 359..361 || width in 383..385)
        for (theme in listOf(false, true)) for (font in listOf(1f, 2f)) for (next in listOf("default", "focus", "loading", "disabled")) {
            compose.runOnIdle { dark = theme; scale = font; state = next }
            if (next == "focus") {
                compose.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard); requester.requestFocus() }
                compose.onNodeWithText("Pokračovať").assertIsFocused()
            }
            compose.onNodeWithText(if (next == "disabled") "Nedostupné" else if (next == "loading") "Pokračovať" else "Pokračovať")
                .performScrollTo().assertIsDisplayed()
            compose.waitForIdle()
            val name = "ds01-" + (if (theme) "dark" else "light") + "-$width-" + (font * 100).toInt() + "-$next.png"
            java.io.File(context.noBackupFilesDir, name).outputStream().use {
                compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }
}
