package eu.taxido.mobile

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.TaxidoTheme
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.ride.RideTrip
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*

class DriverHistoryDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val id = UUID.fromString("10000000-0000-4000-8000-000000000001")
    private val now = Instant.parse("2026-11-26T08:10:00Z")
    private val ride = DriverHistoryRide(id, "COMPLETED", now, null, null, now, "ECONOMY", BigDecimal("12.70"),
        "EUR", "CARD", RideTrip(BigDecimal("2500"), BigDecimal("600")))
    private val page = DriverHistoryPage(listOf(ride), 0, 10, true)

    @Test fun loadingEmptyRetryAndPagingUseTheSameHistoryScreen() {
        val state = mutableStateOf(DriverHistoryState(loading = true))
        val online = mutableStateOf(false)
        var driven = 0
        var refreshed = 0
        var more = 0
        compose.setContent {
            TaxidoTheme { DriverHistoryScreen(state.value, { driven++ }, { refreshed++ }, { more++ }, {}, {}, online = online.value) }
        }
        compose.onNodeWithContentDescription("Načítavame históriu…").assertIsDisplayed()
        compose.runOnIdle { state.value = DriverHistoryState(failure = Failure.NETWORK) }
        compose.onNodeWithText("Zatiaľ žiadne jazdy").assertDoesNotExist()
        compose.onNodeWithText("Začať jazdiť").assertDoesNotExist()
        compose.onNodeWithText("Skúsiť znova").reveal().performClick()
        compose.runOnIdle {
            assertEquals(1, refreshed)
            state.value = DriverHistoryState(page = DriverHistoryPage(emptyList(), 0, 10, false))
        }
        compose.onNodeWithText("Zatiaľ žiadne jazdy").reveal().assertIsDisplayed()
        compose.onNodeWithText("Začať jazdiť").reveal().performClick()
        compose.runOnIdle { assertEquals(1, driven); online.value = true }
        compose.onNodeWithText("Začať jazdiť").assertDoesNotExist()
        compose.onNodeWithText("Späť na mapu").reveal().performClick()
        compose.onNodeWithContentDescription("Obnoviť históriu").reveal().performClick()
        compose.runOnIdle { assertEquals(2, driven); assertEquals(2, refreshed) }
        compose.runOnIdle { state.value = DriverHistoryState(page = page) }
        compose.onNodeWithTag("driver-history").performScrollToNode(hasText("Načítať ďalšie jazdy"))
        compose.onNodeWithText("Načítať ďalšie jazdy").performClick()
        compose.runOnIdle { assertEquals(1, more) }
    }

    @Test fun pullRefreshesTheListOnceKeepsRidesOnFailureAndIsOffInTheDetail() {
        val state = mutableStateOf(DriverHistoryState(page = page))
        var refreshed = 0
        compose.setContent {
            TaxidoTheme { DriverHistoryScreen(state.value, {}, { refreshed++ }, {}, {}, {}) }
        }
        fun pull() = compose.onNodeWithTag("driver-history").performTouchInput { swipeDown() }
        pull()
        compose.runOnIdle {
            assertEquals(1, refreshed)
            state.value = DriverHistoryState(page = page, refreshing = true)
        }
        compose.onNodeWithTag("history-ride-$id").assertIsDisplayed()
        pull()
        compose.runOnIdle {
            assertEquals(1, refreshed)
            state.value = DriverHistoryState(page = page, refreshFailure = Failure.NETWORK)
        }
        compose.onNodeWithTag("history-ride-$id").assertIsDisplayed()
        compose.onNodeWithText("Bez pripojenia. Zobrazené sú predchádzajúce údaje.").assertIsDisplayed()
        compose.onNodeWithText("Skúsiť znova").performClick()
        compose.runOnIdle {
            assertEquals(2, refreshed)
            state.value = DriverHistoryState(page = page, selected = id,
                detail = DriverHistoryDetail(ride, null, DriverHistoryPayment("CAPTURED", "GOPAY", "SANDBOX", null)))
        }
        pull()
        compose.runOnIdle { assertEquals(2, refreshed) }
        compose.onNodeWithTag("history-detail-$id").assertExists()
    }

    @Test fun tripMetricsAtTwoHundredPercentAndPaymentRemainIndependentOfRideState() {
        val state = mutableStateOf(DriverHistoryState(page = page, selected = id,
            detail = DriverHistoryDetail(ride.copy(status = "ABORTED"), null,
                DriverHistoryPayment("VOIDED", "GOPAY", "SANDBOX", "REVIEW"))))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                Box(Modifier.requiredSize(350.dp, 520.dp)) {
                    TaxidoTheme {
                        DriverHistoryScreen(state.value, {}, {}, {}, {}, { state.value = DriverHistoryState(page = page) })
                    }
                }
            }
        }
        compose.onNodeWithText("Jazda ukončená").reveal().assertIsDisplayed()
        compose.onNodeWithTag("history-detail-$id").assertExists()
        compose.onNodeWithText(id.toString(), substring = true).assertDoesNotExist()
        compose.onNodeWithTag("driver-history").performScrollToNode(hasText("Vzdialenosť · 2,5 km"))
        compose.onNodeWithText("Vzdialenosť · 2,5 km").assertExists()
        compose.onNodeWithTag("driver-history").performScrollToNode(hasTestTag("history-payment-status"))
        compose.onNodeWithTag("history-payment-status").assertTextEquals("Autorizácia uvoľnená")
        compose.onNodeWithText("Platobná operácia vyžaduje kontrolu.").assertExists()
        compose.onNodeWithText("Úhrada potvrdená").assertDoesNotExist()
        compose.onNodeWithTag("driver-history").performScrollToIndex(0)
        compose.onNodeWithContentDescription("Späť").performClick()
        compose.onNodeWithTag("history-ride-$id").assertHasClickAction()
        compose.onNodeWithTag("history-payment-status").assertDoesNotExist()
    }
}
