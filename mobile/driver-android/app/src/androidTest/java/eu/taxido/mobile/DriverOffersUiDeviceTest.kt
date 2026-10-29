package eu.taxido.mobile

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.design.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.home.*
import eu.taxido.mobile.feature.offers.*
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Real Compose screens in a synthetic host. No PII, providers or production FLAG_SECURE changes. */
class DriverOffersUiDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val id = UUID.fromString("23e4567e-e89b-12d3-a456-426614174003")
    private val other = UUID.fromString("23e4567e-e89b-12d3-a456-426614174004")
    private val time = Instant.parse("2026-10-30T12:00:00Z")
    private fun offer() = OfferView(id, other, other, OfferStatus.OFFERED, OfferStatus.OFFERED, true, time,
        time.plusSeconds(20), null, null, null, VehicleCategory.ECONOMY, "APPROXIMATE_0_01_DEGREE",
        listOf(AreaPoint(0, "PICKUP", 48.12, 17.12), AreaPoint(1, "VIA", 48.22, 17.22), AreaPoint(2, "DROPOFF", 48.40, 17.40)))
    private fun list() = DriverState(section = DriverSection.OFFERS, fresh = true, offers = OfferPage(listOf(offer()), 0, 20, true))
    private fun detail() = list().copy(selectedId = id, detail = offer())
    private fun pending() = PendingCommand(other, other, DriverOperation.ACCEPT, time, id, other, other)
    private fun accepted() = AcceptanceView(other, id, "ASSIGNED", other, other, time)

    @Composable private fun Host(state: DriverState, onSelect: (UUID?) -> Unit = {}, onPage: (Int) -> Unit = {},
        onPrepare: (DriverOperation) -> Unit = {}, onConfirm: () -> Unit = {}, onCancel: () -> Unit = {},
        onBack: () -> Unit = {}, onActive: () -> Unit = {}, onRecovery: () -> Unit = {}) {
        DriverAppShell(DriverDestination.OFFERS, state, {}, onBack, home = {}, profile = {}, operations = {}, legacy = {}, offers = {
            DriverOffersScreen(state, {}, onSelect, onPage, onPrepare, onConfirm, onCancel, onRecovery, onActive)
        })
    }

    private fun capture(name: String, dialog: Boolean = false) {
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val metrics = context.resources.displayMetrics
        val node = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
        java.io.File(context.noBackupFilesDir, "drv02a-${metrics.widthPixels}x${metrics.heightPixels}-$name.png")
            .outputStream().use { node.captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun listUsesCorrelatedStableControlsAcrossRefreshAndRealPageCallbacks() {
        var state by mutableStateOf(list())
        var selected: UUID? = null; var page: Int? = null
        compose.setContent { TaxidoDesignTheme { Host(state, onSelect = { selected = it }, onPage = { page = it }) } }
        val open = compose.onNodeWithTag("offer-open-$id").reveal()
        open.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        repeat(4) {
            compose.runOnIdle { state = state.copy(refreshing = it % 2 == 0) }
            open.reveal().performClick(); assertEquals(id, selected)
        }
        compose.runOnIdle { state = list() }
        compose.onNodeWithText("Ďalšia strana").reveal().performClick(); assertEquals(1, page)
        compose.runOnIdle { state = list().copy(page = 1, offers = null, fresh = false, failure = Failure.NETWORK) }
        compose.onNodeWithText("Predchádzajúca strana").reveal().assertIsEnabled().performClick(); assertEquals(0, page)
        compose.onNodeWithText("Ďalšia strana").assertIsNotEnabled()
    }

    @Test fun cancelAndSystemBackNeverConfirmEitherOperationAndBusyBlocksDoubleClick() {
        var state by mutableStateOf(detail()); var confirmations = 0; var cancels = 0; var backs = 0
        compose.setContent { TaxidoDesignTheme { Host(state,
            onPrepare = { state = state.copy(decision = OfferDecision(offer(), it)) },
            onConfirm = { confirmations++; state = state.copy(busy = true, decision = null) },
            onCancel = { cancels++; state = state.copy(decision = null) }, onBack = { backs++ }) } }
        for (operation in listOf("Prijať túto ponuku", "Odmietnuť túto ponuku")) {
            compose.onNodeWithText(operation).reveal().performClick()
            compose.onNodeWithText("Späť").reveal().performClick()
            assertEquals(0, confirmations)
            compose.onNodeWithText(operation).reveal().performClick()
            // Select the native dialog root explicitly; the covered Activity is not the Back target.
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.isRoot())
                .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                .perform(androidx.test.espresso.action.ViewActions.pressBack())
            compose.waitUntil(5000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            compose.onNode(isDialog()).assertDoesNotExist(); assertEquals(0, confirmations)
        }
        assertEquals(4, cancels); assertEquals(0, backs)
        compose.onNodeWithText("Prijať túto ponuku").reveal().performClick()
        compose.onNodeWithText("Áno, prijať ponuku").reveal().performClick()
        compose.onNodeWithText("Prijať túto ponuku").reveal().assertIsNotEnabled().performClick()
        compose.onNodeWithText("Odmietnuť túto ponuku").assertIsNotEnabled().performClick()
        assertEquals(1, confirmations)
        compose.onNodeWithText("Server potvrdil ASSIGNED").assertDoesNotExist()
    }

    @Test fun staleUnavailablePendingAndReceiptsRemainTruthful() {
        var state by mutableStateOf(detail()); var active = 0; var recovery = 0
        compose.setContent { TaxidoDesignTheme { Host(state, onActive = { active++ }, onRecovery = { recovery++ }) } }
        for (status in listOf(OfferStatus.EXPIRED, OfferStatus.REVOKED, OfferStatus.DECLINED, OfferStatus.ACCEPTED)) {
            compose.runOnIdle { state = detail().copy(detail = offer().copy(effectiveStatus = status, actionable = false)) }
            compose.onNodeWithText(offerStatus(status)).reveal().assertIsDisplayed()
            compose.onNodeWithText("Prijať túto ponuku").reveal().assertIsNotEnabled()
            compose.onNodeWithText("Odmietnuť túto ponuku").assertIsNotEnabled()
        }
        compose.runOnIdle { state = detail().copy(fresh = false, failure = Failure.UNAVAILABLE) }
        compose.onNodeWithText("Prijať túto ponuku").reveal().assertIsNotEnabled()
        compose.runOnIdle { state = detail().copy(pending = pending(), failure = Failure.NETWORK) }
        compose.onNodeWithText("Overiť pôvodný príkaz").reveal().performClick(); assertEquals(1, recovery)
        compose.onNodeWithText("Server potvrdil ASSIGNED").assertDoesNotExist()
        compose.runOnIdle { state = detail().copy(accepted = accepted(), detail = offer().copy(actionable = false)) }
        compose.onNodeWithText("Server potvrdil ASSIGNED").reveal().assertIsDisplayed()
        compose.onNodeWithText("Zobraziť aktívnu jazdu").reveal().performClick(); assertEquals(1, active)
        compose.runOnIdle { state = detail().copy(declined = offer().copy(status = OfferStatus.DECLINED, effectiveStatus = OfferStatus.DECLINED, actionable = false, respondedAt = time)) }
        compose.onNodeWithText("Server potvrdil DECLINED").reveal().assertIsDisplayed()
    }

    @Test fun screensAndConfirmationsLightDarkLargeTextScreenshots() {
        var state by mutableStateOf(list()); var dark by mutableStateOf(false); var scale by mutableFloatStateOf(1f)
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
            TaxidoDesignTheme(dark) { Host(state) }
        } }
        val scenes = listOf("list", "detail", "accept", "decline", "expired", "revoked", "loading", "error", "stale", "pending", "accepted", "declined", "empty")
        for (theme in listOf(false, true)) for (font in listOf(1f, 2f)) for (scene in scenes) {
            compose.runOnIdle {
                dark = theme; scale = font
                state = when (scene) {
                    "detail" -> detail()
                    "accept" -> detail().copy(decision = OfferDecision(offer(), DriverOperation.ACCEPT))
                    "decline" -> detail().copy(decision = OfferDecision(offer(), DriverOperation.DECLINE))
                    "expired" -> detail().copy(detail = offer().copy(effectiveStatus = OfferStatus.EXPIRED, actionable = false))
                    "revoked" -> detail().copy(detail = offer().copy(effectiveStatus = OfferStatus.REVOKED, actionable = false))
                    "loading" -> DriverState(section = DriverSection.OFFERS, refreshing = true)
                    "error" -> DriverState(section = DriverSection.OFFERS, failure = Failure.NETWORK)
                    "stale" -> list().copy(fresh = false, failure = Failure.UNAVAILABLE)
                    "pending" -> detail().copy(pending = pending(), failure = Failure.NETWORK)
                    "accepted" -> list().copy(accepted = accepted(), offers = OfferPage(emptyList(), 0, 20, false))
                    "declined" -> list().copy(declined = offer().copy(status = OfferStatus.DECLINED, effectiveStatus = OfferStatus.DECLINED, actionable = false, respondedAt = time))
                    "empty" -> list().copy(offers = OfferPage(emptyList(), 0, 20, false))
                    else -> list()
                }
            }
            val dialog = scene in listOf("accept", "decline")
            if (dialog) {
                compose.onNodeWithText(if (scene == "accept") "Áno, prijať ponuku" else "Áno, odmietnuť ponuku")
                    .reveal().assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            } else compose.onNodeWithText(if (scene in listOf("detail", "expired", "revoked", "pending")) "Detail ponuky" else "Ponuky jázd")
                .reveal().assertIsDisplayed()
            capture("${if (theme) "dark" else "light"}-${(font * 100).toInt()}-$scene", dialog)
            if (scene == "detail") {
                compose.onNodeWithText("Prijať túto ponuku").reveal().assertIsDisplayed().assertIsEnabled()
                capture("${if (theme) "dark" else "light"}-${(font * 100).toInt()}-detail-action")
            }
        }
    }
}
