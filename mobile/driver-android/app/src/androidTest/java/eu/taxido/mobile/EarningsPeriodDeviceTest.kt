package eu.taxido.mobile

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.DriverStyle
import eu.taxido.mobile.core.ui.TaxidoTheme
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.earnings.*
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Earnings and history on the real section layout with the navigation pill, synthetic amounts only. */
class EarningsPeriodDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val today = LocalDate.of(2026, 11, 26)
    private var dark by mutableStateOf(false)
    private var font by mutableFloatStateOf(1f)

    private fun day(vararg rides: String) = EarningsSummary("EUR", rides.size.toLong(), sum(rides) , BigDecimal("0.00"), sum(rides),
        BigDecimal("0.00"), sum(rides))
    private fun sum(rides: Array<out String>) = rides.fold(BigDecimal("0.00")) { a, b -> a + BigDecimal(b) }
    private val days = EarningsPeriod.MONTH.days(today).associateWith { date ->
        when (date.dayOfMonth % 7) {
            1 -> day()
            2 -> day("18.40", "9.10")
            3 -> day("31.20", "12.35", "22.10")
            4 -> day("14.90")
            5 -> day("27.60", "16.05")
            6 -> day("41.30", "19.80", "8.75", "13.20")
            else -> day("22.45", "10.15")
        }
    }
    private val history = EarningsPage(listOf("22.10", "12.35", "31.20").mapIndexed { index, amount ->
        val booking = UUID(1, 9L - index)
        DriverEarning(booking, booking, today.minusDays(index.toLong()).atTime(LocalTime.of(15 - index, 20)).toInstant(ZoneOffset.UTC),
            EarningsPaymentMethod.CARD, "EUR", BigDecimal(amount), BigDecimal("0.00"), BigDecimal(amount), EarningsStatus.CONFIRMED,
            SandboxEarningTerms(1, BigDecimal("0.00"), "CAPTURED", BigDecimal("0.00"), BigDecimal(amount)))
    }, 0, 20, false)
    private val content = EarningsState.Ready(days.values.toList().total().copy(sandbox = SandboxEarningsScope(today, days.getValue(today), 0)),
        history, days = days)
    private val empty = EarningsState.Ready(day().copy(sandbox = SandboxEarningsScope(today, day(), 0)),
        EarningsPage(emptyList(), 0, 20, false), days = mapOf(today to day()))

    private fun show(destination: DriverDestination, content: @Composable (androidx.compose.ui.unit.Dp) -> Unit) = compose.setContent {
        val configuration = Configuration(LocalConfiguration.current).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        CompositionLocalProvider(LocalConfiguration provides configuration,
            LocalDensity provides Density(LocalDensity.current.density, font)) {
            TaxidoTheme {
                Box(Modifier.fillMaxSize().background(DriverStyle.background).windowInsetsPadding(WindowInsets.safeDrawing)) {
                    DriverNavigationHost(destination, true, {}) { content(it) }
                }
            }
        }
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("q2Capture") != "true") return
        val target = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "q2-$name.png")
        target.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun periodFilterDrivesTheTotalAndTheChartPicksOneDay() {
        var state by mutableStateOf<EarningsState>(content)
        show(DriverDestination.EARNINGS) { inset ->
            EarningsScreen(state, {}, {}, {}, true, inset, select = { state = content.copy(period = it) }) {}
        }
        fun total(tag: String, value: EarningsSummary) =
            compose.onNodeWithTag(tag).assertTextEquals(formatEarnings(value.totalDriverEarnings))
        total("earnings-today", days.getValue(today))
        compose.onNodeWithTag("earnings-chart").assertDoesNotExist()
        compose.onNodeWithText("Týždeň").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Týždeň").assertIsSelected()
        val week = EarningsPeriod.WEEK.days(today).map { days.getValue(it) }
        total("earnings-period", week.total())
        val chart = compose.onNodeWithTag("earnings-chart").assertIsDisplayed()
        // Tuesday is the second of seven places.
        chart.performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 1.5f / 7, height / 2f)) }
        total("earnings-period", week[1])
        compose.onNodeWithText("utorok 24. 11.").assertIsDisplayed()
        for (night in listOf(false, true)) {
            compose.runOnIdle { dark = night }
            compose.waitForIdle()
            capture("earnings-day-selected-${if (night) "dark" else "light"}")
        }
        chart.performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 6.5f / 7, height / 2f)) }
        total("earnings-period", week[1])
        chart.performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 1.5f / 7, height / 2f)) }
        total("earnings-period", week.total())
        compose.onNodeWithText("Mesiac").performClick()
        total("earnings-period", days.values.toList().total())
        chart.performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        chart.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, dayDescription(today.withDayOfMonth(3),
            days.getValue(today.withDayOfMonth(3)))))
        total("earnings-period", days.getValue(today.withDayOfMonth(3)))
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasText("Po dňoch"))
        compose.onNodeWithText("Po dňoch").performClick()
        compose.onNodeWithTag("earnings-days").onChildren().filter(hasText("jazd", substring = true)).onFirst().assertExists()
        compose.runOnIdle { state = content.copy(period = EarningsPeriod.MONTH, days = mapOf(today to days.getValue(today)), periodFailure = Failure.NETWORK) }
        compose.onNodeWithTag("earnings-list").performScrollToIndex(0)
        compose.onNodeWithTag("earnings-period").assertDoesNotExist()
        compose.onNodeWithText("Bez pripojenia. Zvolené obdobie sa nenačítalo.").assertIsDisplayed()
        compose.onNodeWithText("Skúsiť znova").assertHasClickAction()
    }

    @Test fun everyStateKeepsItsContentReadableInBothThemesAndAtDoubleFont() {
        var state by mutableStateOf<EarningsState>(content)
        show(DriverDestination.EARNINGS) { inset -> EarningsScreen(state, {}, {}, {}, true, inset) {} }
        val states = listOf("content" to content, "content-week" to content.copy(period = EarningsPeriod.WEEK),
            "content-month" to content.copy(period = EarningsPeriod.MONTH), "empty" to empty, "loading" to EarningsState.Loading,
            "error" to EarningsState.Failed(Failure.UNAVAILABLE), "offline" to content.copy(refreshFailure = Failure.NETWORK),
            "offline-first-load" to EarningsState.Failed(Failure.NETWORK))
        if (InstrumentationRegistry.getArguments().getString("q2Capture") == "true") for (night in listOf(false, true)) for ((name, value) in states) {
            compose.runOnIdle { dark = night; state = value }
            compose.waitForIdle()
            capture("earnings-$name-${if (night) "dark" else "light"}")
        }
        for (value in listOf(content.copy(period = EarningsPeriod.MONTH), empty)) {
            compose.runOnIdle { state = value; font = 2f }
            compose.onNodeWithTag("earnings-list").performScrollToNode(hasText("Mesiac").or(hasText("Začať jazdiť")))
            compose.onNodeWithTag("earnings-list").performScrollToNode(hasText("Testovacia evidencia. Zárobky nie sú vyplatiteľné."))
            compose.onNodeWithTag("earnings-list").performTouchInput { repeat(4) { swipeUp() } }
            val last = compose.onNodeWithText("Zobraziť historickú evidenciu").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(last.bottom <= compose.onNodeWithTag("driver-navigation").fetchSemanticsNode().boundsInRoot.top)
        }
        capture("earnings-empty-font200")
        compose.runOnIdle { state = content.copy(period = EarningsPeriod.WEEK) }
        compose.onNodeWithTag("earnings-list").performScrollToIndex(0)
        capture("earnings-content-font200")
    }

    @Test fun emptyHistoryShowsItsIllustrationInBothThemes() {
        show(DriverDestination.HISTORY) { inset ->
            DriverHistoryScreen(DriverHistoryState(page = DriverHistoryPage(emptyList(), 0, 10, false)), {}, {}, {}, {}, {}, inset)
        }
        for (night in listOf(false, true)) {
            compose.runOnIdle { dark = night }
            compose.onNodeWithText("Začať jazdiť").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            capture("history-empty-${if (night) "dark" else "light"}")
        }
    }
}
