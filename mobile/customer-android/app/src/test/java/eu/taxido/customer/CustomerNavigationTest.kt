package eu.taxido.customer

import androidx.lifecycle.viewModelScope
import eu.taxido.customer.app.*
import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.model.Role
import eu.taxido.customer.feature.route.*
import eu.taxido.customer.feature.quote.QuoteRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CustomerNavigationTest {
    private fun session(epoch: Long = 5) = SessionState(SessionStatus.AUTHENTICATED, customer, epoch)
    @Test fun typedDestinationsReturnHomeBeforeCollapsingSheet() {
        val model = CustomerShellViewModel(); model.session(session())
        model.sheet(HomeSheet.EXPANDED)
        for (destination in CustomerDestination.entries.filter { it != CustomerDestination.HOME }) {
            model.open(destination); assertEquals(destination, model.navigation.value.destination)
            assertTrue(model.back())
            val parent = if (destination in setOf(CustomerDestination.PROFILE, CustomerDestination.SETTINGS, CustomerDestination.NOTIFICATIONS, CustomerDestination.SUPPORT)) CustomerDestination.ACCOUNT else CustomerDestination.HOME
            assertEquals(parent, model.navigation.value.destination)
            if (parent == CustomerDestination.ACCOUNT) { assertTrue(model.back()); assertEquals(CustomerDestination.HOME, model.navigation.value.destination) }
        }
        assertTrue(model.back()); assertEquals(HomeSheet.COLLAPSED, model.navigation.value.sheet); assertFalse(model.back())
    }
    @Test fun everyUnprotectedStateBlocksNavigationAndClearsPresentation() {
        for (status in SessionStatus.entries.filter { it != SessionStatus.AUTHENTICATED && it != SessionStatus.REFRESHING }) {
            val model = CustomerShellViewModel(); model.session(session()); model.open(CustomerDestination.ROUTE)
            model.session(SessionState(status, epoch = 6)); model.open(CustomerDestination.PROFILE); model.sheet(HomeSheet.EXPANDED)
            assertEquals(CustomerNavigation(), model.navigation.value); assertFalse(model.back())
        }
    }
    @Test fun refreshingHidesAccessButPreservesSameEpochDestination() {
        val model = CustomerShellViewModel(); model.session(session()); model.open(CustomerDestination.ROUTE)
        val refresh = SessionState(SessionStatus.REFRESHING, epoch = 5)
        model.session(refresh); model.open(CustomerDestination.PROFILE); assertFalse(refresh.customerAccess()); assertFalse(model.back())
        model.session(session()); assertEquals(CustomerDestination.ROUTE, model.navigation.value.destination)
    }
    @Test fun ownerOrEpochChangeResetsNavigationAndSheet() {
        val model = CustomerShellViewModel(); model.session(session()); model.open(CustomerDestination.PROFILE); model.sheet(HomeSheet.EXPANDED)
        model.session(session().copy(identity = customer.copy(accountId = java.util.UUID.randomUUID())))
        assertEquals(CustomerNavigation(), model.navigation.value)
        model.open(CustomerDestination.ROUTE); model.session(session(6)); assertEquals(CustomerNavigation(), model.navigation.value)
    }
    @Test fun authenticatedWithoutCustomerRoleIsDenied() {
        val denied = session().copy(identity = customer.copy(roles = setOf(Role.DRIVER)))
        val model = CustomerShellViewModel(); model.session(denied); model.open(CustomerDestination.ROUTE)
        assertFalse(denied.customerAccess()); assertEquals(CustomerNavigation(), model.navigation.value)
    }
    @Test fun aNewProcessPresentationStartsAtHome() {
        val old = CustomerShellViewModel(); old.session(session()); old.open(CustomerDestination.ROUTE)
        val fresh = CustomerShellViewModel(); fresh.session(session()); assertEquals(CustomerNavigation(), fresh.navigation.value)
    }
    @Test fun navigationAndSheetNeverPostOrInvalidateRouteQuote() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi(); api.respond = { _, _ -> quoteBody(now = java.time.Instant.now()) }
        val auth = AuthRepository(api, MemorySession()); auth.login("synthetic@example.test", "synthetic-password")
        val route = RouteViewModel(auth, QuoteRepository(auth), FakePlacesProvider(), FakeLocationProvider()); runCurrent()
        route.target("pickup"); route.point(routePoint()); route.target("dropoff"); route.point(routePoint("48.2", "17.2")); route.step(3)
        val nav = CustomerShellViewModel(); nav.session(auth.state.value)
        repeat(4) { nav.open(CustomerDestination.ROUTE); nav.back(); nav.sheet(HomeSheet.EXPANDED); nav.back() }
        runCurrent(); assertEquals(0, api.mutations)
        route.price(); runCurrent(); val quote = route.state.value.quote; val draft = route.state.value.draft
        nav.open(CustomerDestination.PROFILE); nav.back(); nav.open(CustomerDestination.ROUTE); runCurrent()
        assertNotNull(quote); assertEquals(quote, route.state.value.quote); assertEquals(draft, route.state.value.draft); assertEquals(1, api.mutations)
        route.viewModelScope.cancel(); Dispatchers.resetMain()
    }
    @Test fun mapNotConfiguredDoesNotNeedProviderAccess() { assertFalse(eu.taxido.customer.core.maps.GoogleCustomerMapAdapter(false).configured) }
    @Test fun bottomNavigationIsLimitedToMainSections() {
        assertTrue(CustomerDestination.HOME.isMainSection())
        assertTrue(CustomerDestination.ACCOUNT.isMainSection())
        assertTrue(CustomerDestination.ACTIVE_BOOKINGS.isMainSection())
        assertTrue(CustomerDestination.BOOKING_HISTORY.isMainSection())
        for (page in listOf(CustomerDestination.ROUTE, CustomerDestination.PROFILE, CustomerDestination.BOOKING_DETAIL,
            CustomerDestination.BOOKING_CONFIRMATION, CustomerDestination.SETTINGS, CustomerDestination.NOTIFICATIONS, CustomerDestination.SUPPORT)) assertFalse(page.isMainSection())
    }
    @Test fun onlyTheThreeMainSectionsShowThePill() {
        val shown = CustomerDestination.entries.filter { CustomerNavigation(it).section() != null }
        assertEquals(CustomerDestination.entries.filter { it.isMainSection() }, shown)
    }
    @Test fun profileOpenedFromCheckoutReturnsToTheOrderOnce() {
        val model = CustomerShellViewModel(); model.session(session())
        model.open(CustomerDestination.BOOKING_CONFIRMATION); model.open(CustomerDestination.PROFILE); assertTrue(model.back())
        assertEquals(CustomerDestination.BOOKING_CONFIRMATION, model.navigation.value.destination)
        model.open(CustomerDestination.ACCOUNT); model.open(CustomerDestination.PROFILE); assertTrue(model.back())
        assertEquals(CustomerDestination.ACCOUNT, model.navigation.value.destination)
        model.session(session(6)); assertEquals(CustomerNavigation(), model.navigation.value)
    }
}
