package eu.taxido.customer

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.app.*
import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.maps.*
import eu.taxido.customer.core.model.*
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.home.HomeScreen
import eu.taxido.customer.feature.profile.*
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.route.*
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Explicit synthetic screenshot host; never launches or changes the secure production Activity. */
class CustomerRedesignDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val dark = mutableStateOf(false)
    private val font = mutableFloatStateOf(1f)
    private val id = UUID.fromString("63e4567e-e89b-12d3-a456-426614174000")
    private val now = Instant.parse("2026-11-24T10:00:00Z")

    @Composable private fun Host(content: @Composable () -> Unit) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, font.floatValue)) {
            TaxidoDesignTheme(dark.value) {
                Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(), content = content)
            }
        }
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("taxido.capture") != "true") return
        if (InstrumentationRegistry.getArguments().getString("polishCapture") == "true" && name !in setOf("ride-searching-light-font100","ride-assigned-light-font100","ride-in_progress-light-font100","ride-completed-light-font100","rides-unified-light-font100")) return
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        java.io.File(context.noBackupFilesDir, "cust-ui02-$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun mainSectionsKeepSelectionAndHideProtectedContentAfterLogout() {
        val shell = CustomerShellViewModel()
        val identity = Identity(id, "synthetic@example.test", setOf(Role.CUSTOMER))
        val session = mutableStateOf(SessionState(SessionStatus.AUTHENTICATED, identity, 1))
        val item = BookingListItem(id, id, BookingStatus.ASSIGNED, now, VehicleCategory.ECONOMY, "2.46".toBigDecimal(), "CARD")
        compose.setContent { Host {
            val navigation by shell.navigation.collectAsState()
            CustomerAppShell(session.value, navigation, shell, {}, {}, {},
                home = { HomeScreen(GoogleCustomerMapAdapter(false), navigation.sheet, shell::sheet,
                    { shell.open(CustomerDestination.ROUTE) }, active = item, openActive = { target -> shell.rides(eu.taxido.customer.core.network.BookingScope.ACTIVE); shell.detail(target) }) },
                route = { Text("Testovací vnorený cieľ") }, profile = { Text("Testovací profil") },
                account = { Text("Neprihlásený zákazník") }, rides = { Text("Testovací zoznam jázd") },
                accountRoot = { AccountOverview(ProfileState(), shell::open, {}) },
                extra = { destination -> CustomerAccountPage(destination, { shell.back() }, { shell.open(CustomerDestination.PROFILE) }) })
        } }
        compose.runOnIdle { shell.rides(eu.taxido.customer.core.network.BookingScope.HISTORY); shell.open(CustomerDestination.HOME) }
        compose.onNodeWithText("Otvoriť aktívnu jazdu").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(id, shell.navigation.value.bookingId); assertEquals(eu.taxido.customer.core.network.BookingScope.ACTIVE, shell.navigation.value.bookingScope); shell.open(CustomerDestination.HOME) }
        capture("home-active-light-font100")
        compose.onNodeWithText("Účet").performClick()
        compose.onNodeWithText("Osobné údaje").assertIsDisplayed()
        capture("account-light-font100")
        compose.onNodeWithText("Upozornenia").performScrollTo().performClick()
        compose.onNodeWithText("Upozornenia zatiaľ nie sú dostupné", substring = true).performScrollTo().assertIsDisplayed()
        compose.onAllNodes(isSelectable()).assertCountEquals(0) // a subpage has a back arrow, not the pill
        compose.runOnIdle { session.value = SessionState(SessionStatus.ANONYMOUS, epoch = 2) }
        compose.onNodeWithText("Neprihlásený zákazník").assertIsDisplayed()
        compose.onNodeWithText("Osobné údaje").assertDoesNotExist()
        compose.runOnIdle { assertEquals(CustomerNavigation(), shell.navigation.value) }
    }

    @Test fun supplementaryPagesHaveTruthfulActionsInBothThemes() {
        val page = mutableStateOf(CustomerDestination.SETTINGS)
        var back = 0
        compose.setContent { Host { CustomerAccountPage(page.value, { back++ }, {}) } }
        for (isDark in listOf(false, true)) {
            compose.runOnIdle { dark.value = isDark; font.floatValue = if (isDark) 2f else 1f }
            for (destination in listOf(CustomerDestination.SETTINGS, CustomerDestination.NOTIFICATIONS, CustomerDestination.SUPPORT)) {
                compose.runOnIdle { page.value = destination }
                capture("${destination.name.lowercase()}-${if (isDark) "dark-font200" else "light-font100"}")
                compose.onNodeWithContentDescription("Späť").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                if (destination == CustomerDestination.NOTIFICATIONS) {
                    compose.onNodeWithText("Systémové upozornenia").performScrollTo().assertHasClickAction()
                    compose.onNodeWithText("Otvoriť moje jazdy").assertDoesNotExist()
                    compose.onNodeWithText("Označiť všetky ako prečítané").assertDoesNotExist()
                }
            }
        }
        compose.onNodeWithContentDescription("Späť").performClick()
        assertEquals(1, back)
    }

    private fun detail(status: BookingStatus) = BookingView(id, id, id, status, now,
        BookingContact("Syntetický zákazník", "+421900000025"),
        BookingPrice(id, VehicleCategory.ECONOMY, "2.00".toBigDecimal(), ".46".toBigDecimal(), "2.46".toBigDecimal()),
        listOf(BookingStop(0, "PICKUP", syntheticPoint().coordinates), BookingStop(1, "DROPOFF", syntheticPoint("48.2", "17.2").coordinates)), paymentMethod = "CARD")

    @Test fun everyRidePhaseHasAnAccessibleStateAndOnlySearchingCanCancel() {
        val state = mutableStateOf(RideState())
        val dialog = mutableStateOf(false)
        compose.setContent { Host {
            ActiveBookingScreen(state.value, GoogleCustomerMapAdapter(false), { dialog.value = true }, {}, {}, {})
            if (dialog.value) CancelConfirmationDialog({ dialog.value = false }, { dialog.value = false })
        } }
        for (status in BookingStatus.entries) {
            compose.runOnIdle { state.value = RideState(id = id, detail = detail(status), fresh = true) }
            compose.onNodeWithText((if (status == BookingStatus.EXPIRED) "Momentálne nie sú dostupní vodiči" else if (status.active()) status.label() else status.receiptTitle())).performScrollTo().assertIsDisplayed()
            if (status == BookingStatus.SEARCHING) compose.onNodeWithText("Zrušiť jazdu").performScrollTo().assertHasClickAction()
            else compose.onNodeWithText("Zrušiť jazdu").assertDoesNotExist()
            compose.onNodeWithText((if (status == BookingStatus.EXPIRED) "Momentálne nie sú dostupní vodiči" else if (status.active()) status.label() else status.receiptTitle())).performScrollTo()
            capture("ride-${status.name.lowercase()}-light-font100")
        }
        compose.runOnIdle { state.value = RideState(id = id, detail = detail(BookingStatus.SEARCHING), fresh = true) }
        compose.onNodeWithText("Zrušiť jazdu").performScrollTo().performClick()
        compose.onNodeWithText("Potvrdiť zrušenie").assertIsDisplayed().assertHasClickAction()
        capture("cancel-dialog-light-font100")

    }

    /** The list is lazy: a row outside the viewport exists only after scrolling to it. */
    private fun ride(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag(RIDE_LIST_TAG).performScrollToNode(matcher)
        return compose.onNode(matcher)
    }

    @Test fun rideListsShowRealStatusEmptyLoadingAndErrorPresentations() {
        val scope = mutableStateOf(eu.taxido.customer.core.network.BookingScope.ACTIVE)
        val state = mutableStateOf(RideState(loaded = true))
        var opened: UUID? = null
        compose.setContent { Host { RideListScreen(state.value, scope.value, { opened = it }, { scope.value = it }, {}, {}, {}) } }
        compose.onNodeWithText("Zatiaľ žiadne jazdy").assertIsDisplayed()
        capture("rides-empty-light-font100")
        val trip = BookingListItem(id, id, BookingStatus.ASSIGNED, now, VehicleCategory.ECONOMY, "2.46".toBigDecimal(), "CARD")
        compose.runOnIdle { state.value = RideState(loaded = true, items = listOf(trip)) }
        capture("rides-active-light-font100")
        compose.onNodeWithContentDescription("Detail jazdy").performScrollTo().performClick()
        assertEquals(id, opened)
        compose.runOnIdle { scope.value = eu.taxido.customer.core.network.BookingScope.HISTORY; state.value = state.value.copy(items = listOf(trip.copy(status = BookingStatus.COMPLETED))) }
        capture("rides-history-light-font100")
        compose.runOnIdle { state.value = RideState(loading = true) }
        compose.onNodeWithText("Načítavame jazdy…").assertIsDisplayed()
        capture("rides-loading-light-font100")
        compose.runOnIdle { state.value = RideState(failure = eu.taxido.customer.core.network.Failure.NETWORK) }
        compose.onNodeWithText("Jazdy sa nepodarilo načítať").assertIsDisplayed()
        compose.onNodeWithText("Zatiaľ žiadne jazdy").assertDoesNotExist() // a failed read is not an empty history
        compose.onNodeWithText("Skúsiť znova").assertHasClickAction()
        capture("rides-error-light-font100")
        val older = trip.copy(id = UUID.fromString("73e4567e-e89b-12d3-a456-426614174000"),
            status = BookingStatus.CANCELLED, createdAt = now.minusSeconds(31L * 86400))
        val route = listOf(BookingRouteLabel(0, "PICKUP", "Testovacia stanica", "Testovacia 1"),
            BookingRouteLabel(1, "DROPOFF", "Testovacie centrum", "Testovacia 2"))
        compose.runOnIdle { state.value = RideState(loaded = true, overview = true,
            activeItems = listOf(trip.copy(stops = route)), items = listOf(trip.copy(id = UUID.fromString("83e4567e-e89b-12d3-a456-426614174000"), status = BookingStatus.COMPLETED, stops = route), older)) }
        ride(hasText("Aktuálna jazda")).assertIsDisplayed()
        compose.onNodeWithText("Aktívne").assertDoesNotExist()
        compose.onNodeWithText("História").assertDoesNotExist()
        ride(hasTestTag("booking-${older.id}")).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(older.id, opened)
        ride(hasText("Október 2026")).assertIsDisplayed()
        ride(hasText("November 2026")).assertIsDisplayed()
        ride(hasText("Aktuálna jazda"))
        capture("rides-unified-light-font100")
        compose.runOnIdle { dark.value = true; font.floatValue = 2f }
        ride(hasTestTag("booking-${older.id}")).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(older.id, opened)
        ride(hasText("November 2026")).assertIsDisplayed()
        ride(hasText("Aktuálna jazda")).assertIsDisplayed()
    }

    @Test fun staleOrTerminalRideNeverPassesLocationToRenderer() {
        val state = mutableStateOf(RideState(id = id, detail = detail(BookingStatus.ASSIGNED), fresh = true))
        val point = DriverLocationSnapshot(48.1, 17.1, 5.0, now, now.plusSeconds(30))
        val tracking = mutableStateOf(TrackingReading(TrackingStatus.CONFIRMED, point))
        val map = object : CustomerMapAdapter {
            override val configured = true
            @Composable override fun Content(draft: RouteDraft, target: String, select: (String) -> Unit, point: (RoutePoint) -> Unit) {}
            @Composable override fun TrackedBookingViewport(draft: RouteDraft, location: DriverLocationSnapshot?, stale: Boolean, modifier: Modifier) {
                assertNotEquals(BookingStatus.COMPLETED, state.value.detail?.status)
                marker(location, stale, modifier)
            }
            @Composable override fun QuoteViewport(draft: RouteDraft, road: List<Coordinates>?, modifier: Modifier) {
                val completed = requireNotNull(state.value.detail)
                assertEquals(BookingStatus.COMPLETED, completed.status)
                assertEquals(completed.routeGeometry?.road, road)
                assertEquals(completed.stops.first().coordinates, draft.pickup?.coordinates)
                assertEquals(completed.stops.last().coordinates, draft.dropoff?.coordinates)
                // This viewport has no driver location input.
                marker(null, false, modifier.testTag("completed-route"))
            }
            @Composable private fun marker(location: DriverLocationSnapshot?, stale: Boolean, modifier: Modifier) {
                Text(when {
                    location == null -> "Test renderer: no point"
                    stale -> "Test renderer: stale point"
                    else -> "Test renderer: confirmed point"
                }, modifier)
            }
        }
        compose.setContent { Host { ActiveBookingScreen(state.value, map, {}, {}, {}, {}, tracking.value) } }
        compose.onNodeWithText("Test renderer: confirmed point").assertIsDisplayed()
        compose.runOnIdle { tracking.value = TrackingReading(TrackingStatus.STALE, point) }
        compose.onNodeWithText("Test renderer: stale point").assertIsDisplayed()
        compose.onNodeWithText("Posledná potvrdená poloha vodiča je staršia a nemusí zodpovedať skutočnej polohe vozidla.").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { tracking.value = TrackingReading(TrackingStatus.EXPIRED) }
        compose.onNodeWithText("Test renderer: no point").assertIsDisplayed()
        compose.onNodeWithText("Platnosť poslednej potvrdenej polohy vodiča vypršala.").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { tracking.value = TrackingReading(TrackingStatus.CONFIRMED, point) }
        compose.runOnIdle { state.value = state.value.copy(fresh = false) }
        compose.onNodeWithText("Test renderer: no point").assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(fresh = true, detail = detail(BookingStatus.COMPLETED)) }
        compose.onNodeWithText("Test renderer: no point").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("completed-route").assertIsDisplayed()
        compose.onNodeWithText("Test renderer: confirmed point").assertDoesNotExist()
        compose.onNodeWithText("Test renderer: stale point").assertDoesNotExist()
    }
}
