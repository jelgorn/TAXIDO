package eu.taxido.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DriverComponentsDeviceTest {
    @get:Rule val compose=createComposeRule()
    @Test fun keyboardActivationAndLoadingNeverAllowDuplicateInput() {
        var calls=0;var busy by mutableStateOf(false);val requester=FocusRequester()
        lateinit var inputMode:InputModeManager
        compose.setContent {inputMode=LocalInputModeManager.current;TaxidoTheme {DriverButton("Pokračovať",{calls++},Modifier.focusRequester(requester),loading=busy)}}
        compose.runOnIdle {inputMode.requestInputMode(InputMode.Keyboard);requester.requestFocus()}
        compose.onNodeWithText("Pokračovať").assertIsFocused().performKeyInput {pressKey(Key.Enter);pressKey(Key.Spacebar)}
        assertEquals(2,calls)
        compose.runOnIdle {busy=true};compose.onNodeWithText("Pokračovať").assertIsNotEnabled();assertEquals(2,calls)
    }
    @Test fun actualButtonsAndIconControlsHaveAccessibleTargetsAndBlockedStates() {
        compose.setContent {TaxidoTheme {Column {
            DriverButton("Pokračovať",{});DriverButton("Späť",{},secondary=true)
            DriverButton("Čakajte",{},loading=true);DriverButton("Nedostupné",{},enabled=false)
            DriverIconButton(eu.taxido.mobile.core.ui.DriverIcons.recenter,"Vycentrovať mapu",{})
        }}}
        for(label in listOf("Pokračovať","Späť","Čakajte","Nedostupné")) compose.onNodeWithText(label).assertHeightIsAtLeast(48.dp).assertHasClickAction()
        compose.onNodeWithText("Čakajte").assertIsNotEnabled();compose.onNodeWithText("Nedostupné").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Vycentrovať mapu").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }
}
