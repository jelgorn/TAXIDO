package eu.taxido.mobile

import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.feature.driver.DriverJson
import eu.taxido.mobile.feature.driver.OfferPollingPolicy
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverLocationTest {
    private val f = DriverFixtures
    class Clock : LocationClock {
        var time = DriverFixtures.time; var elapsed = 100_000_000_000L
        override fun now() = time
        override fun elapsedNanos() = elapsed
    }
    private fun sample(lat: Double = 48.0, lon: Double = 17.0, accuracy: Double = 15.0, time: Instant = f.time, elapsed: Long = 100_000_000_000L) =
        LocationSample(lat, lon, accuracy, time, elapsed)
    @Test fun validationPrecisionAgeClockDriftFiniteAndOrdering() {
        val v = LocationValidation(); val c = Clock()
        assertNull(v.validate(sample(), c.time, c.elapsed))
        assertEquals(LocationStatus.INACCURATE, v.validate(sample(accuracy = 101.0), c.time, c.elapsed))
        for (s in listOf(sample(lat = Double.NaN), sample(lon = 181.0), sample(accuracy = 0.0), sample(accuracy = Double.POSITIVE_INFINITY)))
            assertEquals(LocationStatus.INVALID, v.validate(s, c.time, c.elapsed))
        assertEquals(LocationStatus.STALE, v.validate(sample(time = f.time.minusSeconds(20), elapsed = c.elapsed - 20_000_000_000L), c.time, c.elapsed))
        assertEquals(LocationStatus.INVALID, v.validate(sample(time = f.time.minusSeconds(5)), c.time, c.elapsed))
        assertEquals(LocationStatus.STALE, v.validate(sample(elapsed = c.elapsed + 1), c.time, c.elapsed))
        v.attempted(sample(), c.elapsed)
        assertEquals(LocationStatus.STALE, v.validate(sample(), c.time, c.elapsed))
        assertEquals(LocationStatus.STALE, v.validate(sample(time = f.time.minusMillis(1)), c.time, c.elapsed))
        assertFalse(sample().toString().contains("48.0"))
    }
    @Test fun throttleIsMeasuredBetweenAttemptsIncludingFailedUploads() {
        val v = LocationValidation(); val s = sample()
        assertTrue(v.canAttempt(100_000_000_000L)); v.attempted(s, 100_000_000_000L)
        assertFalse(v.canAttempt(104_999_999_999L)); assertTrue(v.canAttempt(105_000_000_000L))
    }
    @Test fun staleDispatchRecoveryUsesOneOwnerAndRequiresANewConfirmedFix() = runTest {
        val (repo, api) = f.repository()
        val clock = Clock()
        val events = MutableSharedFlow<LocationEvent>()
        var currentCollectors = 0
        var starts = 0
        val source = object : ForegroundLocationSource {
            override fun events() = flow {
                assertEquals(0, currentCollectors++)
                starts++
                try { emitAll(events) } finally { currentCollectors-- }
            }
        }
        val owner = DriverLocationOwner(source, clock, repo, backgroundScope)
        owner.configure(true, f.driver, true, false)
        owner.consent(true)
        runCurrent()
        events.emit(LocationEvent.Sample(sample()))
        runCurrent()
        assertTrue(owner.recoverDispatchFix(6000))
        assertEquals(1, starts)
        clock.elapsed += 31_000_000_000L
        clock.time = clock.time.plusSeconds(31)
        advanceTimeBy(1001)
        assertFalse(owner.hasFreshDispatchFix())
        val pending = async { owner.recoverDispatchFix(6000) }
        runCurrent()
        assertEquals(2, starts)
        events.emit(LocationEvent.Sample(sample()))
        runCurrent()
        assertEquals(1, api.calls.count { it.method == "PUT" })
        assertFalse(pending.isCompleted)
        clock.elapsed += 1_000_000L
        clock.time = clock.time.plusMillis(1)
        events.emit(LocationEvent.Sample(sample(time = clock.time, elapsed = clock.elapsed)))
        runCurrent()
        assertTrue(pending.await())
        assertEquals(2, api.calls.count { it.method == "PUT" })
        assertTrue(api.calls.none { it.method == "POST" })
        owner.close()
        runCurrent()
        assertEquals(0, currentCollectors)
    }

    @Test fun dispatchRecoveryIsBoundedByOfferExpiryAndCannotStartAfterPermissionIsDenied() = runTest {
        val (repo, api) = f.repository()
        val clock = Clock()
        var starts = 0
        val owner = DriverLocationOwner(object : ForegroundLocationSource {
            override fun events() = flow<LocationEvent> { starts++; awaitCancellation() }
        }, clock, repo, backgroundScope)
        owner.configure(true, f.driver, true, false)
        owner.consent(true)
        runCurrent()
        val offer = DriverJson.offer(f.offer(expires = clock.time.plusSeconds(2)), f.offer)
        val pending = async { owner.recoverDispatchFix(offer.remaining(clock.now(), clock.elapsedNanos()).toMillis()) }
        advanceTimeBy(2000)
        clock.elapsed += 2_000_000_000L
        clock.time = clock.time.plusSeconds(2)
        runCurrent()
        assertFalse(pending.await())
        assertFalse(offer.canRespond(clock.now(), clock.elapsedNanos()))
        assertEquals(1, starts)
        owner.configure(true, f.driver, false, false)
        runCurrent()
        assertFalse(owner.recoverDispatchFix(6000))
        assertEquals(1, starts)
        assertTrue(api.calls.none { it.method == "PUT" || it.method == "POST" })
    }
    @Test fun consentForegroundReadinessAndCloseControlSingleSource() = runTest {
        val (repo, api) = f.repository(); val c = Clock(); val events = MutableSharedFlow<LocationEvent>(extraBufferCapacity = 10)
        var starts = 0; var stops = 0
        val source = object : ForegroundLocationSource { override fun events() = flow { starts++; try { emitAll(events) } finally { stops++ } } }
        val owner = DriverLocationOwner(source, c, repo, backgroundScope)
        owner.configure(true, f.driver, true, false); runCurrent(); assertEquals(0, starts)
        owner.consent(true); runCurrent(); assertEquals(1, starts)
        events.emit(LocationEvent.Sample(sample())); runCurrent()
        assertEquals(LocationStatus.CONFIRMED, owner.state.value.status)
        assertEquals(1, api.calls.count { it.method == "PUT" })
        owner.configure(false, f.driver, true, false); runCurrent(); assertEquals(1, stops)
        owner.configure(true, f.driver, true, false); runCurrent(); assertEquals(2, starts)
        events.emit(LocationEvent.Sample(sample())); runCurrent(); assertEquals(1, api.calls.count { it.method == "PUT" })
        owner.configure(true, null, true, false); runCurrent(); assertEquals(2, stops)
        owner.close(); assertFalse(owner.state.value.consent)
        val restarted = DriverLocationOwner(source, c, repo, backgroundScope)
        assertFalse(restarted.state.value.consent); restarted.close()
    }
    @Test fun permissionRevokeCancelsInFlightUploadAndDetachesSource() = runTest {
        val (repo, api) = f.repository(); val c = Clock(); val events = MutableSharedFlow<LocationEvent>(extraBufferCapacity = 10)
        var detached = false; val source = object : ForegroundLocationSource {
            override fun events() = flow { try { emitAll(events) } finally { detached = true } }
        }
        api.onMutation = { awaitCancellation() }
        val owner = DriverLocationOwner(source, c, repo, backgroundScope)
        owner.configure(true, f.driver, true, false); owner.consent(true); runCurrent()
        events.emit(LocationEvent.Sample(sample())); runCurrent(); assertEquals(LocationStatus.UPLOADING, owner.state.value.status)
        events.emit(LocationEvent.Status(LocationStatus.DENIED)); runCurrent()
        assertEquals(LocationStatus.DENIED, owner.state.value.status); assertTrue(detached)
        assertNull(owner.state.value.receipt); owner.close()
    }
    @Test fun uiOnlyOwnerDoesNotResumeAfterUnauthorizedEvenWhenCredentialsRotated() = runTest {
        val (repo, api) = f.repository(); val c = Clock(); val events = MutableSharedFlow<LocationEvent>()
        var detached = false
        val owner = DriverLocationOwner(object : ForegroundLocationSource {
            override fun events() = flow { try { emitAll(events) } finally { detached = true } }
        }, c, repo, backgroundScope)
        owner.configure(true, f.driver, true, false); owner.consent(true); runCurrent()
        val revision = repo.auth.state.value.revision; api.mutateFailure = eu.taxido.mobile.core.network.Failure.UNAUTHORIZED
        events.emit(LocationEvent.Sample(sample())); runCurrent()
        assertTrue(repo.auth.state.value.revision > revision)
        assertEquals(eu.taxido.mobile.core.auth.SessionStatus.AUTHENTICATED, repo.auth.state.value.status)
        assertEquals(LocationStatus.REJECTED, owner.state.value.status); assertTrue(detached)
        assertFalse(owner.state.value.consent); assertNull(owner.state.value.receipt)
        api.mutateFailure = null; c.time = c.time.plusSeconds(10); c.elapsed += 10_000_000_000L
        events.emit(LocationEvent.Sample(sample(time = c.time, elapsed = c.elapsed))); runCurrent()
        assertEquals(1, api.calls.count { it.method == "PUT" }); owner.close()
    }
    @Test fun approximatePermissionAndDisabledProviderDoNotInventFix() = runTest {
        val (repo, api) = f.repository(); val events = MutableSharedFlow<LocationEvent>(extraBufferCapacity = 10)
        val owner = DriverLocationOwner(object : ForegroundLocationSource { override fun events() = events }, Clock(), repo, backgroundScope)
        owner.configure(true, f.driver, false, false); owner.consent(true)
        assertEquals(LocationStatus.WAITING_PERMISSION, owner.state.value.status)
        owner.configure(true, f.driver, false, false); assertEquals(LocationStatus.DENIED, owner.state.value.status)
        owner.configure(true, f.driver, true, true); runCurrent(); assertTrue(owner.state.value.approximate)
        events.emit(LocationEvent.Sample(sample(accuracy = 5.0))); runCurrent()
        assertEquals(LocationStatus.DENIED, owner.state.value.status); assertTrue(api.calls.isEmpty())
        owner.configure(true, f.driver, true, false); runCurrent()
        events.emit(LocationEvent.Status(LocationStatus.DISABLED)); runCurrent()
        assertEquals(LocationStatus.DISABLED, owner.state.value.status)
        events.emit(LocationEvent.Sample(sample(accuracy = 500.0))); runCurrent()
        assertEquals(LocationStatus.INACCURATE, owner.state.value.status); assertTrue(api.calls.isEmpty()); owner.close()
    }
    @Test fun receiptExpiresUsingMonotonicTimeAndCannotPromiseMatching() = runTest {
        val (repo, _) = f.repository(); val c = Clock(); val events = MutableSharedFlow<LocationEvent>()
        val owner = DriverLocationOwner(object : ForegroundLocationSource { override fun events() = events }, c, repo, backgroundScope)
        owner.configure(true, f.driver, true, false); owner.consent(true); runCurrent()
        events.emit(LocationEvent.Sample(sample())); runCurrent(); assertEquals(LocationStatus.CONFIRMED, owner.state.value.status)
        c.elapsed += 30_000_000_000L; advanceTimeBy(1000); runCurrent()
        assertEquals(LocationStatus.STALE, owner.state.value.status); assertNull(owner.state.value.receipt); owner.close()
    }
    @Test fun dispatchReceiptSurvivesTemporaryFixAndUploadFailuresButNotPermissionLoss() = runTest {
        val (repo, api) = f.repository()
        val clock = Clock()
        val events = MutableSharedFlow<LocationEvent>()
        val owner = DriverLocationOwner(object : ForegroundLocationSource { override fun events() = events },
            clock, repo, backgroundScope, adaptiveGpsEnabled = true)
        owner.configure(true, f.driver, true, false); owner.consent(true); runCurrent()
        events.emit(LocationEvent.Sample(sample())); runCurrent()
        val confirmed = owner.state.value.receipt
        assertNotNull(confirmed)
        clock.time = clock.time.plusSeconds(10); clock.elapsed += 10_000_000_000L
        events.emit(LocationEvent.Status(LocationStatus.UNAVAILABLE)); runCurrent()
        assertEquals(confirmed, owner.state.value.receipt)
        api.mutateFailure = eu.taxido.mobile.core.network.Failure.RATE_LIMITED
        events.emit(LocationEvent.Sample(sample(time = clock.time, elapsed = clock.elapsed))); runCurrent()
        assertEquals(2, api.calls.count { it.method == "PUT" })
        assertEquals(confirmed, owner.state.value.receipt)
        assertTrue(owner.hasFreshDispatchFix())
        owner.configure(true, f.driver, false, false); runCurrent()
        assertFalse(owner.hasFreshDispatchFix())
        assertNull(owner.state.value.receipt)
        owner.close()
    }
    @Test fun boundedPollingBackoffResetsAndFitsTwentySecondResponseWindow() {
        val p = OfferPollingPolicy()
        assertEquals(listOf(5000L, 10000L, 20000L, 40000L, 60000L, 60000L), (0..5).map(p::delayMillis))
        assertEquals(5000L, p.delayMillis(0))
        assertTrue(p.intervalMillis < 20000)
        try { OfferPollingPolicy(0); fail() } catch (_: IllegalArgumentException) { }
    }
    @Test fun diagnosticsSeparateRejectedSamplesAndServerReceiptsWithoutCoordinatesOrRetimestamping() = runTest {
        val (repo, api) = f.repository(); val c = Clock(); val events = MutableSharedFlow<LocationEvent>()
        val trace = mutableListOf<String>()
        val owner = DriverLocationOwner(object : ForegroundLocationSource { override fun events() = events },
            c, repo, backgroundScope, trace = { trace += it })
        owner.configure(true, f.driver, true, false); owner.consent(true); runCurrent()
        events.emit(LocationEvent.Sample(sample(accuracy = 101.0))); runCurrent()
        assertTrue(api.calls.isEmpty()); assertTrue(trace.any { it.contains("reason=INACCURATE") })
        events.emit(LocationEvent.Sample(sample())); runCurrent()
        assertEquals(1, api.calls.count { it.method == "PUT" })
        assertTrue(api.calls.single().body!!.contains("\"observedAt\":\"${f.time}\""))
        assertTrue(trace.any { it.startsWith("event=PUT_START ") })
        assertTrue(trace.any { it.startsWith("event=PUT_OK ") && it.contains("receivedAt=${f.time}") })
        events.emit(LocationEvent.Sample(sample())); runCurrent()
        assertTrue(trace.any { it.contains("reason=STALE") }); assertEquals(1, api.calls.size)
        assertTrue(trace.none { it.contains("latitude") || it.contains("longitude") || it.contains(f.driver.toString()) || it.contains("Bearer") })
        owner.close()
    }
}
