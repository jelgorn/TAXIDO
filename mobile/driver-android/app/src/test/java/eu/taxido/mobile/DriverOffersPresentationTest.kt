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
            ready.copy(detail = offer.copy(actionable = false))))
            assertFalse(state.canDecideOffer())
    }
    @Test fun pullToRefreshIsOffWhileACommandIsBusyOrPending() {
        assertTrue(ready.canPullOffers())
        assertTrue(ready.copy(fresh = false).canPullOffers())
        assertFalse(ready.copy(busy = true).canPullOffers())
        assertFalse(ready.copy(pending = f.intent()).canPullOffers())
    }
    @Test fun optionalTripEstimatePreservesLegacyOffersAndIgnoresInvalidValues() {
        fun withEstimate(value: String) =
            DriverJson.offer(f.offer().dropLast(1) + ",\"tripEstimate\":$value}", f.offer)
        val estimated = withEstimate("""{"durationMinutes":8,"distanceKilometers":3}""")
        val active = ready.copy(profile = DriverJson.driver(f.profile, f.account), detail = estimated)
            .toDriverUiState(DriverDestination.OFFERS, f.identity, f.time)
        assertEquals("Približne 8 min · 3 km", active.tripMetric)
        assertEquals("—", active.pickup)
        assertEquals("—", active.destination)
        assertNull(offer.tripEstimate)
        assertNull(withEstimate("null").tripEstimate)
        assertNull(withEstimate("""{"durationMinutes":0,"distanceKilometers":3}""").tripEstimate)
        assertNull(withEstimate("""{"durationMinutes":8,"distanceKilometers":"3"}""").tripEstimate)
        assertNull(withEstimate("""{"durationMinutes":8}""").tripEstimate)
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
    @Test fun serverSampleUsesMonotonicTimeDespiteClockSkewAndDelayedDelivery() {
        val created = offer.createdAt
        val timed = offer.copy(expiresAt = created.plusSeconds(15), serverNow = created.plusSeconds(6),
            requestStartedNanos = 1_000_000_000L)
        val state = ready.copy(profile = DriverJson.driver(f.profile, f.account), detail = timed)
        val fastClock = created.plusSeconds(3600)
        val slowClock = created.minusSeconds(3600)
        val delivered = state.toDriverUiState(DriverDestination.OFFERS, f.identity, fastClock, elapsedNanos = 2_200_000_000L)
        assertEquals(8L, delivered.seconds)
        assertTrue(delivered.enabled)
        val expired = state.toDriverUiState(DriverDestination.OFFERS, f.identity, slowClock, elapsedNanos = 10_000_000_000L)
        assertEquals(0L, expired.seconds)
        assertFalse(expired.enabled)
        assertEquals("Čas na prijatie ponuky uplynul.", expired.feedbackMessage)
    }
    @Test fun allRealVehicleCategoriesHaveLabels() {
        assertEquals(listOf("Economy", "Business", "First Class", "XXL"), VehicleCategory.entries.map(::offerCategory))
    }

    @Test fun `offer payment is read exactly and a malformed one only hides the line`() {
        val f = DriverFixtures
        fun parsed(value: String) = DriverJson.offer(f.offer().dropLast(1) + ",\"payment\":$value}", f.offer).payment
        val payment = parsed("""{"amount":12.40,"currency":"EUR","method":"CARD"}""")!!
        assertEquals(java.math.BigDecimal("12.40"), payment.amount)
        assertEquals("CARD", payment.method)
        for (broken in listOf("null", "{}", """{"amount":"12.40","currency":"EUR","method":"CARD"}""",
            """{"amount":0,"currency":"EUR","method":"CARD"}""", """{"amount":5,"currency":"CZK","method":"CARD"}""",
            """{"amount":5,"currency":"EUR","method":"BARTER"}""")) assertNull(broken, parsed(broken))
    }
}
