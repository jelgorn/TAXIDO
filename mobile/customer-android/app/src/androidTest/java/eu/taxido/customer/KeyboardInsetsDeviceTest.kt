package eu.taxido.customer

import android.view.View
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.places.PlaceSearchState
import eu.taxido.customer.feature.route.*
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Real system IME, synthetic fields, no API/provider or production credentials. */
class KeyboardInsetsDeviceTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var view: View

    private fun imeBottom() = ViewCompat.getRootWindowInsets(view)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
    private fun visibleAboveIme(tag: String) {
        compose.waitUntil(5_000) { imeBottom() > 0 }
        try {
            compose.waitUntil(5_000) {
                val bounds = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
                val frame = android.graphics.Rect(); view.getWindowVisibleDisplayFrame(frame)
                val location = IntArray(2); view.getLocationOnScreen(location)
                // API 29 may pan the window: compare field and visible viewport in screen coordinates.
                bounds.top + location[1] >= frame.top - 1 && bounds.bottom + location[1] <= frame.bottom + 1
            }
        } catch (failure: ComposeTimeoutException) {
            val frame = android.graphics.Rect(); view.getWindowVisibleDisplayFrame(frame)
            val location = IntArray(2); view.getLocationOnScreen(location)
            throw AssertionError("$tag unclipped=${compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()} frame=$frame location=${location.toList()} density=${view.resources.displayMetrics.density} ime=${imeBottom()}", failure)
        }
    }

    private fun entirelyAboveIme(node: SemanticsNodeInteraction) {
        compose.waitUntil(5_000) {
            val bounds = node.getUnclippedBoundsInRoot()
            val frame = android.graphics.Rect(); view.getWindowVisibleDisplayFrame(frame)
            val location = IntArray(2); view.getLocationOnScreen(location)
            val density = view.resources.displayMetrics.density
            imeBottom() > 0 && bounds.top.value * density + location[1] >= frame.top - 1 &&
                bounds.bottom.value * density + location[1] <= frame.bottom + 1
        }
        node.assertIsDisplayed()
    }

    @Test fun fullFieldAndValidationStayAboveImeAndDoneRestoresViewport() {
        val dark = mutableStateOf(false)
        val error = mutableStateOf<String?>(null)
        val doneActions = java.util.concurrent.atomic.AtomicInteger()
        compose.setContent {
            view = LocalView.current
            val focus = LocalFocusManager.current
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (dark.value) 2f else 1f)) {
                TaxidoDesignTheme(dark.value) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                        TaxidoFormLayout("Formulár", "Test systémovej klávesnice") {
                            repeat(3) { index ->
                                var value by remember { mutableStateOf("") }
                                TaxidoTextField(value, { value = it }, "Pole ${index + 1}", Modifier.testTag("field-$index"),
                                    singleLine = true, error = if (index == 2) error.value else null,
                                    keyboardOptions = KeyboardOptions(imeAction = if (index == 2) ImeAction.Done else ImeAction.Next),
                                    keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Next) },
                                        onDone = { doneActions.incrementAndGet(); defaultKeyboardAction(ImeAction.Done) }))
                            }
                            TaxidoButton("Potvrdiť", {}, Modifier.testTag("submit"))
                        }
                    }
                }
            }
        }
        for (theme in listOf(false, true)) {
            compose.runOnIdle { dark.value = theme; error.value = null }
            compose.onNodeWithText("Pole 1").performScrollTo().performClick().assertIsFocused()
            visibleAboveIme("field-0")
            compose.onNodeWithText("Pole 1").performImeAction()
            compose.onNodeWithText("Pole 2").assertIsFocused().performImeAction()
            compose.onNodeWithText("Pole 3").assertIsFocused()
            compose.runOnIdle { error.value = "Skontrolujte zadanú hodnotu. Táto validačná správa musí zostať dostupná." }
            visibleAboveIme("field-2")
            val field = compose.onNodeWithTag("field-2")
            val frame = android.graphics.Rect(); view.getWindowVisibleDisplayFrame(frame)
            val density = view.resources.displayMetrics.density
            val fieldBounds = field.getUnclippedBoundsInRoot()
            if ((fieldBounds.bottom.value - fieldBounds.top.value) * density <= frame.height()) {
                entirelyAboveIme(field)
            } else {
                // At 200% a field plus long error can exceed the viewport; both parts must be readable by scrolling.
                entirelyAboveIme(compose.onNodeWithText("Pole 3", useUnmergedTree = true))
                val help = compose.onNodeWithText(error.value!!, useUnmergedTree = true)
                val location = IntArray(2); view.getLocationOnScreen(location)
                assertTrue(help.getUnclippedBoundsInRoot().top.value * density + location[1] <= frame.bottom + 1)
                help.performScrollTo()
                entirelyAboveIme(help)
                compose.onNodeWithText("Pole 3").assertIsFocused()
            }
            if (!theme) capture()
            compose.onNodeWithText("Pole 3").performImeAction()
            org.junit.Assert.assertEquals(if (theme) 2 else 1, doneActions.get())
            try {
                compose.waitUntil(5_000) { imeBottom() == 0 }
            } catch (failure: ComposeTimeoutException) {
                val frame = android.graphics.Rect(); view.getWindowVisibleDisplayFrame(frame)
                val fields = (1..3).map { compose.onNodeWithText("Pole $it").fetchSemanticsNode().config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Focused) { false } }
                throw AssertionError("Done theme=$theme actions=${doneActions.get()} ime=${imeBottom()} visible=${ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime())} frame=$frame rootHeight=${view.rootView.height} touch=${view.isInTouchMode} fields=$fields", failure)
            }
            compose.onNodeWithTag("submit").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(TaxidoDimensions.touchMin)
            assertTrue(compose.onNodeWithTag("field-2").fetchSemanticsNode().boundsInRoot.height > 0)
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Test fun addressSearchStaysAboveImeInsideRouteSheetAndFallback() {
        val mapAvailable = mutableStateOf(true)
        compose.setContent {
            view = LocalView.current
            TaxidoDesignTheme {
                Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                    key(mapAvailable.value) {
                        CustomerRouteLayout(RouteState(searching = true), WindowInsets.isImeVisible, mapAvailable.value,
                            mapContent = { Box(it) }, back = {}, home = {},
                            primary = { TaxidoButton("Zrušiť vyhľadávanie", {}, Modifier.testTag("cancel")) }) {
                            Box(Modifier.testTag("address")) { AddressPicker(PlaceSearchState(), {}, {}, false) }
                        }
                    }
                }
            }
        }
        for (available in listOf(true, false)) {
            compose.runOnIdle { mapAvailable.value = available }
            compose.onNodeWithText("Adresa alebo miesto").assertIsFocused()
            visibleAboveIme("address")
            val cancel = compose.onNodeWithTag("cancel")
            if (hasAnyAncestor(hasScrollAction()).matches(cancel.fetchSemanticsNode())) cancel.performScrollTo()
            cancel.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            compose.onNodeWithText("Adresa alebo miesto").performScrollTo().performClick().performImeAction()
            compose.waitUntil(5_000) { imeBottom() == 0 }
        }
    }

    private fun capture() {
        val phase = InstrumentationRegistry.getArguments().getString("keyboardCapture") ?: return
        require(phase in listOf("before", "after"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        java.io.File(instrumentation.targetContext.noBackupFilesDir, "keyboard-customer-$phase.png").outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
