package eu.taxido.customer

import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.LogoutResult
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.auth.authorizes
import eu.taxido.customer.core.model.Identity
import eu.taxido.customer.core.model.Role
import eu.taxido.customer.core.model.Tokens
import eu.taxido.customer.core.network.AuthApi
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.security.AtomicBlob
import eu.taxido.customer.core.security.EncryptedSessionStore
import eu.taxido.customer.core.security.Recovery
import eu.taxido.customer.core.security.SecretKeyProvider
import eu.taxido.customer.core.security.SessionStore
import eu.taxido.customer.core.security.StoredRefresh
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AuthRepositoryTest {
    private val identity = Identity(UUID.fromString("23e4567e-e89b-12d3-a456-426614174000"), "customer@example.test", setOf(Role.CUSTOMER))
    private fun tokens(index: Int = 1) = Tokens("a".repeat(42) + index, Instant.now().plusSeconds(900), "r".repeat(42) + index, Instant.now().plusSeconds(86400))
    private class MemoryStore : SessionStore {
        var value: StoredRefresh? = null
        var failSave: ((StoredRefresh) -> Boolean)? = null
        val writes = mutableListOf<Recovery>()
        override fun load() = value
        override fun save(value: StoredRefresh) {
            if (failSave?.invoke(value) == true) throw AuthException(Failure.STORAGE)
            this.value = value; writes += value.recovery
        }
        override fun clear() { value = null }
    }
    private inner class Api : AuthApi {
        var issued = tokens()
        var currentIdentity = identity
        var refreshes = 0
        var mutations = 0
        var requests = 0
        var logoutCalls = 0
        var logoutToken: String? = null
        var loginCalls = 0
        var meCalls = 0
        var loginFailure: Failure? = null
        var logoutFailure: Failure? = null
        var refreshFailure: Failure? = null
        var requestFailure: Failure? = null
        var onRefresh: (suspend () -> Unit)? = null
        var onMe: (suspend () -> Unit)? = null
        var onLogin: (suspend () -> Unit)? = null
        var onRequest: (suspend () -> Unit)? = null
        override suspend fun login(email: String, password: String, epoch: Long): Tokens {
            loginCalls++; onLogin?.invoke(); loginFailure?.let { throw AuthException(it) }; return issued
        }
        override suspend fun refresh(token: String, attempt: String, epoch: Long): Tokens {
            refreshes++; onRefresh?.invoke(); refreshFailure?.let { throw AuthException(it) }; issued = tokens(2); return issued
        }
        override suspend fun me(access: String, epoch: Long): Identity { meCalls++; onMe?.invoke(); return currentIdentity }
        override suspend fun logout(refresh: String, epoch: Long) { logoutCalls++; logoutToken = refresh; logoutFailure?.let { throw AuthException(it) } }
        override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long): String {
            requests++; if (method != "GET") mutations++
            onRequest?.invoke()
            requestFailure?.let { throw AuthException(it) }
            if (access != tokens(2).access) throw AuthException(Failure.UNAUTHORIZED)
            return "{}"
        }
        override fun cancelBefore(epoch: Long) {} // Deliberately ignores cancellation: epoch must still protect us.
    }
    private suspend fun failure(expected: Failure, block: suspend () -> Unit) {
        try { block(); fail("Expected failure") } catch (error: AuthException) { assertEquals(expected, error.failure) }
    }

    @Test fun publicationOrderControlsTheRecordSeenByLogoutAndAccountSwitch() = runBlocking {
        for ((logout, grantFirst) in listOf(false to false, false to true, true to false, true to true)) {
            val api = Api()
            val backing = MemoryStore()
            val oldReady = CompletableDeferred<Unit>()
            val successor = CompletableDeferred<Unit>()
            val releaseOld = CountDownLatch(1)
            val releaseNext = CountDownLatch(1)
            var heldOld = false
            var heldNext = false
            val store = object : SessionStore by backing {
                override fun save(value: StoredRefresh, authorizeCommit: () -> Unit) {
                    val racing = !heldOld && value.token == tokens(2).refresh
                    if (!racing || grantFirst) {
                        authorizeCommit()
                        backing.save(value)
                    }
                    if (racing) {
                        heldOld = true
                        oldReady.complete(Unit)
                        check(releaseOld.await(10, TimeUnit.SECONDS))
                        if (!grantFirst) {
                            authorizeCommit()
                            backing.save(value)
                        }
                    }
                }
                private fun holdSuccessor() {
                    if (heldOld && releaseOld.count == 0L && !heldNext) {
                        heldNext = true
                        successor.complete(Unit)
                        check(releaseNext.await(10, TimeUnit.SECONDS))
                    }
                }
                override fun load(): StoredRefresh? { holdSuccessor(); return backing.load() }
                override fun clear() { holdSuccessor(); backing.clear() }
            }
            val auth = AuthRepository(api, store)
            auth.login(identity.email, "test")
            val previous = auth.state.value.epoch
            val stale = async { failure(Failure.STALE) { auth.request("GET", "/api/v1/customers/me") } }
            try {
                withTimeout(5_000) { oldReady.await() }
                val next = async { if (logout) auth.logout() else auth.login("other@example.test", "test") }
                withTimeout(5_000) { auth.state.first { it.epoch != previous } }
                assertNull(auth.state.value.identity)
                releaseOld.countDown()
                withTimeout(5_000) { successor.await() }
                assertEquals(if (grantFirst) Recovery.READY else Recovery.ROTATING, backing.value?.recovery)
                assertEquals(tokens(if (grantFirst) 2 else 1).refresh, backing.value?.token)
                assertNull(auth.state.value.identity)
                releaseNext.countDown()
                next.await()
                stale.await()
                if (logout) {
                    assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
                    assertEquals(tokens(if (grantFirst) 2 else 1).refresh, api.logoutToken)
                    assertNull(backing.value)
                } else assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
            } finally {
                releaseOld.countDown()
                releaseNext.countDown()
            }
        }
        Unit
    }

    @Test fun cancelledLoginCannotPublishPreparedCredentials() = runBlocking {
        val backing = MemoryStore()
        val prepared = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val store = object : SessionStore by backing {
            override fun save(value: StoredRefresh, authorizeCommit: () -> Unit) {
                prepared.complete(Unit)
                check(release.await(10, TimeUnit.SECONDS))
                authorizeCommit()
                backing.save(value)
            }
        }
        val auth = AuthRepository(Api(), store)
        val login = launch { auth.login(identity.email, "test") }
        try {
            withTimeout(5_000) { prepared.await() }
            login.cancel()
        } finally {
            release.countDown()
        }
        login.join()
        assertTrue(backing.writes.isEmpty())
        assertNull(auth.state.value.identity)
    }

    @Test fun failedSwitchInvalidationRequiresExplicitRecoveryAndSendsNoLogin() = runTest {
        val api = Api()
        val backing = MemoryStore()
        var failClear = false
        val store = object : SessionStore by backing {
            override fun clear() {
                if (failClear) throw AuthException(Failure.STORAGE)
                backing.clear()
            }
        }
        val auth = AuthRepository(api, store)
        auth.login(identity.email, "test")
        failClear = true
        auth.login("other@example.test", "test")
        assertNull(auth.state.value.identity)
        assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
        assertEquals(Failure.STORAGE, auth.state.value.failure)
        failClear = false
        auth.bootstrap()
        assertEquals(0, api.refreshes)
        auth.login("other@example.test", "test")
        assertEquals(1, api.loginCalls)
        auth.forgetLocal()
        assertEquals(LogoutResult.LOCAL_ONLY, auth.state.value.logoutResult)
        auth.login("other@example.test", "test")
        assertEquals(2, api.loginCalls)
    }

    @Test fun bootstrapLoginImplicitRefreshAndLogoutKeepStorageOffMain() = runBlocking {
        Executors.newSingleThreadExecutor { task -> Thread(task, "auth-test-main") }.asCoroutineDispatcher().use { main ->
            val api = Api()
            val memory = MemoryStore()
            val store = object : SessionStore {
                override fun load(): StoredRefresh? { assertOffMain(); return memory.load() }
                override fun save(value: StoredRefresh) { assertOffMain(); memory.save(value) }
                override fun clear() { assertOffMain(); memory.clear() }
                private fun assertOffMain() = assertNotEquals("auth-test-main", Thread.currentThread().name.substringBefore(" @"))
            }
            val auth = AuthRepository(api, store)
            withContext(main) {
                auth.bootstrap()
                assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status)
                auth.login(identity.email, "test")
                api.onRefresh = {
                    assertEquals("auth-test-main", Thread.currentThread().name.substringBefore(" @"))
                    assertEquals(Recovery.ROTATING, memory.value?.recovery)
                }
                auth.request("GET", "/api/v1/customers/me")
                assertEquals(1, api.refreshes)
                assertEquals(Recovery.READY, memory.value?.recovery)
                auth.logout()
                assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
                assertNull(memory.value)
            }
        }
    }

    @Test fun accountSwitchCanInvalidateOnMainDuringBlockedOldCredentialWrite() = runBlocking {
        Executors.newSingleThreadExecutor { task -> Thread(task, "auth-test-main") }.asCoroutineDispatcher().use { main ->
            Executors.newSingleThreadExecutor { task -> Thread(task, "auth-test-storage") }.asCoroutineDispatcher().use { io ->
                val api = Api()
                val memory = MemoryStore()
                val writeEntered = CompletableDeferred<Unit>()
                val releaseWrite = CountDownLatch(1)
                val store = object : SessionStore by memory {
                    override fun save(value: StoredRefresh, authorizeCommit: () -> Unit) {
                        assertEquals("auth-test-storage", Thread.currentThread().name.substringBefore(" @"))
                        if (value.recovery == Recovery.READY && value.token == tokens(2).refresh) {
                            writeEntered.complete(Unit)
                            assertTrue(releaseWrite.await(5, TimeUnit.SECONDS))
                        }
                        authorizeCommit()
                        memory.save(value)
                    }
                }
                val auth = AuthRepository(api, store, io)
                withContext(main) { auth.login(identity.email, "test") }
                val old = auth.state.value
                val request = async(main) { failure(Failure.STALE) { auth.request("GET", "/api/v1/customers/me") } }
                val replacement = try {
                    withTimeout(3_000) { writeEntered.await() }
                    val nextIdentity = identity.copy(accountId = UUID.randomUUID(), email = "other@example.test")
                    api.onLogin = { api.issued = tokens(3); api.currentIdentity = nextIdentity }
                    val switching = async(main) { auth.login(nextIdentity.email, "test") }
                    val switchingState = withTimeout(3_000) { auth.state.first { it.epoch != old.epoch } }
                    assertFalse(switchingState.authorizes(old.epoch, old.revision))
                    assertTrue(switchingState.busy)
                    assertFalse(switching.isCompleted)
                    switching
                } finally {
                    releaseWrite.countDown()
                }
                request.await()
                replacement.await()
                assertTrue(memory.value?.token == tokens(3).refresh)
                assertEquals("other@example.test", auth.state.value.identity?.email)
                assertEquals(listOf(Recovery.READY, Recovery.ROTATING, Recovery.READY), memory.writes)
                assertEquals(1, api.requests)
            }
        }
    }

    @Test fun cancellingAcceptedAccountSwitchStillClearsPreviousDurableOwner() = runTest {
        val api = Api()
        val store = MemoryStore()
        val auth = AuthRepository(api, store)
        auth.login(identity.email, "test")
        val owner = auth.state.value
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        api.onMe = { entered.complete(Unit); release.await() }
        val request = launch { failure(Failure.STALE) { auth.request("GET", "/api/v1/customers/me") } }
        entered.await()
        assertEquals(Recovery.READY, store.value?.recovery)
        val switching = launch { auth.login("other@example.test", "test") }
        auth.state.first { it.epoch != owner.epoch }
        switching.cancel()
        release.complete(Unit)
        switching.join()
        request.join()
        assertEquals(1, api.loginCalls)
        assertNull(store.value)
        assertFalse(auth.state.value.busy)
        assertNull(auth.state.value.identity)
    }

    @Test fun cancelledRefreshOwnerFinishesRotationWithoutReplayingItsRequest() = runTest {
        val api = Api()
        val store = MemoryStore()
        val auth = AuthRepository(api, store)
        auth.login(identity.email, "test")
        val owner = auth.state.value
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        api.onRefresh = { entered.complete(Unit); release.await() }
        val request = launch { auth.request("GET", "/api/v1/customers/me") }
        entered.await()
        assertFalse(auth.state.value.authorizes(owner.epoch, owner.revision))
        request.cancel()
        release.complete(Unit)
        request.cancelAndJoin()
        val rotated = auth.state.value
        assertEquals(owner.epoch, rotated.epoch)
        assertFalse(rotated.authorizes(owner.epoch, owner.revision))
        assertTrue(rotated.authorizes(rotated.epoch, rotated.revision))
        assertEquals(Recovery.READY, store.value?.recovery)
        assertEquals(1, api.refreshes)
        assertEquals(1, api.requests)
    }

    @Test fun sessionAuthorityRejectsOldCallbacksOnLogoutSwitchExpiryRevocationAndRoleLoss() = runTest {
        for (invalidation in listOf("logout", "switch", "expiry", "revocation", "role")) {
            val api = Api()
            val store = MemoryStore()
            val auth = AuthRepository(api, store)
            auth.login(identity.email, "test")
            val owner = auth.state.value
            assertTrue(owner.authorizes(owner.epoch, owner.revision))
            when (invalidation) {
                "logout" -> auth.logout()
                "switch" -> {
                    api.currentIdentity = identity.copy(accountId = UUID.randomUUID(), email = "other@example.test")
                    auth.login(api.currentIdentity.email, "test")
                }
                "expiry" -> {
                    val saved = requireNotNull(store.value)
                    store.value = StoredRefresh(saved.token, Instant.EPOCH, Recovery.READY)
                    failure(Failure.UNAUTHORIZED) { auth.request("GET", "/api/v1/customers/me") }
                    assertEquals(0, api.refreshes)
                }
                "revocation" -> {
                    api.refreshFailure = Failure.UNAUTHORIZED
                    failure(Failure.UNAUTHORIZED) { auth.request("GET", "/api/v1/customers/me") }
                    assertEquals(1, api.refreshes)
                }
                "role" -> {
                    api.currentIdentity = identity.copy(roles = setOf(Role.ADMIN))
                    auth.revalidate()
                }
            }
            assertTrue(auth.state.value.epoch > owner.epoch)
            assertFalse(auth.state.value.authorizes(owner.epoch, owner.revision))
        }
    }

    @Test fun acceptedLogoutSurvivesCancellationWhileWaitingForRefreshAndUsesLatestDurableCredential() = runTest {
        val api = Api()
        val store = MemoryStore()
        val auth = AuthRepository(api, store)
        auth.login(identity.email, "test")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        api.onMe = { entered.complete(Unit); release.await() }
        val request = launch { failure(Failure.STALE) { auth.request("GET", "/api/v1/customers/me") } }
        entered.await()
        assertEquals(Recovery.READY, store.value?.recovery)
        val logout = launch { auth.logout() }
        auth.state.first { it.status == SessionStatus.LOGGING_OUT }
        logout.cancel()
        release.complete(Unit)
        logout.join()
        request.join()
        assertEquals(1, api.logoutCalls)
        assertTrue(api.logoutToken == tokens(2).refresh)
        assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
        assertNull(store.value)
    }

    @Test fun loginRequiresMeAndOnlyPersistsRefresh() = runTest {
        val store = MemoryStore(); val api = Api(); val repository = AuthRepository(api, store)
        api.onMe = { assertNull(repository.state.value.identity) }
        repository.login(identity.email, "synthetic-password")
        assertEquals(SessionStatus.AUTHENTICATED, repository.state.value.status)
        assertEquals(identity, repository.state.value.identity)
        assertEquals(api.issued.refresh, store.value!!.token)
        assertEquals(1, api.meCalls)
        assertFalse(store.value.toString().contains(api.issued.refresh))
    }
    @Test fun foregroundMeRetriesOneNetworkFailureWithoutRotatingOrMutating() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store)
        repo.login(identity.email, "synthetic-password"); val before = api.meCalls; val epoch = repo.state.value.epoch
        api.onMe = { if (api.meCalls == before + 1) throw AuthException(Failure.NETWORK) }
        repo.revalidate()
        assertEquals(before + 2, api.meCalls); assertEquals(0, api.refreshes); assertEquals(0, api.mutations)
        assertEquals(SessionStatus.AUTHENTICATED, repo.state.value.status); assertEquals(epoch, repo.state.value.epoch)
        assertEquals(Recovery.READY, store.value!!.recovery)
    }
    @Test fun twoTransientRevalidationsKeepTheOwnerAndBlockMutationsUntilFreshMe() = runTest {
        for (reason in listOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.RATE_LIMITED)) {
            val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store); repo.login(identity.email, "synthetic-password")
            val before = api.meCalls
            val epoch = repo.state.value.epoch
            val stored = store.value
            api.onMe = { throw AuthException(reason) }
            repeat(2) {
                repo.revalidate()
                assertEquals(SessionStatus.UNAVAILABLE, repo.state.value.status)
                assertEquals(reason, repo.state.value.failure)
                assertEquals(epoch, repo.state.value.epoch)
                assertNull(repo.state.value.identity)
                assertEquals(stored, store.value)
                failure(Failure.STALE) { repo.request("POST", "/api/v1/customers/me") }
            }
            assertEquals(before + if (reason == Failure.NETWORK) 4 else 2, api.meCalls)
            assertEquals(0, api.refreshes); assertEquals(0, api.requests)
            api.onMe = null
            repo.revalidate()
            assertEquals(SessionStatus.AUTHENTICATED, repo.state.value.status)
            assertEquals(identity, repo.state.value.identity); assertEquals(epoch, repo.state.value.epoch)
        }
    }
    @Test fun foregroundMeDenialOrProtocolFailureFailsClosedWithoutRetry() = runTest {
        for (reason in listOf(Failure.FORBIDDEN, Failure.PROTOCOL)) {
            val api = Api(); val repo = AuthRepository(api, MemoryStore()); repo.login(identity.email, "synthetic-password")
            val before = api.meCalls; val epoch = repo.state.value.epoch
            api.onMe = { throw AuthException(reason) }
            repo.revalidate()
            assertEquals(before + 1, api.meCalls)
            assertEquals(SessionStatus.SESSION_EXPIRED, repo.state.value.status); assertEquals(reason, repo.state.value.failure)
            assertTrue(repo.state.value.epoch > epoch); assertNull(repo.state.value.identity)
            assertEquals(0, api.refreshes); assertEquals(0, api.mutations)
        }
    }
    @Test fun coldStartWithConfirmedRotationAndUnavailableMeRecoversUsingTheNewAccess() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store)
        store.save(StoredRefresh(tokens().refresh, tokens().refreshExpiresAt, Recovery.READY))
        api.onMe = { throw AuthException(Failure.UNAVAILABLE) }
        repo.bootstrap()
        val epoch = repo.state.value.epoch
        assertEquals(SessionStatus.UNAVAILABLE, repo.state.value.status); assertNull(repo.state.value.identity)
        assertEquals(tokens(2).refresh, store.value!!.token)
        api.onMe = null
        repo.revalidate()
        assertEquals(SessionStatus.AUTHENTICATED, repo.state.value.status)
        assertEquals(identity, repo.state.value.identity); assertEquals(epoch, repo.state.value.epoch)
        assertEquals(1, api.refreshes); assertEquals(0, api.requests)
    }
    @Test fun logoutOrAccountChangeDuringFailedMePreventsRetryAndSessionResurrection() = runTest {
        for (switch in listOf(false, true)) {
            val api = Api(); val repo = AuthRepository(api, MemoryStore()); repo.login(identity.email, "synthetic-password")
            val before = api.meCalls
            api.onMe = {
                api.onMe = null
                if (switch) { api.currentIdentity = identity.copy(accountId = UUID.randomUUID()); repo.login("other@example.test", "synthetic-password") }
                else repo.logout()
                throw AuthException(Failure.NETWORK)
            }
            repo.revalidate()
            assertEquals(before + if (switch) 2 else 1, api.meCalls)
            if (switch) { assertEquals(api.currentIdentity, repo.state.value.identity); assertEquals(SessionStatus.AUTHENTICATED, repo.state.value.status) }
            else { assertNull(repo.state.value.identity); assertEquals(SessionStatus.ANONYMOUS, repo.state.value.status) }
            assertEquals(0, api.refreshes); assertEquals(0, api.mutations)
        }
    }
    @Test fun failedLoginDoesNotAuthorize() = runTest {
        for (reason in listOf(Failure.UNAUTHORIZED, Failure.FORBIDDEN, Failure.RATE_LIMITED, Failure.UNAVAILABLE, Failure.NETWORK)) {
            val api = Api().apply { loginFailure = reason }; val repo = AuthRepository(api, MemoryStore())
            repo.login(identity.email, "bad")
            assertNull(repo.state.value.identity); assertEquals(reason, repo.state.value.failure)
        }
    }
    @Test fun concurrent401SingleFlightAndStableGetReplay() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store)
        repo.login(identity.email, "password")
        val both = CompletableDeferred<Unit>(); var arrivals = 0
        api.onRequest = { if (++arrivals == 2) both.complete(Unit); both.await() }
        val a = async { repo.request("GET", "/api/v1/customers/me") }
        val b = async { repo.request("GET", "/api/v1/customers/me") }
        assertEquals("{}", a.await()); assertEquals("{}", b.await())
        assertEquals(1, api.refreshes); assertEquals(2, api.meCalls)
        assertEquals(listOf(Recovery.READY, Recovery.ROTATING, Recovery.READY), store.writes)
    }
    @Test fun businessMutationsAreNeverReplayed() = runTest {
        for (method in listOf("POST", "PUT", "PATCH", "DELETE")) {
            val api = Api(); val repo = AuthRepository(api, MemoryStore()); repo.login(identity.email, "password")
            failure(Failure.UNAUTHORIZED) { repo.request(method, "/api/v1/customers/me") }
            assertEquals(1, api.mutations); assertEquals(1, api.refreshes)
        }
    }
    @Test fun responseLossKeepsTheOwnerAndARotationWithoutItsSecretIsNotRepeated() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store)
        repo.login(identity.email, "password"); api.refreshFailure = Failure.NETWORK
        failure(Failure.NETWORK) { repo.request("GET", "/api/v1/customers/me") }
        assertEquals(Recovery.ROTATING, store.value!!.recovery)
        assertEquals(SessionStatus.UNAVAILABLE, repo.state.value.status)
        // A record written by an older version has no secret, so its token may already be used.
        store.value = store.value!!.refused()
        val restarted = AuthRepository(api, store); restarted.bootstrap()
        assertEquals(1, api.refreshes); assertEquals(SessionStatus.ROTATION_UNCERTAIN, restarted.state.value.status)
    }
    @Test fun markerWriteMustSucceedBeforeHttpAndReplacementFailureKeepsMarker() = runTest {
        for (failMode in listOf(Recovery.ROTATING, Recovery.READY)) {
            val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store)
            repo.login(identity.email, "password")
            store.failSave = { it.recovery == failMode }
            failure(Failure.STORAGE) { repo.request("GET", "/api/v1/customers/me") }
            assertEquals(if (failMode == Recovery.ROTATING) 0 else 1, api.refreshes)
            assertEquals(if (failMode == Recovery.ROTATING) Recovery.READY else Recovery.ROTATING, store.value!!.recovery)
            assertNull(repo.state.value.identity)
        }
    }
    @Test fun revokedRefreshEndsSessionWithoutLoop() = runTest {
        val api = Api(); val repo = AuthRepository(api, MemoryStore()); repo.login(identity.email, "password")
        api.refreshFailure = Failure.UNAUTHORIZED
        failure(Failure.UNAUTHORIZED) { repo.request("GET", "/api/v1/customers/me") }
        assertEquals(SessionStatus.SESSION_EXPIRED, repo.state.value.status); assertEquals(1, api.refreshes)
    }
    @Test fun bootstrapOnlyAuthorizesAfterRefreshAndMe() = runTest {
        val api = Api(); val store = MemoryStore(); store.save(StoredRefresh(tokens().refresh, tokens().refreshExpiresAt, Recovery.READY))
        val repo = AuthRepository(api, store)
        api.onRefresh = { assertNull(repo.state.value.identity); assertEquals(Recovery.ROTATING, store.value!!.recovery) }
        api.onMe = { assertNull(repo.state.value.identity); assertEquals(Recovery.READY, store.value!!.recovery) }
        repo.bootstrap(); assertEquals(identity, repo.state.value.identity)
    }
    @Test fun logoutFailureRetryAndRestartNeverShowsProtectedData() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store); repo.login(identity.email, "password")
        api.logoutFailure = Failure.NETWORK; repo.logout()
        assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, repo.state.value.status); assertNull(repo.state.value.identity)
        val restarted = AuthRepository(api, store); restarted.bootstrap()
        assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, restarted.state.value.status); assertEquals(0, api.refreshes)
        restarted.login(identity.email, "password"); assertEquals(1, api.loginCalls)
        api.logoutFailure = null; restarted.logout()
        assertEquals(LogoutResult.CONFIRMED, restarted.state.value.logoutResult); assertNull(store.value)
    }
    @Test fun rejectedLogoutIsDistinctFromLocalOnly() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store); repo.login(identity.email, "password")
        api.logoutFailure = Failure.UNAUTHORIZED; repo.logout()
        assertEquals(LogoutResult.CREDENTIAL_REJECTED, repo.state.value.logoutResult)
        repo.login(identity.email, "password"); repo.forgetLocal()
        assertEquals(LogoutResult.LOCAL_ONLY, repo.state.value.logoutResult); assertNull(store.value)
    }
    @Test fun delayedIdentityCannotRestoreAfterLogout() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store)
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.onMe = { started.complete(Unit); release.await() }
        val login = async { repo.login(identity.email, "password") }; started.await()
        val logout = async { repo.logout() }; testScheduler.runCurrent()
        assertNull(repo.state.value.identity); assertEquals(SessionStatus.LOGGING_OUT, repo.state.value.status)
        release.complete(Unit); login.await(); logout.await()
        assertEquals(SessionStatus.ANONYMOUS, repo.state.value.status)
    }
    @Test fun rapidLoginsDiscardEarlierResponse() = runTest {
        val api = Api(); val repo = AuthRepository(api, MemoryStore())
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.onLogin = { if (api.loginCalls == 1) { started.complete(Unit); release.await() } }
        val first = async { repo.login("old@example.test", "password") }; started.await()
        val second = async { repo.login("new@example.test", "password") }; testScheduler.runCurrent()
        api.currentIdentity = identity.copy(email = "new@example.test", accountId = UUID.randomUUID())
        release.complete(Unit); first.await(); second.await()
        assertEquals("new@example.test", repo.state.value.identity!!.email); assertEquals(1, api.meCalls)
    }
    @Test fun changedServerRolesAdvanceEpochAndPreventReplay() = runTest {
        val api = Api(); val repo = AuthRepository(api, MemoryStore()); repo.login(identity.email, "password")
        val previous = repo.state.value.epoch; api.currentIdentity = identity.copy(roles = setOf(Role.CUSTOMER, Role.ADMIN))
        failure(Failure.UNAUTHORIZED) { repo.request("GET", "/api/v1/customers/me") }
        assertTrue(repo.state.value.epoch > previous); assertEquals(1, api.requests)
        assertEquals(setOf(Role.CUSTOMER, Role.ADMIN), repo.state.value.identity!!.roles)
    }
    @Test fun delayed401CannotInvalidateDifferentAccount() = runTest {
        val api = Api(); val repo = AuthRepository(api, MemoryStore()); repo.login(identity.email, "password")
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.onRequest = { started.complete(Unit); release.await() }
        val request = async { failure(Failure.STALE) { repo.request("GET", "/api/v1/customers/me") } }; started.await()
        api.currentIdentity = identity.copy(accountId = UUID.randomUUID()); repo.login("other@example.test", "password")
        release.complete(Unit); request.await()
        assertEquals(SessionStatus.AUTHENTICATED, repo.state.value.status); assertEquals(0, api.refreshes)
    }
    @Test fun forbiddenRequestDoesNotRotateOrDestroySession() = runTest {
        val api = Api(); val repo = AuthRepository(api, MemoryStore()); repo.login(identity.email, "password")
        api.requestFailure = Failure.FORBIDDEN
        failure(Failure.FORBIDDEN) { repo.request("GET", "/api/v1/customers/me") }
        assertEquals(0, api.refreshes); assertEquals(SessionStatus.AUTHENTICATED, repo.state.value.status)
    }
    @Test fun secondUnauthorizedGetEndsSessionWithoutAnotherRefresh() = runTest {
        val api = Api(); val repo = AuthRepository(api, MemoryStore()); repo.login(identity.email, "password")
        api.requestFailure = Failure.UNAUTHORIZED
        failure(Failure.UNAUTHORIZED) { repo.request("GET", "/api/v1/customers/me") }
        assertEquals(1, api.refreshes); assertEquals(2, api.requests)
        assertEquals(SessionStatus.SESSION_EXPIRED, repo.state.value.status)
    }
    @Test fun serverLogoutCanBeRetriedAfterFallbackRemovedTheDiskCredential() = runTest {
        val api = Api()
        val store = MemoryStore()
        val auth = AuthRepository(api, store)
        auth.login(identity.email, "test")
        store.failSave = { it.recovery == Recovery.LOGOUT_PENDING }
        api.logoutFailure = Failure.NETWORK
        auth.logout()
        assertNull(store.value)
        assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
        api.logoutFailure = null
        auth.logout()
        assertEquals(2, api.logoutCalls)
        assertEquals(tokens().refresh, api.logoutToken)
        assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
    }

    @Test fun failedLogoutMarkerCannotRestoreReadyCredentialOnRestart() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store); repo.login(identity.email, "password")
        store.failSave = { it.recovery == Recovery.LOGOUT_PENDING }
        repo.logout()
        assertNull(store.value); assertEquals(1, api.logoutCalls)
        assertEquals(LogoutResult.CONFIRMED, repo.state.value.logoutResult)
        val restarted = AuthRepository(api, store); restarted.bootstrap()
        assertEquals(SessionStatus.ANONYMOUS, restarted.state.value.status); assertEquals(0, api.refreshes)
    }
    @Test fun logoutTriesBothLocalFallbacksAndAvailableServerRevocation() = runTest {
        fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        for (readFails in listOf(false, true)) for (fileFails in listOf(false, true)) {
            for (keyFails in listOf(false, true)) for (serverFails in listOf(false, true)) {
                var ciphertext: ByteArray? = null
                var faulted = false
                var fileAttempts = 0
                var keyAttempts = 0
                val blob = object : AtomicBlob {
                    override fun read(): ByteArray? { check(!faulted || !readFails); return ciphertext }
                    override fun replace(bytes: ByteArray) { check(!faulted); ciphertext = bytes }
                    override fun delete() {
                        if (faulted) { fileAttempts++; check(!fileFails) }
                        ciphertext = null
                    }
                }
                val keys = object : SecretKeyProvider {
                    private var key = newKey()
                    override fun get(): SecretKey = key
                    override fun delete() {
                        if (faulted) { keyAttempts++; check(!keyFails) }
                        key = newKey()
                    }
                }
                val api = Api()
                val auth = AuthRepository(api, EncryptedSessionStore(blob, keys))
                auth.login(identity.email, "test")
                if (serverFails) api.logoutFailure = Failure.NETWORK
                faulted = true
                auth.logout()
                assertNull(auth.state.value.identity)
                assertEquals(1, api.logoutCalls)
                assertEquals(tokens().refresh, api.logoutToken)
                assertTrue(fileAttempts > 0)
                assertTrue(keyAttempts > 0)
                if (!fileFails && !keyFails && !serverFails) {
                    assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
                } else {
                    assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
                    assertEquals(if (fileFails || keyFails) Failure.STORAGE else Failure.NETWORK, auth.state.value.failure)
                }
                faulted = false
                if (!serverFails) api.refreshFailure = Failure.UNAUTHORIZED
                val restarted = AuthRepository(api, EncryptedSessionStore(blob, keys))
                restarted.bootstrap()
                assertEquals(fileFails && keyFails && serverFails, restarted.state.value.identity != null)
                assertEquals(if (fileFails && keyFails) 1 else 0, api.refreshes)
            }
        }
    }

    @Test fun unreadableLogoutWithoutACapturedTokenDoesNotClaimSuccess() = runTest {
        val api = Api()
        val backing = MemoryStore().apply {
            save(StoredRefresh(tokens().refresh, tokens().refreshExpiresAt, Recovery.READY))
        }
        val store = object : SessionStore by backing {
            override fun load(): StoredRefresh? = throw AuthException(Failure.STORAGE)
        }
        val auth = AuthRepository(api, store)
        auth.logout()
        assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
        assertEquals(Failure.STORAGE, auth.state.value.failure)
        assertNull(backing.value)
        assertEquals(0, api.logoutCalls)
    }
    @Test fun failedMeAfterSuccessfulRotationNeverExposesStoredIdentity() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store); repo.login(identity.email, "password")
        api.onMe = { throw AuthException(Failure.PROTOCOL) }
        failure(Failure.PROTOCOL) { repo.request("GET", "/api/v1/customers/me") }
        assertEquals(Recovery.READY, store.value!!.recovery)
        assertEquals(tokens(2).refresh, store.value!!.token)
        assertNull(repo.state.value.identity); assertEquals(SessionStatus.SESSION_EXPIRED, repo.state.value.status)
    }

}
