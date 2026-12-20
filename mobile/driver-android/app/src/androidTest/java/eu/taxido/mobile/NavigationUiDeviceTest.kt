package eu.taxido.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.navigation.DriverNavigationControls
import eu.taxido.mobile.feature.navigation.navigationPresentation
import eu.taxido.mobile.feature.ride.*
import eu.taxido.mobile.navigation.FakeDriverNavigationEngine
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Only the provider surface is synthetic. DriverScreen supplies the actual sibling layout and ride actions. */
@Composable
internal fun NavigationTestWorkspace(state: NavigationState, phase: RideStatus, modifier: Modifier = Modifier,
    start: () -> Unit = {},
    stop: () -> Unit = {}, advance: () -> Unit = {}, mute: () -> Unit = {}, arrive: () -> Unit = {},
    locationSettings: () -> Unit = {}) {
    val page = when (phase) {
        RideStatus.ASSIGNED -> DriverPage.PICKUP
        RideStatus.ARRIVED -> DriverPage.ARRIVED
        RideStatus.IN_PROGRESS -> DriverPage.ACTIVE
    }
    val guidance = state.status in setOf(NavigationStatus.GUIDING, NavigationStatus.ARRIVED_AT_WAYPOINT)
    val controls: (@Composable () -> Unit)? = if (phase == RideStatus.ARRIVED) null else ({
        DriverNavigationControls(state, phase, true, start, stop, advance, mute, locationSettings)
    })
    DriverScreen(DriverUiState(page, enabled = true, rideBookingId = UUID(0, 1),
        pickup = "Testovacia oblasť nástupu", destination = "Testovacia oblasť cieľa",
        arrivalOutcome = ArrivalOutcome.GPS_UNAVAILABLE),
        DriverActions(arrive = { _, _ -> arrive() }), modifier, map = { mapModifier, bottom, right ->
            if (guidance) {
                check(bottom == 0 && right == 0)
                Surface(mapModifier.testTag("navigation-viewport"), color = DriverStyle.raised) {
                    Box(Modifier.padding(16.dp)) {
                        DriverText("Syntetický navigačný viewport", 16, bold = true)
                    }
                }
            }
        }, navigationControls = controls, navigationMapAvailable = guidance, stopNavigationOnBack = stop.takeIf { state.plan != null })
}

class NavigationUiDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val id = UUID.fromString("23e4567e-e89b-12d3-a456-426614174000")
    private fun plan() = NavigationPlan.from(ActiveRide(id, RideStatus.ASSIGNED, null, null, id, id,
        listOf(RideStop(0, "PICKUP", 48.123456, 17.123456), RideStop(1, "DROPOFF", 48.4, 17.4))), id, 1, 1, id, id, id)

    @Test fun recompositionDoesNotStartAndExplicitStopKeepsTheRideWorkspace() {
        var redraw by mutableStateOf(0)
        var state by mutableStateOf(NavigationState())
        var starts = 0
        var stops = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                TaxidoTheme {
                    Column {
                        DriverText(redraw.toString())
                        NavigationTestWorkspace(state, RideStatus.ASSIGNED, start = {
                            starts++; state = NavigationState(NavigationStatus.GUIDING, plan())
                        }, stop = {
                            stops++; state = NavigationState()
                        })
                    }
                }
            }
        }
        repeat(20) { compose.runOnIdle { redraw++ } }
        assertEquals(0, starts)
        compose.onNodeWithText("Navigovať k zákazníkovi").performScrollTo().performClick()
        compose.onNodeWithText("Zastaviť navigáciu").performScrollTo().performClick()
        compose.onNodeWithText("Na ceste k zákazníkovi").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("navigation-viewport").assertDoesNotExist()
        assertEquals(1, starts)
        assertEquals(1, stops)
    }

    @Test fun configurationGpsTermsErrorsAndTimeoutLeaveBusinessActionsAvailable() {
        var state by mutableStateOf(NavigationState(NavigationStatus.NOT_CONFIGURED))
        var remedies = 0
        compose.setContent {
            TaxidoTheme { NavigationTestWorkspace(state, RideStatus.IN_PROGRESS, locationSettings = { remedies++ }) }
        }
        compose.onNodeWithText("Navigovať do cieľa").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Podmienky a licencie navigácie").performScrollTo().performClick()
        compose.onNodeWithText("Google Navigation SDK 8.0.0").assertExists()
        compose.onNodeWithText("Zavrieť informácie").performClick()
        for (status in listOf(NavigationStatus.LOCATION_UNAVAILABLE, NavigationStatus.TERMS_REQUIRED, NavigationStatus.PAUSED,
            NavigationStatus.NO_ROUTE, NavigationStatus.QUOTA_EXCEEDED, NavigationStatus.NETWORK_UNAVAILABLE,
            NavigationStatus.TIMEOUT, NavigationStatus.FAILED)) {
            compose.runOnIdle { state = NavigationState(status) }
            compose.onNodeWithTag("navigation-status").performScrollTo().assertTextEquals(navigationPresentation(status).title)
            compose.onNodeWithTag("navigation-viewport").assertDoesNotExist()
            compose.onNodeWithText("Dokončiť jazdu").reveal().assertIsEnabled()
        }
        compose.runOnIdle { state = NavigationState(NavigationStatus.LOCATION_UNAVAILABLE) }
        compose.onNodeWithText("Nastavenia polohy").performScrollTo().performClick()
        assertEquals(1, remedies)
    }

    @Test fun fakeArrivalKeepsManualBusinessActionAndBackStopsOnlyGuidance() {
        val fake = FakeDriverNavigationEngine()
        var owner: DriverNavigationOwner? = null
        var arrivals = 0
        compose.setContent {
            val scope = rememberCoroutineScope()
            val navigation = remember { DriverNavigationOwner(fake, scope, { true }, { android.os.SystemClock.elapsedRealtime() }) }
            owner = navigation
            val state by navigation.state.collectAsState()
            DisposableEffect(navigation) { onDispose { navigation.stop() } }
            TaxidoTheme {
                NavigationTestWorkspace(state, RideStatus.ASSIGNED, start = { navigation.start(plan()) },
                    stop = navigation::stop, advance = navigation::advanceWaypoint, mute = navigation::mute,
                    arrive = { arrivals++ }, modifier = Modifier.safeDrawingPadding())
            }
        }
        compose.onNodeWithText("Navigovať k zákazníkovi").performScrollTo().performClick()
        compose.onNodeWithTag("navigation-viewport").assertIsDisplayed()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        val captureName = when {
            arguments.getString("captureUnifiedNavigation05") == "true" -> "driver-navigation-05-pickup.png"
            arguments.getString("taxido.capture") == "true" -> "location-driver-navigation.png"
            else -> null
        }
        if (captureName != null) {
            File(instrumentation.targetContext.noBackupFilesDir, captureName).outputStream().use {
                compose.onNodeWithTag("driver-screen").captureToImage().asAndroidBitmap()
                    .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        compose.runOnIdle { fake.arrival!!(0) }
        compose.onNodeWithTag("navigation-status").performScrollTo().assertTextEquals("Navigačná zastávka dosiahnutá")
        compose.onNodeWithTag("arrival-confirmation").reveal().assertIsEnabled()
        assertEquals(0, arrivals)
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithText("Na ceste k zákazníkovi").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertNull(owner!!.state.value.plan); assertEquals(1, fake.requests) }
    }
}
