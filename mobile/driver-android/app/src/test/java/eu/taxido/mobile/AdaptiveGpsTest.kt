package eu.taxido.mobile

import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.tracking.TrackingHarness
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AdaptiveGpsTest {
    private val f = DriverFixtures

    @Test fun stationaryTimeoutRecoversAfterInaccurateCallbacks() = runTest {
        val dispatch = stationaryDispatch()
        for (elapsed in listOf(23_000L, 31_000L, 39_000L)) {
            dispatch.advanceTo(elapsed)
            dispatch.emit(accuracy = 101.0)
        }
        assertEquals(5_000L, dispatch.sampling.value)
        assertEquals(3, dispatch.harness.puts)
        assertEquals(1, dispatch.harness.starts)
        assertEquals(1, dispatch.harness.maximumListeners)
        assertEquals(1, dispatch.harness.maximumFlights)
    }

    @Test fun stationaryTimeoutWithoutCallbacksUsesTheNextTickAfterSixteenSeconds() = runTest {
        val dispatch = stationaryDispatch()
        for (elapsed in listOf(30_999L, 31_000L, 31_999L)) {
            dispatch.advanceTo(elapsed)
            assertEquals("sampling at $elapsed ms", 8_000L, dispatch.sampling.value)
        }
        dispatch.advanceTo(32_000)
        assertEquals(5_000L, dispatch.sampling.value)
        dispatch.advanceTo(60_000)
        assertEquals(5_000L, dispatch.sampling.value)
        assertEquals(3, dispatch.harness.puts)
        assertEquals(1, dispatch.harness.starts)
    }

    @Test fun delayedCallbacksUseAcquisitionTimeAndNewSlowFixesMustReconfirm() = runTest {
        val dispatch = stationaryDispatch()
        dispatch.advanceTo(29_000)
        dispatch.emit(callbackDelay = 6_000) // The reliable fix was acquired at 23 s.
        dispatch.advanceTo(39_000)
        assertEquals(8_000L, dispatch.sampling.value)
        dispatch.advanceTo(39_001)
        dispatch.emit(callbackDelay = 15_001) // Acquired at 24 s, delivered after expiry and before the next tick.
        assertEquals(5_000L, dispatch.sampling.value)
        dispatch.advanceTo(42_000)
        dispatch.emit(speed = 2.0)
        assertEquals(5_000L, dispatch.sampling.value)
        dispatch.advanceTo(62_000)
        for (acquiredAt in listOf(43_000L, 48_000L, 53_000L, 58_000L)) {
            // The first fix is 19 s old and cannot count toward the new confirmation.
            dispatch.emit(callbackDelay = 62_000L - acquiredAt)
            assertEquals(5_000L, dispatch.sampling.value)
        }
        dispatch.advanceTo(63_000)
        dispatch.emit()
        assertEquals(8_000L, dispatch.sampling.value)
        assertEquals(1, dispatch.harness.starts)
    }

    @Test fun stationaryTimeoutAppliesEightSecondPutCadenceToThePendingFix() = runTest {
        val dispatch = stationaryDispatch()
        dispatch.advanceTo(25_000)
        dispatch.emit(speed = null)
        dispatch.advanceTo(30_000) // The unknown-speed fix is sent at 28 s under the 10 s policy.
        val pending = dispatch.emit(speed = null)
        dispatch.advanceTo(35_999)
        assertEquals(4, dispatch.harness.puts)
        dispatch.advanceTo(36_000)
        assertEquals(5_000L, dispatch.sampling.value)
        assertEquals(5, dispatch.harness.puts)
        assertEquals(pending.observedAt.toString(), dispatch.harness.lastUpload?.get("observedAt")?.jsonPrimitive?.content)
    }

    @Test fun stationaryTimeoutPreservesRetryAfter() = runTest {
        val dispatch = stationaryDispatch()
        val h = dispatch.harness
        h.onPut = { throw AuthException(Failure.RATE_LIMITED, retryAfterMillis = 20_000) }
        dispatch.advanceTo(18_000)
        assertEquals(3, h.puts)
        h.onPut = null
        dispatch.advanceTo(32_000)
        assertEquals(5_000L, dispatch.sampling.value)
        dispatch.advanceTo(33_000)
        dispatch.emit(speed = 2.0)
        dispatch.advanceTo(37_999)
        assertEquals(3, h.puts)
        dispatch.advanceTo(38_000)
        assertEquals(4, h.puts)
        assertEquals(1, h.maximumFlights)
    }

    @Test fun confirmedStationaryTimerStopsOnCloseOrRideHandoff() = runTest {
        for (ride in listOf(false, true)) {
            val dispatch = stationaryDispatch()
            val h = dispatch.harness
            h.onPut = { delay(60_000) }
            dispatch.advanceTo(18_000)
            assertEquals(1, h.flights)
            if (ride) dispatch.owner.activateRide(h.driver, h.booking) { true } else dispatch.owner.close()
            runCurrent()
            h.onPut = null
            dispatch.advanceTo(40_000)
            assertEquals(8_000L, dispatch.sampling.value)
            assertEquals(1, h.cancelled)
            assertEquals(3, h.puts)
            assertEquals(if (ride) 1 else 0, h.listeners)
            assertEquals(if (ride) 2 else 1, h.starts)
            if (ride) {
                dispatch.emit(speed = 10.0)
                assertEquals(4, h.puts)
                assertTrue(h.paths.last().contains("/bookings/"))
            }
            assertEquals(1, h.maximumListeners)
            assertEquals(1, h.maximumFlights)
            dispatch.owner.close()
            runCurrent()
            assertEquals(h.starts, h.stops)
        }
    }

    @Test fun unknownOrUnreliableSpeedRestartsStationaryConfirmation() {
        for ((unknownSpeed, accuracy) in listOf(null to 5.0, Double.NaN to 5.0, 0.0 to 36.0)) {
            val motion = DispatchMotion()
            fun observe(second: Long, speed: Double?, meters: Double = 5.0) = motion.observeAtAcquisition(
                LocationSample(48.0, 17.0, meters, f.time.plusSeconds(second), (100 + second) * 1_000_000_000,
                    speedMetersPerSecond = speed)
            )
            observe(0, 0.0)
            observe(5, unknownSpeed, accuracy)
            observe(10, unknownSpeed, accuracy)
            observe(15, 0.0)
            assertEquals(5_000L, motion.samplingMillis)
            observe(20, 0.0)
            observe(25, 0.0)
            assertEquals(5_000L, motion.samplingMillis)
            observe(30, 0.0)
            assertEquals(8_000L, motion.samplingMillis)
            observe(38, 1.5)
            observe(46, null)
            assertEquals(8_000L, motion.samplingMillis)
        }
    }

    @Test fun twoSlowFixesSeparatedByFifteenSecondsDoNotEstablishStationary() {
        val motion = DispatchMotion()
        motion.observeAtAcquisition(LocationSample(48.0, 17.0, 5.0, f.time, 100_000_000_000, speedMetersPerSecond = 0.0))
        motion.observeAtAcquisition(LocationSample(48.0, 17.0, 5.0, f.time.plusSeconds(15), 115_000_000_000, speedMetersPerSecond = 0.0))
        assertEquals(5_000L, motion.samplingMillis)
    }

    @Test fun motionRequiresSustainedLowSpeedAndSpeedsUpOnMovementOrUnknownSpeed() {
        val motion = DispatchMotion()
        fun observe(seconds: Long, speed: Double?) = motion.observeAtAcquisition(
            LocationSample(48.0, 17.0, 5.0, f.time.plusSeconds(seconds), (100 + seconds) * 1_000_000_000, speedMetersPerSecond = speed)
        )
        for (t in listOf(0L, 5L, 10L)) observe(t, 0.0)
        assertEquals(5_000L, motion.samplingMillis)
        observe(15, 0.0)
        assertEquals(8_000L, motion.samplingMillis)
        assertEquals(10_000_000_000L, motion.uploadNanos)
        observe(23, 1.5)
        assertEquals(8_000L, motion.samplingMillis)
        observe(31, 2.0)
        assertEquals(5_000L, motion.samplingMillis)
        for (t in listOf(36L, 41L, 46L, 51L)) observe(t, 0.0)
        observe(59, null)
        assertEquals(8_000L, motion.samplingMillis)
        observe(68, null)
        assertEquals(5_000L, motion.samplingMillis)
    }

    @Test fun thirtyMinuteVirtualClockComparison() = runTest {
        for ((scenario, speed) in listOf("stationary" to 0.0, "moving" to 10.0, "ride" to 10.0)) {
            for (adaptive in listOf(false, true)) {
                val h = TrackingHarness(StandardTestDispatcher(testScheduler))
                val origin = currentTime
                val clock = clock(origin)
                var interval: StateFlow<Long>? = null
                val source = object : ForegroundLocationSource by h.source {
                    override fun events(intervalMillis: StateFlow<Long>) =
                        h.source.events().also { interval = intervalMillis }
                }
                val owner = DriverLocationOwner(source, clock, h.repository(), backgroundScope, adaptiveGpsEnabled = adaptive)
                if (scenario == "ride") owner.activateRide(h.driver, h.booking) { true }
                else {
                    owner.configure(true, h.driver, true, false)
                    owner.consent(true)
                }
                runCurrent()
                var nextSample = if (scenario == "ride") 5_000L else 0L
                var samples = 0
                var maxAge = Duration.ZERO
                var maxAgeAtPut = Duration.ZERO
                var bytes = 0
                var counted = 0
                for (elapsed in 0L until 1_800_000L step 1_000L) {
                    h.clock.time = clock.now()
                    if (elapsed == nextSample) {
                        h.events.emit(LocationEvent.Sample(fix(clock, speed, 48.0 + elapsed * speed / 100_000_000)))
                        samples++
                        runCurrent()
                        nextSample += interval?.value ?: 5_000L
                    }
                    h.lastUpload?.let { body ->
                        val age = Duration.between(Instant.parse(body.getValue("observedAt").jsonPrimitive.content), clock.now())
                        maxAge = maxOf(maxAge, age)
                        if (counted < h.puts) {
                            maxAgeAtPut = maxOf(maxAgeAtPut, age)
                            bytes += body.toString().encodeToByteArray().size
                            counted++
                        }
                    }
                    advanceTimeBy(1_000)
                    h.clock.time = clock.now()
                    if (elapsed < 1_799_000L) runCurrent()
                }
                val expected = when {
                    scenario == "ride" -> 120
                    !adaptive -> 360
                    scenario == "stationary" -> 181
                    else -> 225
                }
                assertEquals("$scenario adaptive=$adaptive", expected, h.puts)
                if (!adaptive || scenario == "ride") assertNull(interval)
                assertEquals(1, h.starts)
                assertEquals(1, h.maximumFlights)
                assertEquals(1, h.maximumListeners)
                assertTrue(maxAge < Duration.ofSeconds(30))
                println("RT-05 $scenario adaptive=$adaptive samples=$samples puts=${h.puts} maxAgeMs=${maxAge.toMillis()} " +
                    "maxAgeAtPutMs=${maxAgeAtPut.toMillis()} jsonBytes=$bytes")
                owner.close()
                runCurrent()
            }
        }
    }

    @Test fun retainsNewestValidFixWhilePutIsInFlightAndDenialClearsTheBuffer() = runTest {
        val h = TrackingHarness(StandardTestDispatcher(testScheduler))
        val clock = clock()
        val held = CompletableDeferred<Unit>()
        h.onPut = { held.await() }
        val owner = DriverLocationOwner(h.source, clock, h.repository(), backgroundScope, adaptiveGpsEnabled = true)
        owner.configure(true, h.driver, true, false)
        owner.consent(true)
        runCurrent()
        val first = fix(clock)
        h.events.emit(LocationEvent.Sample(first)); runCurrent()
        advanceTimeBy(5_000)
        h.events.emit(LocationEvent.Sample(fix(clock))); runCurrent()
        advanceTimeBy(3_000)
        val newest = fix(clock)
        h.events.emit(LocationEvent.Sample(newest)); runCurrent()
        advanceTimeBy(2_000)
        h.events.emit(LocationEvent.Sample(first)); runCurrent()
        h.events.emit(LocationEvent.Sample(fix(clock, accuracy = 101.0))); runCurrent()
        assertEquals(1, h.puts)
        h.clock.time = clock.now()
        held.complete(Unit); runCurrent()
        advanceTimeBy(1_000)
        h.clock.time = clock.now()
        runCurrent()
        assertEquals(2, h.puts)
        assertEquals(newest.observedAt.toString(), h.lastUpload?.get("observedAt")?.jsonPrimitive?.content)
        assertEquals(1, h.maximumFlights)
        h.events.emit(LocationEvent.Sample(fix(clock))); runCurrent()
        h.events.emit(LocationEvent.Status(LocationStatus.DENIED)); runCurrent()
        advanceTimeBy(30_000); runCurrent()
        assertEquals(2, h.puts)
        assertEquals(0, h.listeners)
        assertEquals(LocationStatus.DENIED, owner.state.value.status)
        assertNull(owner.state.value.receipt)
        owner.close()
    }

    @Test fun reconnectWaitsForBackoffAndFreshAuthorityWithoutReplayingFailedFix() = runTest {
        reconnect(Failure.NETWORK, retryAfterMillis = 0, backoffMillis = 10_000)
        reconnect(Failure.RATE_LIMITED, retryAfterMillis = 12_000, backoffMillis = 12_000)
    }

    @Test fun stationaryFreshnessUnderLatencyRateLimitAndReconnect() = runTest {
        val ages = listOf(0L, 4_000L, 8_000L, 12_000L).associateWith { stationaryReplay(it) }
        stationaryReplay(0, jitter = true)
        stationaryReplay(4_000, Failure.RATE_LIMITED)
        stationaryReplay(4_000, Failure.NETWORK)
        val age = ages.getValue(8_000)
        assertTrue("Reserve at least 3 s at 8 s latency, max age was $age", age <= 27_000)
    }

    private suspend fun TestScope.stationaryReplay(latency: Long, fault: Failure? = null, jitter: Boolean = false): Long {
        val h = TrackingHarness(StandardTestDispatcher(testScheduler))
        val origin = currentTime
        val clock = clock(origin)
        lateinit var interval: StateFlow<Long>
        val source = object : ForegroundLocationSource by h.source {
            override fun events(intervalMillis: StateFlow<Long>) =
                h.source.events().also { interval = intervalMillis }
        }
        var limitedAt: Long? = null
        var sentAfterLimit = false
        var accepted = 0
        val putLatencies = listOf(4_000L, 12_000L, 8_000L, 6_000L)
        val sampleJitter = listOf(0L, 1_000L, 0L, 2_000L)
        h.onPut = {
            val sent = currentTime - origin
            limitedAt?.let {
                if (!sentAfterLimit) {
                    assertTrue(sent >= it + latency + 12_000)
                    sentAfterLimit = true
                }
            }
            delay(if (jitter) putLatencies[(h.puts - 1) % putLatencies.size] else latency)
            if (fault == Failure.RATE_LIMITED && sent >= 600_000 && limitedAt == null) {
                limitedAt = sent
                throw AuthException(Failure.RATE_LIMITED, retryAfterMillis = 12_000)
            }
            if (fault == Failure.NETWORK && sent in 900_000L until 940_000L) throw AuthException(Failure.NETWORK)
            accepted++
        }
        val owner = DriverLocationOwner(source, clock, h.repository(), backgroundScope, adaptiveGpsEnabled = true)
        owner.configure(true, h.driver, true, false)
        owner.consent(true)
        var nextSample = 0L
        var samples = 0
        var maxAge = 0L
        var ineligibleSeconds = 0
        var outageCount = 0
        var wasEligible = false
        var maxAgeAtAccept = 0L
        var lastAccepted = 0
        for (elapsed in 0L until 1_800_000L step 1_000L) {
            advanceTimeBy(elapsed - (currentTime - origin))
            h.clock.time = clock.now()
            runCurrent()
            if (elapsed == nextSample) {
                h.events.emit(LocationEvent.Sample(fix(clock, speed = 0.0)))
                runCurrent()
                samples++
                nextSample += interval.value
                if (jitter) nextSample += sampleJitter[(samples - 1) % sampleJitter.size]
            }
            val observed = h.lastUpload?.get("observedAt")?.jsonPrimitive?.content?.let(Instant::parse) ?: continue
            val age = Duration.between(observed, clock.now()).toMillis()
            maxAge = maxOf(maxAge, age)
            if (accepted > lastAccepted) {
                maxAgeAtAccept = maxOf(maxAgeAtAccept, age)
                lastAccepted = accepted
            }
            val eligible = age < 30_000
            if (!eligible) {
                ineligibleSeconds++
                if (wasEligible) outageCount++
            }
            wasEligible = eligible
        }
        println("RT-05 latencyMs=$latency jitter=$jitter fault=$fault samples=$samples puts=${h.puts} " +
            "accepted=$accepted maxAgeAtAcceptMs=$maxAgeAtAccept maxAgeMs=$maxAge marginMs=${30_000 - maxAge} " +
            "outages=$outageCount ineligibleSeconds=$ineligibleSeconds")
        owner.close()
        runCurrent()
        assertEquals(1, h.maximumFlights)
        assertTrue("Replay must successfully store a fix", lastAccepted > 0)
        assertTrue("Every accepted PUT must arrive before the 30 s boundary", maxAgeAtAccept < 30_000)
        if (!jitter && fault == null && latency in listOf(8_000L, 12_000L)) {
            assertTrue("At $latency ms latency the stored fix reached $maxAge ms between writes", maxAge < 30_000)
            assertEquals("GPS-ineligible seconds after the first write at $latency ms latency", 0, ineligibleSeconds)
        }
        if (fault == Failure.RATE_LIMITED) assertTrue(sentAfterLimit)
        if (fault == Failure.NETWORK) {
            assertTrue("An outage must make dispatch ineligible", ineligibleSeconds > 0)
            assertTrue("Dispatch eligibility should recover with a fresh fix", wasEligible)
        }
        return maxAge
    }

    private suspend fun TestScope.reconnect(failure: Failure, retryAfterMillis: Long, backoffMillis: Long) {
        val h = TrackingHarness(StandardTestDispatcher(testScheduler))
        val clock = clock()
        var authorized = true
        val owner = DriverLocationOwner(h.source, clock, h.repository(), backgroundScope,
            canUpload = { authorized }, adaptiveGpsEnabled = true)
        owner.configure(true, h.driver, true, false)
        owner.consent(true)
        runCurrent()
        h.onPut = { throw AuthException(failure, retryAfterMillis = retryAfterMillis) }
        h.events.emit(LocationEvent.Sample(fix(clock))); runCurrent()
        val waiting = if (failure == Failure.NETWORK) LocationStatus.NETWORK else LocationStatus.SEARCHING
        assertEquals(waiting, owner.state.value.status)
        h.onPut = null
        advanceTimeBy(backoffMillis - 4_000)
        h.events.emit(LocationEvent.Sample(fix(clock))); runCurrent()
        assertEquals(1, h.puts)
        advanceTimeBy(1_000)
        authorized = false
        owner.pauseConfirmation()
        runCurrent()
        advanceTimeBy(2_000)
        authorized = true
        runCurrent()
        advanceTimeBy(1_000)
        h.clock.time = clock.now()
        runCurrent()
        assertEquals(1, h.puts)
        val fresh = fix(clock)
        h.events.emit(LocationEvent.Sample(fresh)); runCurrent()
        assertEquals(2, h.puts)
        assertEquals(fresh.observedAt.toString(), h.lastUpload?.get("observedAt")?.jsonPrimitive?.content)
        owner.configure(true, null, true, false)
        runCurrent()
        assertEquals(0, h.listeners)
        owner.close()
        runCurrent()
    }

    private suspend fun TestScope.stationaryDispatch(): StationaryDispatch {
        val dispatch = StationaryDispatch(this)
        dispatch.start()
        for (elapsed in listOf(0L, 5_000L, 10_000L, 15_000L)) {
            dispatch.advanceTo(elapsed)
            dispatch.emit()
        }
        assertEquals(8_000L, dispatch.sampling.value)
        return dispatch
    }

    private inner class StationaryDispatch(private val scope: TestScope) {
        private val origin = scope.currentTime
        private val clock = scope.clock(origin)
        val harness = TrackingHarness(StandardTestDispatcher(scope.testScheduler))
        lateinit var sampling: StateFlow<Long>
            private set
        lateinit var owner: DriverLocationOwner
            private set

        suspend fun start() {
            val source = object : ForegroundLocationSource by harness.source {
                override fun events(intervalMillis: StateFlow<Long>) =
                    harness.source.events().also { sampling = intervalMillis }
            }
            owner = DriverLocationOwner(source, clock, harness.repository(), scope.backgroundScope, adaptiveGpsEnabled = true)
            owner.configure(true, harness.driver, true, false)
            owner.consent(true)
            scope.runCurrent()
        }

        fun advanceTo(elapsed: Long) {
            scope.advanceTimeBy(origin + elapsed - scope.currentTime)
            harness.clock.time = clock.now()
            scope.runCurrent()
        }

        suspend fun emit(speed: Double? = 0.0, accuracy: Double = 5.0, callbackDelay: Long = 0): LocationSample {
            val sample = fix(scope.clock(origin + callbackDelay), speed = speed, accuracy = accuracy)
            harness.events.emit(LocationEvent.Sample(sample))
            scope.runCurrent()
            return sample
        }
    }

    private fun DispatchMotion.observeAtAcquisition(sample: LocationSample) = observe(sample, sample.elapsedRealtimeNanos)

    private fun TestScope.clock(origin: Long = currentTime) = object : LocationClock {
        override fun now() = f.time.plusMillis(currentTime - origin)
        override fun elapsedNanos() = (100_000 + currentTime - origin) * 1_000_000
    }

    private fun fix(clock: LocationClock, speed: Double? = 10.0, latitude: Double = 48.0, accuracy: Double = 5.0) =
        LocationSample(latitude, 17.0, accuracy, clock.now(), clock.elapsedNanos(), speedMetersPerSecond = speed)
}
