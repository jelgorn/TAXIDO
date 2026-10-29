package eu.taxido.mobile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import eu.taxido.mobile.core.auth.SessionState
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.ui.design.TaxidoDesignTheme
import eu.taxido.mobile.feature.login.LoginScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LoginUiDeviceTest {
    @get:Rule val compose = createComposeRule()
    @Test fun validationFocusPasswordVisibilityAndClearing() {
        var submitted: Pair<String, String>? = null
        compose.setContent { TaxidoDesignTheme { LoginScreen(SessionState(SessionStatus.ANONYMOUS)) { e, p -> submitted = e to p } } }
        compose.onNodeWithText("Prihlásiť sa").performScrollTo().performClick()
        compose.onNodeWithText("Zadajte platný e-mail a heslo (najviac 128 znakov).").assertIsDisplayed()
        assertNull(submitted)
        compose.onNodeWithText("E-mail").performScrollTo().performClick().assertIsFocused().performTextInput("test@example.test")
        compose.onNode(hasSetTextAction() and hasText("Heslo")).performScrollTo().performTextInput("synthetic-password")
        compose.onNodeWithText("Zobraziť heslo").performScrollTo().performClick()
        compose.onNodeWithText("synthetic-password").assertIsDisplayed()
        compose.onNodeWithText("Prihlásiť sa").performScrollTo().performClick()
        assertEquals("test@example.test" to "synthetic-password", submitted)
        compose.onNodeWithText("synthetic-password").assertDoesNotExist()
    }
    @Test fun darkTwoHundredPercentFontAndBusySemantics() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                TaxidoDesignTheme(dark = true) {
                    LoginScreen(SessionState(SessionStatus.ANONYMOUS, busy = true)) { _, _ -> error("Busy submit") }
                }
            }
        }
        compose.onNodeWithText("E-mail").assertIsNotEnabled()
        compose.onNodeWithText("Prihlásiť sa").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
    }
}
