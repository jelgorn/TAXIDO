package eu.taxido.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.session.SessionStatusScreen
import eu.taxido.mobile.feature.settings.LocationConsentDialog
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DriverShellUiDeviceTest {
    @get:Rule val compose=createComposeRule()
    @Test fun missingGpsWarningNeverBlocksManualRideCompletion() {
        var completed = 0; var recovered = 0
        compose.setContent { TaxidoTheme { DriverScreen(DriverUiState(DriverPage.ACTIVE, enabled = true,
            locationWarning = "Presná poloha nie je dostupná. Jazdu môžete naďalej manuálne ovládať.", locationRecovery = true),
            DriverActions(complete = { completed++ }, gps = { recovered++ })) } }
        compose.onNodeWithText("Presná poloha nie je dostupná.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Obnoviť polohu").assertIsEnabled().performClick()
        assertEquals(1, recovered)
        compose.onNodeWithText("Dokončiť jazdu").assertIsEnabled()
        compose.confirmCompletion()
        assertEquals(1, completed)
    }
    @Test fun initialDisclosureClearlyKeepsCustomerSharingOptional() {
        var customer: Boolean? = null
        compose.setContent { TaxidoTheme { LocationConsentDialog({ customer = it }, {}, true) } }
        val optional = compose.onNodeWithText("Zdieľať polohu aj so zákazníkom aktívnej jazdy (voliteľné)")
        optional.performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("Rozumiem, pokračovať ONLINE").performScrollTo().performClick()
        assertEquals(true, customer)
    }
    @Test fun homeAvailabilityIsExplicitAndStaleControlsCannotWrite() {
        var ui by mutableStateOf(DriverUiState(DriverPage.OFFLINE,enabled=true));var calls=0
        compose.setContent {TaxidoTheme {DriverScreen(ui,DriverActions(presence={calls++}))}}
        compose.onNodeWithText("Prejsť online").assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f)).performClick()
        assertEquals(1,calls);compose.onNodeWithText("Ste offline").assertIsDisplayed()
        compose.runOnIdle {ui=ui.copy(enabled=false,feedback="connection")}
        compose.onNodeWithText("Prejsť online").assertIsNotEnabled();assertEquals(1,calls)
        compose.runOnIdle {ui=DriverUiState(DriverPage.ONLINE,enabled=true,locationWarning="Hľadá sa poloha")}
        compose.onNodeWithText("Čakáte na objednávky").assertIsDisplayed()
        compose.onNodeWithText("Hľadá sa poloha").assertDoesNotExist()
        compose.onNodeWithText("Prejsť offline").assertIsEnabled().performClick();assertEquals(2,calls)
        compose.runOnIdle { ui = ui.copy(homeReadinessIssue =
            HomeReadinessIssue("Poloha zariadenia je vypnutá.", ReadinessAction.GPS)) }
        compose.onNodeWithText("Poloha zariadenia je vypnutá.").assertIsDisplayed()
        compose.onNodeWithText("Zapnúť polohu").assertIsEnabled()
        compose.onNodeWithText("Prejsť offline").assertIsEnabled()
    }
    @Test fun gpsConsentDialogBackNeverStartsAndConfirmationIsExplicit() {
        var show by mutableStateOf(true);var starts=0
        compose.setContent {TaxidoTheme {if(show) LocationConsentDialog({starts++;show=false},{show=false})}}
        compose.onNodeWithText("Poloha počas vašej služby").assertIsDisplayed()
        androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.isRoot())
            .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
            .perform(androidx.test.espresso.action.ViewActions.pressBack())
        assertEquals(0,starts)
        compose.runOnIdle {show=true}
        compose.onNodeWithText("Rozumiem, pokračovať ONLINE").performScrollTo().performClick();assertEquals(1,starts)
    }
    @Test fun typedMenuAndSystemBackNeverMutateBusinessState() {
        var ui by mutableStateOf(DriverUiState(DriverPage.OFFLINE));var writes=0;var backs=0
        compose.setContent {TaxidoTheme {DriverScreen(ui,DriverActions(navigate={ui=ui.copy(page=it)},back={backs++;ui=ui.copy(page=DriverPage.OFFLINE)},presence={writes++},accept={writes++}))}}
        compose.onNodeWithContentDescription("Otvoriť menu").performClick();compose.onNodeWithText("Môj účet").performClick()
        compose.onNodeWithText("Môj účet").assertIsDisplayed();androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithText("Ste offline").assertIsDisplayed();assertEquals(1,backs);assertEquals(0,writes)
    }
    @Test fun unknownLogoutKeepsProtectedUiAbsentAndRequiresExplicitActions() {
        var reads=0;var forgets=0
        compose.setContent {TaxidoTheme {SessionStatusScreen("Odhlásenie nie je potvrdené","Chránený obsah zostáva skrytý.","Zopakovať odhlásenie",{reads++},"Vymazať iba lokálne prihlásenie",{forgets++})}}
        compose.onNodeWithText("Ste online").assertDoesNotExist();assertEquals(0,reads);assertEquals(0,forgets)
        compose.onNodeWithText("Zopakovať odhlásenie").performClick();assertEquals(1,reads);assertEquals(0,forgets)
    }
}
