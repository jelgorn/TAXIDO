package eu.taxido.mobile

import eu.taxido.mobile.core.location.DriverShift
import eu.taxido.mobile.core.location.ForegroundLocationSource
import eu.taxido.mobile.core.location.LocationClock
import eu.taxido.mobile.core.location.LocationEvent
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.DriverJson
import eu.taxido.mobile.feature.offers.DriverCommands
import eu.taxido.mobile.feature.offers.OfferAnnouncements
import eu.taxido.mobile.feature.offers.OfferStatus
import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfferSoundTest {
    private val f = DriverFixtures
    private fun clock(scheduler: TestCoroutineScheduler) = object : LocationClock {
        override fun now() = f.time.plusMillis(scheduler.currentTime)
        override fun elapsedNanos() = 100_000_000_000L + scheduler.currentTime * 1_000_000L
    }
    private fun page(vararg offers: String) = """{"items":[${offers.joinToString(",")}],"page":0,"size":20,"hasNext":false}"""

    /** The real session owner with scripted HTTP; [sounds] counts what the driver would hear. */
    private inner class Session(private val test: TestScope, val api: DriverFixtures.Api) {
        var sounds = 0
        var offers = page()
        lateinit var shift: DriverShift
        suspend fun open(): Session {
            api.responseFor = { offers.takeIf { _ -> it.path.endsWith("/offers") } }
            val source = object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() }
            shift = DriverShift(f.repository(api).first, source, clock(test.testScheduler),
                DriverCommands(DriverFixtures.Store(), StandardTestDispatcher(test.testScheduler)), test.backgroundScope,
                announceOffer = { sounds++ })
            shift.coordinator.foreground(this, true, 0)
            test.runCurrent()
            return this
        }
        fun polls(count: Int = 1) = repeat(count) { test.advanceTimeBy(5_000); test.runCurrent() }
        fun background() { shift.coordinator.foreground(this, false, null); test.runCurrent() }
        fun offerReads() = api.calls.count { it.path.endsWith("/offers") }
    }
    private fun session(test: suspend TestScope.(Session) -> Unit) = runTest {
        val session = Session(this, DriverFixtures.Api()).open()
        try { test(session) } finally { session.shift.close(); runCurrent() }
    }

    @Test fun oneOpenOfferIsHeardOnceHoweverOftenItIsRead() = session { s ->
        assertEquals(0, s.sounds)
        s.offers = page(f.offer(expires = f.time.plusSeconds(60)))
        s.polls(5)
        assertTrue(s.offerReads() > 3)
        assertEquals(1, s.sounds)
    }

    @Test fun theNextOfferIsHeardAgain() = session { s ->
        val first = f.offer(expires = f.time.plusSeconds(60))
        s.offers = page(first); s.polls()
        s.offers = page(first, first.replace(f.offer.toString(), UUID.randomUUID().toString())); s.polls(2)
        assertEquals(2, s.sounds)
    }

    @Test fun closedOffersAreSilent() = session { s ->
        for (status in listOf("EXPIRED", "REVOKED", "DECLINED", "ACCEPTED")) {
            s.offers = page(f.offer(status)); s.polls()
        }
        s.offers = page(f.offer(expires = f.time)); s.polls()
        assertEquals(0, s.sounds)
    }

    @Test fun offlineDriverHearsNothing() = runTest {
        val api = DriverFixtures.Api().apply { profile = profile.replace("\"online\":true", "\"online\":false") }
        val s = Session(this, api).open()
        try {
            s.offers = page(f.offer(expires = f.time.plusSeconds(60))); s.polls(3)
            assertEquals(0, s.sounds)
        } finally { s.shift.close(); runCurrent() }
    }

    @Test fun recoveredConnectionDoesNotRepeatAHeardOffer() = session { s ->
        s.offers = page(f.offer(expires = f.time.plusSeconds(300))); s.polls()
        assertEquals(1, s.sounds)
        s.api.failure = Failure.NETWORK; s.polls(4)
        s.api.failure = null
        val reads = s.offerReads()
        s.polls(20)
        assertTrue(s.offerReads() > reads)
        assertEquals(1, s.sounds)
    }

    @Test fun backgroundOfferIsHeardOnceWhileTheShiftServiceRuns() = session { s ->
        s.shift.coordinator.service(true)
        s.background()
        s.offers = page(f.offer(expires = f.time.plusSeconds(60))); s.polls(3)
        assertEquals(1, s.sounds)
        s.shift.coordinator.foreground(s, true, 0); runCurrent(); s.polls(2)
        assertEquals(1, s.sounds)
    }

    @Test fun backgroundWithoutTheShiftServiceReadsNoOffers() = session { s ->
        s.background()
        val reads = s.offerReads()
        s.offers = page(f.offer(expires = f.time.plusSeconds(60))); s.polls(3)
        assertEquals(reads, s.offerReads())
        assertEquals(0, s.sounds)
    }

    @Test fun backgroundRideReadsNoOffers() = session { s ->
        s.shift.coordinator.service(true)
        s.background()
        s.api.hasActive = true; s.polls(2)
        val reads = s.offerReads()
        s.offers = page(f.offer(expires = f.time.plusSeconds(60))); s.polls(3)
        assertEquals(reads, s.offerReads())
        assertEquals(0, s.sounds)
    }

    @Test fun closedSessionIsSilent() = session { s ->
        s.shift.close(); runCurrent()
        s.offers = page(f.offer(expires = f.time.plusSeconds(60))); s.polls(3)
        assertEquals(0, s.sounds)
    }

    @Test fun offerIdentityDecidesNotTheTransportOrTheListPosition() {
        val announcements = OfferAnnouncements(clock(TestCoroutineScheduler()))
        val stream = DriverJson.offer(f.offer(), f.offer)
        val rest = stream.copy(serverNow = f.time, requestStartedNanos = 100_000_000_000L)
        val second = stream.copy(offerId = UUID.randomUUID())
        assertFalse(announcements.admit(emptyList()))
        assertTrue(announcements.admit(listOf(stream)))
        assertFalse(announcements.admit(listOf(rest)))
        assertTrue(announcements.admit(listOf(second, rest)))
        assertFalse(announcements.admit(listOf(rest, second)))
    }

    @Test fun offerIsHeardOnceItBecomesAnswerable() {
        val announcements = OfferAnnouncements(clock(TestCoroutineScheduler()))
        val offer = DriverJson.offer(f.offer(), f.offer)
        assertFalse(announcements.admit(listOf(offer.copy(actionable = false, unavailabilityReason = "GPS_UNAVAILABLE"))))
        assertFalse(announcements.admit(listOf(offer.copy(expiresAt = f.time - Duration.ofSeconds(1)))))
        assertFalse(announcements.admit(listOf(offer.copy(status = OfferStatus.REVOKED, actionable = false))))
        assertTrue(announcements.admit(listOf(offer)))
    }
}
