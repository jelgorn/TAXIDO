package eu.taxido.customer

import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.feature.quote.QuoteView
import eu.taxido.customer.feature.rideoptions.*
import eu.taxido.customer.feature.route.VehicleCategory
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RideOptionsCoordinatorTest {
    private val economy = VehicleCategory.ECONOMY
    private val business = VehicleCategory.BUSINESS
    private val routeA = RideOptionsRequest(ridePickup, rideDropoff)
    private val routeB = RideOptionsRequest(ridePickup, ridePoint("48.2000", "17.3000"))

    private class Transport(val respond: suspend (Int) -> String) : RideOptionsTransport {
        val bodies = mutableListOf<String>()
        override suspend fun rideOptions(body: String): String { bodies += body; return respond(bodies.size) }
    }
    private class Offers(val respond: suspend (VehicleCategory) -> QuoteView) : OfferSource {
        val asked = mutableListOf<VehicleCategory>()
        override suspend fun obtain(category: VehicleCategory): QuoteView { asked += category; return respond(category) }
    }
    private fun quote(category: VehicleCategory, gross: String, ttl: Long = 300) = QuoteView(UUID.randomUUID(), UUID.randomUUID(), category,
        null, null, BigDecimal(gross), BigDecimal(gross), BigDecimal.ZERO, BigDecimal.ZERO, rideNow, rideNow.plusSeconds(ttl))
    private fun coordinator(scope: kotlinx.coroutines.CoroutineScope, transport: Transport, offers: Offers, clock: () -> Instant = { rideNow }) =
        RideOptionsCoordinator(scope, RideOptionsClient(transport, now = clock), offers, clock)

    @Test fun routeLoadsOneRequestWithFourEstimatesAndNoQuote() = runTest {
        val transport = Transport { rideOptionsBody() }; val offers = Offers { error("no quote expected") }
        val c = coordinator(this, transport, offers)
        c.routeChanged(routeA); runCurrent()
        assertEquals(1, transport.bodies.size); assertEquals(0, offers.asked.size)
        assertEquals(4, c.state.value.snapshot!!.estimate.options.size)
        assertFalse(c.state.value.presentation(rideNow).binding)
    }

    @Test fun unchangedRouteAndRepeatedRefreshAreDeduplicatedWhileInFlight() = runTest {
        val gate = CompletableDeferred<String>(); val transport = Transport { gate.await() }
        val c = coordinator(this, transport, Offers { error("none") })
        c.routeChanged(routeA); c.routeChanged(routeA); c.refresh(); c.refresh(); runCurrent()
        assertEquals(1, transport.bodies.size)
        gate.complete(rideOptionsBody()); runCurrent()
        c.routeChanged(routeA); runCurrent()
        assertEquals(1, transport.bodies.size)
    }

    @Test fun routeChangeCancelsTheOldRequestAndDiscardsItsLateResult() = runTest {
        val first = CompletableDeferred<String>()
        val transport = Transport { n -> if (n == 1) first.await() else rideOptionsBody(categories = """
          {"category":"ECONOMY","grossTotal":20.00,"currency":"EUR","availability":"AVAILABILITY_UNKNOWN"},
          {"category":"BUSINESS","grossTotal":null,"currency":null,"availability":"UNPRICED"},
          {"category":"FIRST_CLASS","grossTotal":null,"currency":null,"availability":"UNPRICED"},
          {"category":"XXL","grossTotal":null,"currency":null,"availability":"UNPRICED"}""") }
        val c = coordinator(this, transport, Offers { error("none") })
        c.routeChanged(routeA); runCurrent()
        c.routeChanged(routeB); runCurrent()
        first.complete(rideOptionsBody()); runCurrent()
        assertEquals(2, transport.bodies.size)
        assertEquals(BigDecimal("20.00"), c.state.value.snapshot!!.estimate.option(economy).grossTotal)
    }

    @Test fun routeChangeVoidsQuoteAndKeepsCategoryPreference() = runTest {
        val transport = Transport { rideOptionsBody() }; val offers = Offers { quote(it, "8.90") }
        val c = coordinator(this, transport, offers)
        c.routeChanged(routeA); runCurrent(); c.select(economy); c.requestOffer(); runCurrent()
        assertNotNull(c.state.value.checkoutOffer(rideNow))
        c.routeChanged(routeB); runCurrent()
        assertNull(c.state.value.checkoutOffer(rideNow)); assertNull(c.state.value.offer)
        assertEquals(economy, c.state.value.selected)
    }

    @Test fun quoteIsRequestedOnlyForTheSelectedCategoryAndOnlyOnceInFlight() = runTest {
        val gate = CompletableDeferred<QuoteView>(); val offers = Offers { gate.await() }
        val c = coordinator(this, Transport { rideOptionsBody() }, offers)
        c.routeChanged(routeA); runCurrent(); c.requestOffer(); runCurrent()
        assertEquals(0, offers.asked.size) // nothing selected: no quote
        c.select(business); c.requestOffer(); c.requestOffer(); c.perform(VehicleAction.REQUEST_OFFER); runCurrent()
        assertEquals(listOf(business), offers.asked)
        assertEquals(OfferPhase.REQUESTING, c.state.value.offerPhase)
        gate.complete(quote(business, "12.40")); runCurrent()
        assertNotNull(c.state.value.checkoutOffer(rideNow))
    }

    @Test fun categoryChangeCancelsTheRequestAndStaleQuoteIsNeverApplied() = runTest {
        val gates = mutableMapOf<VehicleCategory, CompletableDeferred<QuoteView>>()
        val offers = Offers { gates.getOrPut(it) { CompletableDeferred() }.await() }
        val c = coordinator(this, Transport { rideOptionsBody() }, offers)
        c.routeChanged(routeA); runCurrent(); c.select(economy); c.requestOffer(); runCurrent()
        c.select(business); runCurrent()
        assertEquals(OfferPhase.NONE, c.state.value.offerPhase)
        gates.getValue(economy).complete(quote(economy, "8.90")); runCurrent()
        assertNull(c.state.value.offer); assertEquals(business, c.state.value.selected)
        c.requestOffer(); runCurrent()
        assertEquals(listOf(economy, business), offers.asked)
        gates.getValue(business).complete(quote(business, "12.40")); runCurrent()
        assertEquals(business, c.state.value.offer!!.category)
    }

    @Test fun changedBindingPriceNeedsExplicitConfirmationBeforeCheckout() = runTest {
        val c = coordinator(this, Transport { rideOptionsBody() }, Offers { quote(it, "9.50") })
        c.routeChanged(routeA); runCurrent(); c.select(economy); c.requestOffer(); runCurrent()
        assertNull(c.state.value.checkoutOffer(rideNow))
        assertEquals(VehicleSelectionStage.PRICE_CHANGED, c.state.value.presentation(rideNow).stage)
        c.perform(VehicleAction.CONFIRM_PRICE_CHANGE)
        assertEquals(BigDecimal("9.50"), c.state.value.checkoutOffer(rideNow)!!.grossTotal)
    }

    @Test fun decliningThePriceChangeDropsTheOfferButKeepsTheCategory() = runTest {
        val c = coordinator(this, Transport { rideOptionsBody() }, Offers { quote(it, "9.50") })
        c.routeChanged(routeA); runCurrent(); c.select(economy); c.requestOffer(); runCurrent()
        c.declinePriceChange()
        assertNull(c.state.value.offer); assertEquals(economy, c.state.value.selected)
    }

    @Test fun quoteFailureIsMappedToSlovakMessageAndNeverRetriedAutomatically() = runTest {
        val offers = Offers { throw AuthException(Failure.NETWORK) }
        val c = coordinator(this, Transport { rideOptionsBody() }, offers)
        c.routeChanged(routeA); runCurrent(); c.select(economy); c.requestOffer(); runCurrent()
        assertEquals(VehicleSelectionStage.OFFER_FAILED, c.state.value.presentation(rideNow).stage)
        assertEquals(1, offers.asked.size)
        assertEquals(economy, c.state.value.selected)
    }

    @Test fun refreshAfterExpiryKeepsThePricedSelectionWithoutAutomaticRequests() = runTest {
        var clock = rideNow
        val transport = Transport { rideOptionsBody(calculatedAt = clock, expiresAt = clock.plusSeconds(90)) }
        val c = coordinator(this, transport, Offers { quote(it, "8.90") }) { clock }
        c.routeChanged(routeA); runCurrent(); c.select(economy)
        clock = rideNow.plusSeconds(120); runCurrent()
        assertEquals(1, transport.bodies.size)
        assertEquals(VehicleSelectionStage.EXPIRED, c.state.value.presentation(clock).stage)
        c.perform(VehicleAction.REFRESH_PRICE); runCurrent()
        assertEquals(2, transport.bodies.size)
        assertEquals(economy, c.state.value.selected)
        assertEquals(VehicleSelectionStage.READY, c.state.value.presentation(clock).stage)
    }

    @Test fun refreshAfterOfferExpiryReleasesItSoANewQuoteCanBeRequested() = runTest {
        var clock = rideNow
        val transport = Transport { rideOptionsBody(calculatedAt = clock, expiresAt = clock.plusSeconds(90)) }
        val offers = Offers { quote(it, "8.90", ttl = 20) }
        val c = coordinator(this, transport, offers) { clock }
        c.routeChanged(routeA); runCurrent(); c.select(economy); c.requestOffer(); runCurrent()
        clock = rideNow.plusSeconds(10); c.refresh(); runCurrent()
        assertNotNull("A still-valid offer survives a refresh", c.state.value.offer)
        clock = rideNow.plusSeconds(20)
        assertEquals(VehicleSelectionStage.EXPIRED, c.state.value.presentation(clock).stage)
        c.perform(VehicleAction.REFRESH_PRICE); runCurrent()
        assertNull(c.state.value.offer); assertEquals(economy, c.state.value.selected)
        assertEquals(VehicleAction.REQUEST_OFFER, c.state.value.presentation(clock).cta.action)
        assertEquals("Refreshing never requests a quote", 1, offers.asked.size)
    }

    @Test fun failedEstimateAllowsExplicitRetryOnly() = runTest {
        val transport = Transport { n -> if (n == 1) throw AuthException(Failure.UNAVAILABLE) else rideOptionsBody() }
        val c = coordinator(this, transport, Offers { error("none") })
        c.routeChanged(routeA); runCurrent()
        assertEquals(VehicleAction.RETRY, c.state.value.presentation(rideNow).cta.action)
        assertEquals(1, transport.bodies.size)
        c.perform(VehicleAction.RETRY); runCurrent()
        assertEquals(EstimatePhase.READY, c.state.value.estimatePhase)
    }

    @Test fun noRouteResetsAndCancelsEverything() = runTest {
        val transport = Transport { awaitCancellation() }
        val c = coordinator(this, transport, Offers { error("none") })
        c.routeChanged(routeA); runCurrent(); c.routeChanged(null); runCurrent()
        assertEquals(EstimatePhase.IDLE, c.state.value.estimatePhase)
        c.refresh(); runCurrent()
        assertEquals(1, transport.bodies.size)
    }
}