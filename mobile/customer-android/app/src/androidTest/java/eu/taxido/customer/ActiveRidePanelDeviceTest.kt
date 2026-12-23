package eu.taxido.customer

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.route.Coordinates
import eu.taxido.customer.feature.route.VehicleCategory
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Assertion-only presentation checks for the shared active-ride panel. No image capture. */
class ActiveRidePanelDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val dark = mutableStateOf(false)
    private val font = mutableFloatStateOf(1f)
    private val size = mutableStateOf(Pair(400, 560))
    private val model = mutableStateOf<ActiveRidePanelModel?>(null)
    private val photo = mutableStateOf<Bitmap?>(null)
    private var cancels = 0
    private var refreshes = 0
    private var supports = 0
    private var retries = 0
    private val id = UUID.fromString("63e4567e-e89b-12d3-a456-426614174222")
    private val now = Instant.parse("2026-10-29T12:00:00Z")
    private val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    private val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
    private val driver = BookingDriver(UUID.randomUUID(), "Testovací Vodič", true, "4.50".toBigDecimal(), 12)
    private val vehicle = BookingVehicle(UUID.randomUUID(), "Škoda", "Octavia", "Strieborná", "BA123XY", VehicleCategory.BUSINESS)
    private val point = DriverLocationSnapshot(48.12, 17.12, 8.0, now.plusSeconds(170), now.plusSeconds(200))

    private fun detail(status: BookingStatus, longText: Boolean = false): BookingView {
        val suffix = if (longText) " s veľmi dlhým testovacím názvom miesta".repeat(4) else ""
        return BookingView(id, UUID.randomUUID(), UUID.randomUUID(), status, now, BookingContact("Zákazník", "+421900000025"),
            BookingPrice(UUID.randomUUID(), VehicleCategory.BUSINESS, "10.00".toBigDecimal(), "2.30".toBigDecimal(), "12.30".toBigDecimal()),
            listOf(BookingStop(0, "PICKUP", Coordinates.parse("48.1", "17.1"), "Hlavná stanica$suffix", null),
                BookingStop(1, "DROPOFF", Coordinates.parse("48.2", "17.2"), "Letisko$suffix", null)),
            arrivedAt = if (status in setOf(BookingStatus.ARRIVED, BookingStatus.IN_PROGRESS)) now.plusSeconds(60) else null,
            startedAt = if (status == BookingStatus.IN_PROGRESS) now.plusSeconds(120) else null,
            driver = driver.takeIf { status.assigned() }, vehicle = vehicle.takeIf { status.assigned() })
    }
    private fun show(state: RideState, tracking: TrackingReading = TrackingReading(), map: Boolean = true, restored: Boolean = false) =
        compose.runOnIdle { model.value = requireNotNull(activeRidePanelModel(state, tracking, map, restored)) }
    private fun ride(status: BookingStatus, fresh: Boolean = true, longText: Boolean = false) =
        RideState(epoch = 1, id = id, detail = detail(status, longText), fresh = fresh)
    private fun reading(status: TrackingStatus) = TrackingReading(status, point, id, 1)

    private fun host() = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(1f, font.floatValue)) {
            Box(Modifier.requiredSize(size.value.first.dp, size.value.second.dp)) {
                TaxidoDesignTheme(dark.value) {
                    model.value?.let {
                        ActiveRidePanel(it, { cancels++ }, { refreshes++ }, Modifier.align(Alignment.BottomCenter).heightIn(max = size.value.second.dp),
                            onSupport = { supports++ }, onRetry = { retries++ }, driverPhoto = photo.value, zone = ZoneOffset.UTC)
                    }
                }
            }
        }
    }

    @Test fun everyPhaseShowsServerStatusAsPoliteHeadingInLightAndDark() {
        host()
        for (isDark in listOf(false, true)) for (status in listOf(BookingStatus.SEARCHING, BookingStatus.EXPIRED, BookingStatus.ASSIGNED,
            BookingStatus.ARRIVED, BookingStatus.IN_PROGRESS, BookingStatus.UNKNOWN)) {
            compose.runOnIdle { dark.value = isDark }
            show(ride(status), reading(TrackingStatus.CONFIRMED))
            compose.onNode(hasText(if (status == BookingStatus.EXPIRED) "Momentálne nie sú dostupní vodiči" else status.label()) and heading and polite).performScrollTo().assertIsDisplayed()
            compose.onNode(hasText("Trasa") and heading).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Hlavná stanica").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Letisko").performScrollTo().assertIsDisplayed()
            if (status == BookingStatus.SEARCHING) compose.onNodeWithText("Zrušiť jazdu").assertIsEnabled()
            else compose.onNodeWithText("Zrušiť jazdu").assertDoesNotExist()
            if (status.assigned()) {
                compose.onNodeWithContentDescription("EČV BA123XY").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("Posledná potvrdená poloha vodiča", substring = true).performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("Potvrdené o 12:02").assertExists()
            } else {
                compose.onNodeWithContentDescription("EČV BA123XY").assertDoesNotExist()
                compose.onNodeWithText("poloha vodiča", substring = true, ignoreCase = true).assertDoesNotExist()
            }
        }
        show(RideState(id = id, loading = true))
        compose.onNode(hasText("Overujeme stav jazdy…") and heading).assertIsDisplayed()
        compose.onNodeWithText("Načítať aktuálny stav").performScrollTo().assertIsNotEnabled()
        // The skeleton already says that the first read runs; a spinner in the button belongs to a refresh.
        compose.onNodeWithText("Obnovujeme stav…").assertDoesNotExist()
        show(ride(BookingStatus.SEARCHING, fresh = false).copy(loading = true))
        compose.onNodeWithText("Obnovujeme stav…").performScrollTo().assertIsNotEnabled()
    }

    @Test fun callbacksFireOnlyFromEnabledActions() {
        host()
        show(ride(BookingStatus.SEARCHING))
        compose.onNodeWithText("Zrušiť jazdu").performScrollTo().performClick()
        compose.onNodeWithText("Načítať aktuálny stav").performScrollTo().performClick()
        compose.onNodeWithText("Pomoc a podpora").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(1, 1, 1, 0), listOf(cancels, refreshes, supports, retries)) }
        show(ride(BookingStatus.SEARCHING, fresh = false))
        compose.onNodeWithText("Zrušiť jazdu").performScrollTo().assertIsNotEnabled().performClick()
        show(ride(BookingStatus.SEARCHING).copy(cancelling = true, fresh = false))
        compose.onNodeWithText("Overujeme zrušenie jazdy…").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Načítať aktuálny stav").performScrollTo().assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(1, cancels); assertEquals(1, refreshes) }
        show(ride(BookingStatus.EXPIRED))
        compose.onNodeWithText("Skúsiť znova").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun assignedRideShowsPlateVehicleAndDriverWithoutInventedPhotoOrEta() {
        host()
        compose.runOnIdle { photo.value = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888) }
        // A loaded bitmap is still hidden until the model confirms the fresh server photo.
        show(ride(BookingStatus.ASSIGNED), reading(TrackingStatus.WAITING))
        compose.onNodeWithContentDescription("EČV BA123XY").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Škoda Octavia").assertIsDisplayed()
        compose.onNodeWithText("Strieborná · Business").assertIsDisplayed()
        compose.onNodeWithText("Testovací Vodič").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("4,50 z 5 · Hodnotení 12").assertIsDisplayed()
        compose.onNodeWithContentDescription("Fotografia vodiča").assertDoesNotExist()
        compose.onNodeWithText("Čakáme na potvrdenú polohu vodiča.").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("min", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("ETA", substring = true).assertCountEquals(0)
        show(ride(BookingStatus.ASSIGNED).copy(photo = photo.value), reading(TrackingStatus.WAITING))
        compose.onNodeWithContentDescription("Fotografia vodiča").performScrollTo().assertIsDisplayed()
        show(RideState(id = id, detail = detail(BookingStatus.ASSIGNED).copy(vehicle = null), fresh = true))
        compose.onNodeWithText("Údaje o pridelenom vozidle sa momentálne nedajú overiť.").performScrollTo().assertIsDisplayed()
    }

    @Test fun overlayStatesAndOldLocationWordingAreAnnounced() {
        host()
        show(ride(BookingStatus.IN_PROGRESS, fresh = false).copy(failure = Failure.NETWORK), reading(TrackingStatus.NETWORK))
        compose.onNode(hasText("Ste offline", substring = true) and polite).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Zobrazujeme posledný potvrdený stav. Akcie sú do overenia nedostupné.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Polohu vodiča sa nepodarilo načítať. Skontrolujte pripojenie.").performScrollTo().assertIsDisplayed()
        show(ride(BookingStatus.IN_PROGRESS, fresh = false).copy(failure = Failure.UNAVAILABLE))
        compose.onNodeWithText("Služba TAXIDO je dočasne nedostupná", substring = true).performScrollTo().assertIsDisplayed()
        show(ride(BookingStatus.ARRIVED).copy(loading = true))
        compose.onNodeWithText("Obnovujeme stav jazdy. Akcie sú do overenia nedostupné.").performScrollTo().assertIsDisplayed()
        show(ride(BookingStatus.ARRIVED), reading(TrackingStatus.STALE), map = false, restored = true)
        compose.onNodeWithText("Posledná potvrdená poloha vodiča je staršia", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Mapa nie je dostupná. Stav jazdy sa zobrazuje aj bez nej.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Jazdu sme po prerušení obnovili. Stav je potvrdený.").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("aktuálna poloha", substring = true, ignoreCase = true).assertCountEquals(0)
        show(ride(BookingStatus.ARRIVED), reading(TrackingStatus.EXPIRED))
        compose.onNodeWithText("Platnosť poslednej potvrdenej polohy vodiča vypršala.").performScrollTo().assertIsDisplayed()
        show(ride(BookingStatus.SEARCHING, fresh = false).copy(cancelUnknown = true))
        compose.onNodeWithText("Výsledok zrušenia nie je potvrdený", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test fun twoHundredPercentFontKeepsEveryActionReachableAndTouchSized() {
        host()
        compose.runOnIdle { font.floatValue = 2f; size.value = Pair(320, 420) }
        for (isDark in listOf(false, true)) {
            compose.runOnIdle { dark.value = isDark }
            show(ride(BookingStatus.SEARCHING, longText = true).copy(failure = Failure.NETWORK, fresh = true), map = false, restored = true)
            for (label in listOf("Zrušiť jazdu", "Načítať aktuálny stav", "Pomoc a podpora"))
                compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            compose.onNodeWithText("Zrušiť jazdu").performScrollTo().performClick()
            show(ride(BookingStatus.ASSIGNED, longText = true), reading(TrackingStatus.STALE), map = false)
            compose.onNodeWithContentDescription("EČV BA123XY").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Posledná potvrdená poloha vodiča je staršia", substring = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Pomoc a podpora").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
            compose.onNode(hasText(BookingStatus.ASSIGNED.label()) and heading).performScrollTo().assertIsDisplayed()
            show(ride(BookingStatus.EXPIRED, longText = true))
            compose.onNodeWithText("Skúsiť znova").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }
        // The panel keeps its bounded height and scrolls inside it instead of overflowing the host.
        val panel = compose.onNodeWithTag(ACTIVE_RIDE_PANEL_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue(panel.height <= 420f + 0.5f)
        compose.runOnIdle { assertEquals(2, cancels); assertEquals(2, supports) }
    }
}
