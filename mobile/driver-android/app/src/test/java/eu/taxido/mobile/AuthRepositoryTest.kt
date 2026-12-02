package eu.taxido.mobile

import eu.taxido.mobile.core.security.AtomicBlob
import eu.taxido.mobile.core.security.EncryptedSessionStore
import eu.taxido.mobile.core.security.SecretKeyProvider

import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.auth.LogoutResult
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.auth.authorizes
import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.model.Role
import eu.taxido.mobile.core.model.Tokens
import eu.taxido.mobile.core.network.AuthApi
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.network.OfferQuery
import eu.taxido.mobile.core.security.Recovery
import eu.taxido.mobile.core.security.SessionStore
import eu.taxido.mobile.core.security.StoredRefresh
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.app.AuthViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test

class AuthRepositoryTest {
    private val identity = Identity(UUID.fromString("23e4567e-e89b-12d3-a456-426614174000"), "driver@example.test", setOf(Role.DRIVER))
    private fun tokens(index: Int = 1) = Tokens("a".repeat(42) + index, Instant.now().plusSeconds(900), "r".repeat(42) + index, Instant.now().plusSeconds(86400))
    private class MemoryStore : SessionStore {
        var value: StoredRefresh? = null
        var failSave: ((StoredRefresh) -> Boolean)? = null
        var failClear = false
        val writes = mutableListOf<Recovery>()
        override fun load() = value
        override fun save(value: StoredRefresh) {
            if (failSave?.invoke(value) == true) throw AuthException(Failure.STORAGE)
            this.value = value; writes += value.recovery
        }
        override fun clear() { if (failClear) throw AuthException(Failure.STORAGE); value = null }
    }
    private class EncryptedFixture {
        var bytes: ByteArray? = null
        var failReadOnce = false
        var failDelete = false
        var failKeyDelete = false
        var failWrite = false
        var onRead: (() -> Unit)? = null
        var onWrite: (() -> Unit)? = null
        var onDelete: (() -> Unit)? = null
        var fileDeletes = 0
        var keyDeletes = 0
        private fun newKey() = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        private var key = newKey()
        private val blob = object : AtomicBlob {
            override fun read(): ByteArray? {
                onRead?.invoke()
                if (failReadOnce) { failReadOnce = false; throw IllegalStateException("Injected read failure") }
                return bytes
            }
            override fun replace(bytes: ByteArray) { onWrite?.invoke(); check(!failWrite); this@EncryptedFixture.bytes = bytes }
            override fun delete() {
                fileDeletes++
                onDelete?.invoke()
                check(!failDelete)
                bytes = null
            }
        }
        private val keys = object : SecretKeyProvider {
            override fun get() = key
            override fun delete() {
                keyDeletes++
                check(!failKeyDelete)
                key = newKey()
            }
        }
        fun store() = EncryptedSessionStore(blob, keys)
    }
    private inner class Api : AuthApi {
        var issued = tokens()
        var currentIdentity = identity
        var refreshes = 0
        var mutations = 0
        var requests = 0
        val queries = mutableListOf<OfferQuery?>()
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
        var onLogout: (suspend () -> Unit)? = null
        override suspend fun login(email: String, password: String, epoch: Long): Tokens {
            loginCalls++; onLogin?.invoke(); loginFailure?.let { throw AuthException(it) }; return issued
        }
        override suspend fun refresh(token: String, epoch: Long): Tokens {
            refreshes++; onRefresh?.invoke(); refreshFailure?.let { throw AuthException(it) }; issued = tokens(2); return issued
        }
        override suspend fun me(access: String, epoch: Long): Identity { meCalls++; onMe?.invoke(); return currentIdentity }
        override suspend fun logout(refresh: String, epoch: Long) { logoutCalls++; logoutToken = refresh; onLogout?.invoke(); logoutFailure?.let { throw AuthException(it) } }
        override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?): String {
            queries += query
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
            val stale = async { failure(Failure.STALE) { auth.request("GET", "/api/v1/drivers/me") } }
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
                auth.request("GET", "/api/v1/drivers/me")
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
                val request = async(main) { failure(Failure.STALE) { auth.request("GET", "/api/v1/drivers/me") } }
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
        val request = launch { failure(Failure.STALE) { auth.request("GET", "/api/v1/drivers/me") } }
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
        val request = launch { auth.request("GET", "/api/v1/drivers/me") }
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
                    failure(Failure.UNAUTHORIZED) { auth.request("GET", "/api/v1/drivers/me") }
                    assertEquals(0, api.refreshes)
                }
                "revocation" -> {
                    api.refreshFailure = Failure.UNAUTHORIZED
                    failure(Failure.UNAUTHORIZED) { auth.request("GET", "/api/v1/drivers/me") }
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

    @Test fun repeatedMeWithSameBearerCannotMasqueradeAsRotationForAnOutstanding401() = runTest {
        val api = Api()
        val auth = AuthRepository(api, MemoryStore())
        auth.login(identity.email, "test")
        val original = auth.state.value
        val firstRequest = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        api.onRequest = { firstRequest.complete(Unit); release.await() }
        val request = async { auth.request("GET", "/api/v1/drivers/me") }
        firstRequest.await()
        assertTrue(auth.revalidate())
        assertEquals(original.revision, auth.state.value.revision)
        release.complete(Unit)
        assertEquals("{}", request.await())
        assertEquals(1, api.refreshes)
        assertEquals(2, api.requests)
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
        assertTrue(repo.revalidate())
        assertEquals(before + 2, api.meCalls); assertEquals(0, api.refreshes); assertEquals(0, api.mutations)
        assertEquals(SessionStatus.AUTHENTICATED, repo.state.value.status); assertEquals(epoch, repo.state.value.epoch)
        assertEquals(Recovery.READY, store.value!!.recovery)
    }
    @Test fun foregroundMeOutagePreservesCredentialsAndRecoversWithoutLoginOrRotation() = runTest {
        for (reason in listOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.RATE_LIMITED)) {
            val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store)
            repo.login(identity.email, "synthetic-password")
            val before = repo.state.value; val saved = store.value; val calls = api.meCalls
            api.onMe = { throw AuthException(reason) }
            repo.revalidate()
            assertEquals(calls + if (reason == Failure.NETWORK) 2 else 1, api.meCalls)
            assertEquals(before, repo.state.value); assertEquals(saved, store.value)
            assertEquals(0, api.refreshes); assertEquals(0, api.mutations)
            api.onMe = null; repo.revalidate()
            assertEquals(SessionStatus.AUTHENTICATED, repo.state.value.status)
            assertEquals(before.epoch, repo.state.value.epoch); assertEquals(identity, repo.state.value.identity)
            assertEquals(1, api.loginCalls); assertEquals(0, api.refreshes)
        }
    }
    @Test fun preservedCredentialsAreNotSuccessfulFreshIdentityVerification() = runTest {
        for (reason in listOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.RATE_LIMITED)) {
            val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store)
            repo.login(identity.email, "synthetic-password")
            val before = repo.state.value; val saved = store.value
            api.onMe = { throw AuthException(reason) }
            assertEquals(false, repo.revalidate())
            assertEquals(before, repo.state.value); assertEquals(saved, store.value)
            assertEquals(0, api.refreshes); assertEquals(0, api.mutations)
            api.onMe = null
            assertEquals(true, repo.revalidate())
        }
    }
    @Test fun freshIdentityAfterSafeRotationCanAuthorizeRevalidation() = runTest {
        val api = Api(); val repo = AuthRepository(api, MemoryStore())
        assertFalse(repo.revalidate())
        repo.login(identity.email, "synthetic-password")
        val before = api.meCalls; val epoch = repo.state.value.epoch
        api.onMe = { if (api.meCalls == before + 1) throw AuthException(Failure.UNAUTHORIZED) }
        assertTrue(repo.revalidate())
        assertEquals(before + 2, api.meCalls); assertEquals(1, api.refreshes)
        assertEquals(epoch, repo.state.value.epoch); assertEquals(identity, repo.state.value.identity)
        assertEquals(0, api.mutations)
    }
    @Test fun foregroundMeStillFailsClosedOnRejectedAccessAndInvalidResponses() = runTest {
        for (reason in listOf(Failure.FORBIDDEN, Failure.PROTOCOL)) {
            val api = Api(); val repo = AuthRepository(api, MemoryStore()); repo.login(identity.email, "synthetic-password")
            val before = api.meCalls
            api.onMe = { throw AuthException(reason) }
            assertFalse(repo.revalidate())
            assertEquals(before + 1, api.meCalls)
            assertEquals(SessionStatus.SESSION_EXPIRED, repo.state.value.status); assertEquals(reason, repo.state.value.failure)
            assertEquals(0, api.refreshes); assertEquals(0, api.mutations)
        }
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
    @Test fun shiftReadOutagePreservesSessionWithoutRefreshAndCanRecover() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store)
        repo.login(identity.email, "synthetic-password"); val epoch = repo.state.value.epoch
        api.onMe = { throw AuthException(Failure.NETWORK) }
        failure(Failure.NETWORK) { repo.verifyIdentity(epoch) }
        assertEquals(SessionStatus.AUTHENTICATED, repo.state.value.status); assertEquals(0, api.refreshes)
        assertEquals(Recovery.READY, store.value!!.recovery)
        api.onMe = null; repo.verifyIdentity(epoch); assertEquals(identity, repo.state.value.identity)
    }
    @Test fun shiftRead401UsesExistingRotationMarkerAndNeverReusesUncertainRefresh() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store)
        repo.login(identity.email, "synthetic-password"); val epoch = repo.state.value.epoch
        api.onMe = { if (api.refreshes == 0) throw AuthException(Failure.UNAUTHORIZED) }
        api.onRefresh = { assertEquals(Recovery.ROTATING, store.value!!.recovery) }
        api.refreshFailure = Failure.NETWORK
        failure(Failure.NETWORK) { repo.verifyIdentity(epoch) }
        assertEquals(1, api.refreshes); assertEquals(SessionStatus.SESSION_EXPIRED, repo.state.value.status)
        failure(Failure.UNAUTHORIZED) { repo.verifyIdentity(epoch) }; assertEquals(1, api.refreshes)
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
            failure(Failure.UNAUTHORIZED) { repo.request(method, "/api/v1/bookings") }
            assertEquals(1, api.mutations); assertEquals(1, api.refreshes)
        }
    }
    @Test fun safeRefreshReplayPreservesTypedOfferQuery() = runTest {
        val api = Api(); val repo = AuthRepository(api, MemoryStore()); repo.login(identity.email, "password")
        val query = OfferQuery(3, 20)
        assertEquals("{}", repo.request("GET", "/api/v1/drivers/me/offers", query = query))
        assertEquals(listOf(query, query), api.queries); assertEquals(1, api.refreshes)
    }
    @Test fun responseLossLeavesDurableMarkerAndRestartDoesNotReuseToken() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store)
        repo.login(identity.email, "password"); api.refreshFailure = Failure.NETWORK
        failure(Failure.NETWORK) { repo.request("GET", "/api/v1/customers/me") }
        assertEquals(Recovery.ROTATING, store.value!!.recovery)
        val restarted = AuthRepository(api, store); restarted.bootstrap()
        assertEquals(1, api.refreshes); assertEquals(SessionStatus.SESSION_EXPIRED, restarted.state.value.status)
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
        val previous = repo.state.value.epoch; api.currentIdentity = identity.copy(roles = setOf(Role.CUSTOMER))
        failure(Failure.UNAUTHORIZED) { repo.request("GET", "/api/v1/customers/me") }
        assertTrue(repo.state.value.epoch > previous); assertEquals(1, api.requests)
        assertEquals(setOf(Role.CUSTOMER), repo.state.value.identity!!.roles)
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
    @Test fun failedMeAfterSuccessfulRotationNeverExposesStoredIdentity() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store); repo.login(identity.email, "password")
        api.onMe = { throw AuthException(Failure.PROTOCOL) }
        failure(Failure.PROTOCOL) { repo.request("GET", "/api/v1/customers/me") }
        assertEquals(Recovery.READY, store.value!!.recovery)
        assertEquals(tokens(2).refresh, store.value!!.token)
        assertNull(repo.state.value.identity); assertEquals(SessionStatus.SESSION_EXPIRED, repo.state.value.status)
    }
    @Test fun unreadableLogoutMarkerAndUndeletableBlobCannotRestoreAfterKeyInvalidation() = runTest {
        var ciphertext: ByteArray? = null
        var failFile = false
        val blob = object : AtomicBlob {
            override fun read() = ciphertext
            override fun replace(bytes: ByteArray) { check(!failFile); ciphertext = bytes }
            override fun delete() { check(!failFile); ciphertext = null }
        }
        fun newKey() = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val keys = object : SecretKeyProvider {
            private var key = newKey()
            override fun get() = key
            override fun delete() { key = newKey() }
        }
        val api = Api().apply { logoutFailure = Failure.NETWORK }
        val auth = AuthRepository(api, EncryptedSessionStore(blob, keys))
        auth.login(identity.email, "test")
        val original = requireNotNull(ciphertext).copyOf()
        failFile = true
        auth.logout()
        assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
        assertArrayEquals(original, ciphertext)
        // The replacement process can read the file, but must be unable to use its token.
        failFile = false
        val restarted = AuthRepository(api, EncryptedSessionStore(blob, keys))
        restarted.bootstrap()
        assertEquals(0, api.refreshes)
        assertNull(restarted.state.value.identity)
        assertEquals(1, api.logoutCalls)
    }
    @Test fun totalLocalInvalidationFailureStillAttemptsServerAndReportsStorageIfUnconfirmed() = runTest {
        val api = Api().apply { logoutFailure = Failure.NETWORK }
        val store = MemoryStore()
        val auth = AuthRepository(api, store)
        auth.login(identity.email, "test")
        store.failSave = { it.recovery == Recovery.LOGOUT_PENDING }
        store.failClear = true
        auth.logout()
        assertEquals(1, api.logoutCalls)
        assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
        assertEquals(Failure.STORAGE, auth.state.value.failure)
        assertNull(auth.state.value.identity)
        assertEquals(Recovery.READY, store.value?.recovery)
    }

    @Test fun transientLoadFailureStillCleansAndRevokesCapturedCredentialWithoutRestartRefresh() = runTest {
        for (fileFailure in listOf(false, true)) for (networkFailure in listOf(false, true)) {
            val fixture = EncryptedFixture()
            val api = Api()
            val auth = AuthRepository(api, fixture.store())
            auth.login(identity.email, "test")
            val original = requireNotNull(fixture.bytes).copyOf()
            fixture.fileDeletes = 0; fixture.keyDeletes = 0
            fixture.failReadOnce = true; fixture.failDelete = fileFailure
            if (networkFailure) api.logoutFailure = Failure.NETWORK
            auth.logout()
            assertEquals(1, api.logoutCalls)
            assertTrue(api.logoutToken == api.issued.refresh)
            assertTrue(fixture.fileDeletes > 0)
            assertTrue(fixture.keyDeletes > 0)
            if (fileFailure) {
                assertArrayEquals(original, fixture.bytes)
                assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
                assertEquals(Failure.STORAGE, auth.state.value.failure)
            } else if (networkFailure) {
                assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
                assertEquals(Failure.NETWORK, auth.state.value.failure)
                assertNull(auth.state.value.logoutResult)
            } else {
                assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
            }
            fixture.failDelete = false
            val restarted = AuthRepository(api, fixture.store())
            restarted.bootstrap()
            assertEquals(0, api.refreshes)
            assertNull(restarted.state.value.identity)
        }
    }

    @Test fun loadFailureWithoutCapturedCredentialStillCleansAndNeverInventsServerLogout() = runTest {
        val fixture = EncryptedFixture()
        fixture.store().save(StoredRefresh(tokens().refresh, tokens().refreshExpiresAt, Recovery.READY))
        fixture.failReadOnce = true
        val api = Api()
        val auth = AuthRepository(api, fixture.store())
        auth.logout()
        assertEquals(0, api.logoutCalls)
        assertTrue(fixture.keyDeletes > 0)
        assertNull(fixture.bytes)
        assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
        assertEquals(Failure.STORAGE, auth.state.value.failure)
    }

    @Test fun loadFailureOfAnyStoreStillAttemptsClearAndRevokesTheCapturedToken() = runTest {
        val backing = MemoryStore()
        var failLoad = false
        var clears = 0
        val store = object : SessionStore by backing {
            override fun load(): StoredRefresh? {
                check(!failLoad)
                return backing.load()
            }
            override fun clear() { clears++; backing.clear() }
        }
        val api = Api()
        val auth = AuthRepository(api, store)
        auth.login(identity.email, "test")
        clears = 0; failLoad = true
        auth.logout()
        assertTrue(clears > 0)
        assertNull(backing.value)
        assertEquals(1, api.logoutCalls)
        assertTrue(api.logoutToken == api.issued.refresh)
        assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
    }

    @Test fun allLoadCleanupMechanismsFailAndUncertainRevocationRemainAnExplicitResidualRisk() = runTest {
        val fixture = EncryptedFixture()
        val api = Api().apply { logoutFailure = Failure.NETWORK }
        val auth = AuthRepository(api, fixture.store())
        auth.login(identity.email, "test")
        val original = requireNotNull(fixture.bytes).copyOf()
        fixture.fileDeletes = 0; fixture.keyDeletes = 0
        fixture.failReadOnce = true; fixture.failDelete = true; fixture.failKeyDelete = true
        auth.logout()
        assertTrue(fixture.fileDeletes > 0)
        assertTrue(fixture.keyDeletes > 0)
        assertEquals(1, api.logoutCalls)
        assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
        assertEquals(Failure.STORAGE, auth.state.value.failure)
        assertNull(auth.state.value.identity)
        assertNull(auth.state.value.logoutResult)
        assertArrayEquals(original, fixture.bytes)
        fixture.failDelete = false; fixture.failKeyDelete = false
        val restarted = AuthRepository(api, fixture.store())
        restarted.bootstrap()
        assertEquals(1, api.refreshes)
        assertEquals(SessionStatus.AUTHENTICATED, restarted.state.value.status)
    }

    @Test fun failedDeviceRevocationCannotSkipRefreshLogoutOrMasqueradeAsItsRejection() = runTest {
        for (failure in listOf(Failure.NETWORK, Failure.UNAUTHORIZED)) {
            val api = Api()
            val store = MemoryStore()
            val auth = AuthRepository(api, store)
            auth.login(identity.email, "test")
            auth.revokeDevice = { _, _ -> throw AuthException(failure) }
            auth.logout()
            assertEquals(1, api.logoutCalls)
            assertNull(store.value)
            assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
            assertEquals(failure, auth.state.value.failure)
            assertNull(auth.state.value.logoutResult)
        }
    }

    @Test fun logoutDuringInFlightRefreshRevokesTheOriginalFamilyWithoutRestoringIdentity() = runTest {
        val api = Api()
        val store = MemoryStore()
        val auth = AuthRepository(api, store)
        auth.login(identity.email, "test")
        val originalRefresh = api.issued.refresh
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        api.onRefresh = { entered.complete(Unit); release.await() }
        val request = async {
            try { auth.request("GET", "/api/v1/drivers/me"); fail("Expected stale request") }
            catch (error: AuthException) { assertEquals(Failure.STALE, error.failure) }
        }
        entered.await()
        val logout = async { auth.logout() }
        testScheduler.runCurrent()
        assertEquals(SessionStatus.LOGGING_OUT, auth.state.value.status)
        assertNull(auth.state.value.identity)
        release.complete(Unit)
        request.await(); logout.await()
        assertEquals(1, api.refreshes)
        assertEquals(1, api.requests)
        assertEquals(1, api.logoutCalls)
        assertTrue(api.logoutToken == originalRefresh)
        assertNull(store.value)
        assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
        assertNull(auth.state.value.identity)
    }

    @Test fun cancelledLogoutWaitingForRotatedReadyStillRevokesAndPreventsBootstrapRefresh() = runTest {
        val fixture = EncryptedFixture()
        val api = Api()
        val auth = AuthRepository(api, fixture.store())
        auth.login(identity.email, "test")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        api.onMe = { entered.complete(Unit); release.await() }
        val request = async { failure(Failure.STALE) { auth.request("GET", "/api/v1/drivers/me") } }
        entered.await()
        assertEquals(Recovery.READY, fixture.store().load()!!.recovery)
        val rotated = api.issued.refresh
        val owner = Job()
        val logout = CoroutineScope(owner + StandardTestDispatcher(testScheduler)).launch { auth.logout() }
        testScheduler.runCurrent()
        assertEquals(SessionStatus.LOGGING_OUT, auth.state.value.status)
        assertFalse(logout.isCompleted)
        owner.cancel()
        release.complete(Unit)
        request.await(); logout.join()
        val refreshes = api.refreshes
        val restarted = AuthRepository(api, fixture.store())
        restarted.bootstrap()
        assertEquals("Cancelled logout must never refresh persisted READY", refreshes, api.refreshes)
        assertEquals(SessionStatus.ANONYMOUS, restarted.state.value.status)
        assertEquals(1, api.logoutCalls)
        assertTrue(api.logoutToken == rotated)
        assertTrue(fixture.keyDeletes > 0)
        assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
        assertNull(auth.state.value.identity)
    }

    @Test fun cancelledLogoutAtLocalBoundariesStillRevokesCapturedCredential() = runTest {
        for (point in listOf("accepted", "load", "marker", "cleanup")) {
            val fixture = EncryptedFixture()
            val api = Api()
            val owner = Job()
            var armed = false
            val transport = object : AuthApi by api {
                override fun cancelBefore(epoch: Long) { if (armed && point == "accepted") owner.cancel() }
            }
            val auth = AuthRepository(transport, fixture.store())
            auth.login(identity.email, "test")
            fixture.onRead = { if (point == "load") owner.cancel() }
            fixture.onWrite = { if (point == "marker") owner.cancel() }
            fixture.onDelete = { if (point == "cleanup") owner.cancel() }
            fixture.failWrite = point == "cleanup"
            armed = true
            val logout = CoroutineScope(owner + StandardTestDispatcher(testScheduler)).launch { auth.logout() }
            logout.join()
            assertTrue("Cancellation boundary was not exercised: $point", owner.isCancelled)
            assertEquals(1, api.logoutCalls)
            assertTrue(api.logoutToken == api.issued.refresh)
            assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
            assertNull(fixture.bytes)
            assertNull(auth.state.value.identity)
            fixture.failWrite = false
            val restarted = AuthRepository(api, fixture.store())
            restarted.bootstrap()
            assertEquals(0, api.refreshes)
            assertEquals(SessionStatus.ANONYMOUS, restarted.state.value.status)
        }
    }

    @Test fun cancelledLogoutDuringRevocationPreservesMarkerAndExactServerOutcome() = runTest {
        for (serverFailure in listOf(null, Failure.NETWORK, Failure.UNAUTHORIZED)) {
            val fixture = EncryptedFixture()
            val api = Api()
            val auth = AuthRepository(api, fixture.store())
            auth.login(identity.email, "test")
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            api.onLogout = { entered.complete(Unit); release.await() }
            api.logoutFailure = serverFailure
            val owner = Job()
            val logout = CoroutineScope(owner + StandardTestDispatcher(testScheduler)).launch { auth.logout() }
            entered.await()
            assertEquals(Recovery.LOGOUT_PENDING, fixture.store().load()!!.recovery)
            owner.cancel()
            auth.login("other@example.test", "test")
            assertEquals(1, api.loginCalls)
            release.complete(Unit)
            logout.join()
            if (serverFailure == Failure.NETWORK) {
                assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
                assertEquals(Failure.NETWORK, auth.state.value.failure)
                assertNull(auth.state.value.logoutResult)
            } else {
                assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status)
                assertEquals(if (serverFailure == null) LogoutResult.CONFIRMED else LogoutResult.CREDENTIAL_REJECTED,
                    auth.state.value.logoutResult)
            }
            val restarted = AuthRepository(api, fixture.store())
            restarted.bootstrap()
            assertEquals(0, api.refreshes)
            assertNull(restarted.state.value.identity)
            assertEquals(if (serverFailure == Failure.NETWORK) SessionStatus.LOGOUT_UNCONFIRMED else SessionStatus.ANONYMOUS,
                restarted.state.value.status)
            if (serverFailure == null) {
                val oldEpoch = auth.state.value.epoch
                api.currentIdentity = identity.copy(accountId = UUID.randomUUID(), email = "other@example.test")
                auth.login(api.currentIdentity.email, "test")
                assertEquals(api.currentIdentity, auth.state.value.identity)
                assertTrue(auth.state.value.epoch > oldEpoch)
            }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun cancelledLogoutRemoteDeadlinesStillAttemptRefreshRevocation() = runTest {
        for (deviceTimeout in listOf(false, true)) {
            val fixture = EncryptedFixture()
            val api = Api()
            val auth = AuthRepository(api, fixture.store())
            auth.login(identity.email, "test")
            if (deviceTimeout) auth.revokeDevice = { _, _ -> awaitCancellation() }
            else api.onLogout = { awaitCancellation() }
            val owner = Job()
            val logout = CoroutineScope(owner + StandardTestDispatcher(testScheduler)).launch { auth.logout() }
            testScheduler.runCurrent()
            owner.cancel()
            testScheduler.advanceTimeBy(29_999)
            assertFalse(logout.isCompleted)
            testScheduler.advanceTimeBy(1)
            testScheduler.runCurrent()
            logout.join()
            assertEquals(1, api.logoutCalls)
            assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
            assertEquals(Failure.NETWORK, auth.state.value.failure)
            assertNull(auth.state.value.logoutResult)
            assertNull(auth.state.value.identity)
            val restarted = AuthRepository(api, fixture.store())
            restarted.bootstrap()
            assertEquals(0, api.refreshes)
            assertNull(restarted.state.value.identity)
        }
    }

    @Test fun cancelledLogoutFallbacksKeepAliasIsolationAndExplicitTotalFailureLimit() = runTest {
        for (failure in listOf("none", "file", "file-and-key")) {
            val fixture = EncryptedFixture()
            val unrelated = EncryptedFixture()
            unrelated.store().save(StoredRefresh(tokens().refresh, tokens().refreshExpiresAt, Recovery.READY))
            val untouched = requireNotNull(unrelated.bytes).copyOf()
            val api = Api().apply { logoutFailure = Failure.NETWORK }
            val auth = AuthRepository(api, fixture.store())
            auth.login(identity.email, "test")
            val owner = Job()
            fixture.failWrite = true
            fixture.failDelete = failure != "none"
            fixture.failKeyDelete = failure == "file-and-key"
            fixture.onWrite = { owner.cancel() }
            val fileDeletes = fixture.fileDeletes
            val keyDeletes = fixture.keyDeletes
            CoroutineScope(owner + StandardTestDispatcher(testScheduler)).launch { auth.logout() }.join()
            assertTrue(owner.isCancelled)
            assertTrue(fixture.fileDeletes > fileDeletes)
            assertTrue(fixture.keyDeletes > keyDeletes)
            assertEquals(1, api.logoutCalls)
            assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, auth.state.value.status)
            assertEquals(if (failure == "none") Failure.NETWORK else Failure.STORAGE, auth.state.value.failure)
            assertNull(auth.state.value.logoutResult)
            assertNull(auth.state.value.identity)
            fixture.failWrite = false; fixture.failDelete = false; fixture.failKeyDelete = false
            val restarted = AuthRepository(api, fixture.store())
            restarted.bootstrap()
            if (failure == "file-and-key") {
                // Total local failure plus uncertain revocation remains outside the cancellation guarantee.
                assertEquals(1, api.refreshes)
                assertEquals(SessionStatus.AUTHENTICATED, restarted.state.value.status)
            } else {
                assertEquals(0, api.refreshes)
                assertNull(restarted.state.value.identity)
            }
            assertArrayEquals(untouched, unrelated.bytes)
            assertEquals(0, unrelated.keyDeletes)
            assertTrue(unrelated.store().load()!!.token == tokens().refresh)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun clearingViewModelOwnerDoesNotAbandonAcceptedLogout() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val models = ViewModelStore()
        try {
            val fixture = EncryptedFixture()
            val api = Api()
            val auth = AuthRepository(api, fixture.store())
            auth.login(identity.email, "test")
            val model = AuthViewModel(auth)
            models.put("auth", model)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            api.onLogout = { entered.complete(Unit); release.await() }
            val logout = model.viewModelScope.launch(StandardTestDispatcher(testScheduler)) { auth.logout() }
            entered.await()
            models.clear()
            assertTrue(logout.isCancelled)
            release.complete(Unit)
            logout.join()
            assertEquals(1, api.logoutCalls)
            assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
            val restarted = AuthRepository(api, fixture.store())
            restarted.bootstrap()
            assertEquals(0, api.refreshes)
            assertEquals(SessionStatus.ANONYMOUS, restarted.state.value.status)
        } finally { models.clear(); Dispatchers.resetMain() }
    }

    @Test fun deviceRevocationRunsAfterDurableLogoutMarkerAndBeforeRefreshLogout() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store); repo.login(identity.email, "password")
        var revoked = false
        repo.revokeDevice = { access, epoch ->
            assertEquals(Recovery.LOGOUT_PENDING, store.value!!.recovery); assertEquals(0, api.logoutCalls)
            assertEquals(tokens().access, access); assertEquals(repo.state.value.epoch, epoch); revoked = true
        }
        repo.logout(); assertTrue(revoked); assertEquals(1, api.logoutCalls)
    }
}
