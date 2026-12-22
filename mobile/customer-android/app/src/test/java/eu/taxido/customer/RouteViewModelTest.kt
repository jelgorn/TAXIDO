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
    private suspend fun model(api: CustomerApi, location: FakeLocationProvider = FakeLocationProvider(),
        places: FakePlacesProvider = FakePlacesProvider()): Pair<AuthRepository, RouteViewModel> {
        val auth = AuthRepository(api, MemorySession()); auth.login("customer@example.test", "synthetic-password")
        val model = RouteViewModel(auth, QuoteRepository(auth), places, location)
        return auth to model
    }
    @Test fun cancelAndHomeRecenterPreserveTheConfirmedQuoteUntilARealEdit() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi()
        val location = FakeLocationProvider()
        val places = FakePlacesProvider().apply { respond = { throw eu.taxido.customer.feature.places.PlaceException(eu.taxido.customer.feature.places.PlaceFailure.NETWORK) } }
        val (_, model) = model(api, location, places)
        try {
            runCurrent()
            ready(model)
            api.respond = { _, _ -> quoteBody(model.state.value.draft, now = Instant.now()) }
            model.price()
            runCurrent()
            val original = model.state.value
            model.openSearch()
            model.search.query("test address")
            advanceTimeBy(500)
            runCurrent()
            assertEquals(original.draft, model.state.value.draft)
            assertNotNull(model.search.state.value.message)
            model.cancelInput()
            assertSame(original.quote, model.state.value.quote)
            model.locationPermissionResult(model.locationPermissionRequest(home = true), false)
            assertEquals(LocationFailure.DENIED, model.state.value.homeLocation.failure)
            model.locate(home = true)
            runCurrent()
            assertTrue(model.state.value.homeLocation.fix!!.approximate)
            assertEquals(original.draft, model.state.value.draft)
            assertSame(original.quote, model.state.value.quote)
            val request = model.state.value.homeLocation.request
            model.locate(home = true)
            runCurrent()
            assertNotEquals(request, model.state.value.homeLocation.request)
            location.fix = LocationFix(routePoint().coordinates, false, 10f, 59_999)
            model.locate(home = true)
            runCurrent()
            assertFalse(model.state.value.homeLocation.fix!!.approximate)
            advanceTimeBy(3)
            runCurrent()
            assertNull(model.state.value.homeLocation.fix)
            assertEquals(LocationFailure.STALE, model.state.value.homeLocation.failure)
            location.reason = LocationFailure.DISABLED
            model.locate(home = true)
            runCurrent()
            assertNull(model.state.value.homeLocation.fix)
            assertEquals(LocationFailure.DISABLED, model.state.value.homeLocation.failure)
            assertEquals(1, api.mutations)
            model.openSearch()
            model.cancelEdit()
            assertSame(original.quote, model.state.value.quote)
            assertEquals(original.draft, model.state.value.draft)
            model.point(routePoint("48.7", "17.7"))
            assertNull(model.state.value.quote)
            assertNull(model.state.value.draft.quoteReference)
            model.price()
            runCurrent()
            assertEquals(2, api.mutations)
            assertNotNull(model.state.value.draft.quoteReference)
        } finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }
    @Test fun swapAndClearChangeOnlyTheNamedPointsAndInvalidateTheQuote() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi()
        val (_, model) = model(api)
        try {
            runCurrent()
            ready(model)
            val pickup = model.state.value.draft.pickup; val dropoff = model.state.value.draft.dropoff
            api.respond = { _, _ -> quoteBody(model.state.value.draft, now = Instant.now()) }
            model.price(); runCurrent()
            assertNotNull(model.state.value.quote)
            model.swap()
            assertEquals(dropoff, model.state.value.draft.pickup); assertEquals(pickup, model.state.value.draft.dropoff)
            assertNull(model.state.value.quote); assertNull(model.state.value.draft.quoteReference)
            model.price(); runCurrent()
            assertNotNull(model.state.value.quote)
            model.clear("dropoff")
            assertNull(model.state.value.draft.dropoff); assertEquals(dropoff, model.state.value.draft.pickup)
            assertNull(model.state.value.quote); assertEquals("dropoff", model.state.value.target); assertEquals(1, model.state.value.step)
        } finally { model.viewModelScope.cancel() }
    }
    private fun ready(model: RouteViewModel) {
        model.target("pickup"); model.point(routePoint()); model.target("dropoff"); model.point(routePoint("48.2", "17.2")); model.step(3)
    }
    @Test fun pickerEditsACandidateOnlyAndBackKeepsDraftAndQuote() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi()
        val (_, model) = model(api)
        try {
            runCurrent(); ready(model)
            api.respond = { _, _ -> quoteBody(model.state.value.draft, now = Instant.now()) }
            model.price(); runCurrent()
            val original = model.state.value
            model.openPicker("dropoff")
            assertEquals(original.draft.dropoff, model.state.value.pendingMapPoint)
            model.previewMapPoint(routePoint("48.31", "17.31"))
            // Search inside the picker must not drop the confirmed point, and recreation must not drop the candidate.
            model.openSearch(); model.queryAddress("synthetic"); model.cancelEdit()
            assertEquals(routePoint("48.31", "17.31").coordinates, model.state.value.pendingMapPoint!!.coordinates)
            assertEquals(original.draft, model.state.value.draft)
            model.cancelPicker()
            assertFalse(model.state.value.picking); assertNull(model.state.value.pendingMapPoint)
            assertEquals(original.draft, model.state.value.draft)
            assertSame(original.quote, model.state.value.quote)
            // Confirming the unchanged point is not an edit.
            model.openPicker("dropoff"); model.confirmMapPoint()
            assertEquals(original.draft, model.state.value.draft)
            model.openPicker("dropoff"); model.previewMapPoint(routePoint("48.32", "17.32")); model.confirmMapPoint()
            assertEquals("MAP", model.state.value.draft.dropoff!!.source)
            assertEquals(original.draft.pickup, model.state.value.draft.pickup)
            assertNull(model.state.value.draft.quoteReference)
            assertEquals(1, api.mutations)
        } finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }
    @Test fun addressLookupIsDebouncedAndAStaleAnswerNeverNamesAMovedPin() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val auth = AuthRepository(CustomerApi(), MemorySession()); auth.login("customer@example.test", "synthetic-password")
        val asked = mutableListOf<Coordinates>()
        val model = RouteViewModel(auth, QuoteRepository(auth), FakePlacesProvider(), FakeLocationProvider(),
            addresses = { point -> asked += point; delay(1_000); if (asked.size == 1) "stará adresa" else "nová adresa" })
        try {
            runCurrent()
            model.openPicker("pickup")
            model.previewMapPoint(routePoint("48.1", "17.1")); advanceTimeBy(700); runCurrent()
            model.previewMapPoint(routePoint("48.2", "17.2")); advanceTimeBy(100); runCurrent()
            assertEquals(1, asked.size)
            assertEquals("Vybrané miesto na mape", model.state.value.pendingMapPoint!!.label)
            advanceTimeBy(2_000); runCurrent()
            assertEquals("nová adresa", model.state.value.pendingMapPoint!!.label)
            assertEquals(routePoint("48.2", "17.2").coordinates, model.state.value.pendingMapPoint!!.coordinates)
            // A silent provider leaves the truthful fallback and the point stays confirmable.
            model.previewMapPoint(routePoint("48.3", "17.3")); advanceTimeBy(600); runCurrent()
            model.confirmMapPoint()
            assertEquals(routePoint("48.3", "17.3").coordinates, model.state.value.draft.pickup!!.coordinates)
        } finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }
    @Test fun vehicleChoiceRequestsCheckoutUntilItIsOpenedOrTheStepChanges() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val (_, model) = model(CustomerApi())
        try {
            runCurrent(); ready(model)
            model.requestOffer()
            assertTrue(model.state.value.checkoutRequested)
            model.checkoutOpened(); assertFalse(model.state.value.checkoutRequested)
            model.requestOffer(); model.step(2); assertFalse(model.state.value.checkoutRequested)
        } finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }
    @Test fun aQuoteUsedByABookingIsNoLongerBookableOnTheVehiclePanel() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi(); val auth = AuthRepository(api, MemorySession()); auth.login("customer@example.test", "synthetic-password")
        val estimates = eu.taxido.customer.feature.rideoptions.RideOptionsClient(object : eu.taxido.customer.feature.rideoptions.RideOptionsTransport {
            override suspend fun rideOptions(body: String) = Instant.now().let { rideOptionsBody(calculatedAt = it, expiresAt = it.plusSeconds(90)) }
        })
        val model = RouteViewModel(auth, QuoteRepository(auth), FakePlacesProvider(), FakeLocationProvider(), estimates)
        try {
            runCurrent(); ready(model); model.step(2); runCurrent()
            api.respond = { _, _ -> quoteBody(model.state.value.draft, now = Instant.now()) }
            model.requestOffer(); runCurrent()
            assertNotNull(model.offers.value.offer)
            model.bookingCreated(model.state.value.quote!!.quoteId)
            assertNull(model.state.value.quote); assertNull(model.offers.value.offer)
        } finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }
    @Test fun addressesAreShortAndDropPostcodeAndCountry() {
        assertEquals("Pribinova 8, Bratislava", shortAddress("Pribinova", "8", "Bratislava", "Pribinova 8, 811 09 Bratislava, Slovensko"))
        assertEquals("Pribinova, Bratislava", shortAddress("Pribinova", null, "Bratislava", null))
        assertEquals("Eurovea, Bratislava", shortAddress(null, null, "Bratislava", "Eurovea, 811 09 Bratislava, Slovensko"))
        assertNull(shortAddress(null, null, null, null))
    }
    @Test fun homeSuggestsOnlyAFreshPrecisePickupAndNeverReplacesAChosenOne() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val location = FakeLocationProvider()
        val (_, model) = model(CustomerApi(), location)
        try {
            runCurrent()
            model.locate(home = true); runCurrent()
            model.suggestPickup() // approximate fix
            assertNull(model.state.value.draft.pickup)
            location.fix = LocationFix(routePoint().coordinates, false, 10f, 0)
            model.locate(home = true); runCurrent()
            model.suggestPickup()
            assertEquals("GPS", model.state.value.draft.pickup!!.source)
            model.target("pickup"); model.point(routePoint("48.4", "17.4"))
            model.suggestPickup()
            assertEquals(routePoint("48.4", "17.4").coordinates, model.state.value.draft.pickup!!.coordinates)
        } finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }
    @Test fun onlyConfirmedPinReplacesPlacesAuthorityAndInvalidatesQuote() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi()
        val (_, model) = model(api)
        try {
            runCurrent()
            ready(model)
            model.target("pickup")
            model.point(routePoint().copy(googlePlace = true, placeId = "fixture-object"))
            api.respond = { _, _ ->
                quoteBody(model.state.value.draft, now = Instant.now()).replaceFirst(
                    "{", "{\"placesPositions\":[0],")
            }
            model.price(); runCurrent()
            val original = model.state.value
            assertNotNull(original.quote)
            model.previewMapPoint(routePoint("48.11", "17.1"))
            model.previewMapPoint(routePoint("48.12", "17.1"))
            model.cancelMapPoint()
            assertEquals(original.draft, model.state.value.draft)
            assertSame(original.quote, model.state.value.quote)
            model.previewMapPoint(routePoint("48.13", "17.1"))
            model.price(); runCurrent()
            assertEquals(1, api.mutations)
            model.confirmMapPoint()
            assertNull(model.state.value.quote)
            assertNull(model.state.value.draft.quoteReference)
            val pickup = requireNotNull(model.state.value.draft.pickup)
            assertNull(pickup.placeId)
            assertFalse(pickup.googlePlace)
            assertEquals("PLACES", pickup.source)
            assertEquals(routePoint("48.13", "17.1").coordinates, pickup.coordinates)
            assertFalse(model.state.value.draft.request().contains("placeId"))
        } finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }
    @Test fun twoUnavailableMeChecksRetainConfirmedDraftAndQuoteExpiry() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi(); val start = Instant.now(); var now = start
        val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
        val model = RouteViewModel(auth, QuoteRepository(auth), FakePlacesProvider(), FakeLocationProvider()) { now }
        try {
            runCurrent(); ready(model)
            model.category(VehicleCategory.BUSINESS)
            api.respond = { _, _ -> quoteBody(model.state.value.draft, now = start) }
            model.price(); runCurrent()
            val quoted = model.state.value
            assertNotNull(quoted.quote)
            api.onMe = { throw AuthException(Failure.NETWORK) }
            repeat(2) {
                auth.revalidate(); runCurrent()
                model.price(); runCurrent()
                assertEquals(quoted.draft, model.state.value.draft)
                assertSame(quoted.quote, model.state.value.quote)
                assertEquals(1, api.mutations)
            }
            now = start.plusSeconds(301); advanceTimeBy(1001); runCurrent()
            api.onMe = null; auth.revalidate(); runCurrent()
            assertEquals(quoted.draft, model.state.value.draft.copy(quoteReference = quoted.draft.quoteReference, revision = quoted.draft.revision))
            assertTrue(model.state.value.expired); assertNull(model.state.value.draft.quoteReference)
            assertEquals(1, api.mutations)
            api.identity = customer.copy(accountId = java.util.UUID.randomUUID())
            auth.revalidate(); runCurrent()
            assertNull(model.state.value.draft.pickup)
        } finally { model.viewModelScope.cancel(); Dispatchers.resetMain() }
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
        model.viewModelScope.cancel(); Dispatchers.resetMain()
    }
    @Test fun quoteExpiresWithoutBackgroundBusinessRequests() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = CustomerApi(); val start = Instant.now(); var now = start
        api.respond = { _, _ -> quoteBody(now = start) }
        val auth = AuthRepository(api, MemorySession()); auth.login("customer@example.test", "synthetic-password")
        val model = RouteViewModel(auth, QuoteRepository(auth), FakePlacesProvider(), FakeLocationProvider()) { now }
        runCurrent(); ready(model); model.price(); runCurrent()
        model.openSearch()
        now = start.plusSeconds(301); advanceTimeBy(1001); runCurrent()
        model.cancelInput()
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
