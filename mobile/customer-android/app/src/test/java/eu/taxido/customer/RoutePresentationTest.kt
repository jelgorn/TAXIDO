package eu.taxido.customer

import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.network.*
import eu.taxido.customer.feature.quote.*
import eu.taxido.customer.feature.route.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class RoutePresentationTest {
    @Test fun stepsAndBackAreDerivedWithoutMutation() {
        val draft = RouteDraft(pickup = routePoint())
        assertEquals("Kam cestujete?", RouteState(draft = draft).stepTitle())
        assertEquals("Vyberte adresu", RouteState(searching = true).stepTitle())
        assertNull(RouteState().previousStep())
        assertEquals(1, RouteState(step = 2).previousStep())
        assertEquals(2, RouteState(step = 3).previousStep())
        assertEquals(draft, RouteState(draft = draft, step = 3).draft)
    }
    @Test fun allQuoteStatesHaveAnExplicitPresentation() {
        assertEquals(QuotePresentation.NOT_REQUESTED, RouteState().quotePresentation())
        assertEquals(QuotePresentation.LOADING, RouteState(busy = true).quotePresentation())
        assertEquals(QuotePresentation.EXPIRED, RouteState(expired = true).quotePresentation())
        assertEquals(QuotePresentation.EXPIRED, RouteState(quoteFailureCode = "QUOTE_EXPIRED").quotePresentation())
        for ((failure, expected) in listOf(Failure.NETWORK to QuotePresentation.REQUEST_UNKNOWN,
            Failure.PROTOCOL to QuotePresentation.PROTOCOL_ERROR, Failure.STALE to QuotePresentation.SESSION_CHANGED,
            Failure.UNAUTHORIZED to QuotePresentation.SESSION_CHANGED, Failure.UNAVAILABLE to QuotePresentation.UNAVAILABLE)) {
            assertEquals(expected, RouteState(quoteFailure = failure).quotePresentation())
        }
        val quote = QuoteJson.parse(quoteBody(now = Instant.now()), RouteDraft(pickup = routePoint(), dropoff = routePoint("48.2", "17.2")), customer.accountId)
        assertEquals(QuotePresentation.VALID, RouteState(quote = quote).quotePresentation())
        assertEquals(QuotePresentation.EXPIRED, RouteState(quote = quote, expired = true).quotePresentation())
    }
    private fun withModel(test: suspend TestScope.(CustomerApi, AuthRepository, RouteViewModel) -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi()
        val auth = AuthRepository(api, MemorySession()); auth.login("synthetic@example.test", "synthetic-password")
        val model = RouteViewModel(auth, QuoteRepository(auth), FakePlacesProvider(), FakeLocationProvider())
        try { runCurrent(); test(api, auth, model) }
        finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }
    @Test fun permissionResultCannotCrossTargetEvenWhenTargetChangesBack() = withModel { _, _, model ->
        val ticket = model.locationPermissionRequest()
        model.target("dropoff"); model.target("pickup")
        model.locationPermissionResult(ticket, true); runCurrent()
        assertNull(model.state.value.draft.pickup); assertFalse(model.state.value.locating)
    }
    @Test fun permissionResultCannotCrossStopOrSearchCancellation() = withModel { _, _, model ->
        val ticket = model.locationPermissionRequest(); model.cancelInput()
        model.locationPermissionResult(ticket, false)
        assertNull(model.state.value.message)
        val next = model.locationPermissionRequest(); model.openSearch()
        model.locationPermissionResult(next, true); runCurrent()
        assertTrue(model.state.value.searching); assertNull(model.state.value.draft.pickup)
    }
    @Test fun permissionResultCannotCrossAccountEpoch() = withModel { api, auth, model ->
        val ticket = model.locationPermissionRequest()
        auth.logout(); api.identity = customer.copy(accountId = java.util.UUID.randomUUID())
        auth.login("other@example.test", "synthetic-password"); runCurrent()
        model.locationPermissionResult(ticket, true); runCurrent()
        assertNull(model.state.value.draft.pickup)
    }
    @Test fun currentPermissionDenialHasTextRecoveryAndNoDraftMutation() = withModel { _, _, model ->
        model.locationPermissionResult(model.locationPermissionRequest(), false)
        assertTrue(model.state.value.message!!.contains("nepovolili")); assertNull(model.state.value.draft.pickup)
    }
    @Test fun backNavigationAndRefreshPreserveQuoteWithoutPost() = withModel { api, auth, model ->
        api.respond = { _, _ -> quoteBody(now = Instant.now()) }
        model.point(routePoint()); model.target("dropoff"); model.point(routePoint("48.2", "17.2"))
        model.step(3); model.price(); runCurrent()
        val quote = model.state.value.quote
        model.step(requireNotNull(model.state.value.previousStep())); model.step(1); model.step(3)
        auth.revalidate(); runCurrent()
        assertSame(quote, model.state.value.quote); assertEquals(1, api.mutations)
    }
    @Test fun viaEditsInvalidateQuoteAndKeepStableTargetsAndOtherPoints() = withModel { api, _, model ->
        model.point(routePoint()); model.target("dropoff"); model.point(routePoint("48.2", "17.2"))
        model.add(); val first = model.state.value.target; model.point(routePoint("48.3", "17.3"))
        model.add(); val second = model.state.value.target; model.point(routePoint("48.4", "17.4"))
        // Response must correlate the actual VIA payload; the existing strict parser handles it.
        model.move(second, -1)
        assertEquals(listOf(second, first), model.state.value.draft.stops.map { it.id })
        assertEquals(second, model.state.value.target)
        model.remove(second); assertEquals("pickup", model.state.value.target)
        assertEquals(first, model.state.value.draft.stops.single().id)
        assertNotNull(model.state.value.draft.pickup); assertNotNull(model.state.value.draft.dropoff)
        assertNull(model.state.value.quote); assertEquals(0, api.mutations)
    }
    @Test fun responseLossPresentationSurvivesBackWithoutReplayAndClearsOnEdit() = withModel { api, _, model ->
        api.respond = { _, _ -> throw AuthException(Failure.NETWORK) }
        model.point(routePoint()); model.target("dropoff"); model.point(routePoint("48.2", "17.2")); model.step(3)
        model.price(); runCurrent(); model.step(2); model.step(3)
        assertEquals(QuotePresentation.REQUEST_UNKNOWN, model.state.value.quotePresentation()); assertEquals(1, api.mutations)
        model.category(VehicleCategory.BUSINESS)
        assertEquals(QuotePresentation.NOT_REQUESTED, model.state.value.quotePresentation()); assertEquals(1, api.mutations)
    }
}
