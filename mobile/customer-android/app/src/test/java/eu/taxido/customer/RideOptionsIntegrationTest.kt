package eu.taxido.customer

import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.feature.quote.QuoteRepository
import eu.taxido.customer.feature.rideoptions.*
import eu.taxido.customer.feature.route.*
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

private class FakeRideOptionsTransport : RideOptionsTransport {
    var calls = 0
    val bodies = mutableListOf<String>()
    var respond: suspend (String) -> String = { rideOptionsBody() }
    override suspend fun rideOptions(body: String): String { calls++; bodies += body; return respond(body) }
}

/** Route ViewModel + public estimates + authorized quote: the production flow Route -> four estimates -> one quote. */
@OptIn(ExperimentalCoroutinesApi::class)
class RideOptionsIntegrationTest {
    private class Rig(val api: CustomerApi, val transport: FakeRideOptionsTransport, val model: RouteViewModel, val auth: AuthRepository)

    private fun fresh(categories: String?) = Instant.now().let { at ->
        if (categories == null) rideOptionsBody(calculatedAt = at, expiresAt = at.plusSeconds(90))
        else rideOptionsBody(calculatedAt = at, expiresAt = at.plusSeconds(90), categories = categories)
    }
    private var clock: () -> Instant = { Instant.now() }
    private suspend fun rig(categories: String?): Rig {
        val api = CustomerApi(); val transport = FakeRideOptionsTransport().apply { respond = { fresh(categories) } }
        val auth = AuthRepository(api, MemorySession()); auth.login("customer@example.test", "synthetic-password")
        val model = RouteViewModel(auth, QuoteRepository(auth), FakePlacesProvider(), FakeLocationProvider(),
            RideOptionsClient(transport)) { clock() }
        api.respond = { _, _ -> quoteBody(model.state.value.draft, now = Instant.now()) }
        return Rig(api, transport, model, auth)
    }
    private fun confirmRoute(model: RouteViewModel) {
        model.target("pickup"); model.point(routePoint()); model.target("dropoff"); model.point(routePoint("48.2", "17.2"))
    }
    private fun withRig(categories: String? = null, block: suspend TestScope.(Rig) -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val rig = rig(categories)
        try { runCurrent(); block(rig) } finally { rig.model.viewModelScope.cancel(); Dispatchers.resetMain() }
    }

    @Test fun oneConfirmedRouteIsPricedByOnePublicRequestAndNothingIsSentBeforeTheCategoryStep() = withRig { r ->
        confirmRoute(r.model); runCurrent()
        assertEquals("editing the route never spends the public budget", 0, r.transport.calls)
        r.model.step(2); runCurrent()
        assertEquals(1, r.transport.calls)
        assertFalse(r.transport.bodies.single().contains("stops")); assertFalse(r.transport.bodies.single().contains("vehicleCategory"))
        assertEquals(4, r.model.offers.value.snapshot!!.estimate.options.size)
        r.model.step(1); r.model.step(2); r.model.selectVehicle(VehicleCategory.BUSINESS); runCurrent()
        assertEquals("same route and a category change reuse the held estimates", 1, r.transport.calls)
        assertEquals(0, r.api.mutations)
    }

    @Test fun theSelectedCategoryOfTheDraftIsPreselectedWhenPriced() = withRig { r ->
        confirmRoute(r.model); r.model.step(2); runCurrent()
        assertEquals(VehicleCategory.ECONOMY, r.model.offers.value.selected)
    }

    @Test fun onlyTheChosenCategoryGetsAnAuthoritativeQuoteAndAChangedPriceNeedsExplicitConfirmation() = withRig { r ->
        confirmRoute(r.model); r.model.step(2); runCurrent()
        r.model.selectVehicle(VehicleCategory.BUSINESS); runCurrent()
        r.model.requestOffer(); runCurrent()
        assertEquals("one quote, one category", 1, r.api.mutations)
        assertEquals(VehicleCategory.BUSINESS, r.model.state.value.quote!!.category)
        val offers = r.model.offers.value
        assertNotNull("12.40 estimate differs from the 2.46 server price", offers.priceChange)
        assertNull("checkout is blocked until the customer confirms", offers.checkoutOffer(Instant.now()))
        r.model.confirmPriceChange(); runCurrent()
        assertNotNull(r.model.offers.value.checkoutOffer(Instant.now()))
        assertEquals(r.model.state.value.quote!!.quoteId, r.model.offers.value.checkoutOffer(Instant.now())!!.quoteId)
    }

