package eu.taxido.mobile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.ui.TaxidoTheme
import eu.taxido.mobile.feature.driver.DriverShiftControls
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ShiftUiDeviceTest {
    @get:Rule val compose = createComposeRule()
    @Test fun darkLargeTextConsentAndStopRemainAccessible() {
        var stopped = false
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                TaxidoTheme(dark = true) { Column(Modifier.verticalScroll(rememberScrollState())) {
                    DriverShiftControls(ShiftState(ShiftStatus.RUNNING), true, {}, { stopped = true })
                } }
            }
        }
        compose.onNodeWithText("Začatím služby", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Začať službu a zdieľať polohu").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Ukončiť službu").performScrollTo().assertHasClickAction().performClick()
        assertTrue(stopped)
        compose.onNodeWithText("Posledná prijatá poloha", substring = true).performScrollTo().assertIsDisplayed()
    }
}
