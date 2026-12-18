package eu.taxido.mobile

import android.graphics.Bitmap
import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.ui.TaxidoTheme
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.ride.ArrivalMode
import eu.taxido.mobile.feature.ride.ArrivalOutcome
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class ArrivalEvidenceDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun activeRideProjectionAndGestureWithSyntheticGps() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("taxido.capture") == "true")
        val video = args.getString("taxido.record") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val light = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES
        val palette = if (light) "light" else "dark"
        val booking = UUID(0, 1)
        val assigned = DriverUiState(DriverPage.PICKUP, enabled = true, rideBookingId = booking,
            pickup = "Námestie SNP", destination = "Stanica", category = "Economy",
            instruction = "Smerujte k miestu vyzdvihnutia", instructionDetail = "Námestie SNP",
            arrivalOutcome = ArrivalOutcome.OUTSIDE_ZONE)
        var ui by mutableStateOf(assigned)
        var vehicle by mutableFloatStateOf(.12f)
        val submitted = mutableListOf<ArrivalMode>()
        var reads = 0
        val actions = DriverActions(arrive = { id, mode ->
            assertEquals(booking, id)
            submitted += mode
            ui = ui.copy(busy = "Potvrdzujeme príchod…", enabled = false)
        }, retry = { reads++; ui = ui.copy(feedback = "", rideStale = false, enabled = true, busy = "") })
        compose.setContent {
            TaxidoTheme {
                DriverScreen(ui, actions, map = { modifier, bottom, right ->
                        val density = LocalDensity.current
                        Canvas(modifier.padding(bottom = with(density) { bottom.toDp() }, end = with(density) { right.toDp() })) {
                            drawRect(if (light) Color(0xFFE7E8E3) else Color(0xFF2C3033))
                            val route = listOf(Offset(.16f, .8f), Offset(.42f, .52f), Offset(.74f, .52f), Offset(.82f, .28f))
                                .map { Offset(it.x * size.width,it.y * size.height) }
                            route.zipWithNext().forEach { (from, to) ->
                                drawLine(Color(0xFF777D80), from, to, strokeWidth = 19f)
                                drawLine(Color(0xFFFFD200), from, to, strokeWidth = 5f)
                            }
                            drawCircle(Color.White, 14f, route.last())
                            val leg = (vehicle * 3).toInt().coerceIn(0,2)
                            drawCircle(Color(0xFFFFD200), 12f, route[leg] + (route[leg+1]-route[leg]) * (vehicle*3-leg))
                        }
                })
            }
        }
        val directory = context.noBackupFilesDir
        fun capture(name: String) {
            compose.waitForIdle()
            File(directory, "arrival-$palette-$name.png").outputStream().use {
                assertTrue(compose.onNodeWithTag("driver-screen").captureToImage().asAndroidBitmap()
                    .compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            if (video) Thread.sleep(950)
        }
        val slider = compose.onNodeWithTag("arrival-confirmation")
        compose.onNodeWithText("Na ceste k zákazníkovi").assertIsDisplayed()
        capture("01-en-route")
        if (video) for (step in 1..8) {
            compose.runOnIdle { vehicle = .12f + step * .089f }
            Thread.sleep(120)
        }
        compose.runOnIdle { vehicle = .93f; ui = assigned.copy(arrivalOutcome = ArrivalOutcome.INSIDE_ZONE) }
        assertTrue(submitted.isEmpty())
        capture("02-inside")
        slider.assertIsEnabled()
        val rail = slider.captureToImage().asAndroidBitmap()
        val railLuminance = android.graphics.Color.luminance(rail.getPixel(rail.width-16, rail.height/2))
        assertTrue(if (light) railLuminance > .8f else railLuminance < .3f)
        compose.confirmArrival()
        slider.assertIsNotEnabled()
        capture("03-sending")
        compose.runOnIdle { ui = ui.copy(busy = "Overujeme stav jazdy…", feedback = "pending") }
        capture("04-checking")
        compose.runOnIdle { ui = assigned.copy(page = DriverPage.ARRIVED) }
        compose.onNodeWithText("Ste na mieste").assertIsDisplayed()
        capture("05-arrived")

        compose.runOnIdle { vehicle = .52f; ui = assigned }
        capture("06-outside")
        compose.confirmArrival()
        assertEquals(listOf(ArrivalMode.STANDARD, ArrivalMode.MANUAL), submitted)
        compose.runOnIdle { ui = assigned.copy(page = DriverPage.ARRIVED) }
        capture("07-manual-arrived")
        compose.runOnIdle { ui = assigned.copy(arrivalOutcome = ArrivalOutcome.GPS_INACCURATE) }
        capture("08-inaccurate")
        compose.runOnIdle { ui = assigned.copy(arrivalOutcome = ArrivalOutcome.GPS_UNAVAILABLE) }
        capture("09-gps-unavailable")
        compose.runOnIdle { ui = assigned.copy(feedback = "connection", rideStale = true, enabled = false) }
        slider.assertIsNotEnabled()
        capture("10-offline")
        compose.onNodeWithText("Obnoviť pripojenie").performClick()
        slider.assertIsEnabled()
        assertEquals(1, reads)
        assertEquals(2, submitted.size)
        capture("11-recovered")
    }
}
