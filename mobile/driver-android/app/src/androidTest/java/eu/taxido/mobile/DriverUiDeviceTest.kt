package eu.taxido.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import eu.taxido.mobile.core.model.*
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.session.DriverAccessGate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class DriverUiDeviceTest {
    @get:Rule val compose=createComposeRule()
    @Test fun onlyVerifiedDriverRoleShowsDriverNavigationIncludingMixedRoles() {
        var roles by mutableStateOf(setOf(Role.CUSTOMER));var revalidations=0;var logouts=0
        compose.setContent {TaxidoTheme {DriverAccessGate(Identity(UUID(0,1),"test@example.test",roles),{logouts++},{revalidations++}) {DriverText("DRIVER oblasť")}}}
        for(value in listOf(setOf(Role.CUSTOMER),setOf(Role.ADMIN),setOf(Role.CUSTOMER,Role.ADMIN))) {
            compose.runOnIdle {roles=value};compose.onNodeWithText("DRIVER oblasť").assertDoesNotExist()
            compose.onNodeWithText("Overiť prístup").performClick()
        }
        assertEquals(3,revalidations);assertEquals(0,logouts)
        for(value in listOf(setOf(Role.DRIVER),Role.entries.toSet())) {
            compose.runOnIdle {roles=value};compose.onNodeWithText("DRIVER oblasť").assertIsDisplayed()
        }
    }
}