    @Test fun anEqualServerPriceNeedsNoConfirmation() = withRig("""
        {"category":"ECONOMY","grossTotal":2.46,"currency":"EUR","availability":"AVAILABILITY_UNKNOWN"},
        {"category":"BUSINESS","grossTotal":3.10,"currency":"EUR","availability":"AVAILABILITY_UNKNOWN"},
        {"category":"FIRST_CLASS","grossTotal":null,"currency":null,"availability":"UNPRICED"},
        {"category":"XXL","grossTotal":null,"currency":null,"availability":"UNPRICED"}""") { r ->
        confirmRoute(r.model); r.model.step(2); runCurrent()
        r.model.requestOffer(); runCurrent()
        assertNull(r.model.offers.value.priceChange); assertNotNull(r.model.offers.value.checkoutOffer(Instant.now()))
    }

    @Test fun decliningTheChangedPriceDropsTheQuoteAndReturnsToTheCategoryChoice() = withRig { r ->
        confirmRoute(r.model); r.model.step(2); runCurrent(); r.model.requestOffer(); runCurrent()
        assertNotNull(r.model.offers.value.priceChange)
        r.model.declinePriceChange(); runCurrent()
        assertNull(r.model.state.value.quote); assertNull(r.model.state.value.draft.quoteReference)
        assertEquals(2, r.model.state.value.step); assertNull(r.model.offers.value.offer)
        assertEquals("declining never creates another quote", 1, r.api.mutations)
    }

    @Test fun aRouteChangeVoidsEstimatesAndQuoteAndTheNextCategoryStepPricesTheNewRoute() = withRig { r ->
        confirmRoute(r.model); r.model.step(2); runCurrent(); r.model.requestOffer(); runCurrent()
        r.model.target("pickup"); r.model.point(routePoint("48.15", "17.15")); runCurrent()
        assertNull(r.model.state.value.quote); assertNull(r.model.offers.value.snapshot); assertNull(r.model.offers.value.offer)
        r.model.step(2); runCurrent()
        assertEquals(2, r.transport.calls); assertNotNull(r.model.offers.value.snapshot)
    }

    @Test fun aCategoryChangeVoidsTheQuoteButKeepsTheEstimates() = withRig { r ->
        confirmRoute(r.model); r.model.step(2); runCurrent(); r.model.requestOffer(); runCurrent()
        r.model.selectVehicle(VehicleCategory.BUSINESS); runCurrent()
        assertNull(r.model.state.value.quote); assertNull(r.model.offers.value.offer)
        assertNotNull(r.model.offers.value.snapshot); assertEquals(1, r.transport.calls)
        assertEquals(VehicleCategory.BUSINESS, r.model.offers.value.selected)
    }

    @Test fun aLateEstimateOfAnOlderRouteIsDiscarded() = withRig { r ->
        val gate = CompletableDeferred<String>(); r.transport.respond = { gate.await() }
        confirmRoute(r.model); r.model.step(2); runCurrent()
        r.model.target("pickup"); r.model.point(routePoint("48.15", "17.15")); runCurrent()
        gate.complete(fresh(null)); runCurrent()
        assertNull("the answer belongs to a route that no longer exists", r.model.offers.value.snapshot)
    }

