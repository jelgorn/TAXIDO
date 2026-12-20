package eu.taxido.mobile

import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.DriverState
import eu.taxido.mobile.feature.driver.canChangePresence
import eu.taxido.mobile.feature.offers.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class DriverCommandsTest {
    private val f = DriverFixtures
    @Test fun bothNormalDecisionsAreDurableBeforePostAndConfirmOnlyTheirOwnResult() = runTest {
        for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
            val (repo, api) = f.repository(); val intent = f.intent(operation); val store = DriverFixtures.Store()
            api.onMutation = { assertEquals(intent, store.value) }
            val result = DriverCommands(store).execute(repo, intent)
            assertEquals(DecisionOutcome.CONFIRMED_COMMITTED, result.decisionOutcome)
            assertNull(store.value); assertNull(result.pending)
            if (operation == DriverOperation.ACCEPT) assertEquals(f.offer, result.accepted!!.acceptedOfferId)
            else assertEquals(f.offer, result.declined!!.offerId)
            assertEquals(1, api.calls.count { it.method == "POST" })
        }
    }
    @Test fun lostResponsesBeforeAndAfterCommitHaveDifferentAuthoritativeOutcomes() = runTest {
        for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) for (committed in listOf(false, true)) {
            val (repo, api) = f.repository(); val intent = f.intent(operation); val store = DriverFixtures.Store()
            if (committed) api.mutateFailure = Failure.NETWORK
            else api.onRequest = { if (it.method == "POST") throw AuthException(Failure.NETWORK) }
            val result = DriverCommands(store).execute(repo, intent)
            assertEquals(if (committed) DecisionOutcome.CONFIRMED_COMMITTED else DecisionOutcome.UNKNOWN, result.decisionOutcome)
            if (committed) assertNull(store.value) else assertEquals(intent, store.value)
            assertEquals(1, api.calls.count { it.method == "POST" })
        }
    }
    @Test fun stoppingAfterSaveBeforeSendLeavesTheOriginalForReadOnlyRecovery() = runTest {
        for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
            val (repo, api) = f.repository()
            val intent = f.intent(operation)
            val durable = DriverFixtures.Store()
            lateinit var sender: Deferred<CommandResult>
            val store = object : PendingCommandStore by durable {
                override fun save(value: PendingCommand) {
                    durable.save(value)
                    sender.cancel()
                }
            }
            sender = async(start = CoroutineStart.LAZY) {
                DriverCommands(store).execute(repo, intent)
            }
            sender.join()
            assertTrue(sender.isCancelled)
            assertEquals(intent, durable.value)

            val recovered = DriverCommands(durable).restore(repo)
            assertEquals(intent, recovered.pending)
            assertEquals(DecisionOutcome.UNKNOWN, recovered.decisionOutcome)
            assertTrue(api.calls.all { it.method == "GET" })
        }
    }

    @Test fun rotatedSessionReconcilesOriginalDecisionWithoutProjectingTheOldResponse() = runTest {
        for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
            val (repo, api) = f.repository()
            val revision = repo.auth.state.value.revision
            val intent = f.intent(operation)
            val store = DriverFixtures.Store()
            val commands = DriverCommands(store)
            api.onMutation = {
                api.onRequest = { call ->
                    if (call.method == "GET") {
                        api.onRequest = null
                        throw AuthException(Failure.UNAUTHORIZED)
                    }
                }
                repo.profile()
                assertNotEquals(revision, repo.auth.state.value.revision)
            }
            val result = commands.execute(repo, intent)
            assertEquals(DecisionOutcome.UNKNOWN, result.decisionOutcome)
            assertEquals(intent, result.pending)
            assertEquals(intent, store.value)
            assertNull(result.accepted)
            assertNull(result.declined)

            val recovered = commands.restore(repo)
            assertEquals(DecisionOutcome.CONFIRMED_COMMITTED, recovered.decisionOutcome)
            assertNull(store.value)
            assertEquals(1, api.calls.count { it.method == "POST" })
        }
    }

    @Test fun maskedNegativeReadCanPrecedeTheOriginalCommitAndNeverClearsTheIntent() = runTest {
        for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) for (masked in listOf("EXPIRED", "REVOKED")) {
            val (repo, api) = f.repository(); val intent = f.intent(operation); val store = DriverFixtures.Store().apply { value = intent }
            api.offerResponse = f.offer(actionable = false).replace("\"effectiveStatus\":\"OFFERED\"", "\"effectiveStatus\":\"$masked\"")
            val owner = DriverCommands(store)
            assertEquals(DecisionOutcome.UNKNOWN, owner.restore(repo).decisionOutcome)
            assertEquals(intent, store.value)
            api.offerResponse = null
            api.status = if (operation == DriverOperation.ACCEPT) "ACCEPTED" else "DECLINED"
            api.hasActive = operation == DriverOperation.ACCEPT
            assertEquals(DecisionOutcome.CONFIRMED_COMMITTED, owner.restore(repo).decisionOutcome)
            assertNull(store.value)
            assertTrue(api.calls.all { it.method == "GET" })
        }
    }
    @Test fun offerRecoveryResolvesOnlyWithImmutableEvidenceAndNeverReplaysTheMutation() = runTest {
        for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) for (closed in listOf(false, true)) {
            val (repo, api) = f.repository(); val intent = f.intent(operation); val store = DriverFixtures.Store().apply { value = intent }
            api.onRequest = { if (it.method == "POST") throw AuthException(Failure.CONFLICT) }
            if (closed) api.offerResponse = f.offer("EXPIRED")
            val result = DriverCommands(store).execute(repo, intent, retryOriginal = true)
            assertEquals(if (closed) DecisionOutcome.CONFIRMED_NOT_COMMITTED else DecisionOutcome.UNKNOWN, result.decisionOutcome)
            if (closed) assertNull(store.value) else assertEquals(intent, store.value)
            assertNull(result.accepted); assertNull(result.declined)
            assertTrue(api.calls.all { it.method == "GET" })
            assertTrue(api.calls.any { it.path.endsWith("/offers/${f.offer}") })
        }
    }
    @Test fun immutableOppositeDecisionExcludesTheOriginalWithoutClaimingItsSuccess() = runTest {
        for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
            val (repo, api) = f.repository(); val intent = f.intent(operation); val store = DriverFixtures.Store().apply { value = intent }
            api.status = if (operation == DriverOperation.ACCEPT) "DECLINED" else "ACCEPTED"
            val result = DriverCommands(store).restore(repo)
            assertEquals(DecisionOutcome.CONFIRMED_NOT_COMMITTED, result.decisionOutcome)
            assertNull(store.value); assertNull(result.accepted); assertNull(result.declined)
            assertTrue(api.calls.all { it.method == "GET" })
        }
    }
    @Test fun inconsistentOfferEvidenceAndNotFoundNeverEraseTheOriginal() = runTest {
        val responses = listOf(f.offer("EXPIRED").replace(f.booking.toString(), f.account.toString()),
            f.offer("EXPIRED").replace(f.vehicle.toString(), f.account.toString()),
            f.offer("EXPIRED").replace(f.offer.toString(), f.account.toString()),
            f.offer("EXPIRED").replace("\"respondedAt\":null", "\"respondedAt\":\"${f.time}\""),
            f.offer("DECLINED", reasonCode = "DRIVER_ACCEPTED"),
            f.offer("ACCEPTED").replace("\"effectiveStatus\":\"ACCEPTED\"", "\"effectiveStatus\":\"REVOKED\""))
        for (body in responses) {
            val (repo, api) = f.repository(); val intent = f.intent(); val store = DriverFixtures.Store().apply { value = intent }
            api.offerResponse = body
            val result = DriverCommands(store).restore(repo)
            assertEquals(DecisionOutcome.INCONSISTENT, result.decisionOutcome)
            assertEquals(Failure.PROTOCOL, result.failure); assertEquals(intent, store.value)
            assertTrue(api.calls.all { it.method == "GET" })
        }
        val (repo, api) = f.repository(); val store = DriverFixtures.Store().apply { value = f.intent() }
        api.onRequest = { if (it.path.endsWith("/offers/${f.offer}")) throw AuthException(Failure.NOT_FOUND) }
        assertEquals(DecisionOutcome.UNKNOWN, DriverCommands(store).restore(repo).decisionOutcome)
        assertEquals(f.intent(), store.value)
    }
    @Test fun knownHistoricalAcceptanceSurvivesActiveReadOutageWithoutInventingAssignment() = runTest {
        val (repo, api) = f.repository(); val store = DriverFixtures.Store().apply { value = f.intent() }
        api.status = "ACCEPTED"
        api.onRequest = { if (it.path.endsWith("/active-booking")) throw AuthException(Failure.UNAVAILABLE) }
        val result = DriverCommands(store).restore(repo)
        assertEquals(DecisionOutcome.CONFIRMED_COMMITTED, result.decisionOutcome)
        assertEquals(Failure.UNAVAILABLE, result.failure); assertNull(result.accepted); assertNull(result.active)
        assertNull(store.value); assertNull(result.pending)
        assertTrue(api.calls.all { it.method == "GET" })
    }
    @Test fun sessionExpirationDuringRecoveryCannotClearThePreviousAccountIntent() = runTest {
        val (repo, api) = f.repository(); val store = DriverFixtures.Store().apply { value = f.intent() }
        api.onRequest = { if (it.path.endsWith("/offers/${f.offer}")) repo.auth.logout() }
        try { DriverCommands(store).restore(repo); fail("Expected stale owner") }
        catch (error: AuthException) { assertEquals(Failure.STALE, error.failure) }
        assertEquals(f.intent(), store.value)
        assertTrue(api.calls.all { it.method == "GET" })
    }
    @Test fun concurrentRecoveryPollKeepsTheCommandLockUntilItsReadFinishes() = runTest {
        val (repo, api) = f.repository(); val store = DriverFixtures.Store().apply { value = f.intent() }
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.onRequest = { if (it.path.endsWith("/offers/${f.offer}")) { entered.complete(Unit); release.await() } }
        val commands = DriverCommands(store)
        val read = async { commands.restore(repo) }; entered.await()
        try { commands.execute(repo, f.intent(DriverOperation.PRESENCE)); fail("Expected command lock") }
        catch (error: AuthException) { assertEquals(Failure.CONFLICT, error.failure) }
        release.complete(Unit); assertEquals(DecisionOutcome.UNKNOWN, read.await().decisionOutcome)
        assertEquals(f.intent(), store.value); assertTrue(api.calls.all { it.method == "GET" })
    }
    @Test fun encryptedPendingRestartsWithoutChangingItsOriginalDecisionIdentity() = runTest {
        var ciphertext: ByteArray? = null
        val blob = object : eu.taxido.mobile.core.security.AtomicBlob {
            override fun read() = ciphertext
            override fun replace(bytes: ByteArray) { ciphertext = bytes }
            override fun delete() { ciphertext = null }
        }
        val keys = object : eu.taxido.mobile.core.security.SecretKeyProvider {
            private val key = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            override fun get() = key
            override fun delete() { fail("Command key must not be invalidated") }
        }
        for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
            val (repo, api) = f.repository(); val original = f.intent(operation)
            EncryptedCommandStore(blob, keys).save(original)
            val restartedStore = EncryptedCommandStore(blob, keys)
            assertEquals(original, restartedStore.load())
            api.offerResponse = f.offer("REVOKED")
            assertEquals(DecisionOutcome.CONFIRMED_NOT_COMMITTED, DriverCommands(restartedStore).restore(repo).decisionOutcome)
            assertNull(restartedStore.load()); assertTrue(api.calls.all { it.method == "GET" })
        }
    }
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
    @Test fun historicalAcceptWithOtherOrMissingActiveResolvesWithoutClaimingAssigned() = runTest {
        for (missing in listOf(false, true)) {
            val (repo, api) = f.repository(); val store = DriverFixtures.Store()
            api.mutateFailure = Failure.NETWORK
            api.activeBody = RideFixtures.ride(booking = RideFixtures.nextBooking)
            api.onRequest = { if (missing && it.path.endsWith("/active-booking")) api.hasActive = false }
            val result = DriverCommands(store).execute(repo, f.intent())
            assertNull(result.accepted); assertNull(result.pending); assertNull(store.value)
            assertEquals(DecisionOutcome.CONFIRMED_COMMITTED, result.decisionOutcome)
            assertEquals(1, api.calls.count { it.method == "POST" })
        }
    }
    @Test fun lostDeclineNeedsStoredDeclinedToConfirmSuccess() = runTest {
        val (repo, api) = f.repository(); val store = DriverFixtures.Store(); val command = f.intent(DriverOperation.DECLINE)
        api.mutateFailure = Failure.NETWORK
        var result = DriverCommands(store).execute(repo, command)
        assertEquals(OfferStatus.DECLINED, result.declined!!.status); assertNull(store.value)
        store.value = command; api.status = "EXPIRED"; api.calls.clear()
        result = DriverCommands(store).restore(repo)
        assertNull(result.pending); assertNull(result.declined); assertNull(store.value)
        assertEquals(DecisionOutcome.CONFIRMED_NOT_COMMITTED, result.decisionOutcome)
        assertTrue(api.calls.all { it.method == "GET" })
        store.value = command
        api.offerResponse = f.offer(actionable = false).replace("\"effectiveStatus\":\"OFFERED\"", "\"effectiveStatus\":\"EXPIRED\"")
        result = DriverCommands(store).restore(repo)
        assertEquals(command, result.pending); assertEquals(command, store.value)
        assertEquals(DecisionOutcome.UNKNOWN, result.decisionOutcome)
    }
    @Test fun authoritativeClosureResolvesUnsentDecisionsAndAllowsOfflineAfterRestart() = runTest {
        val closures = listOf("EXPIRED" to "OFFER_TTL_ELAPSED", "REVOKED" to "BOOKING_NOT_READY",
            "REVOKED" to "CANDIDATE_NOT_ELIGIBLE", "REVOKED" to "BOOKING_ASSIGNED", "REVOKED" to "CAPACITY_UNAVAILABLE")
        for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
            for ((status, reason) in closures) {
                val (repo, api) = f.repository()
                val store = DriverFixtures.Store()
                val intent = f.intent(operation)
                api.onRequest = { if (it.method == "POST") throw AuthException(Failure.NETWORK) }
                assertEquals(intent, DriverCommands(store).execute(repo, intent).pending)
                api.offerResponse = f.offer(status, reasonCode = reason)
                api.onRequest = { if (it.path.endsWith("/active-booking")) throw AuthException(Failure.UNAVAILABLE) }
                val restarted = DriverCommands(store)
                val result = restarted.restore(repo)
                assertEquals(Failure.CONFLICT, result.failure)
                assertNull(result.pending); assertNull(result.accepted); assertNull(result.declined)
                assertNull(store.value)
                assertEquals(1, api.calls.count { it.method == "POST" })
                assertTrue(DriverState(profile = result.profile, pending = result.pending, fresh = true).canChangePresence())
                assertFalse(restarted.execute(repo, f.intent(DriverOperation.PRESENCE)).profile!!.online)
            }
        }
    }
    @Test fun maskedStatusWrongIdentityAndRejectedRetryRemainPending() = runTest {
        val (repo, api) = f.repository()
        val intent = f.intent()
        val store = DriverFixtures.Store().apply { value = intent }
        val commands = DriverCommands(store)
        api.onRequest = { if (it.method == "POST") throw AuthException(Failure.CONFLICT) }
        api.offerResponse = f.offer(actionable = false).replace("\"effectiveStatus\":\"OFFERED\"", "\"effectiveStatus\":\"EXPIRED\"")
        assertEquals(intent, commands.execute(repo, intent, retryOriginal = true).pending)
        api.offerResponse = f.offer("EXPIRED").replace("\"respondedAt\":\"${f.time}\"", "\"respondedAt\":null")
            .replace("\"reasonCode\":null", "\"reasonCode\":\"OFFER_TTL_ELAPSED\"")
            .replace(f.booking.toString(), f.account.toString())
        assertEquals(intent, commands.restore(repo).pending)
        assertEquals(intent, store.value)
        assertTrue(api.calls.all { it.method == "GET" })
    }
    @Test fun accountSwitchOrCancellationDuringIoPersistenceNeverDispatches() = runTest {
        for (switchAccount in listOf(false, true)) {
            val (repo, api) = f.repository()
            val entered = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val backing = DriverFixtures.Store()
            val store = object : PendingCommandStore by backing {
                override fun save(value: PendingCommand) {
                    entered.complete(Unit)
                    check(release.await(10, TimeUnit.SECONDS))
                    backing.save(value)
                }
            }
            val commands = DriverCommands(store, Dispatchers.IO)
            val action = async { try { commands.execute(repo, f.intent()) } catch (error: AuthException) { error.failure } }
            try {
                entered.await()
                assertTrue(commands.hasPending(repo))
                if (switchAccount) {
                    api.identity = f.identity.copy(accountId = f.vehicle)
                    repo.auth.revalidate()
                } else action.cancel()
            } finally { release.countDown() }
            if (switchAccount) assertEquals(Failure.STALE, action.await()) else action.join()
            assertEquals(f.intent(), backing.value)
            assertTrue(api.calls.none { it.method == "POST" })
        }
    }
    @Test fun anInFlightGpsPendingProbeCannotRejectAnExplicitCommand() = runTest {
        val (repo, api) = f.repository()
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val firstRead = AtomicBoolean(true)
        val backing = DriverFixtures.Store()
        val store = object : PendingCommandStore by backing {
            override fun load(): PendingCommand? {
                if (firstRead.getAndSet(false)) {
                    entered.complete(Unit)
                    check(release.await(10, TimeUnit.SECONDS))
                }
                return backing.load()
            }
        }
        Executors.newFixedThreadPool(2).asCoroutineDispatcher().use { io ->
            val commands = DriverCommands(store, io)
            val probe = async { commands.pendingIfIdle(repo) }
            entered.await()
            val command = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { commands.execute(repo, f.intent()) }
            }
            try {
                withContext(io) { Unit }
                assertTrue(api.calls.isEmpty())
            } finally { release.countDown() }
            assertEquals(false, probe.await())
            assertEquals(DecisionOutcome.CONFIRMED_COMMITTED, command.await().getOrThrow().decisionOutcome)
            assertEquals(1, api.calls.count { it.method == "POST" })
            assertNull(backing.value)
        }
    }

    @Test fun restartedPollWaitsForCancelledStorageReadWithoutACommandConflict() = runTest {
        val (repo, api) = f.repository()
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val firstRead = AtomicBoolean(true)
        val store = object : PendingCommandStore by DriverFixtures.Store() {
            override fun load(): PendingCommand? {
                if (firstRead.getAndSet(false)) {
                    entered.complete(Unit)
                    check(release.await(10, TimeUnit.SECONDS))
                }
                return null
            }
        }
        Executors.newFixedThreadPool(2).asCoroutineDispatcher().use { io ->
            val commands = DriverCommands(store, io)
            val previous = launch { commands.restore(repo) }
            entered.await()
            previous.cancel()
            val restarted = async(start = CoroutineStart.UNDISPATCHED) { commands.restore(repo) }
            try {
                withContext(io) { Unit }
                assertFalse(restarted.isCompleted)
            } finally { release.countDown() }
            assertEquals(CommandResult(), restarted.await())
            previous.join()
        }
        assertTrue(api.calls.isEmpty())
    }
    @Test fun restartedAcceptAllowsOnlyReadsOfTheOriginalOffer() = runTest {
        val (repo, api) = f.repository(); val store = DriverFixtures.Store().apply { value = f.intent() }
        val restarted = DriverCommands(store)
        val result = restarted.restore(repo)
        assertEquals(f.intent(), result.pending); assertTrue(api.calls.all { it.method == "GET" })
        val replacement = f.intent().copy(offerId = f.account)
        assertEquals(f.intent(), restarted.execute(repo, replacement).pending)
        assertEquals(0, api.calls.count { it.method == "POST" })
        assertEquals(f.intent(), restarted.execute(repo, f.intent(), retryOriginal = true).pending)
        assertEquals(f.intent(), store.value)
        assertTrue(api.calls.all { it.method == "GET" })
        assertEquals(2, api.calls.count { it.path.endsWith("/offers/${f.offer}") })
    }
    @Test fun restartedDeclineOnlyReadsAndRetainsAnUnconfirmedIntent() = runTest {
        val (repo, api) = f.repository()
        val intent = f.intent(DriverOperation.DECLINE)
        val store = DriverFixtures.Store().apply { value = intent }
        val restarted = DriverCommands(store)
        assertEquals(intent, restarted.restore(repo).pending)
        assertEquals(intent, restarted.execute(repo, intent, retryOriginal = true).pending)
        assertEquals(intent, store.value)
        assertTrue(api.calls.all { it.method == "GET" })
        assertEquals(2, api.calls.count { it.path.endsWith("/offers/${f.offer}") })
    }
    @Test fun unrecognizedAcceptPostNotFoundDoesNotEraseTheJournal() = runTest {
        val (repo, api) = f.repository(); val store = DriverFixtures.Store(); val intent = f.intent()
        api.onRequest = { if (it.method == "POST" || it.path.endsWith("/offers/${f.offer}")) throw AuthException(Failure.NOT_FOUND) }
        val result = DriverCommands(store).execute(repo, intent)
        assertEquals(DecisionOutcome.UNKNOWN, result.decisionOutcome)
        assertEquals(intent, result.pending)
        assertEquals(intent, store.value)
        assertEquals(1, api.calls.count { it.method == "POST" })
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
