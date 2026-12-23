package eu.taxido.customer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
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

    /** The list is lazy: a row outside the viewport exists only after scrolling to it. */
    private fun ride(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag(RIDE_LIST_TAG).performScrollToNode(matcher)
        return compose.onNode(matcher)
    }

    @Test fun historyStatesAreReachableInLightDarkAndLargeFont() {
        compose.setContent { Host { RideListScreen(state.value, BookingScope.HISTORY, {}, {}, {}, {}, {}) } }
        compose.onNodeWithText("Zatiaľ žiadne jazdy").assertIsDisplayed()
        compose.onNodeWithText("Objednať jazdu").assertHasClickAction()
        for (isDark in listOf(false, true)) for (scale in listOf(1f, 2f)) {
            val rides = listOf(trip(BookingStatus.COMPLETED), trip(BookingStatus.CANCELLED, "CASH"))
            compose.runOnIdle {
                dark.value = isDark; font.floatValue = scale
                state.value = RideState(loaded = true, cursor = "next", items = rides)
            }
            for (item in rides) ride(hasTestTag("booking-${item.id}")).assertIsDisplayed().assertHasClickAction()
                .assert(hasContentDescription("Detail jazdy"))
            ride(hasText("Načítať ďalšie")).performScrollTo().assertIsDisplayed().assertHasClickAction()
                .assertHeightIsAtLeast(48.dp)
            compose.onNodeWithContentDescription("Obnoviť zoznam").assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        }
    }

    @Test fun unavailableServerKeepsRetryReachable() {
        compose.setContent { Host { RideListScreen(state.value, BookingScope.HISTORY, {}, {}, {}, {}, {}) } }
        compose.runOnIdle { state.value = RideState(loaded = false, failure = eu.taxido.customer.core.network.Failure.NETWORK) }
        compose.onNodeWithText("Skúsiť znova").performScrollTo().assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
    }

    @Test fun pullRefreshesOnceAndKeepsRidesWhileSkeletonIsForTheFirstLoadOnly() {
        var refreshes = 0
        val item = trip(BookingStatus.COMPLETED).copy(stops = emptyList())
        compose.setContent { Host { RideListScreen(state.value, BookingScope.HISTORY, {}, {}, {},
            { refreshes++; state.value = state.value.copy(loading = true, failure = null) }, {}) } }
        compose.runOnIdle { state.value = RideState(loading = true) }
        compose.onNodeWithContentDescription("Načítavame jazdy…").assertIsDisplayed()
        compose.runOnIdle { state.value = RideState(loaded = true, items = listOf(item)) }
        compose.onNodeWithContentDescription("Načítavame jazdy…").assertDoesNotExist()
        repeat(2) { compose.onNodeWithTag(RIDE_LIST_TAG).performTouchInput { swipeDown() } }
        compose.runOnIdle { assertEquals(1, refreshes); assertTrue(state.value.refreshing) }
        compose.onNodeWithContentDescription("Načítavame jazdy…").assertDoesNotExist()
        compose.onNodeWithTag("booking-${item.id}").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(loading = false, failure = eu.taxido.customer.core.network.Failure.NETWORK) }
        compose.onNodeWithText("Spojenie sa prerušilo. Skontrolujte pripojenie.").assertIsDisplayed()
        compose.onNodeWithTag("booking-${item.id}").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(1_000) // The indicator leaves shortly after the read has ended.
        compose.onNodeWithTag(RIDE_LIST_TAG).performTouchInput { swipeDown() }
        compose.runOnIdle { assertEquals(2, refreshes) }
    }

    @Test fun rowSkeletonHasTheHeightOfARealRowAlsoWithLargeFont() {
        val item = trip(BookingStatus.COMPLETED).copy(stops = listOf(BookingRouteLabel(0, "PICKUP", null, "Testovacia 1"), BookingRouteLabel(1, "DROPOFF", null, "Testovacia 2")))
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, font.floatValue)) { TaxidoDesignTheme(false) {
            Column(Modifier.requiredWidth(600.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                Box(Modifier.testTag("skeleton-row")) { BookingRowSkeleton() }
                Box(Modifier.testTag("real-row")) { BookingHistoryRow(item) {} }
            }
        } } }
        for (scale in listOf(1f, 2f)) {
            compose.runOnIdle { font.floatValue = scale }
            val real = compose.onNodeWithTag("real-row").getUnclippedBoundsInRoot()
            val skeleton = compose.onNodeWithTag("skeleton-row").getUnclippedBoundsInRoot()
            assertEquals("font $scale", (real.bottom - real.top).value, (skeleton.bottom - skeleton.top).value, 2f)
        }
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
