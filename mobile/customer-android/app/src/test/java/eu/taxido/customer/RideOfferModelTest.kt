package eu.taxido.customer

import eu.taxido.customer.feature.rideoptions.*
import eu.taxido.customer.feature.route.VehicleCategory
import java.math.BigDecimal
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class RideOfferModelTest {
    private val economy = VehicleCategory.ECONOMY
    private val business = VehicleCategory.BUSINESS
    private fun loaded(revision: Long = 1, snapshot: RideEstimateSnapshot = snapshotOf()) =
        RideOfferModel().routeChanged(revision).estimateRequested(revision).estimateLoaded(revision, snapshot)
    private fun offer(category: VehicleCategory = economy, gross: String = "8.90", ttl: Long = 300) =
        AuthoritativeOffer(UUID.randomUUID(), category, BigDecimal(gross), rideNow.plusSeconds(ttl))

    @Test fun onlyPricedCategoriesOfAValidEstimateCanBeSelected() {
        val model = loaded()
        assertNull(model.select(VehicleCategory.FIRST_CLASS, rideNow).selected)
        assertEquals(economy, model.select(economy, rideNow).selected)
        assertNull(model.select(economy, rideNow.plusSeconds(90)).selected)
        assertNull(RideOfferModel().select(economy, rideNow).selected)
    }

    @Test fun routeChangeVoidsEstimatesAndOfferButKeepsCategoryPreference() {
        val selected = loaded().select(economy, rideNow).offerRequested(economy, rideNow).offerLoaded(1, offer(), rideNow)
        assertNotNull(selected.checkoutOffer(rideNow))
        val changed = selected.routeChanged(2)
        assertNull(changed.snapshot); assertNull(changed.offer); assertNull(changed.checkoutOffer(rideNow))
        assertEquals(EstimatePhase.IDLE, changed.estimatePhase); assertEquals(economy, changed.selected)
        assertEquals(VehicleSelectionStage.IDLE, changed.presentation(rideNow).stage)
    }

    @Test fun lateResultsOfAnOlderRouteAreIgnored() {
        val current = RideOfferModel().routeChanged(2).estimateRequested(2)
        assertNull(current.estimateLoaded(1, snapshotOf()).snapshot)
        assertEquals(EstimatePhase.LOADING, current.estimateFailed(1, RideOptionsFailure.TIMEOUT).estimatePhase)
        val ready = loaded(2).select(economy, rideNow).offerRequested(economy, rideNow)
        assertNull(ready.offerLoaded(1, offer(), rideNow).offer)
        assertEquals(OfferPhase.REQUESTING, ready.offerFailed(1, economy, "x").offerPhase)
    }

    @Test fun categoryChangeVoidsAnIncompatibleOffer() {
        val withOffer = loaded().select(economy, rideNow).offerRequested(economy, rideNow).offerLoaded(1, offer(), rideNow)
        val switched = withOffer.select(business, rideNow)
        assertEquals(business, switched.selected); assertNull(switched.offer); assertNull(switched.checkoutOffer(rideNow))
        assertEquals(economy, withOffer.select(economy, rideNow).offer!!.category)
    }

    @Test fun offerForAnotherCategoryThanSelectedIsDiscarded() {
        val requested = loaded().select(economy, rideNow).offerRequested(economy, rideNow)
        val switchedMeanwhile = requested.select(business, rideNow)
        assertNull(switchedMeanwhile.offerLoaded(1, offer(economy), rideNow).offer)
        assertNull(requested.offerLoaded(1, offer(business), rideNow).offer)
    }

    @Test fun matchingServerPriceNeedsNoConfirmation() {
        val model = loaded().select(economy, rideNow).offerRequested(economy, rideNow).offerLoaded(1, offer(gross = "8.9"), rideNow)
        assertNull(model.priceChange)
        assertNotNull(model.checkoutOffer(rideNow))
        assertEquals(VehicleSelectionStage.OFFER_READY, model.presentation(rideNow).stage)
    }

    @Test fun changedServerPriceMustBeConfirmedBeforeCheckout() {
        val model = loaded().select(economy, rideNow).offerRequested(economy, rideNow).offerLoaded(1, offer(gross = "9.40"), rideNow)
        val change = model.priceChange!!
        assertEquals("8.90", change.estimated.toPlainString()); assertEquals("9.40", change.authoritative.toPlainString())
        assertTrue(change.increased)
        assertNull("Unconfirmed price must not reach checkout", model.checkoutOffer(rideNow))
        assertEquals(VehicleSelectionStage.PRICE_CHANGED, model.presentation(rideNow).stage)
        val confirmed = model.confirmPriceChange()
        assertEquals("9.40", confirmed.checkoutOffer(rideNow)!!.grossTotal.toPlainString())
        val declined = model.declinePriceChange()
        assertNull(declined.offer); assertNull(declined.checkoutOffer(rideNow)); assertEquals(economy, declined.selected)
    }

    @Test fun decreasedPriceIsAlsoAChange() {
        val model = loaded().select(economy, rideNow).offerRequested(economy, rideNow).offerLoaded(1, offer(gross = "7.00"), rideNow)
        assertFalse(model.priceChange!!.increased)
        assertNull(model.checkoutOffer(rideNow))
    }

    @Test fun offerExpiryFollowsTheServerAndIsIndependentOfTheEstimate() {
        val model = loaded().select(economy, rideNow).offerRequested(economy, rideNow).offerLoaded(1, offer(ttl = 300), rideNow)
        // Estimate (90 s) is gone, the 5 minute offer is still valid.
        assertNotNull(model.checkoutOffer(rideNow.plusSeconds(120)))
        assertEquals(VehicleSelectionStage.OFFER_READY, model.presentation(rideNow.plusSeconds(120)).stage)
        assertNull(model.checkoutOffer(rideNow.plusSeconds(300)))
        assertEquals(VehicleSelectionStage.EXPIRED, model.presentation(rideNow.plusSeconds(300)).stage)
    }

    @Test fun offerAlreadyExpiredOnArrivalFails() {
        val model = loaded().select(economy, rideNow).offerRequested(economy, rideNow).offerLoaded(1, offer(ttl = 0), rideNow)
        assertNull(model.offer); assertEquals(OfferPhase.FAILED, model.offerPhase)
        assertEquals(VehicleSelectionStage.OFFER_FAILED, model.presentation(rideNow).stage)
    }

    @Test fun offerFailureKeepsSelectionAndAllowsRetry() {
        val model = loaded().select(economy, rideNow).offerRequested(economy, rideNow).offerFailed(1, economy, "Cenová služba teraz nie je dostupná.")
        val ui = model.presentation(rideNow)
        assertEquals(VehicleSelectionStage.OFFER_FAILED, ui.stage); assertEquals(economy, model.selected)
        assertEquals(VehicleAction.REQUEST_OFFER, ui.cta.action); assertEquals("Cenová služba teraz nie je dostupná.", ui.message)
    }

    @Test fun refreshKeepsASelectedCategoryThatIsStillPriced() {
        val before = loaded().select(business, rideNow)
        val refreshing = before.estimateRequested(1)
        assertTrue(refreshing.refreshing); assertNotNull(refreshing.snapshot)
        assertNull("Selection is frozen while refreshing", refreshing.select(economy, rideNow).selected?.takeIf { it == economy })
        val fresh = snapshotOf(estimateOf(economy to "9.00", business to "13.00"), receivedAt = rideNow.plusSeconds(100))
        val after = refreshing.estimateLoaded(1, fresh)
        assertEquals(business, after.selected); assertFalse(after.refreshing); assertEquals(EstimatePhase.READY, after.estimatePhase)
    }

    @Test fun refreshDropsASelectionThatBecameUnpricedAndItsOffer() {
        val withOffer = loaded().select(business, rideNow).offerRequested(business, rideNow).offerLoaded(1, offer(business, "12.40"), rideNow)
        val fresh = snapshotOf(estimateOf(economy to "9.00"), receivedAt = rideNow.plusSeconds(100))
        val after = withOffer.estimateRequested(1).estimateLoaded(1, fresh)
        assertNull(after.selected); assertNull(after.offer)
    }

    @Test fun refreshKeepsAValidOfferForTheKeptCategory() {
        val withOffer = loaded().select(economy, rideNow).offerRequested(economy, rideNow).offerLoaded(1, offer(), rideNow)
        val fresh = snapshotOf(estimateOf(economy to "9.10", business to "13.00"), receivedAt = rideNow.plusSeconds(100))
        val after = withOffer.estimateRequested(1).estimateLoaded(1, fresh)
        assertEquals(economy, after.selected); assertNotNull(after.checkoutOffer(rideNow.plusSeconds(100)))
    }

    @Test fun failedRefreshKeepsSelectionAndReportsReason() {
        val failed = loaded().select(economy, rideNow).estimateRequested(1).estimateFailed(1, RideOptionsFailure.OFFLINE)
        assertEquals(economy, failed.selected)
        val ui = failed.presentation(rideNow)
        assertEquals(VehicleSelectionStage.FAILED, ui.stage); assertEquals(RideOptionsFailure.OFFLINE, ui.failure)
    }

    @Test fun offerRequestRequiresASelectedCategoryAndAValidEstimate() {
        val model = loaded()
        assertEquals(OfferPhase.NONE, model.offerRequested(economy, rideNow).offerPhase)
        val selected = model.select(economy, rideNow)
        assertEquals(OfferPhase.NONE, selected.offerRequested(economy, rideNow.plusSeconds(91)).offerPhase)
        assertEquals(OfferPhase.NONE, selected.offerRequested(business, rideNow).offerPhase)
        val requested = selected.offerRequested(economy, rideNow)
        assertEquals(OfferPhase.REQUESTING, requested.offerPhase)
        assertSame("No duplicate request while one is in flight", requested, requested.offerRequested(economy, rideNow))
    }

    @Test fun needsEstimateReflectsHeldSnapshotAndPhase() {
        assertTrue(RideOfferModel().needsEstimate(rideNow))
        assertFalse(RideOfferModel().routeChanged(1).estimateRequested(1).needsEstimate(rideNow))
        assertFalse(loaded().needsEstimate(rideNow)); assertTrue(loaded().needsEstimate(rideNow.plusSeconds(90)))
    }
}
