package eu.taxido.mobile

import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import org.junit.Assert.*
import org.junit.Test

class DriverOffersPresentationTest {
    private val f = DriverFixtures
    private val offer = DriverJson.offer(f.offer(), f.offer)
    private val ready = DriverState(selectedId = f.offer, detail = offer, fresh = true)

    @Test fun onlyFreshCorrelatedActionableDetailEnablesDecision() {
        assertTrue(ready.canDecideOffer())
        for (state in listOf(ready.copy(fresh = false), ready.copy(busy = true), ready.copy(pending = f.intent()),
            ready.copy(selectedId = null), ready.copy(selectedId = f.booking), ready.copy(detail = null),
            ready.copy(detail = offer.copy(actionable = false)), ready.copy(decision = OfferDecision(offer, DriverOperation.ACCEPT))))
            assertFalse(state.canDecideOffer())
    }
    @Test fun effectiveStatusIsDisplayedWithoutDerivingItFromClockOrStoredStatus() {
        val expired = offer.copy(effectiveStatus = OfferStatus.EXPIRED, actionable = false)
        assertEquals(OfferStatus.OFFERED, expired.status)
        assertFalse(ready.copy(detail=expired).canDecideOffer())
        assertTrue(ready.copy(detail=expired).hasFinishedSelectedOffer())
    }
    @Test fun elapsedCountdownNeverChangesServerAuthority() {
        val withProfile=ready.copy(profile=DriverJson.driver(f.profile,f.account))
        assertEquals(0L,withProfile.toDriverUiState(DriverDestination.OFFERS,f.identity,offer.expiresAt.plusSeconds(1)).seconds)
        assertTrue(ready.canDecideOffer()) // Even a historical fixture timestamp is not a command permission.
        assertEquals(5L,withProfile.toDriverUiState(DriverDestination.OFFERS,f.identity,offer.expiresAt.minusSeconds(5)).seconds)
    }
    @Test fun allRealVehicleCategoriesHaveLabels() {
        assertEquals(listOf("Economy", "Business", "First Class", "XX7"), VehicleCategory.entries.map(::offerCategory))
    }
}
