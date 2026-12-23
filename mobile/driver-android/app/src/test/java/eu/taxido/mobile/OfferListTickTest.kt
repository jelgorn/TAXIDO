package eu.taxido.mobile

import eu.taxido.mobile.feature.driver.VehicleCategory
import eu.taxido.mobile.feature.driver.offerListChangeMillis
import eu.taxido.mobile.feature.offers.OfferStatus
import eu.taxido.mobile.feature.offers.OfferView
import java.time.Instant
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfferListTickTest {
    private val server = Instant.parse("2026-01-01T12:00:00Z")
    private fun offer(lifeMillis: Long, deadlineNanos: Long = Long.MAX_VALUE) = OfferView(UUID.randomUUID(), UUID.randomUUID(),
        UUID.randomUUID(), OfferStatus.OFFERED, OfferStatus.OFFERED, true, server, server.plusMillis(lifeMillis), null, null,
        null, VehicleCategory.ECONOMY, "AREA", emptyList(), serverNow = server, requestStartedNanos = 0,
        actionDeadlineNanos = deadlineNanos)
    private fun next(vararg offers: OfferView, elapsed: Long = 0) = offerListChangeMillis(offers.toList(), server, elapsed)

    @Test fun nothingToWaitForWithoutOffers() = assertNull(next())

    @Test fun wakesWhenTheFirstListedOfferRunsOut() = assertEquals(3_000L, next(offer(9_000), offer(3_000)))

    @Test fun actionDeadlineComesBeforeExpiry() = assertEquals(5_000L, next(offer(15_000, 5_000_000_000L)))

    @Test fun passedDeadlineStillWaitsForExpiry() =
        assertEquals(9_000L, next(offer(15_000, 5_000_000_000L), elapsed = 6_000_000_000L))

    @Test fun neverWakesBeforeTheChange() = assertEquals(1L, next(offer(1_000), elapsed = 999_999_999L))

    @Test fun expiredOffersNeedNoTimer() = assertNull(next(offer(1_000), elapsed = 2_000_000_000L))
}
