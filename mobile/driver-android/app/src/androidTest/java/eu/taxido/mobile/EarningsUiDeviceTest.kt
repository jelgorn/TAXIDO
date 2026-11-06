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
        compose.setContent {
            TaxidoTheme {
                EarningsScreen(state.value, {}, {
                    state.value = EarningsState.Ready(EarningsSummary("EUR", 0, zero, zero, zero, zero, zero),
                        EarningsPage(emptyList(), 0, 20, false))
                }, {})
            }
        }
        compose.onNodeWithText("Načítavame zárobky…").assertIsDisplayed().assertIsNotEnabled()
        compose.runOnIdle { state.value = EarningsState.Failed(Failure.UNAVAILABLE) }
        compose.onNodeWithText("Služba zárobkov je dočasne nedostupná.").assertIsDisplayed()
        compose.onNodeWithTag("earnings-total").assertDoesNotExist()
        compose.onNodeWithText("Skúsiť znova").performClick()
        compose.onNodeWithTag("earnings-total").assertTextEquals(formatEarnings(zero))
        reveal("Zatiaľ nemáte evidované zárobky.").assertIsDisplayed()
    }

    @Test fun compactLandscapeAtLargeFontScrollsCashAndCardPagesAndRefreshes() {
        val cash = DriverEarning(UUID.randomUUID(), UUID.randomUUID(), Instant.parse("2026-11-06T12:00:00Z"),
            EarningsPaymentMethod.CASH, "EUR", BigDecimal("10.00"), BigDecimal("1.00"), value, EarningsStatus.EARNING_RECORDED)
        val card = cash.copy(earningId = UUID.randomUUID(), bookingId = UUID.randomUUID(),
            paymentMethod = EarningsPaymentMethod.CARD, status = EarningsStatus.PAYMENT_CONFIRMED_DEMO)
        val totals = EarningsSummary("EUR", 2, BigDecimal("20.00"), BigDecimal("2.00"), BigDecimal("18.00"), value, value)
        val state = mutableStateOf<EarningsState>(EarningsState.Ready(totals, EarningsPage(listOf(cash), 0, 20, true)))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                Box(Modifier.requiredSize(350.dp, 275.dp)) {
                    TaxidoTheme {
                        EarningsScreen(state.value, {}, { state.value = EarningsState.Refreshing }, {
                            state.value = EarningsState.Ready(totals, EarningsPage(listOf(cash, card), 1, 20, false))
                        })
                    }
                }
            }
        }
        reveal("Hotovosť (CASH)").assertIsDisplayed()
        reveal("Evidované · čaká na potvrdenie").assertIsDisplayed()
        reveal("Načítať ďalšie").assertHasClickAction().performClick()
        reveal("Karta (CARD)").assertIsDisplayed()
        reveal("Koniec histórie").assertIsDisplayed()
        reveal("Obnoviť zárobky").performClick()
        reveal("Obnovujeme zárobky…").assertIsNotEnabled()
        compose.onNodeWithText("Karta (CARD)").assertDoesNotExist()
    }

    private fun reveal(label: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasText(label))
        return compose.onNodeWithText(label)
    }
}
