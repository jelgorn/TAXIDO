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
import eu.taxido.mobile.feature.earnings.*
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import org.junit.Rule
import org.junit.Test

class EarningsUiDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val zero = BigDecimal("0.00")
    private val value = BigDecimal("9.00")

    @Test fun loadingFailureRetryAndEmptySummaryAreDistinct() {
        val state = mutableStateOf<EarningsState>(EarningsState.Loading)
        var refreshed = 0
        var driven = 0
        compose.setContent {
            TaxidoTheme {
                EarningsScreen(state.value, { driven++ }, {
                    refreshed++
                    state.value = EarningsState.Ready(EarningsSummary("EUR", 0, zero, zero, zero, zero, zero),
                        EarningsPage(emptyList(), 0, 20, false))
                }, {})
            }
        }
        compose.onNodeWithContentDescription("Načítavame zárobky…").assertIsDisplayed().assert(hasClickAction().not())
        compose.runOnIdle { state.value = EarningsState.Failed(Failure.UNAVAILABLE) }
        compose.onNodeWithText("Služba zárobkov je dočasne nedostupná.").assertIsDisplayed()
        compose.onNodeWithTag("earnings-total").assertDoesNotExist()
        compose.onNodeWithText("Zatiaľ bez zárobkov").assertDoesNotExist()
        compose.onNodeWithText("Začať jazdiť").assertDoesNotExist()
        compose.onNodeWithText("Skúsiť znova").performClick()
        compose.onNodeWithTag("earnings-total").assertTextEquals(formatEarnings(zero))
        reveal("Zatiaľ bez zárobkov").assertIsDisplayed()
        reveal("Začať jazdiť").performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(1 to 1, refreshed to driven) }
        val ready = state.value as EarningsState.Ready
        for (kept in listOf(ready.copy(refreshing = true), ready.copy(refreshFailure = Failure.NETWORK))) {
            compose.runOnIdle { state.value = kept }
            compose.onNodeWithTag("earnings-list").performScrollToNode(hasTestTag("earnings-total"))
            compose.onNodeWithTag("earnings-total").assertTextEquals(formatEarnings(zero))
        }
        compose.onNodeWithTag("earnings-list").performScrollToIndex(0)
        compose.onNodeWithText("Bez pripojenia. Zobrazené sú predchádzajúce údaje.").assertIsDisplayed()
        compose.onNodeWithTag("earnings-list").performTouchInput { swipeDown() }
        compose.onNodeWithText("Bez pripojenia. Zobrazené sú predchádzajúce údaje.").assertDoesNotExist()
        compose.onNodeWithTag("earnings-total").assertTextEquals(formatEarnings(zero))
        compose.runOnIdle { state.value = EarningsState.Failed(Failure.STALE) }
        compose.onNodeWithTag("earnings-total").assertDoesNotExist()
        reveal("Na zobrazenie zárobkov sa znova prihláste.").assertIsDisplayed()
        compose.onNodeWithText("Skúsiť znova").assertDoesNotExist()
    }

    @Test fun compactLandscapeAtLargeFontScrollsPagesAndRefreshes() {
        val pending = DriverEarning(UUID.randomUUID(), UUID.randomUUID(), Instant.parse("2026-11-06T12:00:00Z"),
            "EUR", BigDecimal("10.00"), BigDecimal("1.00"), value, EarningsStatus.EARNING_RECORDED)
        val confirmed = pending.copy(earningId = UUID.randomUUID(), bookingId = UUID.randomUUID(),
            status = EarningsStatus.PAYMENT_CONFIRMED_DEMO)
        val totals = EarningsSummary("EUR", 2, BigDecimal("20.00"), BigDecimal("2.00"), BigDecimal("18.00"), value, value)
        val state = mutableStateOf<EarningsState>(EarningsState.Ready(totals, EarningsPage(listOf(pending), 0, 20, true)))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                Box(Modifier.requiredSize(350.dp, 275.dp)) {
                    TaxidoTheme {
                        EarningsScreen(state.value, {}, { state.value = EarningsState.Refreshing }, {
                            state.value = EarningsState.Ready(totals, EarningsPage(listOf(pending, confirmed), 1, 20, false))
                        })
                    }
                }
            }
        }
        reveal("Čaká na potvrdenie").assertIsDisplayed()
        reveal("Načítať ďalšie").assertHasClickAction().performClick()
        val entry = hasText("Potvrdené") and hasAnyAncestor(hasTestTag("earnings-entry"))
        compose.onNodeWithTag("earnings-list").performScrollToNode(entry)
        compose.onNode(entry).assertIsDisplayed()
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasContentDescription("Obnoviť zárobky"))
        compose.onNodeWithContentDescription("Obnoviť zárobky").assertIsDisplayed().performClick()
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasContentDescription("Obnovujeme zárobky…"))
        compose.onNodeWithContentDescription("Obnovujeme zárobky…").assertIsDisplayed().assert(hasClickAction().not())
        compose.onNodeWithTag("earnings-entry").assertDoesNotExist()
    }

    @Test fun sandboxShowsDailyNetAndRefundBreakdownWithLegacySwitch() {
        val booking = UUID.randomUUID()
        val day = EarningsSummary("EUR", 1, zero, zero, zero, zero, zero)
        val date = java.time.LocalDate.of(2026, 11, 26)
        val totals = day.copy(sandbox = SandboxEarningsScope(date, day, 0))
        val record = DriverEarning(booking, booking, Instant.parse("2026-11-26T12:00:00Z"),
            "EUR", BigDecimal("2.46"), BigDecimal("0.25"), BigDecimal("2.21"),
            EarningsStatus.REFUNDED, SandboxEarningTerms(1, BigDecimal("0.10"), "REFUNDED", BigDecimal("-2.21"), zero))
        val switched = mutableStateOf(false)
        compose.setContent { TaxidoTheme {
            EarningsScreen(EarningsState.Ready(totals, EarningsPage(listOf(record), 0, 20, false), days = mapOf(date to day)),
                {}, {}, {}, sandboxSelected = true) { switched.value = true }
        } }
        reveal("Zobraziť historickú evidenciu").performClick()
        compose.runOnIdle { org.junit.Assert.assertTrue(switched.value) }
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasTestTag("earnings-today"))
        compose.onNodeWithTag("earnings-today").assertTextEquals(formatEarnings(zero))
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasTestTag("earnings-entry"))
        compose.onNode(hasText("Platba vrátená") and hasClickAction()).performClick()
        reveal("Korekcia").assertIsDisplayed()
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasTestTag("sandbox-entry-status"))
        compose.onNodeWithTag("sandbox-entry-status").assertTextEquals("Platba vrátená")
    }

    private fun reveal(label: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasText(label))
        return compose.onNodeWithText(label)
    }
}
