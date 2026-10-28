package eu.taxido.customer

import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.location.*
import eu.taxido.customer.core.network.*
import eu.taxido.customer.feature.quote.*
import eu.taxido.customer.feature.route.*
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RouteViewModelTest {
    private suspend fun model(api: CustomerApi, location: FakeLocationProvider = FakeLocationProvider()): Pair<AuthRepository, RouteViewModel> {
        val auth = AuthRepository(api, MemorySession()); auth.login("customer@example.test", "synthetic-password")
        val model = RouteViewModel(auth, QuoteRepository(auth), FakePlacesProvider(), location)
        return auth to model
    }
    private fun ready(model: RouteViewModel) {
        model.target("pickup"); model.point(routePoint()); model.target("dropoff"); model.point(routePoint("48.2", "17.2")); model.step(3)
    }
    @Test fun explicitSingleFlightAndCategoryChangeInvalidateQuote() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi(); api.respond = { _, _ -> quoteBody(now = Instant.now()) }
        val (_, model) = model(api); runCurrent(); ready(model)
        assertEquals(0, api.mutations)
        model.price(); model.price(); runCurrent(); assertEquals(1, api.mutations)
        assertNotNull(model.state.value.quote); assertNotNull(model.state.value.draft.quoteReference)
        model.category(VehicleCategory.BUSINESS); assertNull(model.state.value.quote); assertNull(model.state.value.draft.quoteReference)
        model.viewModelScope.cancel(); Dispatchers.resetMain()
    }
    @Test fun latePostCannotOverrideEditedDraftOrAccountSwitch() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi(); val deferred = CompletableDeferred<String>()
        api.respond = { _, _ -> withContext(NonCancellable) { deferred.await() } }
        val (auth, model) = model(api); runCurrent(); ready(model); model.price(); runCurrent()
        model.category(VehicleCategory.XX7)
        auth.logout(); api.identity = customer.copy(accountId = java.util.UUID.randomUUID()); auth.login("other@example.test", "synthetic-password"); runCurrent()
        deferred.complete(quoteBody(now = Instant.now())); runCurrent()
        assertNull(model.state.value.quote); assertNull(model.state.value.draft.pickup); assertFalse(model.state.value.busy)
        model.viewModelScope.cancel(); Dispatchers.resetMain()
    }
    @Test fun responseLossNeverSchedulesRetryAndSessionRefreshPreservesSameOwnerDraft() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi(); api.respond = { _, _ -> throw AuthException(Failure.NETWORK) }
        val (auth, model) = model(api); runCurrent(); ready(model); model.price(); runCurrent(); advanceTimeBy(60_000); runCurrent()
        assertEquals(1, api.mutations); assertTrue(model.state.value.message!!.contains("nezopakovali")); assertNull(model.state.value.quote)
        val draft = model.state.value.draft; auth.revalidate(); runCurrent(); assertEquals(draft, model.state.value.draft)
        model.viewModelScope.cancel(); Dispatchers.resetMain()
    }
    @Test fun deniedApproximateLocationAndTargetCancellation() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val provider = FakeLocationProvider(); provider.reason = LocationFailure.DENIED
        val (_, model) = model(CustomerApi(), provider); runCurrent()
        model.locate(); runCurrent(); assertNull(model.state.value.draft.pickup); assertTrue(model.state.value.message!!.contains("nepovolili"))
        provider.reason = null; model.locate(); runCurrent(); assertNotNull(model.state.value.draft.pickup)
        assertTrue(model.state.value.message!!.contains("Približná"))
        model.add(); val target = model.state.value.target; model.point(routePoint("48.3", "17.3"))
        assertEquals(target, model.state.value.draft.stops.single().id); assertNotNull(model.state.value.draft.stops.single().point)
        model.remove(target); assertEquals("pickup", model.state.value.target)
        model.viewModelScope.cancel(); Dispatchers.resetMain()
    }
    @Test fun quoteExpiresWithoutBackgroundBusinessRequests() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi(); val start = Instant.now(); var now = start
        api.respond = { _, _ -> quoteBody(now = start) }
        val auth = AuthRepository(api, MemorySession()); auth.login("customer@example.test", "synthetic-password")
        val model = RouteViewModel(auth, QuoteRepository(auth), FakePlacesProvider(), FakeLocationProvider()) { now }
        runCurrent(); ready(model); model.price(); runCurrent()
        now = start.plusSeconds(301); advanceTimeBy(1001); runCurrent()
        assertTrue(model.state.value.expired); assertNull(model.state.value.draft.quoteReference); assertEquals(1, api.mutations)
        model.viewModelScope.cancel(); Dispatchers.resetMain()
    }
    @Test fun foregroundRevalidationCannotStopExpiryOrStrandAnAlreadySentQuote() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi(); val post = CompletableDeferred<String>(); val me = CompletableDeferred<Unit>()
        api.respond = { _, _ -> post.await() }
        val (auth, model) = model(api); runCurrent(); ready(model); model.price(); runCurrent()
        api.onMe = { me.await() }; val refresh = launch { auth.revalidate() }; runCurrent()
        post.complete(quoteBody(now = Instant.now())); runCurrent()
        assertTrue(model.state.value.busy); assertNull(model.state.value.quote)
        me.complete(Unit); runCurrent(); refresh.join()
        assertFalse(model.state.value.busy); assertNotNull(model.state.value.quote); assertEquals(1, api.mutations)
        model.viewModelScope.cancel(); Dispatchers.resetMain()
    }
    @Test fun expiryContinuesWhileSameAccountMeTemporarilyHidesIdentity() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi(); val start = Instant.now(); var now = start
        api.respond = { _, _ -> quoteBody(now = start) }
        val auth = AuthRepository(api, MemorySession()); auth.login("customer@example.test", "synthetic-password")
        val model = RouteViewModel(auth, QuoteRepository(auth), FakePlacesProvider(), FakeLocationProvider()) { now }
        runCurrent(); ready(model); model.price(); runCurrent()
        val me = CompletableDeferred<Unit>(); api.onMe = { me.await() }; val refresh = launch { auth.revalidate() }; runCurrent()
        now = start.plusSeconds(301); advanceTimeBy(1001); runCurrent()
        assertTrue(model.state.value.expired); assertNull(model.state.value.draft.quoteReference)
        me.complete(Unit); runCurrent(); refresh.join(); assertTrue(model.state.value.expired); assertEquals(1, api.mutations)
        model.viewModelScope.cancel(); Dispatchers.resetMain()
    }
    @Test fun failedKnownQuoteGetKeepsOnlyRecoveryIdAndNeverRequiresAnotherPost() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi(); api.respond = { _, _ -> quoteBody(now = Instant.now()) }
        val (_, model) = model(api); runCurrent(); ready(model); model.price(); runCurrent()
        val id = requireNotNull(model.state.value.knownQuoteId)
        api.respond = { _, _ -> throw AuthException(Failure.NETWORK) }; model.price(id); runCurrent()
        assertNull(model.state.value.quote); assertNull(model.state.value.draft.quoteReference); assertEquals(id, model.state.value.knownQuoteId)
        api.respond = { _, _ -> quoteBody(now = Instant.now()) }; model.price(id); runCurrent()
        assertEquals(id, model.state.value.quote!!.quoteId); assertEquals(1, api.mutations); assertEquals(2, api.reads)
        model.category(VehicleCategory.BUSINESS); assertNull(model.state.value.knownQuoteId)
        model.viewModelScope.cancel(); Dispatchers.resetMain()
    }
}
