package eu.taxido.customer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.network.BookingScope
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.route.VehicleCategory
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Synthetic, assertion-only presentation checks (no screenshots). Compile-checked; run on a device only with approval. */
class RideHistoryDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val dark = mutableStateOf(false)
    private val font = mutableFloatStateOf(1f)
    private val state = mutableStateOf(RideState(loaded = true))
    private val long = "Dlhá testovacia ulica a adresa v meste ".repeat(8)
    private fun trip(status: BookingStatus, method: String = "CARD") = BookingListItem(UUID.randomUUID(), UUID.randomUUID(), status,
        Instant.parse("2026-10-29T12:00:00Z"), VehicleCategory.ECONOMY, "12.50".toBigDecimal(), method,
        listOf(BookingRouteLabel(0, "PICKUP", null, long), BookingRouteLabel(1, "DROPOFF", null, long)))

    @Composable private fun Host(content: @Composable () -> Unit) = CompositionLocalProvider(LocalDensity provides Density(1f, font.floatValue)) {
        Box(Modifier.requiredSize(if (font.floatValue >= 2f) 320.dp else 412.dp, 600.dp)) { TaxidoDesignTheme(dark.value) { Surface { content() } } }
    }

    @Test fun historyStatesAreReachableInLightDarkAndLargeFont() {
        compose.setContent { Host { RideListScreen(state.value, BookingScope.HISTORY, {}, {}, {}, {}, {}) } }
        compose.onNodeWithText("Zatiaľ žiadne jazdy").assertIsDisplayed()
        compose.onNodeWithText("Objednať jazdu").assertHasClickAction()
        for (isDark in listOf(false, true)) for (scale in listOf(1f, 2f)) {
            compose.runOnIdle {
                dark.value = isDark; font.floatValue = scale
                state.value = RideState(loaded = true, cursor = "next",
                    items = listOf(trip(BookingStatus.COMPLETED), trip(BookingStatus.CANCELLED, "CASH")))
            }
            compose.onAllNodesWithContentDescription("Detail jazdy").assertCountEquals(2)
            compose.onAllNodesWithContentDescription("Detail jazdy")[1].performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Načítať ďalšie").performScrollTo().assertIsDisplayed().assertHasClickAction()
                .assertHeightIsAtLeast(48.dp)
            compose.onNodeWithText("Obnoviť zoznam").performScrollTo().assertIsDisplayed().assertHasClickAction()
        }
    }

    @Test fun unavailableServerKeepsRetryReachable() {
        compose.setContent { Host { RideListScreen(state.value, BookingScope.HISTORY, {}, {}, {}, {}, {}) } }
        compose.runOnIdle { state.value = RideState(loaded = false, failure = eu.taxido.customer.core.network.Failure.NETWORK) }
        compose.onNodeWithText("Obnoviť zoznam").performScrollTo().assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
    }

    @Test fun completedRideSectionsShowPaidByCardOnlyForConfirmedCapture() {
        val base = BookingView(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), BookingStatus.COMPLETED, Instant.parse("2026-10-29T12:00:00Z"),
            BookingContact("Žofia Testová", "+421900000025"),
            BookingPrice(UUID.randomUUID(), VehicleCategory.ECONOMY, "2.00".toBigDecimal(), "0.46".toBigDecimal(), "2.46".toBigDecimal()),
            listOf(BookingStop(0, "PICKUP", null, null, long), BookingStop(1, "DROPOFF", null, null, long)), paymentMethod = "CARD")
        val ride = mutableStateOf(base.copy(payment = BookingPayment("GOPAY", "AUTHORIZED", "SANDBOX")))
        compose.setContent { Host { Column(Modifier.fillMaxSize().scrolling(androidx.compose.foundation.rememberScrollState())) {
            CompletedRideRouteSection(ride.value); CompletedRidePaymentSection(ride.value, true)
        } } }
        compose.onNodeWithText("Platba sa spracúva").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Zaplatené kartou").assertDoesNotExist()
        compose.runOnIdle { ride.value = base.copy(payment = BookingPayment("GOPAY", "CAPTURED", "SANDBOX")) }
        compose.onNodeWithText("Zaplatené kartou").performScrollTo().assertIsDisplayed()
    }
}

private fun Modifier.scrolling(state: androidx.compose.foundation.ScrollState): Modifier = this.then(Modifier.verticalScroll(state))
