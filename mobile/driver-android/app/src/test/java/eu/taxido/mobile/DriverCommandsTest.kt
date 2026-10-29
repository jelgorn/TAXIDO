package eu.taxido.mobile

import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.offers.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class DriverCommandsTest {
    private val f = DriverFixtures
    @Test fun presenceWritesIntentBeforeHttpAndConfirmsBackendBoolean() = runTest {
        val (repo, api) = f.repository(); val store = DriverFixtures.Store(); val commands = DriverCommands(store)
        api.onMutation = { assertEquals(f.intent(DriverOperation.PRESENCE), store.value) }
        val result = commands.execute(repo, f.intent(DriverOperation.PRESENCE))
        assertEquals(false, result.profile!!.online); assertNull(result.pending); assertNull(store.value)
        assertEquals("{\"online\":false}", api.calls.single().body)
    }
    @Test fun failedStorageStopsBeforeAnyMutation() = runTest {
        val (repo, api) = f.repository(); val store = DriverFixtures.Store().apply { fail = true }
        try { DriverCommands(store).execute(repo, f.intent()); fail() } catch (e: AuthException) { assertEquals(Failure.STORAGE, e.failure) }
        assertTrue(api.calls.isEmpty())
    }
    @Test fun lostAcceptIsConfirmedOnlyByOriginalAcceptedOfferAndMatchingActive() = runTest {
        val (repo, api) = f.repository(); val store = DriverFixtures.Store()
        api.mutateFailure = Failure.NETWORK
        val result = DriverCommands(store).execute(repo, f.intent())
        assertEquals(f.offer, result.accepted!!.acceptedOfferId); assertEquals(f.booking, result.active!!.bookingId)
        assertNull(result.pending); assertNull(store.value)
        assertEquals(1, api.calls.count { it.method == "POST" })
        assertTrue(api.calls.any { it.path.endsWith("/${f.offer}") })
    }
    @Test fun lostAcceptWithOtherOrMissingActiveCannotClaimAssigned() = runTest {
        for (missing in listOf(false, true)) {
            val (repo, api) = f.repository(); val store = DriverFixtures.Store()
            api.mutateFailure = Failure.NETWORK
            api.activeBody = f.active.replace(f.booking.toString(), f.account.toString())
            api.onRequest = { if (missing && it.path.endsWith("/active-booking")) api.hasActive = false }
            val result = DriverCommands(store).execute(repo, f.intent())
            assertNull(result.accepted); assertEquals(f.intent(), result.pending); assertEquals(f.intent(), store.value)
            assertEquals(1, api.calls.count { it.method == "POST" })
        }
    }
    @Test fun lostDeclineNeedsStoredDeclinedNotAnotherTerminalState() = runTest {
        val (repo, api) = f.repository(); val store = DriverFixtures.Store(); val command = f.intent(DriverOperation.DECLINE)
        api.mutateFailure = Failure.NETWORK
        var result = DriverCommands(store).execute(repo, command)
        assertEquals(OfferStatus.DECLINED, result.declined!!.status); assertNull(store.value)
        store.value = command; api.status = "EXPIRED"; api.calls.clear()
        result = DriverCommands(store).restore(repo)
        assertEquals(command, result.pending); assertNull(result.declined); assertTrue(api.calls.all { it.method == "GET" })
    }
    @Test fun processRestartOnlyReadsAndRetryPreservesOriginalOffer() = runTest {
        val (repo, api) = f.repository(); val store = DriverFixtures.Store().apply { value = f.intent() }
        val restarted = DriverCommands(store)
        val result = restarted.restore(repo)
        assertEquals(f.intent(), result.pending); assertTrue(api.calls.all { it.method == "GET" })
        val replacement = f.intent().copy(offerId = f.account)
        assertEquals(f.intent(), restarted.execute(repo, replacement).pending)
        assertEquals(0, api.calls.count { it.method == "POST" })
        restarted.execute(repo, f.intent(), retryOriginal = true)
        assertEquals("/api/v1/drivers/me/offers/${f.offer}/accept", api.calls.single { it.method == "POST" }.path)
    }
    @Test fun sharedLockBlocksDoubleTapAndOppositeDecision() = runTest {
        val (repo, api) = f.repository(); val store = DriverFixtures.Store(); val commands = DriverCommands(store)
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.onMutation = { entered.complete(Unit); release.await() }
        val one = async { commands.execute(repo, f.intent()) }; entered.await()
        for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
            try { commands.execute(repo, f.intent(operation)); fail() } catch (e: AuthException) { assertEquals(Failure.CONFLICT, e.failure) }
        }
        release.complete(Unit); one.await()
        assertEquals(1, api.calls.count { it.method == "POST" })
    }
    @Test fun canceledCommandKeepsDurableIntentForNewOwner() = runTest {
        val (repo, api) = f.repository(); val store = DriverFixtures.Store(); val entered = CompletableDeferred<Unit>()
        api.onMutation = { entered.complete(Unit); awaitCancellation() }
        val task = launch { DriverCommands(store).execute(repo, f.intent()) }; entered.await(); task.cancelAndJoin()
        assertEquals(f.intent(), store.value)
        api.onMutation = null; api.calls.clear()
        assertEquals(f.intent(), DriverCommands(store).restore(repo).pending)
        assertTrue(api.calls.all { it.method == "GET" })
    }
    @Test fun accountAndEpochBoundariesHidePendingAndRejectOldRepository() = runTest {
        val (repo, api) = f.repository(); val store = DriverFixtures.Store().apply { value = f.intent() }
        api.identity = f.identity.copy(accountId = f.vehicle)
        repo.auth.revalidate()
        try { repo.profile(); fail() } catch (e: AuthException) { assertEquals(Failure.STALE, e.failure) }
        val other = eu.taxido.mobile.feature.driver.DriverRepository(repo.auth, api.identity, repo.auth.state.value.epoch)
        assertNull(DriverCommands(store).restore(other).pending)
        assertEquals(f.intent(), store.value); assertTrue(api.calls.isEmpty())
    }
    @Test fun presenceLossConfirmsOnlyAfterGetAndNeverRepeatsPatch() = runTest {
        val (repo, api) = f.repository(); api.mutateFailure = Failure.NETWORK
        val result = DriverCommands(DriverFixtures.Store()).execute(repo, f.intent(DriverOperation.PRESENCE))
        assertEquals(false, result.profile!!.online); assertNull(result.pending)
        assertEquals(listOf("PATCH", "GET"), api.calls.map { it.method })
    }
    @Test fun missingProfileVehicleActiveAreAbsentNotProtocolDtos() = runTest {
        val (repo, api) = f.repository(); api.failure = Failure.NOT_FOUND
        assertNull(repo.profile()); assertNull(repo.vehicle()); assertNull(repo.active(f.driver))
        try { repo.offer(f.offer); fail() } catch (e: AuthException) { assertEquals(Failure.NOT_FOUND, e.failure) }
    }
    @Test fun networkAnd503KeepBothOriginalIntentsUntilReadOnlyServerReconciliation() = runTest {
        for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
            for (failure in listOf(Failure.NETWORK, Failure.UNAVAILABLE)) {
                val (repo, api) = f.repository(); val store = DriverFixtures.Store(); val intent = f.intent(operation)
                api.mutateFailure = failure
                api.onRequest = { if (it.method == "GET") throw AuthException(Failure.UNAVAILABLE) }
                val result = DriverCommands(store).execute(repo, intent)
                assertEquals(intent, result.pending); assertNull(result.accepted); assertNull(result.declined)
                // New command owner models restart: restore can read but cannot replay a POST.
                val restarted = DriverCommands(store)
                assertEquals(intent, restarted.restore(repo).pending)
                assertEquals(1, api.calls.count { it.method == "POST" })
                api.onRequest = null
                val reconciled = restarted.restore(repo)
                assertNull(reconciled.pending); assertNull(store.value)
                if (operation == DriverOperation.ACCEPT) assertEquals(f.offer, reconciled.accepted!!.acceptedOfferId)
                else assertEquals(OfferStatus.DECLINED, reconciled.declined!!.status)
                assertEquals(1, api.calls.count { it.method == "POST" })
            }
        }
    }
    @Test fun definitive409ForEitherDecisionNeverPublishesReceiptOrRetries() = runTest {
        for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
            val (repo, api) = f.repository(); val store = DriverFixtures.Store()
            api.onRequest = { if (it.method == "POST") throw AuthException(Failure.CONFLICT) }
            val result = DriverCommands(store).execute(repo, f.intent(operation))
            assertEquals(Failure.CONFLICT, result.failure); assertNull(result.pending)
            assertNull(result.accepted); assertNull(result.declined); assertNull(store.value)
            assertEquals(1, api.calls.count { it.method == "POST" })
        }
    }
}
