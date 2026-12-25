package eu.taxido.mobile

import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.DriverRepository
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.ride.ArrivalMode
import eu.taxido.mobile.feature.ride.RideStatus
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ActiveRideCommandsTest {
    private val f = DriverFixtures; private val r = RideFixtures
    private suspend fun repository(status: String = "ASSIGNED"): Pair<DriverRepository, DriverFixtures.Api> = f.repository().also {
        it.second.hasActive = true; it.second.activeBody = r.ride(status)
    }
    @Test fun networkReadRetriesOnceWhileWritesAndChangedSessionsCannotReplay() = runTest {
        val (repo, api) = repository("IN_PROGRESS"); var reads = 0
        api.onRequest = { if (it.method == "GET" && ++reads == 1) throw AuthException(Failure.NETWORK) }
        assertNotNull(repo.ride(f.driver)); assertEquals(2, reads)
        api.mutateFailure = Failure.NETWORK
        try { repo.complete(r.intent()); fail() } catch (e: AuthException) { assertEquals(Failure.NETWORK, e.failure) }
        assertEquals(1, api.calls.count { it.method == "POST" })
        val (changed, other) = repository()
        other.onRequest = { changed.auth.logout(); throw AuthException(Failure.NETWORK) }
        try { changed.ride(f.driver); fail() } catch (e: AuthException) { assertEquals(Failure.STALE, e.failure) }
        assertEquals(1, other.calls.size)
    }
    @Test fun allCommandsPersistOriginalIntentBeforeEmptyPostAndValidateReceipt() = runTest {
        for ((operation, status) in listOf(DriverOperation.ARRIVE to "ASSIGNED", DriverOperation.START to "ARRIVED", DriverOperation.COMPLETE to "IN_PROGRESS")) {
            val (repo, api) = repository(status); val store = DriverFixtures.Store(); val intent = r.intent(operation)
            api.lifecycleBody = when (operation) { DriverOperation.ARRIVE -> r.ride("ARRIVED"); DriverOperation.START -> r.ride("IN_PROGRESS"); else -> r.completion() }
            api.onMutation = { assertEquals(intent, store.value) }
            val result = DriverCommands(store).execute(repo, intent)
            val post = api.calls.single { it.method == "POST" }
            assertEquals("/api/v1/drivers/me/bookings/${f.booking}/${operation.name.lowercase()}", post.path)
            assertNull(post.body); assertNull(result.pending); assertNull(store.value)
            if (operation == DriverOperation.COMPLETE) assertEquals(f.booking, result.completion!!.bookingId)
            else assertNotNull(result.ride)
        }
    }
    @Test fun arriveAndStartLostResponsesOnlyReadCurrentServerStateWithoutPostReplay() = runTest {
        for ((operation, before, after) in listOf(Triple(DriverOperation.ARRIVE, "ASSIGNED", "ARRIVED"), Triple(DriverOperation.START, "ARRIVED", "IN_PROGRESS"))) {
            val (repo, api) = repository(before); val store = DriverFixtures.Store()
            api.onMutation = { api.activeBody = r.ride(after) }; api.mutateFailure = Failure.NETWORK
            val result = DriverCommands(store).execute(repo, r.intent(operation))
            assertEquals(RideStatus.valueOf(after), result.ride!!.status); assertNull(result.completion); assertNull(store.value)
            assertEquals(1, api.calls.count { it.method == "POST" })
        }
    }
    @Test fun arriveAtLaterPhaseIsResolvedByReadWithoutInvalidReplay() = runTest {
        val (repo, api) = repository("IN_PROGRESS"); val store = DriverFixtures.Store().apply { value = r.intent(DriverOperation.ARRIVE) }
        val result = DriverCommands(store).execute(repo, store.value!!, retryOriginal = true)
        assertNull(result.pending); assertEquals(RideStatus.IN_PROGRESS, result.ride!!.status)
        assertTrue(api.calls.all { it.method == "GET" })
    }

    @Test fun lostManualArrivalResponseVerifiesTheCommittedRideWithoutAnotherPost() = runTest {
        val (repo, api) = repository()
        val intent = r.intent(DriverOperation.ARRIVE).copy(arrivalMode = ArrivalMode.MANUAL)
        val store = DriverFixtures.Store()
        api.onMutation = {
            assertEquals(intent, store.load())
            api.activeBody = r.ride("ARRIVED")
        }
        api.mutateFailure = Failure.NETWORK
        val result = DriverCommands(store).execute(repo, intent)
        assertEquals(RideStatus.ARRIVED, result.ride!!.status)
        assertNull(result.pending)
        assertNull(store.load())
        assertEquals("""{"mode":"MANUAL"}""", api.calls.single { it.method == "POST" }.body)
    }
    @Test fun lostArrivalAndStartResolveFromOriginalTerminalRideWhileRideBRemainsActive() = runTest {
        for ((operation, before) in listOf(DriverOperation.ARRIVE to "ASSIGNED", DriverOperation.START to "ARRIVED")) {
            for (confirmed in listOf(true, false)) {
                val (repo, api) = repository(before)
                val intent = r.intent(operation)
                val store = DriverFixtures.Store()
                api.onMutation = { assertEquals(intent, store.value) }
                api.mutateFailure = Failure.NETWORK
                api.onRequest = { if (it.path.endsWith("/arrival-start-status")) throw AuthException(Failure.NOT_FOUND) }
                assertEquals(intent, DriverCommands(store).execute(repo, intent).pending)
                assertEquals(intent, store.value)
                api.activeBody = r.ride("IN_PROGRESS", r.nextBooking)
                api.onRequest = null
                api.lifecycleBody = terminalArrivalStartBody(
                    arrival = confirmed || operation == DriverOperation.START, start = confirmed && operation == DriverOperation.START)
                val restored = DriverCommands(store).restore(repo)
                assertEquals(if (confirmed) DecisionOutcome.CONFIRMED_COMMITTED else DecisionOutcome.TERMINAL_WITHOUT_PROOF,
                    restored.decisionOutcome)
                assertEquals(intent, restored.recoveredRideCommand)
                assertEquals(f.booking, restored.terminalBookingId)
                assertEquals(r.nextBooking, restored.ride?.bookingId)
                assertNull(restored.rideReceipt)
                assertNull(store.value)
                assertEquals(1, api.calls.count { it.method == "POST" })
                assertTrue(api.calls.filter { it.path.endsWith("/arrival-start-status") }
                    .all { it.method == "GET" && it.path.contains("/${f.booking}/") })
            }
        }
    }
    @Test fun mismatchedTerminalEvidenceOrAnOpaqueNotFoundCannotResolveTheOriginalRide() = runTest {
        val (repo, api) = repository("IN_PROGRESS")
        val intent = r.intent(DriverOperation.START)
        val store = DriverFixtures.Store().apply { value = intent }
        val commands = DriverCommands(store)
        api.activeBody = r.ride("IN_PROGRESS", r.nextBooking)
        val valid = terminalArrivalStartBody(arrival = true, start = true)
        for (invalid in listOf(valid.replace(f.booking.toString(), r.nextBooking.toString()),
            valid.replace(f.driver.toString(), f.account.toString()), valid.replace(f.vehicle.toString(), f.account.toString()),
            terminalArrivalStartBody(arrival = false, start = true))) {
            api.lifecycleBody = invalid
            assertEquals(DecisionOutcome.INCONSISTENT, commands.restore(repo).decisionOutcome)
            assertEquals(intent, store.value)
        }
        for (failure in listOf(Failure.NOT_FOUND, Failure.FORBIDDEN, Failure.UNAVAILABLE)) {
            api.onRequest = { if (it.path.endsWith("/arrival-start-status")) throw AuthException(failure) }
            assertEquals(DecisionOutcome.UNKNOWN, commands.restore(repo).decisionOutcome)
            assertEquals(intent, store.value)
        }
        assertTrue(api.calls.all { it.method == "GET" })
    }
    @Test fun refreshedCredentialsFenceThePreviousRecoveryRead() = runTest {
        val (repo, api) = repository()
        val intent = r.intent(DriverOperation.START)
        val store = DriverFixtures.Store().apply { value = intent }
        val commands = DriverCommands(store)
        api.activeBody = r.ride(booking = r.nextBooking)
        api.lifecycleBody = terminalArrivalStartBody(arrival = true, start = true)
        var unauthorized = true
        api.onRequest = {
            if (unauthorized && it.path.endsWith("/arrival-start-status")) {
                unauthorized = false
                throw AuthException(Failure.UNAUTHORIZED)
            }
        }
        val revision = repo.auth.state.value.revision
        assertEquals(Failure.STALE, commands.restore(repo).failure)
        assertTrue(repo.auth.state.value.revision > revision)
        assertEquals(intent, store.value)
        assertEquals(DecisionOutcome.CONFIRMED_COMMITTED, commands.restore(repo).decisionOutcome)
        assertNull(store.value)
        assertTrue(api.calls.all { it.method == "GET" })
    }

    private fun terminalArrivalStartBody(arrival: Boolean, start: Boolean) =
        """{"bookingId":"${f.booking}","driverId":"${f.driver}","vehicleId":"${f.vehicle}","status":"ABORTED","arrivalConfirmed":$arrival,"startConfirmed":$start}"""
    @Test fun completeLossWith404OrNewBookingNeverConfirmsCompletion() = runTest {
        for (hasB in listOf(false, true)) {
            val (repo, api) = repository("IN_PROGRESS"); val store = DriverFixtures.Store()
            api.onMutation = { api.hasActive = hasB; api.activeBody = r.ride(booking = r.nextBooking) }; api.mutateFailure = Failure.NETWORK
            val result = DriverCommands(store).execute(repo, r.intent())
            assertEquals(r.intent(), result.pending); assertEquals(r.intent(), store.value); assertNull(result.completion)
            assertEquals(1, api.calls.count { it.method == "POST" })
        }
    }
    @Test fun abortPersistsReasonBeforePostAndOnlyCorrelatedReceiptClearsAfterRestart() = runTest {
        val (repo, api) = repository()
        val intent = f.intent(DriverOperation.ABORT)
        val store = DriverFixtures.Store()
        api.onMutation = { assertEquals(intent, store.value) }
        api.mutateFailure = Failure.NETWORK
        api.onRequest = {
            if (it.method == "GET" && (it.path.endsWith("/abort") || "/bookings/history/" in it.path)) throw AuthException(Failure.NOT_FOUND)
        }
        assertEquals(intent, DriverCommands(store).execute(repo, intent).pending)
        val post = api.calls.single { it.method == "POST" }
        assertTrue(post.body!!.contains("\"reason\":\"VEHICLE_BREAKDOWN\""))
        api.activeBody = r.ride("ASSIGNED", r.nextBooking)
        val restarted = DriverCommands(store)
        assertEquals(intent, restarted.restore(repo).pending)
        api.onRequest = null
        val receipt = """{"bookingId":"${f.booking}","driverId":"${f.driver}","vehicleId":"${f.vehicle}","status":"ABORTED","reason":"VEHICLE_BREAKDOWN","abortedAt":"${f.time}"}"""
        api.lifecycleBody = receipt.replace(f.booking.toString(), r.nextBooking.toString())
        assertEquals(intent, restarted.restore(repo).pending)
        api.lifecycleBody = receipt
        assertEquals(f.booking, restarted.restore(repo).aborted?.bookingId)
        assertNull(store.value)
        assertEquals(1, api.calls.count { it.method == "POST" })
    }
    @Test fun losingAbortRecoversOnlyFromTheOriginalStartedRide() = runTest {
        val (repo, api) = repository("IN_PROGRESS")
        val intent = f.intent(DriverOperation.ABORT)
        val store = DriverFixtures.Store().apply { value = intent }
        api.onRequest = {
            if (it.path.endsWith("/abort") || "/bookings/history/" in it.path) throw AuthException(Failure.NOT_FOUND)
        }
        val commands = DriverCommands(store)
        api.activeBody = r.ride("IN_PROGRESS", r.nextBooking)
        assertEquals(intent, commands.restore(repo).pending)
        api.activeBody = r.ride("IN_PROGRESS")
        val result = commands.restore(repo)
        assertEquals(RideStatus.IN_PROGRESS, result.ride?.status)
        assertEquals(Failure.CONFLICT, result.failure)
        assertNull(result.aborted)
        assertNull(store.value)
        assertTrue(api.calls.all { it.method == "GET" })
    }
    @Test fun incidentAbortOfAStartedRideIsSentConfirmedAndStaysPendingUntilItsReceipt() = runTest {
        val (repo, api) = repository("IN_PROGRESS")
        val intent = f.intent(DriverOperation.ABORT).copy(incident = true)
        val store = DriverFixtures.Store()
        api.mutateFailure = Failure.NETWORK
        api.onRequest = {
            if (it.method == "GET" && (it.path.endsWith("/abort") || "/bookings/history/" in it.path)) throw AuthException(Failure.NOT_FOUND)
        }
        assertEquals(intent, DriverCommands(store).execute(repo, intent).pending)
        assertTrue(api.calls.single { it.method == "POST" }.body!!.contains("\"confirmIncident\":true"))
        assertEquals(intent, DriverCommands(store).restore(repo).pending)
        assertEquals(intent, store.value)
    }
    @Test fun processDeathReadRestoreThenOriginalCompleteAReplayPreservesB() = runTest {
        val (repo, api) = repository(); api.activeBody = r.ride(booking = r.nextBooking)
        val store = DriverFixtures.Store().apply { value = r.intent() }; val restarted = DriverCommands(store)
        val restored = restarted.restore(repo)
        assertEquals(r.intent(), restored.pending); assertEquals(r.nextBooking, restored.ride!!.bookingId)
        assertNull(restored.completion); assertTrue(api.calls.all { it.method == "GET" })
        assertEquals(r.intent(), restarted.execute(repo, f.intent()).pending)
        api.lifecycleBody = r.completion()
        val result = restarted.execute(repo, r.intent(), retryOriginal = true)
        assertEquals(f.booking, result.completion!!.bookingId); assertNull(store.value)
        assertEquals(r.ride(booking = r.nextBooking), api.activeBody)
        assertEquals("/api/v1/drivers/me/bookings/${f.booking}/complete", api.calls.single { it.method == "POST" }.path)
    }
    @Test fun malformedCompletionCannotClearPendingAndPriorUncertaintySurvives409() = runTest {
        val (repo, api) = repository("IN_PROGRESS"); val store = DriverFixtures.Store(); val commands = DriverCommands(store)
        api.lifecycleBody = r.completion().replace("\"completed\":true", "\"completed\":false")
        val result = commands.execute(repo, r.intent())
        assertEquals(r.intent(), result.pending); assertNull(result.completion)
        api.mutateFailure = Failure.CONFLICT
        assertEquals(r.intent(), commands.execute(repo, r.intent(), retryOriginal = true).pending)
        assertEquals(r.intent(), store.value)
    }
    @Test fun singleLockRejectsAcceptWhileCompleteIsInFlightAndBlocksReplacementAfterLoss() = runTest {
        val (repo, api) = repository("IN_PROGRESS"); val store = DriverFixtures.Store(); val commands = DriverCommands(store)
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.onMutation = { entered.complete(Unit); release.await() }; api.mutateFailure = Failure.NETWORK
        val task = async { commands.execute(repo, r.intent()) }; entered.await()
        try { commands.execute(repo, f.intent()); fail() } catch (e: AuthException) { assertEquals(Failure.CONFLICT, e.failure) }
        release.complete(Unit); task.await()
        for (op in DriverOperation.entries) assertEquals(r.intent(), commands.execute(repo, if (op.isLifecycle) r.intent(op, r.nextBooking) else f.intent(op)).pending)
        assertEquals(1, api.calls.count { it.method == "POST" })
    }
    @Test fun storageFailurePreventsLifecycleHttpAndCanceledCommandKeepsIntent() = runTest {
        val (repo, api) = repository("IN_PROGRESS"); val store = DriverFixtures.Store().apply { fail = true }
        try { DriverCommands(store).execute(repo, r.intent()); fail() } catch (e: AuthException) { assertEquals(Failure.STORAGE, e.failure) }
        assertTrue(api.calls.isEmpty()); store.fail = false
        val entered = CompletableDeferred<Unit>(); api.onMutation = { entered.complete(Unit); awaitCancellation() }
        val task = launch { DriverCommands(store).execute(repo, r.intent()) }; entered.await(); task.cancelAndJoin()
        assertEquals(r.intent(), store.value)
    }
    @Test fun logoutRejectsEvenAnUncancelableOldSuccessWithoutClearingOriginalIntent() = runTest {
        val (repo, api) = repository("IN_PROGRESS"); val store = DriverFixtures.Store()
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.lifecycleBody = r.completion(); api.onMutation = { withContext(NonCancellable) { entered.complete(Unit); release.await() } }
        val task = async { try { DriverCommands(store).execute(repo, r.intent()); fail() } catch (e: AuthException) { assertEquals(Failure.STALE, e.failure) } }
        entered.await(); repo.auth.logout(); release.complete(Unit); task.await(); assertEquals(r.intent(), store.value)
    }
}
