package eu.taxido.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.settings.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ShiftUiDeviceTest {
    @get:Rule val compose=createComposeRule()
    @Test fun staleStateCanAlwaysStopTheExistingServiceWithoutStartingAnother() {
        var stopped=0;var starts=0
        compose.setContent {CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density,2f)) {
            TaxidoTheme {DriverSettingsScreen(DriverState(busy=true),LocationState(),ShiftState(ShiftStatus.RUNNING),false,false,true,{starts++},{stopped++},{},{})}
        }}
        compose.onNodeWithText("Zastaviť zdieľanie").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1,stopped);assertEquals(0,starts)
        compose.onNodeWithText("Stop zastaví lokálny zber",substring=true).performScrollTo().assertIsDisplayed()
    }
}