    @Test fun unavailableEstimatesLeaveTheAuthoritativeQuotePathFullyUsable() = withRig { r ->
        r.transport.respond = { throw AuthException(Failure.NOT_FOUND, "PUBLIC_ESTIMATES_DISABLED") }
        confirmRoute(r.model); r.model.step(2); runCurrent()
        assertEquals(EstimatePhase.FAILED, r.model.offers.value.estimatePhase)
        assertEquals(RideOptionsFailure.ESTIMATES_DISABLED, r.model.offers.value.failure)
        r.model.requestOffer(); runCurrent()
        assertNotNull(r.model.state.value.quote); assertNull("no estimate means nothing to compare", r.model.offers.value.priceChange)
    }

    private val equalPrices = """
        {"category":"ECONOMY","grossTotal":2.46,"currency":"EUR","availability":"AVAILABILITY_UNKNOWN"},
        {"category":"BUSINESS","grossTotal":2.46,"currency":"EUR","availability":"AVAILABILITY_UNKNOWN"},
        {"category":"FIRST_CLASS","grossTotal":2.46,"currency":"EUR","availability":"AVAILABILITY_UNKNOWN"},
        {"category":"XXL","grossTotal":2.46,"currency":"EUR","availability":"AVAILABILITY_UNKNOWN"}"""
    /** Spring's answer to a quote made from a held estimate: no Google metrics. */
    private fun heldQuote(draft: RouteDraft, now: Instant = Instant.now()) = quoteBody(draft, now = now)
        .replace("\"distanceMeters\":2000,\"durationSeconds\":120", "\"distanceMeters\":null,\"durationSeconds\":null")

    @Test fun oneEstimatePricesFourCategoriesAThirtyMinuteWaitAndTheOrder() = withRig(equalPrices) { r ->
        val token = "t".repeat(43); val sent = mutableListOf<String?>()
        r.transport.respond = { val at = Instant.now(); rideOptionsBody(calculatedAt = at, expiresAt = at.plusSeconds(90), categories = equalPrices, offerToken = token) }
        r.api.respond = { _, body ->
            sent += body?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) as kotlinx.serialization.json.JsonObject }
                ?.get("offerToken")?.let { (it as kotlinx.serialization.json.JsonPrimitive).content }
            heldQuote(r.model.state.value.draft)
        }
        confirmRoute(r.model); r.model.step(2); runCurrent()
        for (category in VehicleCategory.entries) { r.model.selectVehicle(category); r.model.requestOffer(); runCurrent() }
        val quote = r.model.state.value.quote!!
        assertEquals("metrics come from the held estimate", "12000.5", quote.distanceMeters!!.toPlainString()); assertTrue(quote.googleRoute)
        clock = { Instant.now().plusSeconds(1800) }; advanceTimeBy(1_001); runCurrent()
        assertTrue(r.model.state.value.expired); assertEquals("waiting sends nothing", 4, r.api.mutations)
        clock = { Instant.now() }
        var ordered: RouteState? = null
        r.model.order { ordered = it }; runCurrent()
        assertNotEquals(null, ordered); assertEquals(ordered!!.quote!!.quoteId, ordered!!.draft.quoteReference)
        assertEquals("one route for the whole order", 1, r.transport.calls)
        assertEquals(List<String?>(5) { token }, sent)
    }

    @Test fun aRenewedQuoteWithAnotherPriceIsShownAndNeedsAnotherTap() = withRig(equalPrices) { r ->
        confirmRoute(r.model); r.model.step(2); runCurrent(); r.model.requestOffer(); runCurrent()
        clock = { Instant.now().plusSeconds(1800) }; advanceTimeBy(1_001); runCurrent(); clock = { Instant.now() }
        r.api.respond = { _, _ -> quoteBody(r.model.state.value.draft, now = Instant.now()).replace("\"vatTotal\":0.46,\"grossTotal\":2.46", "\"vatTotal\":0.56,\"grossTotal\":2.56") }
        var orders = 0
        r.model.order { orders++ }; runCurrent()
        assertEquals("a different price is never ordered silently", 0, orders)
        assertEquals("2.46", r.model.state.value.priceBefore!!.toPlainString()); assertEquals("2.56", r.model.state.value.quote!!.grossTotal.toPlainString())
        r.model.order { orders++ }; runCurrent()
        assertEquals(1, orders); assertEquals(2, r.api.mutations)
    }

    @Test fun aFailedRenewalKeepsThePriceOnScreenAndOrdersNothing() = withRig(equalPrices) { r ->
        confirmRoute(r.model); r.model.step(2); runCurrent(); r.model.requestOffer(); runCurrent()
        clock = { Instant.now().plusSeconds(1800) }; advanceTimeBy(1_001); runCurrent(); clock = { Instant.now() }
        var orders = 0
        val answer = r.api.respond
        r.api.respond = { _, _ -> throw AuthException(Failure.NETWORK) }
        r.model.order { orders++ }; runCurrent()
        assertEquals(0, orders); assertNotNull(r.model.state.value.quote); assertNotNull(r.model.state.value.message)
        r.api.respond = answer
        r.model.order { orders++ }; runCurrent()
        assertEquals(1, orders); assertNull(r.model.state.value.message); assertEquals(1, r.transport.calls)
    }

    @Test fun aSessionChangeClearsEstimatesAndOffers() = withRig { r ->
        confirmRoute(r.model); r.model.step(2); runCurrent(); r.model.requestOffer(); runCurrent()
        assertNotNull(r.model.offers.value.snapshot)
        r.api.identity = customer.copy(accountId = java.util.UUID.randomUUID())
        r.auth.revalidate(); runCurrent()
        assertNull("no estimate of the previous customer survives", r.model.offers.value.snapshot)
        assertNull(r.model.offers.value.offer); assertNull(r.model.state.value.draft.pickup)
    }

    @Test fun expiredQuoteIsNeverRecordedAsAnOffer() = withRig { r ->
        confirmRoute(r.model); r.model.step(2); runCurrent()
        r.api.respond = { _, _ -> quoteBody(r.model.state.value.draft, now = Instant.now().minusSeconds(600)) }
        r.model.requestOffer(); runCurrent()
        assertNull(r.model.offers.value.offer); assertTrue(r.model.state.value.expired)
    }
}

