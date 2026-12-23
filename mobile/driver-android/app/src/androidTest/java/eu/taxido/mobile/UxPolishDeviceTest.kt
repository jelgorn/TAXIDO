package eu.taxido.mobile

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
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.earnings.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.OfferPage
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Synthetic native preview host. Production Activity is untouched. */
class UxPolishDeviceTest {
    @get:Rule val compose = createComposeRule()
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("polishCapture") != "true") return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        java.io.File(context.noBackupFilesDir,"polish-driver-$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
    }
    @Test fun earningsDistinguishesUnavailableZeroAndRecordsAndKeepsBreakdownReachable() {
        val zero = BigDecimal("0.00")
        val state = mutableStateOf<EarningsState>(EarningsState.Failed(Failure.UNAVAILABLE))
        val font = mutableFloatStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,font.floatValue)) {
                TaxidoTheme { Surface(Modifier.fillMaxSize(), color = DriverStyle.background) {
                    Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) { EarningsScreen(state.value, {}, {}, {}) }
                } }
            }
        }
        compose.onNodeWithTag("earnings-total").assertDoesNotExist()
        compose.onNodeWithText("Skúsiť znova").assertHasClickAction().assertHeightIsAtLeast(48.dp)
        capture("earnings-unavailable")
        compose.runOnIdle { state.value = EarningsState.Ready(EarningsSummary("EUR",0,zero,zero,zero,zero,zero), EarningsPage(emptyList(),0,20,false)) }
        compose.onNodeWithTag("earnings-total").assertTextEquals(formatEarnings(zero))
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasText("Zatiaľ bez zárobkov"))
        capture("earnings-empty")
        val amount=BigDecimal("9.00")
        val entry=DriverEarning(UUID.randomUUID(),UUID.randomUUID(),Instant.parse("2026-11-24T10:00:00Z"),EarningsPaymentMethod.CARD,"EUR",BigDecimal("10.00"),BigDecimal("1.00"),amount,EarningsStatus.EARNING_RECORDED)
        compose.runOnIdle { state.value = EarningsState.Ready(EarningsSummary("EUR",1,BigDecimal("10.00"),BigDecimal("1.00"),amount,amount,zero), EarningsPage(listOf(entry),0,20,false)) }
        compose.onNodeWithTag("earnings-list").performScrollToIndex(0)
        compose.onNodeWithText("Dnes").assertDoesNotExist(); compose.onNodeWithText("Tento týždeň").assertDoesNotExist()
        capture("earnings-ready")
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasText("Rozpis zárobkov"))
        compose.onNodeWithText("Rozpis zárobkov").performClick()
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasTestTag("earnings-pending"))
        compose.onNodeWithTag("earnings-pending").assertExists()
        compose.runOnIdle { font.floatValue=2f }
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasContentDescription("Obnoviť zárobky"))
        compose.onNodeWithContentDescription("Obnoviť zárobky").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        capture("earnings-large")
    }
    @Test fun offersEmptyIsShownOnlyAfterSuccessfulRead() {
        val state=mutableStateOf(DriverState(fresh=true,offers=OfferPage(emptyList(),0,20,false)))
        compose.setContent { TaxidoTheme { Surface(Modifier.fillMaxSize(), color = DriverStyle.background) {
            Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) { DriverOfferList(state.value,Instant.now(),0L,{},{},{},open={}) }
        } } }
        compose.onNodeWithText("Žiadne ponuky").assertIsDisplayed(); capture("offers-empty")
        compose.runOnIdle { state.value=DriverState(failure=Failure.NETWORK) }
        compose.onNodeWithText("Žiadne ponuky").assertDoesNotExist()
    }
}
