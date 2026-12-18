package eu.taxido.mobile

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.core.ui.TaxidoTheme
import eu.taxido.mobile.feature.navigation.DriverNavigationScreen
import eu.taxido.mobile.feature.ride.*
import eu.taxido.mobile.navigation.FakeDriverNavigationEngine
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NavigationUiDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val id = UUID.fromString("23e4567e-e89b-12d3-a456-426614174000")
    private fun plan() = NavigationPlan.from(ActiveRide(id, RideStatus.ASSIGNED, null, null, id, id,
        listOf(RideStop(0, "PICKUP", 48.123456, 17.123456), RideStop(1, "DROPOFF", 48.4, 17.4))), id, 1, 1, id, id, id)
    @Test fun compositionOnlyRendersExplicitStartAndStopWithLargeDarkText() {
        var redraw by mutableStateOf(0)
        var starts = 0; var stops = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                TaxidoTheme {
                    Column {
                        Text("$redraw")
                        DriverNavigationScreen(NavigationState(NavigationStatus.STOPPED), RideStatus.ASSIGNED, true,
                            { starts++ }, { stops++ }, {}, {}) { Text("Test viewport", it) }
                    }
                }
            }
        }
        repeat(20) { compose.runOnIdle { redraw++ } }
        assertEquals(0, starts)
        compose.onNodeWithText("Navigovať k zákazníkovi").performScrollTo().performClick()
        compose.onNodeWithText("Zastaviť navigáciu a späť").performScrollTo().performClick()
        assertEquals(1, starts); assertEquals(1, stops)
    }
    @Test fun configurationPermissionsTermsQuotaAndErrorsHaveNoFakeSuccessfulEta() {
        var state by mutableStateOf(NavigationState(NavigationStatus.NOT_CONFIGURED))
        compose.setContent { TaxidoTheme { DriverNavigationScreen(state, RideStatus.ASSIGNED, true, {}, {}, {}, {}) { Text("Test viewport", it) } } }
        compose.onNodeWithText("Navigovať k zákazníkovi").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Podmienky a licencie navigácie").performScrollTo().performClick()
        compose.onNodeWithText("Google Navigation SDK 8.0.0").assertExists()
        compose.onNodeWithText("Zavrieť informácie").performClick()
        for (status in listOf(NavigationStatus.LOCATION_UNAVAILABLE, NavigationStatus.TERMS_REQUIRED, NavigationStatus.PAUSED,
            NavigationStatus.NO_ROUTE, NavigationStatus.QUOTA_EXCEEDED, NavigationStatus.NETWORK_UNAVAILABLE, NavigationStatus.FAILED)) {
            compose.runOnIdle { state = NavigationState(status) }
            compose.onNodeWithTag("navigation-status").assert(hasStateDescription(status.name))
            compose.onNodeWithTag("navigation-viewport").assertDoesNotExist()
        }
    }
    @Test fun fakeArrivalAndStopDoNotExposeBusinessActionsInNavigationPanel() {
        val fake = FakeDriverNavigationEngine()
        var owner: DriverNavigationOwner? = null
        compose.setContent {
            val scope = rememberCoroutineScope()
            val navigation = remember { DriverNavigationOwner(fake, scope, { true }, { android.os.SystemClock.elapsedRealtime() }) }
            owner = navigation
            val state by navigation.state.collectAsState()
            DisposableEffect(navigation) { onDispose { navigation.stop() } }
            TaxidoTheme { DriverNavigationScreen(state, RideStatus.ASSIGNED, true, { navigation.start(plan()) }, navigation::stop,
                navigation::advanceWaypoint, navigation::mute) { Text("Test viewport", it) } }
        }
        compose.onNodeWithText("Navigovať k zákazníkovi").performScrollTo().performClick()
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("taxido.capture") == "true") {
            java.io.File(instrumentation.targetContext.noBackupFilesDir, "location-driver-navigation.png").outputStream().use {
                compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        compose.runOnIdle { fake.arrival!!(0) }
        compose.onNodeWithTag("navigation-status").assert(hasStateDescription("ARRIVED_AT_WAYPOINT"))
        for (label in listOf("Áno, potvrdiť príchod", "Áno, začať jazdu", "Áno, dokončiť jazdu",
            "Potvrdiť príchod", "Začať jazdu", "Dokončiť jazdu")) compose.onNodeWithText(label).assertDoesNotExist()
        compose.onNodeWithText("Zastaviť navigáciu a späť").performScrollTo().performClick()
        compose.runOnIdle { assertNull(owner!!.state.value.plan); assertEquals(1, fake.requests) }
    }
}
