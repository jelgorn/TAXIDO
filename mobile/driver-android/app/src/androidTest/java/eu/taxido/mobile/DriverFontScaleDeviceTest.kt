package eu.taxido.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.login.*
import eu.taxido.mobile.feature.session.*
import eu.taxido.mobile.feature.settings.*
import org.junit.*
import org.junit.Assert.*

class DriverFontScaleDeviceTest {
    @get:Rule val compose = createComposeRule()
    @Test fun allRideConfirmationsAtRealSystem200PercentKeepBothActionsReachable() {
        assertTrue(InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.fontScale >= 2f)
        var confirmations=0
        var ui by mutableStateOf(DriverUiState(DriverPage.ACTIVE))
        compose.setContent {DriverScreen(ui,DriverActions(arrive={ _, _ -> confirmations++ },start={confirmations++},complete={confirmations++}))}
        compose.runOnIdle { ui=DriverUiState(DriverPage.PICKUP, enabled=true, rideBookingId=java.util.UUID(0,1)) }
        compose.onNodeWithTag("arrival-confirmation").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
        for((page,tag) in listOf(DriverPage.ARRIVED to "start-confirmation",DriverPage.ACTIVE to "complete-confirmation")) {
            compose.runOnIdle {ui=DriverUiState(page,enabled=true)}
            compose.onNodeWithTag(tag).reveal().assertHeightIsAtLeast(48.dp)
                .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it()) }
            compose.onNodeWithText("Jazda dokončená").assertDoesNotExist()
        }
        assertEquals(3,confirmations)
    }
}
