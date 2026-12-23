package eu.taxido.mobile

import android.content.res.Configuration
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DriverLandscapeDeviceTest {
    @get:Rule val compose=createComposeRule()
    @Test fun actualLandscapeAtSystem200PercentKeepsOfferActionsReachable() {
        var calls=0
        var ready by mutableStateOf(true)
        compose.setContent {
            assertEquals(Configuration.ORIENTATION_LANDSCAPE,LocalConfiguration.current.orientation)
            assertTrue(LocalDensity.current.fontScale>=2f)
            TaxidoTheme {DriverScreen(DriverUiState(DriverPage.OFFER,enabled=true,pickup="48.123456°, 17.123456°",destination="48.423456°, 17.423456°",offerLocationReady=ready),DriverActions(accept={calls++}))}
        }
        compose.onNodeWithText("Prijať jazdu").assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNodeWithText("Odmietnuť").assertIsDisplayed();assertEquals(1,calls)
        // Without a location the advice scrolls away from the two decisions.
        compose.runOnIdle {ready=false}
        compose.onNodeWithText("Prijať jazdu").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("Odmietnuť").assertIsDisplayed()
    }
}
