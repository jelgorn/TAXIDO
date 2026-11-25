package eu.taxido.customer

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.core.maps.GoogleCustomerMapAdapter
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.route.*
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Synthetic presentation capture; production FLAG_SECURE remains enabled. */
class RidePresentationDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val dark = mutableStateOf(false)
    private val font = mutableFloatStateOf(1f)
    private val state = mutableStateOf(RideState())
    private val list = mutableStateOf(false)
    private val dialog = mutableStateOf(false)
    private var cancelled = 0
    private val id = UUID.fromString("63e4567e-e89b-12d3-a456-426614174000")
    private val now = Instant.parse("2026-10-29T12:00:00Z")
    private fun detail(status: BookingStatus) = BookingView(id, UUID.randomUUID(), UUID.randomUUID(), status, now,
        BookingContact("Žofia Testová", "+421900000025"), BookingPrice(UUID.randomUUID(), VehicleCategory.ECONOMY, "2.00".toBigDecimal(), "0.46".toBigDecimal(), "2.46".toBigDecimal()),
        listOf(BookingStop(0, "PICKUP", syntheticPoint().coordinates), BookingStop(1, "VIA", syntheticPoint("48.15", "17.15").coordinates), BookingStop(2, "DROPOFF", syntheticPoint("48.2", "17.2").coordinates)))
    private fun capture(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext; val config = context.resources.configuration
        java.io.File(context.noBackupFilesDir, "cust03-b-${config.screenWidthDp}x${config.screenHeightDp}-$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    @Test fun statusAssignmentHistoryAndCancelDialogRemainAccessible() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, font.floatValue)) {
                TaxidoDesignTheme(dark.value) {
                    Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), color = LocalTaxidoColors.current.background) {
                        if (list.value) TaxidoFormLayout("Moje jazdy", "Dve samostatné serverové objednávky") {
                            for (itemId in listOf(id, UUID.fromString("73e4567e-e89b-12d3-a456-426614174000"))) BookingHistoryRow(
                                BookingListItem(itemId, UUID.randomUUID(), BookingStatus.COMPLETED, now, VehicleCategory.ECONOMY, "2.46".toBigDecimal())) {}
                        } else ActiveBookingScreen(state.value, GoogleCustomerMapAdapter(false), { dialog.value = true }, {}, {}, {})
                        if (dialog.value) CancelConfirmationDialog({ dialog.value = false }, { cancelled++; dialog.value = false })
                    }
                }
            }
        }
        for (status in listOf(BookingStatus.SEARCHING, BookingStatus.ASSIGNED)) {
            for (isDark in listOf(false, true)) for (scale in listOf(1f, 2f)) {
                compose.runOnIdle {
                    dark.value = isDark; font.floatValue = scale
                    state.value = RideState(id = id, detail = detail(status), fresh = true, assignment = if (status == BookingStatus.ASSIGNED)
                        BookingAssignment(id, status, UUID.randomUUID(), UUID.randomUUID(), "TEST123", "Test", "Sedan", VehicleCategory.ECONOMY) else null)
                }
                compose.onNodeWithText((if (status.active()) status.label() else status.receiptTitle())).performScrollTo().assertIsDisplayed()
                if (status == BookingStatus.SEARCHING) compose.onNodeWithText("Zrušiť jazdu").performScrollTo().assertHeightIsAtLeast(48.dp)
                else compose.onNodeWithText("EČV TEST123").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText((if (status.active()) status.label() else status.receiptTitle())).performScrollTo()
                capture("${status.name.lowercase()}-${if (isDark) "dark" else "light"}-font${(scale * 100).toInt()}")
            }
        }
        compose.runOnIdle { state.value = RideState(id = id, detail = detail(BookingStatus.SEARCHING), fresh = true) }
        compose.onNodeWithText("Zrušiť jazdu").performScrollTo().performClick()
        compose.onNodeWithText("Potvrdiť zrušenie").assertHeightIsAtLeast(48.dp); capture("cancel-dialog")
        Espresso.pressBack(); compose.waitForIdle(); assertEquals(0, cancelled)
        for (status in BookingStatus.entries.filter { it != BookingStatus.SEARCHING && it != BookingStatus.ASSIGNED }) {
            compose.runOnIdle { state.value = RideState(id = id, detail = detail(status), fresh = true) }
            compose.onNodeWithText((if (status.active()) status.label() else status.receiptTitle())).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Zrušiť jazdu").assertDoesNotExist()
        }
        capture("unknown")
        compose.runOnIdle { state.value = state.value.copy(fresh = false, cancelUnknown = true) }
        compose.onNodeWithText("Výsledok zrušenia nie je potvrdený.", substring = true).performScrollTo().assertExists(); capture("cancel-unknown")
        compose.runOnIdle { list.value = true }
        compose.onAllNodesWithContentDescription("Detail jazdy").assertCountEquals(2)
        compose.onAllNodesWithContentDescription("Detail jazdy")[1].performScrollTo().assertIsDisplayed(); capture("history-multiple")
    }
}
