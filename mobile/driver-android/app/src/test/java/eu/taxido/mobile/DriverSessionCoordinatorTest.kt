package eu.taxido.mobile

import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.location.LocationClock
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.DriverRepository
import eu.taxido.mobile.feature.driver.DriverSessionCoordinator
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverSessionCoordinatorTest {
    private val fixture = DriverFixtures
    private val readinessPath = "/api/v1/drivers/me/readiness"
    private val offersPath = "/api/v1/drivers/me/offers"

    private class Clock(private val scheduler: TestCoroutineScheduler) : LocationClock {
        var offsetMillis = 0L
        override fun now() = DriverFixtures.time.plusMillis(scheduler.currentTime + offsetMillis)
        override fun elapsedNanos() = (scheduler.currentTime + offsetMillis) * 1_000_000L
    }

    @Test fun restoredConnectivityEndsTheReadBackoffOnceWithoutAddingHealthyOrRateLimitedReads() = runTest {
        val (repo, api) = fixture.repository()
        val coordinator = DriverSessionCoordinator(repo, Clock(testScheduler), backgroundScope)
        coordinator.foreground(Any(), true, null)
        runCurrent()
        fun reads() = api.calls.count { it.path == readinessPath }
        val healthy = reads()
        coordinator.connectivityRestored(); runCurrent()
        assertEquals("a healthy session gets no extra read", healthy, reads())

        api.readinessProfileFailure = Failure.NETWORK
        advanceTimeBy(80_000); runCurrent()
        assertNull(coordinator.authority())
        api.readinessProfileFailure = null
        val failing = reads()
        advanceTimeBy(3_000); runCurrent()
        assertEquals("still backing off", failing, reads())
        val restored = testScheduler.currentTime
        coordinator.connectivityRestored(); coordinator.connectivityRestored(); runCurrent()
        assertNotNull(coordinator.authority())
        assertEquals(failing + 1, reads())
        assertEquals("recovered without waiting out the backoff", restored, testScheduler.currentTime)

        api.readinessRetryAfterMillis = 30_000
        api.readinessProfileFailure = Failure.RATE_LIMITED
        advanceTimeBy(5_000); runCurrent()
        api.readinessProfileFailure = null
        val limited = reads()
        coordinator.connectivityRestored(); advanceTimeBy(10_000); runCurrent()
        assertEquals("Retry-After is not shortened", limited, reads())
    }

    @Test fun latePollCannotReopenAnOfferRevokedByTheDetailRead() = runTest {
        val (repository, api) = fixture.repository()
        val clock = Clock(testScheduler)
        val coordinator = DriverSessionCoordinator(
            DriverRepository(repository.auth, repository.identity, repository.epoch, clock::elapsedNanos),
            clock, backgroundScope, realtimeEnabled = false)
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var pages = 0
        api.responseFor = { call ->
            if (call.path == offersPath && ++pages == 2) {
                held.complete(Unit)
                release.await()
                fixture.page()
            } else null
        }
        coordinator.foreground(this, true, 0)
        runCurrent()
        assertTrue(coordinator.state.value.offers!!.items.single().actionable)
        advanceTimeBy(5000)
        runCurrent()
        held.await()
        api.status = "REVOKED"
        assertFalse(coordinator.offerDetail(fixture.offer).actionable)
        release.complete(Unit)
        runCurrent()
        assertTrue(coordinator.endedOffer(fixture.offer))
        assertTrue(coordinator.state.value.offers!!.items.none { it.actionable })
    }

    @Test fun cancellingOneWaiterDoesNotCancelSharedUiAndServiceRead() = runTest {
        val (repo, api) = fixture.repository()
        val coordinator = DriverSessionCoordinator(repo, Clock(testScheduler), backgroundScope)
        val ui = Any()
        val release = CompletableDeferred<Unit>()
        api.onRequest = { if (it.path == readinessPath) release.await() }
        coordinator.foreground(ui, true, 0)
        val cancelled = async { coordinator.refresh() }
        val remaining = async { coordinator.refresh() }
        runCurrent()
        coordinator.service(true)
        coordinator.foreground(ui, false, null)
        cancelled.cancel()
        release.complete(Unit)
        runCurrent()
        assertTrue(cancelled.isCancelled)
        assertSame(remaining.await(), coordinator.authority())
        assertEquals(1, api.calls.count { it.path == readinessPath })
        assertEquals(0, api.calls.count { it.path == offersPath })
    }

    @Test fun forcedReadStartsAfterAnOlderInFlightRead() = runTest {
        val (repo, api) = fixture.repository()
        val coordinator = DriverSessionCoordinator(repo, Clock(testScheduler), backgroundScope)
        val release = CompletableDeferred<Unit>()
        var attempts = 0
        api.onRequest = {
            if (it.path == readinessPath && ++attempts == 1) release.await()
            else api.profile = api.profile.replace("\"online\":true", "\"online\":false")
        }
        val first = async { coordinator.refresh() }
        runCurrent()
        val forced = async { coordinator.revalidate() }
        runCurrent()
        assertEquals(1, attempts)
        assertFalse(forced.isCompleted)
        release.complete(Unit)
        runCurrent()
        assertTrue(first.await().snapshot.profile.online)
        assertFalse(forced.await().snapshot.profile.online)
        assertEquals(2, attempts)
    }

    @Test fun commandPreflightRecoversWhenTheFirstReadinessConnectionCloses() = runTest {
        val (repo, api) = fixture.repository()
        val coordinator = DriverSessionCoordinator(repo, Clock(testScheduler), backgroundScope)
        var attempts = 0
        api.onRequest = {
            if (it.path == readinessPath && ++attempts == 1) throw AuthException(Failure.NETWORK)
        }

        assertSame(coordinator.revalidate(), coordinator.authority())
        assertEquals(2, attempts)
    }

    @Test fun commandPreflightDoesNotExtendTheReadinessBudgetForASecondAttempt() = runTest {
        val (repo, api) = fixture.repository()
        val coordinator = DriverSessionCoordinator(repo, Clock(testScheduler), backgroundScope)
        var attempts = 0
        api.onRequest = {
            if (it.path == readinessPath) {
                attempts++
                delay(4_500)
                if (attempts == 1) throw AuthException(Failure.NETWORK)
            }
        }

        val failure = runCatching { coordinator.revalidate() }.exceptionOrNull() as AuthException
        assertEquals(Failure.NETWORK, failure.failure)
        assertEquals(2, attempts)
        assertEquals(8_000L, testScheduler.currentTime)
        assertNull(coordinator.authority())
    }

    @Test fun mutationsPauseScheduledReadsAndRecoveryStartsWithAFreshBackoff() = runTest {
        val (repo, api) = fixture.repository()
        val coordinator = DriverSessionCoordinator(repo, Clock(testScheduler), backgroundScope)
        val ui = Any()
        coordinator.foreground(ui, true, 0)
        coordinator.service(true)
        runCurrent()
        assertNotNull(coordinator.gpsAuthority())
        api.readinessProfileFailure = Failure.UNAVAILABLE
        advanceTimeBy(5_000)
        runCurrent()
        coordinator.beginMutation(ui)
        api.readinessProfileFailure = null
        assertNotNull(coordinator.revalidate())
        assertNull(coordinator.gpsAuthority())
        val replacement = Any()
        coordinator.foreground(replacement, true, 0)
        val conflict = runCatching { coordinator.beginMutation(replacement) }.exceptionOrNull() as AuthException
        assertEquals(Failure.CONFLICT, conflict.failure)
        coordinator.endMutation(replacement)
        assertNull(coordinator.gpsAuthority())
        api.calls.clear()
        api.readinessProfileFailure = Failure.UNAVAILABLE
        coordinator.invalidate() // Local receipt cannot launch a scheduled GET during command recovery.
        advanceTimeBy(20_000)
        runCurrent()
        assertTrue(api.calls.isEmpty())

        coordinator.endMutation(ui)
        runCurrent()
        assertEquals(1, api.calls.count { it.path == readinessPath })
        api.readinessProfileFailure = null
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(2, api.calls.count { it.path == readinessPath })
        assertNotNull(coordinator.gpsAuthority())
    }

    @Test fun equivalentNewerReadKeepsAnUnexpiredCommandProofButInvalidationRevokesIt() = runTest {
        val (repo, _) = fixture.repository()
        val coordinator = DriverSessionCoordinator(repo, Clock(testScheduler), backgroundScope)
        val forced = coordinator.revalidate()
        advanceTimeBy(5_000)
        assertNotSame(forced, coordinator.refresh())
        coordinator.requireAuthority(forced)
        coordinator.invalidate()
        assertEquals(Failure.STALE, (runCatching { coordinator.requireAuthority(forced) }.exceptionOrNull() as AuthException).failure)
    }

    @Test fun equivalentRecoveryFencesOlderConflictingObservationWithoutRefreshingLease() = runTest {
        val (repo, api) = fixture.repository()
        api.hasActive = true
        api.activeBody = RideFixtures.ride(booking = RideFixtures.nextBooking)
        val coordinator = DriverSessionCoordinator(repo, Clock(testScheduler), backgroundScope)
        val owner = Any()
        coordinator.foreground(owner, true, null)
        runCurrent()
        val proof = requireNotNull(coordinator.authority())
        val older = coordinator.beginRideObservation(owner)
        val newer = coordinator.beginRideObservation(owner)
        coordinator.projectRideObservation(owner, fixture.driver, proof.snapshot.ride, newer)
        assertSame(proof, coordinator.authority())
        coordinator.projectRideObservation(owner, fixture.driver, null, older)
        assertEquals(RideFixtures.nextBooking, coordinator.state.value.display?.ride?.bookingId)
        assertNull(coordinator.authority())
        assertNull(coordinator.gpsAuthority())
        assertFalse(api.calls.any { it.method == "POST" })
    }

    @Test fun oldCredentialObservationCannotRevokeNewCredentialProof() = runTest {
        val (repo, api) = fixture.repository()
        api.hasActive = true
        val coordinator = DriverSessionCoordinator(repo, Clock(testScheduler), backgroundScope)
        val owner = Any()
        coordinator.foreground(owner, true, null)
        runCurrent()
        val before = requireNotNull(coordinator.authority())
        val old = coordinator.beginRideObservation(owner)
        var unauthorized = false
        api.onRequest = {
            if (it.path.endsWith("/drivers/me") && !unauthorized) {
                unauthorized = true
                throw AuthException(Failure.UNAUTHORIZED)
            }
        }
        assertEquals(fixture.driver, repo.profile()?.driverId)
        runCurrent()
        val after = coordinator.refresh()
        assertTrue(after.credentialRevision > before.credentialRevision)
        assertEquals(repo.epoch, repo.auth.state.value.epoch)
        coordinator.projectRideObservation(owner, fixture.driver, null, old)
        assertEquals(fixture.booking, coordinator.state.value.display?.ride?.bookingId)
        assertSame(after, coordinator.gpsAuthority())
        assertFalse(api.calls.any { it.method == "POST" })
    }

    @Test fun oldRecoveryCannotReplaceNewDriverOrVehicleWithSameBooking() = runTest {
        for (changeDriver in listOf(true, false)) {
            val (repo, api) = fixture.repository()
            api.hasActive = true
            api.activeBody = RideFixtures.ride()
            val coordinator = DriverSessionCoordinator(repo, Clock(testScheduler), backgroundScope)
            val owner = Any()
            coordinator.foreground(owner, true, null)
            runCurrent()
            val original = requireNotNull(coordinator.authority()?.snapshot?.ride)
            val old = coordinator.beginRideObservation(owner)
            val changedId = if (changeDriver) fixture.driver else fixture.vehicle
            api.activeBody = api.activeBody.replace(changedId.toString(), RideFixtures.nextBooking.toString())
            if (changeDriver) api.profile = api.profile.replace(changedId.toString(), RideFixtures.nextBooking.toString())
            val newProof = coordinator.refresh()
            assertNotEquals(original, newProof.snapshot.ride)
            coordinator.projectRideObservation(owner, fixture.driver, original, old)
            assertEquals(newProof.snapshot.ride, coordinator.state.value.display?.ride)
            if (changeDriver) assertSame(newProof, coordinator.gpsAuthority())
            else assertNull(coordinator.gpsAuthority())
            assertFalse(api.calls.any { it.method == "POST" })
            coordinator.close()
        }
    }

    @Test fun slowResponseUsesReadStartAndInvalidationCannotExtendLease() = runTest {
        val (repo, api) = fixture.repository()
        val clock = Clock(testScheduler)
        val coordinator = DriverSessionCoordinator(repo, clock, backgroundScope)
        api.onRequest = { if (it.path == readinessPath) delay(7_500) }
        val manual = async { coordinator.refresh() }
        advanceTimeBy(7_500)
        runCurrent()
        assertSame(manual.await(), coordinator.authority())
        advanceTimeBy(7_499)
        assertNotNull(coordinator.authority())
        advanceTimeBy(1)
        assertNull(coordinator.authority())
        assertNotNull(coordinator.state.value.display)
        coordinator.invalidate()
        assertNull(coordinator.authority())
        assertEquals(1, api.calls.count { it.path == readinessPath })
        api.onRequest = { clock.offsetMillis += 15_000 }
        val late = async { runCatching { coordinator.refresh() } }
        runCurrent()
        assertEquals(Failure.STALE, (late.await().exceptionOrNull() as AuthException).failure)
        assertNull(coordinator.authority())
    }

    @Test fun scheduledRenewalReservesFiveSecondsEvenWhenResponsesTakeFour() = runTest {
        val (repo, api) = fixture.repository()
        val coordinator = DriverSessionCoordinator(repo, Clock(testScheduler), backgroundScope, realtimeEnabled = false,
            polling = eu.taxido.mobile.feature.driver.OfferPollingPolicy(10_000))
        val starts = mutableListOf<Long>()
        api.onRequest = {
            if (it.path == readinessPath) {
                starts += currentTime
                delay(4_000)
            }
        }
        coordinator.service(true)
        advanceTimeBy(4_000)
        runCurrent()
        val first = requireNotNull(coordinator.gpsAuthority())
        advanceTimeBy(9_999)
        runCurrent()
        assertSame(first, coordinator.gpsAuthority())
        advanceTimeBy(1)
        runCurrent()
        assertNotSame(first, requireNotNull(coordinator.gpsAuthority()))
        assertEquals(listOf(0L, 10_000L), starts)
        advanceTimeBy(1_000)
        runCurrent()
        assertNotNull(coordinator.gpsAuthority())
    }

    @Test fun timeoutAndRetryAfterCannotBeBypassedByRefreshSignals() = runTest {
        val (repo, api) = fixture.repository()
        val coordinator = DriverSessionCoordinator(repo, Clock(testScheduler), backgroundScope, realtimeEnabled = false,
            polling = eu.taxido.mobile.feature.driver.OfferPollingPolicy(10_000))
        val starts = mutableListOf<Long>()
        var concurrent = 0
        var maximum = 0
        api.onRequest = {
            if (it.path == readinessPath) {
                starts += currentTime
                maximum = maxOf(maximum, ++concurrent)
                try {
                    when (starts.size) {
                        2 -> awaitCancellation()
                        3 -> throw AuthException(Failure.RATE_LIMITED, retryAfterMillis = 45_000)
                    }
                } finally { concurrent-- }
            }
        }
        coordinator.service(true)
        runCurrent()
        advanceTimeBy(15_000)
        runCurrent()
        assertNull(coordinator.gpsAuthority())
        assertEquals(listOf(0L, 10_000L), starts)
        coordinator.requestRefresh()
        advanceTimeBy(23_000)
        runCurrent()
        assertEquals(listOf(0L, 10_000L, 38_000L), starts)
        repeat(4) {
            coordinator.requestRefresh()
            assertEquals(Failure.RATE_LIMITED, failRead(coordinator))
            advanceTimeBy(10_000)
            runCurrent()
        }
        assertNull(coordinator.gpsAuthority())
        assertEquals(3, starts.size)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf(0L, 10_000L, 38_000L, 83_000L), starts)
        assertEquals(1, maximum)
        assertNotNull(coordinator.gpsAuthority())
    }

    @Test fun logoutAndAccountSwitchFenceNonCooperativeResponse() = runTest {
        val (repo, api) = fixture.repository()
        val clock = Clock(testScheduler)
        val coordinator = DriverSessionCoordinator(repo, clock, backgroundScope)
        val release = CompletableDeferred<Unit>()
        api.onRequest = { if (it.path == readinessPath) withContext(NonCancellable) { release.await() } }
        val old = async { coordinator.refresh() }
        runCurrent()
        repo.auth.logout()
        val account = UUID.randomUUID()
        api.identity = api.identity.copy(accountId = account)
        api.profile = api.profile.replace(fixture.account.toString(), account.toString())
        repo.auth.login("next@example.test", "synthetic")
        val nextRepository = DriverRepository(repo.auth, api.identity, repo.auth.state.value.epoch)
        val next = DriverSessionCoordinator(nextRepository, clock, backgroundScope)
        api.onRequest = null
        assertEquals(account, next.refresh().snapshot.profile.accountId)
        release.complete(Unit)
        runCurrent()
        assertTrue(old.isCancelled)
        assertNull(coordinator.state.value.display)
        assertNull(coordinator.authority())
        assertEquals(account, next.authority()?.snapshot?.profile?.accountId)
    }

    @Test fun absenceTransportDeniedAndRevokedSessionAreDistinct() = runTest {
        val (repo, api) = fixture.repository()
        val coordinator = DriverSessionCoordinator(repo, Clock(testScheduler), backgroundScope)
        api.readinessVehicle = "null"
        val first = coordinator.refresh()
        assertNull(first.snapshot.vehicle)
        assertNull(first.snapshot.ride)
        api.readinessProfileFailure = Failure.NETWORK
        assertEquals(Failure.NETWORK, failRead(coordinator))
        assertEquals(first.snapshot, coordinator.state.value.display)
        assertNull(coordinator.authority())
        api.readinessProfileFailure = Failure.NOT_FOUND
        assertEquals(Failure.NOT_FOUND, failRead(coordinator))
        assertNull(coordinator.state.value.display)
        api.readinessProfileFailure = Failure.FORBIDDEN
        assertEquals(Failure.FORBIDDEN, failRead(coordinator))
        assertNull(coordinator.authority())
        api.readinessProfileFailure = Failure.UNAUTHORIZED
        assertEquals(Failure.UNAUTHORIZED, failRead(coordinator))
        runCurrent()
        assertEquals(SessionStatus.SESSION_EXPIRED, repo.auth.state.value.status)
        assertNull(coordinator.state.value.display)
        assertNull(coordinator.authority())
    }

    @Test fun restoredProcessStartsWithoutAuthorityAndCanRecoverOfflineRide() = runTest {
        val api = DriverFixtures.Api()
        val disk = DriverFixtures.RefreshStore()
        AuthRepository(api, disk).login("synthetic@example.test", "synthetic")
        val restored = AuthRepository(api, disk)
        restored.bootstrap()
        api.profile = api.profile.replace("\"online\":true", "\"online\":false")
        api.hasActive = true
        val coordinator = DriverSessionCoordinator(DriverRepository(restored, api.identity, restored.state.value.epoch),
            Clock(testScheduler), backgroundScope)
        assertNull(coordinator.authority())
        coordinator.foreground(Any(), true, 0)
        runCurrent()
        assertEquals(fixture.booking, coordinator.authority()?.snapshot?.ride?.bookingId)
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(4, api.calls.count { it.path == readinessPath })
        assertEquals(0, api.calls.count { it.path == offersPath })
    }

    private suspend fun failRead(coordinator: DriverSessionCoordinator): Failure =
        (runCatching { coordinator.refresh() }.exceptionOrNull() as AuthException).failure
}
