package eu.taxido.customer

import eu.taxido.customer.core.location.*
import eu.taxido.customer.feature.places.*
import eu.taxido.customer.feature.route.RoutePoint
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

internal class FakePlacesProvider : PlaceSearchProvider {
    override var configured = true
    class Session : PlaceSession
    val sessions = mutableListOf<PlaceSession>()
    val queries = mutableListOf<String>()
    val detailsSessions = mutableListOf<PlaceSession>()
    var respond: suspend (String) -> List<PlaceSuggestion> = { listOf(PlaceSuggestion("synthetic-id", "Syntetický testovací bod")) }
    var resolve: suspend () -> RoutePoint = { routePoint() }
    override fun session() = Session().also { sessions += it }
    override suspend fun predictions(query: String, session: PlaceSession): List<PlaceSuggestion> { queries += query; return respond(query) }
    override suspend fun details(suggestion: PlaceSuggestion, session: PlaceSession): RoutePoint { detailsSessions += session; return resolve() }
}
internal class FakeLocationProvider : CustomerLocationProvider {
    var fix = LocationFix(routePoint().coordinates, true, 500f, 0)
    var reason: LocationFailure? = null
    override suspend fun current(): LocationFix { reason?.let { throw LocationException(it) }; return fix }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PlacesAndLocationTest {
    @Test fun ordinaryDebugBuildKeepsGoogleOff() {
        assertTrue("Ordinary tests require a provider-OFF debug build", BuildConfig.GOOGLE_KEY.isEmpty())
    }

    @Test fun equivalentQueriesAreDispatchedOnceAndOneSelectionFetchesOnce() = runTest {
        val provider = FakePlacesProvider()
        val search = PlaceSearchController(provider, backgroundScope)
        search.query("  Staré   Mesto ")
        advanceTimeBy(400); runCurrent()
        search.query("staré mesto")
        advanceTimeBy(400); runCurrent()
        assertEquals(listOf("Staré Mesto"), provider.queries)
        search.query("Bratislava")
        advanceTimeBy(400); runCurrent()
        search.query("STARÉ MESTO")
        advanceTimeBy(400); runCurrent()
        assertEquals(listOf("Staré Mesto", "Bratislava"), provider.queries)
        val selected = search.state.value.suggestions.single()
        search.select(selected) {}
        search.select(selected) { fail("Duplicate details callback") }
        runCurrent()
        assertEquals(1, provider.detailsSessions.size)
    }

    @Test fun emptyPredictionsAreDistinctFromFailureAndNewQuery() = runTest {
        val provider = FakePlacesProvider().apply { respond = { emptyList() } }
        val search = PlaceSearchController(provider, backgroundScope)
        search.query("nothing"); advanceTimeBy(400); runCurrent()
        assertTrue(search.state.value.noResults); assertFalse(search.state.value.busy)
        provider.respond = { throw PlaceException(PlaceFailure.NETWORK) }
        search.query("failure"); assertFalse(search.state.value.noResults)
        advanceTimeBy(400); runCurrent()
        assertFalse(search.state.value.noResults); assertNotNull(search.state.value.message)
    }
    @Test fun minimumLengthBoundedDebounceAndSessionReuse() = runTest {
        val provider = FakePlacesProvider(); val search = PlaceSearchController(provider, backgroundScope)
        search.query("ab"); advanceTimeBy(1000); runCurrent(); assertTrue(provider.queries.isEmpty())
        search.query("Bra"); advanceTimeBy(200); search.query("Brat"); advanceTimeBy(399); runCurrent()
        assertTrue(provider.queries.isEmpty()); advanceTimeBy(1); runCurrent(); assertEquals(listOf("Brat"), provider.queries)
        search.query("Bratis"); advanceTimeBy(400); runCurrent(); assertEquals(1, provider.sessions.size)
    }
    @Test fun completedAndCancelledSessionsNeverReuseToken() = runTest {
        val provider = FakePlacesProvider(); val search = PlaceSearchController(provider, backgroundScope)
        search.query("test"); advanceTimeBy(400); runCurrent()
        var point: RoutePoint? = null
        search.select(search.state.value.suggestions.single()) { point = it }; runCurrent()
        assertNotNull(point); assertSame(provider.sessions.single(), provider.detailsSessions.single())
        search.query("other"); advanceTimeBy(400); runCurrent(); assertEquals(2, provider.sessions.size)
        search.close(); search.query("again"); advanceTimeBy(400); runCurrent(); assertEquals(3, provider.sessions.size)
    }
    @Test fun noResultAndNotConfiguredAreHonest() = runTest {
        val provider = FakePlacesProvider(); provider.respond = { emptyList() }
        val search = PlaceSearchController(provider, backgroundScope)
        search.query("test"); advanceTimeBy(400); runCurrent()
        assertTrue(search.state.value.suggestions.isEmpty()); assertTrue(search.state.value.message!!.contains("Nenašli"))
        provider.configured = false; search.query("test"); runCurrent()
        assertTrue(search.state.value.message!!.contains("Vyhľadávanie adries teraz nie je dostupné")); assertEquals(1, provider.queries.size)
    }
    @Test fun staleResponseCannotReplaceLatestSearchOrReviveCancelledLookup() = runTest {
        val provider = FakePlacesProvider(); val deferred = CompletableDeferred<List<PlaceSuggestion>>()
        provider.respond = { if (it == "old") withContext(NonCancellable) { deferred.await() } else listOf(PlaceSuggestion("new", "new synthetic result")) }
        val search = PlaceSearchController(provider, backgroundScope)
        search.query("old"); advanceTimeBy(400); runCurrent()
        search.query("new"); advanceTimeBy(400); runCurrent()
        deferred.complete(listOf(PlaceSuggestion("old", "old synthetic result"))); runCurrent()
        assertEquals("new", search.state.value.suggestions.single().id)
        search.close(); assertTrue(search.state.value.suggestions.isEmpty())
    }
    @Test fun invalidDetailsTimeoutAndIdleSessionHaveBoundedRecovery() = runTest {
        var time = 0L; val provider = FakePlacesProvider()
        val search = PlaceSearchController(provider, backgroundScope) { time }
        search.query("test"); advanceTimeBy(400); runCurrent()
        provider.resolve = { throw PlaceException(PlaceFailure.INVALID_DETAILS) }
        search.select(search.state.value.suggestions.single()) { fail("Invalid details selected") }; runCurrent()
        assertTrue(search.state.value.message!!.contains("nepodarilo potvrdiť"))
        search.query("other"); advanceTimeBy(400); runCurrent(); assertEquals(2, provider.sessions.size)
        time = 180_001; search.query("again"); advanceTimeBy(400); runCurrent(); assertEquals(3, provider.sessions.size)
        provider.respond = { delay(20_000); emptyList() }
        search.query("timeout"); advanceTimeBy(10_401); runCurrent()
        assertFalse(search.state.value.busy); assertTrue(search.state.value.message!!.contains("dlho"))
    }
    @Test fun approximateFreshLocationIsAcceptedButStaleInaccurateAndInvalidFixesAreRejected() {
        val point = routePoint().coordinates
        assertTrue(LocationFix(point, true, 2000f, 1000).valid())
        assertTrue(LocationFix(point, false, 20f, 1000).valid())
        for (fix in listOf(LocationFix(point, true, 5001f, 0), LocationFix(point, false, 201f, 0),
            LocationFix(point, false, 10f, 60001), LocationFix(point, false, Float.NaN, 0), LocationFix(point, false, 10f, -1))) assertFalse(fix.valid())
    }
    @Test fun cancelledDetailsCannotConfirmPointOrReuseSession() = runTest {
        val provider = FakePlacesProvider(); val pending = CompletableDeferred<RoutePoint>()
        provider.resolve = { withContext(NonCancellable) { pending.await() } }
        val search = PlaceSearchController(provider, backgroundScope)
        search.query("test"); advanceTimeBy(400); runCurrent()
        search.select(search.state.value.suggestions.single()) { fail("Cancelled lookup confirmed a point") }; runCurrent()
        search.close(); pending.complete(routePoint()); runCurrent()
        assertFalse(search.state.value.busy); assertTrue(search.state.value.suggestions.isEmpty())
        search.query("next"); advanceTimeBy(400); runCurrent(); assertEquals(2, provider.sessions.size)
    }
}
