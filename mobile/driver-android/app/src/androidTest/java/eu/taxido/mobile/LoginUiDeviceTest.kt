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
import eu.taxido.mobile.core.ui.TaxidoTheme
import eu.taxido.mobile.feature.login.LoginScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LoginUiDeviceTest {
    @Test fun registrationHelpDoesNotCollectCredentialsWithoutASavePath() {
        var requests=0
        compose.setContent { TaxidoTheme { LoginScreen(SessionState(SessionStatus.ANONYMOUS), { _,_->requests++ }) } }
        compose.onNodeWithText("Zaregistrovať sa").performScrollTo().performClick()
        compose.onNodeWithText("Registráciu vodiča zabezpečuje správca.", substring=true).assertIsDisplayed()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        assertEquals(0,requests)
        compose.onNodeWithContentDescription("Späť na prihlásenie").performClick()
        compose.onNodeWithContentDescription("E-mail").assertExists()
    }
    @get:Rule val compose = createComposeRule()
    @Test fun validationFocusPasswordVisibilityAndClearing() {
        var submitted: Pair<String, String>? = null
        compose.setContent { TaxidoTheme { LoginScreen(SessionState(SessionStatus.ANONYMOUS), { e, p -> submitted = e to p }) } }
        compose.onNodeWithText("Prihlásiť sa").performScrollTo().performClick()
        compose.onNodeWithText("Zadajte platný e-mail a heslo.").assertIsDisplayed()
        assertNull(submitted)
        compose.onNodeWithContentDescription("E-mail").performScrollTo().performClick().assertIsFocused().performTextInput("test@example.test")
        compose.onNodeWithContentDescription("Heslo").performScrollTo().performTextInput("synthetic-password")
        compose.onNodeWithContentDescription("Zobraziť heslo").performScrollTo().performClick()
        compose.onNodeWithText("synthetic-password").assertIsDisplayed()
        compose.onNodeWithText("Prihlásiť sa").performScrollTo().performClick()
        assertEquals("test@example.test" to "synthetic-password", submitted)
        compose.onNodeWithText("synthetic-password").assertDoesNotExist()
    }
    @Test fun darkTwoHundredPercentFontAndBusySemantics() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                TaxidoTheme {
                    LoginScreen(SessionState(SessionStatus.ANONYMOUS, busy = true), { _, _ -> error("Busy submit") })
                }
            }
        }
        compose.onNodeWithContentDescription("E-mail").assertIsNotEnabled()
        compose.onNodeWithText("Overujeme účet…").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
    }
}
