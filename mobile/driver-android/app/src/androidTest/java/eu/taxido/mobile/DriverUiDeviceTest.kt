package eu.taxido.mobile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.model.*
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.design.TaxidoDesignTheme
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.home.HomeScreen
import eu.taxido.mobile.feature.offers.*
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DriverUiDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val id = UUID.fromString("23e4567e-e89b-12d3-a456-426614174000")
    private val time = Instant.parse("2026-10-27T12:00:00Z")
    private val driver = DriverView(id, id, Approval.APPROVED, false, time, time, time)
    private fun offer() = OfferView(id, id, id, OfferStatus.OFFERED, OfferStatus.OFFERED, true, time, time.plusSeconds(20), null,
        null, null, VehicleCategory.ECONOMY, "APPROXIMATE_0_01_DEGREE", listOf(AreaPoint(0, "PICKUP", 48.12, 17.12), AreaPoint(1, "DROPOFF", 48.4, 17.4)))
    @Test fun onlyVerifiedDriverRoleShowsDriverNavigationIncludingMixedRoles() {
        var roles by mutableStateOf(setOf(Role.CUSTOMER))
        compose.setContent { TaxidoDesignTheme { HomeScreen(Identity(id, "synthetic@example.test", roles), {}, {}) { androidx.compose.material3.Text("DRIVER oblasť") } } }
        for (set in listOf(setOf(Role.CUSTOMER), setOf(Role.ADMIN), setOf(Role.CUSTOMER, Role.ADMIN))) {
            compose.runOnIdle { roles = set }; compose.onNodeWithText("DRIVER oblasť").assertDoesNotExist()
        }
        for (set in listOf(setOf(Role.DRIVER), setOf(Role.DRIVER, Role.CUSTOMER, Role.ADMIN))) {
            compose.runOnIdle { roles = set }; compose.onNodeWithText("DRIVER oblasť").assertIsDisplayed()
        }
    }
    @Test fun navigationPresenceAndTwoHundredPercentDarkLayout() {
        var s by mutableStateOf(DriverState(profile = driver, fresh = true, section = DriverSection.PRESENCE))
        var requested: Boolean? = null
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
            TaxidoDesignTheme(dark = true) { Column(Modifier.verticalScroll(rememberScrollState())) { TestScreen(s, onSection = { s = s.copy(section = it) }, onPresence = { requested = it }) } }
        } }
        compose.onNodeWithText("Prejsť ONLINE").performScrollTo().assertIsEnabled().performClick()
        assertEquals(true, requested)
        compose.onNodeWithText("Prejsť OFFLINE").assertIsNotEnabled()
        compose.runOnIdle { s = s.copy(profile = driver.copy(approvalStatus = Approval.PENDING)) }
        compose.onNodeWithText("Prejsť ONLINE").assertIsNotEnabled()
        compose.onAllNodesWithText("Vozidlo").filter(hasClickAction()).onFirst().performScrollTo().performClick()
        compose.onNodeWithText("Nemáte potvrdené aktívne vozidlo.").performScrollTo().assertIsDisplayed()
    }
    @Test fun offerDecisionRequiresExplicitNamedConfirmation() {
        var confirmed = 0; var prepared: DriverOperation? = null
        var s by mutableStateOf(DriverState(section = DriverSection.OFFERS, profile = driver, fresh = true,
            offers = OfferPage(listOf(offer()), 0, 20, false), selectedId = id, detail = offer()))
        compose.setContent { TaxidoDesignTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
            TestScreen(s, onPrepare = { prepared = it; s = s.copy(decision = OfferDecision(offer(), it)) }, onConfirm = { confirmed++ })
        } } }
        compose.onNodeWithText("Prijať túto ponuku").performScrollTo().performClick()
        assertEquals(DriverOperation.ACCEPT, prepared); assertEquals(0, confirmed)
        compose.onNodeWithText("Potvrdiť prijatie").assertIsDisplayed()
        compose.onNodeWithText("Potvrdiť ACCEPT").performClick(); assertEquals(1, confirmed)
        compose.runOnIdle { s = s.copy(decision = null) }
        compose.onNodeWithText("Odmietnuť túto ponuku").performScrollTo().performClick()
        compose.onNodeWithText("Potvrdiť odmietnutie").assertIsDisplayed(); assertEquals(1, confirmed)
    }
    @Test fun locationPermissionApproximateDisabledStaleAndReceiptLabels() {
        var status by mutableStateOf(LocationState())
        compose.setContent { TaxidoDesignTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
            TestScreen(DriverState(section = DriverSection.LOCATION, profile = driver.copy(online = true), fresh = true), status)
        } } }
        for (value in listOf(LocationStatus.DENIED, LocationStatus.WAITING_PERMISSION, LocationStatus.DISABLED,
            LocationStatus.SEARCHING, LocationStatus.STALE, LocationStatus.INACCURATE, LocationStatus.CONFIRMED)) {
            compose.runOnIdle { status = LocationState(true, value, approximate = value == LocationStatus.INACCURATE) }
            compose.onNodeWithText(locationLabel(value)).performScrollTo().assertIsDisplayed()
        }
        compose.runOnIdle { status = LocationState(true, LocationStatus.INACCURATE, approximate = true) }
        compose.onNodeWithText("Android povolil iba približnú polohu.", substring = true).performScrollTo().assertIsDisplayed()
    }
    @Test fun emptyErrorAndUncertainCommandNeverClaimAssigned() {
        var s by mutableStateOf(DriverState(section = DriverSection.OFFERS, offers = OfferPage(emptyList(), 0, 20, false),
            pending = PendingCommand(id, id, DriverOperation.ACCEPT, time, id, id, id), failure = Failure.NETWORK))
        compose.setContent { TaxidoDesignTheme { Column(Modifier.verticalScroll(rememberScrollState())) { TestScreen(s) } } }
        compose.onNodeWithText("Výsledok príkazu nie je potvrdený").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Server potvrdil ASSIGNED").assertDoesNotExist()
        compose.onNodeWithText("Zatiaľ nemáte ponuky jázd.").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { s = s.copy(pending = null, busy = true, refreshing = true) }
        compose.onNodeWithText("Obnoviť údaje").assertIsNotEnabled()
    }
    @Composable private fun TestScreen(s: DriverState, location: LocationState = LocationState(), onSection: (DriverSection) -> Unit = {},
        onPresence: (Boolean) -> Unit = {}, onPrepare: (DriverOperation) -> Unit = {}, onConfirm: () -> Unit = {}) {
        DriverScreen(s, location, onSection, {}, onPresence, {}, {}, {}, onPrepare, onConfirm, {}, {}, {})
    }
}