class RideOfferAcquiredTest {
    private fun held() = RideOfferModel().routeChanged(1).estimateRequested(1)
        .estimateLoaded(1, snapshotOf(estimateOf(VehicleCategory.ECONOMY to "8.90", VehicleCategory.BUSINESS to "12.40")))
    private fun offer(category: VehicleCategory, gross: String, ttl: Long = 300) =
        AuthoritativeOffer(java.util.UUID.randomUUID(), category, java.math.BigDecimal(gross), rideNow.plusSeconds(ttl))

    @Test fun aDifferentServerPriceIsAChangeEvenWhenTheEstimateHasMeanwhileExpired() {
        val later = rideNow.plusSeconds(600) // an old estimate; the comparison still has to happen
        val model = held().offerAcquired(1, offer(VehicleCategory.ECONOMY, "9.40", 900), later)
        assertNotNull(model.priceChange); assertTrue(model.priceChange!!.increased)
        assertNull(model.checkoutOffer(later)); assertNotNull(model.confirmPriceChange().checkoutOffer(later))
    }
    @Test fun anEqualPriceIsImmediatelyBookable() {
        val model = held().offerAcquired(1, offer(VehicleCategory.ECONOMY, "8.9"), rideNow)
        assertNull(model.priceChange); assertNotNull(model.checkoutOffer(rideNow.plusSeconds(1)))
    }
    @Test fun aLateOrExpiredOfferIsIgnored() {
        assertNull(held().offerAcquired(0, offer(VehicleCategory.ECONOMY, "8.90"), rideNow).offer)
        assertNull(held().offerAcquired(1, offer(VehicleCategory.ECONOMY, "8.90", -1), rideNow).offer)
    }
    @Test fun droppingTheOfferKeepsTheCategoryChoice() {
        val model = held().offerAcquired(1, offer(VehicleCategory.BUSINESS, "12.40"), rideNow).offerDropped()
        assertNull(model.offer); assertEquals(VehicleCategory.BUSINESS, model.selected)
    }
}
