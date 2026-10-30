package eu.taxido.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.auth.*
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.model.*
import eu.taxido.mobile.core.push.RegistrationStatus
import eu.taxido.mobile.core.ui.design.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.home.*
import eu.taxido.mobile.feature.login.LoginScreen
import eu.taxido.mobile.feature.offers.*
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Synthetic data only, no provider/network and no production FLAG_SECURE changes. */
class DriverShellUiDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val id = UUID.fromString("23e4567e-e89b-12d3-a456-426614174000")
    private val time = Instant.parse("2026-10-29T12:00:00Z")
    private val driver = DriverView(id, id, Approval.APPROVED, false, time, time, time)
    private val car = VehicleView(id, "TEST DRV01", "Test", "Vozidlo", 4, VehicleCategory.ECONOMY, Approval.APPROVED, true, time, time)
    private fun ready() = DriverState(profile = driver, vehicle = car, assignments = listOf(AssignedVehicleView(id, car, time, null)), fresh = true)
    private fun active() = ActiveBooking(id, "ASSIGNED", null, null, id, id)
    private fun pending() = PendingCommand(id, id, DriverOperation.COMPLETE, time, bookingId = id, vehicleId = id)
    private fun offer() = OfferView(id, id, id, OfferStatus.OFFERED, OfferStatus.OFFERED, true, time, time.plusSeconds(20), null,
        null, null, VehicleCategory.ECONOMY, "APPROXIMATE_0_01_DEGREE", emptyList())

    private fun capture(name: String) {
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val metrics = context.resources.displayMetrics
        val geometry = "${metrics.widthPixels}x${metrics.heightPixels}"
        java.io.File(context.noBackupFilesDir, "drv01-$geometry-$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun homeStateScreenshotsAndAccessibleAvailability() {
        var state by mutableStateOf(ready())
        var location by mutableStateOf(LocationState())
        var dark by mutableStateOf(false)
        var font by mutableFloatStateOf(1f)
        var permission by mutableStateOf(false)
        var presence: Boolean? = null
        var target: DriverDestination? = null
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                TaxidoDesignTheme(dark) {
                    DriverAppShell(DriverDestination.HOME, state, { target = it }, {}, home = {
                        DriverHomeScreen(state, location, ShiftState(), permission, location.approximate, false,
                            RegistrationStatus.NOT_CONFIGURED, { presence = it }, { target = it }, {}, {}, {})
                    }, profile = {}, operations = {}, legacy = {})
                }
            }
        }
        val cases = listOf("offline", "online", "gps-disabled", "gps-stale", "gps-denied", "gps-approximate", "gps-unavailable",
            "profile-unapproved", "vehicle-missing", "offer", "active", "pending")
        for (theme in listOf(false, true)) for (name in cases) {
            compose.runOnIdle {
                dark = theme
                state = when (name) {
                    "online" -> ready().copy(profile = driver.copy(online = true))
                    "profile-unapproved" -> ready().copy(profile = driver.copy(approvalStatus = Approval.PENDING))
                    "vehicle-missing" -> ready().copy(vehicle = null)
                    "offer" -> ready().copy(offers = OfferPage(listOf(offer()), 0, 20, false))
                    "active" -> ready().copy(active = active())
                    "pending" -> ready().copy(active = active(), pending = pending())
                    else -> ready()
                }
                permission = name !in listOf("offline", "gps-denied")
                location = LocationState(status = when (name) {
                    "gps-disabled" -> LocationStatus.DISABLED
                    "gps-stale" -> LocationStatus.STALE
                    "gps-denied" -> LocationStatus.DENIED
                    "gps-approximate" -> LocationStatus.INACCURATE
                    "gps-unavailable" -> LocationStatus.UNAVAILABLE
                    else -> LocationStatus.OFF
                }, approximate = name == "gps-approximate")
            }
            compose.onNodeWithText("Mapa a pracovný kontext").performScrollTo()
            capture("${if (theme) "dark" else "light"}-100-$name")
            if (name.startsWith("gps-")) {
                compose.onNodeWithText(locationLabel(location.status)).performScrollTo().assertIsDisplayed()
                capture("${if (theme) "dark" else "light"}-100-$name-detail")
            }
        }
        compose.runOnIdle { state = ready(); font = 2f }
        val button = compose.onNodeWithText("Prejsť ONLINE").performScrollTo().assertIsDisplayed().assertIsEnabled()
        button.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(true, presence)
        compose.onNodeWithText("Ste OFFLINE").assertExists() // Callback alone cannot claim server success.
        capture("dark-200-offline-action")
        compose.runOnIdle { state = ready().copy(pending = pending(), active = active()) }
        compose.onNodeWithText("Prejsť ONLINE").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Pokračovať v jazde").performScrollTo().performClick()
        assertEquals(DriverDestination.ACTIVE_RIDE, target)
        capture("dark-200-pending-active")
        compose.runOnIdle { state = state.copy(failure = eu.taxido.mobile.core.network.Failure.STORAGE) }
        compose.onNodeWithText("Overiť pôvodný príkaz").performScrollTo().performClick()
        assertEquals(DriverDestination.RECOVERY, target)
    }

    @Test fun gpsConsentDialogBackAndPermissionDoNotChangePresence() {
        var starts = 0
        compose.setContent { TaxidoDesignTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
            DriverShiftPanel(ready().copy(profile = driver.copy(online = true)), LocationState(), ShiftState(), false, false, true, { starts++ }, {})
        } } }
        compose.onNodeWithText("Začať službu a zdieľať polohu").performScrollTo().performClick()
        compose.onNodeWithText("Zdieľanie presnej polohy").assertIsDisplayed()
        compose.onNodeWithText("Späť").performClick(); assertEquals(0, starts)
        compose.onNodeWithText("Začať službu a zdieľať polohu").performClick()
        compose.onNodeWithText("Súhlasím a začať službu").performClick(); assertEquals(1, starts)
    }

    @Test fun typedMenuAndSystemBackNeverMutateBusinessState() {
        var destination by mutableStateOf(DriverDestination.HOME)
        var backs = 0
        compose.setContent { TaxidoDesignTheme {
            DriverAppShell(destination, ready(), { destination = it }, { backs++; destination = DriverDestination.HOME },
                home = { Text("Domov test"); repeat(40) { Text("Domov riadok $it") } }, profile = { Text("Profil test") },
                operations = { Text("Prevádzka test") }, legacy = { Text("Existujúca obnova") }, activeRide = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("Existujúce funkcie"); repeat(40) { Text("Jazda riadok $it") }
                    }
                })
        } }
        compose.onNodeWithText("Domov riadok 39").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Menu").performClick()
        compose.onNodeWithText("Aktívna jazda").performClick()
        compose.onNodeWithText("Existujúce funkcie").assertIsDisplayed()
        compose.onNodeWithText("Jazda riadok 39").performScrollTo().assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithText("Domov test").assertIsDisplayed()
        assertEquals(1, backs)
    }

    @Test fun loginAndLogoutUnknownScreenshotsHaveNoCredentials() {
        var dark by mutableStateOf(false)
        var font by mutableFloatStateOf(1f)
        var unknown by mutableStateOf(false)
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
            TaxidoDesignTheme(dark) {
                Surface(Modifier.fillMaxSize()) {
                if (unknown) DriverSessionPanel("Odhlásenie nie je potvrdené", "Chránený obsah zostáva skrytý.") {
                    TaxidoButton("Zopakovať odhlásenie", {})
                    TaxidoButton("Vymazať iba lokálne prihlásenie", {}, variant = TaxidoButtonVariant.SECONDARY)
                } else LoginScreen(SessionState(SessionStatus.ANONYMOUS)) { _, _ -> error("No login in capture host") }
                }
            }
        } }
        for (theme in listOf(false, true)) for (scale in listOf(1f, 2f)) {
            compose.runOnIdle { dark = theme; font = scale; unknown = false }
            compose.onNodeWithText("Prihlásiť sa").performScrollTo().assertIsDisplayed()
            capture("${if (theme) "dark" else "light"}-${(scale * 100).toInt()}-login")
            compose.runOnIdle { unknown = true }
            compose.onNodeWithText("Zopakovať odhlásenie").performScrollTo().assertIsDisplayed()
            capture("${if (theme) "dark" else "light"}-${(scale * 100).toInt()}-logout-unknown")
        }
    }
}
