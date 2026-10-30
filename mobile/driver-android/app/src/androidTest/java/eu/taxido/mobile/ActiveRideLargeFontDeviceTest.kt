package eu.taxido.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.ui.design.TaxidoDesignTheme
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.ride.*
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Native windows must be checked with real Android font scale, independent of synthetic host density. */
class ActiveRideLargeFontDeviceTest {
    @get:Rule val compose = createComposeRule()
    @Test fun nativeConfirmationsUseActualSystemFont200AndAllActionsRemainReachable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Runner must set Android font_scale=2", context.resources.configuration.fontScale >= 2f)
        val id = UUID.fromString("23e4567e-e89b-12d3-a456-426614174000")
        val time = Instant.parse("2026-10-30T12:00:00Z")
        val profile = DriverView(id, id, Approval.APPROVED, false, time, time, time)
        var state by mutableStateOf(DriverState())
        var dark by mutableStateOf(false)
        var submitted = 0
        compose.setContent { TaxidoDesignTheme(dark) {
            ActiveRideScreen(state, {}, { submitted++ }, { state = state.copy(rideDecision = null) })
        } }
        fun capture(name: String) {
            val metrics = context.resources.displayMetrics
            java.io.File(context.noBackupFilesDir, "drv02b-${metrics.widthPixels}x${metrics.heightPixels}-$name.png").outputStream().use {
                compose.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        for (theme in listOf(false, true)) for (phase in RideStatus.entries) {
            val ride = ActiveRide(id, phase, time.takeIf { phase != RideStatus.ASSIGNED }, time.takeIf { phase == RideStatus.IN_PROGRESS },
                id, id, listOf(RideStop(0, "PICKUP", 0.0, 0.0), RideStop(1, "DROPOFF", 0.0, 0.0)))
            val operation = phase.nextRideOperation()
            compose.runOnIdle {
                dark = theme
                state = DriverState(section = DriverSection.ACTIVE, profile = profile, fresh = true, rideFresh = true,
                    ride = ride, rideDecision = RideDecision(ride, operation))
            }
            val name = "${if (theme) "dark" else "light"}-200-${operation.name.lowercase()}"
            compose.onNode(hasText(rideAction(operation)) and hasAnyAncestor(isDialog())).reveal().assertIsDisplayed()
            capture(name)
            compose.onNodeWithText(rideConfirmation(operation)).reveal().assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            capture("$name-actions")
            compose.onNodeWithText("Späť").reveal().performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            assertEquals(0, submitted)
        }
    }
}
