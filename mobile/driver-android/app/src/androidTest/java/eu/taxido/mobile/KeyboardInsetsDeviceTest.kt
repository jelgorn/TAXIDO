package eu.taxido.mobile

import android.view.View
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.auth.SessionState
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.ui.TaxidoTheme
import eu.taxido.mobile.feature.login.LoginScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Production login in a synthetic host with the real system IME; no network. */
class KeyboardInsetsDeviceTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var view: View
    private fun imeBottom() = ViewCompat.getRootWindowInsets(view)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
    private fun visibleAboveIme(label: String) {
        compose.waitUntil(5_000) { imeBottom() > 0 }
        compose.waitUntil(5_000) {
            val bounds = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot
            val labelBounds = compose.onNodeWithText(label).fetchSemanticsNode().boundsInRoot
            labelBounds.top >= 0 && bounds.bottom <= view.rootView.height - imeBottom() + 1
        }
    }

    @Test fun firstAndLastFieldStayVisibleAndImeActionsUseLoginValidation() {
        var requests = 0
        compose.setContent {
            view = LocalView.current
            TaxidoTheme {
                LoginScreen(SessionState(SessionStatus.ANONYMOUS), { _, _ -> requests++ },
                    Modifier.fillMaxSize().safeDrawingPadding().imePadding())
            }
        }
        compose.onNodeWithContentDescription("E-mail").performScrollTo().performClick().assertIsFocused()
        visibleAboveIme("E-mail")
        compose.onNodeWithContentDescription("Heslo").performScrollTo().performClick()
        visibleAboveIme("Heslo")
        capture()
        compose.onNodeWithContentDescription("E-mail").performScrollTo().performClick().assertIsFocused()
        compose.onNodeWithContentDescription("E-mail").performImeAction()
        compose.onNodeWithContentDescription("Heslo").assertIsFocused()
        visibleAboveIme("Heslo")
        compose.onNodeWithContentDescription("Heslo").performImeAction()
        compose.onNodeWithText("Zadajte platný e-mail a heslo.").performScrollTo().assertIsDisplayed()
        assertEquals(0, requests)
        compose.onNodeWithContentDescription("E-mail").performScrollTo().performTextInput("synthetic@example.test")
        compose.onNodeWithContentDescription("E-mail").performImeAction()
        compose.onNodeWithContentDescription("Heslo").performTextInput("synthetic-password")
        compose.onNodeWithContentDescription("Heslo").performImeAction()
        compose.waitUntil(5_000) { imeBottom() == 0 }
        assertEquals(1, requests)
        compose.onNodeWithText("Prihlásiť sa").performScrollTo().assertIsDisplayed()
    }

    private fun capture() {
        val phase = InstrumentationRegistry.getArguments().getString("keyboardCapture") ?: return
        require(phase in listOf("before", "after"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        java.io.File(instrumentation.targetContext.noBackupFilesDir, "keyboard-driver-$phase.png").outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
