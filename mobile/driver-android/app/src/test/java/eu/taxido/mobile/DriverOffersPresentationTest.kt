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
        assertEquals("Platnosť uplynula · EXPIRED", offerStatus(expired.effectiveStatus))
        OfferStatus.entries.forEach { assertTrue(offerStatus(it).endsWith(it.name)) }
    }
    @Test fun elapsedCountdownNeverChangesServerAuthority() {
        assertTrue(offerRemaining(offer.expiresAt, offer.expiresAt.plusSeconds(1)).contains("podľa zariadenia"))
        assertTrue(ready.canDecideOffer()) // Even a historical fixture timestamp is not a command permission.
        assertTrue(offerRemaining(offer.expiresAt, offer.expiresAt.minusSeconds(5)).contains("5 s"))
    }
    @Test fun allRealVehicleCategoriesHaveLabels() {
        assertEquals(listOf("Economy", "Business", "First Class", "XX7"), VehicleCategory.entries.map(::offerCategory))
    }
}
