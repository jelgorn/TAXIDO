package eu.taxido.mobile

import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.auth.LogoutResult
import eu.taxido.mobile.core.auth.SessionStatus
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AuthRepositoryTest {
    private val identity = Identity(UUID.fromString("23e4567e-e89b-12d3-a456-426614174000"), "driver@example.test", setOf(Role.DRIVER))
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
        val queries = mutableListOf<OfferQuery?>()
        var logoutCalls = 0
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
        override suspend fun refresh(token: String, epoch: Long): Tokens {
            refreshes++; onRefresh?.invoke(); refreshFailure?.let { throw AuthException(it) }; issued = tokens(2); return issued
        }
        override suspend fun me(access: String, epoch: Long): Identity { meCalls++; onMe?.invoke(); return currentIdentity }
        override suspend fun logout(refresh: String, epoch: Long) { logoutCalls++; logoutFailure?.let { throw AuthException(it) } }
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
    @Test fun foregroundMeStillFailsClosedAfterBoundedOutageAndDoesNotRetryOtherErrors() = runTest {
        for (reason in listOf(Failure.NETWORK, Failure.FORBIDDEN, Failure.UNAVAILABLE, Failure.PROTOCOL)) {
            val api = Api(); val repo = AuthRepository(api, MemoryStore()); repo.login(identity.email, "synthetic-password")
            val before = api.meCalls
            api.onMe = { throw AuthException(reason) }
            repo.revalidate()
            assertEquals(before + if (reason == Failure.NETWORK) 2 else 1, api.meCalls)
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
    @Test fun failedLogoutMarkerCannotRestoreReadyCredentialOnRestart() = runTest {
        val api = Api(); val store = MemoryStore(); val repo = AuthRepository(api, store); repo.login(identity.email, "password")
        store.failSave = { it.recovery == Recovery.LOGOUT_PENDING }
        repo.logout()
        assertNull(store.value); assertEquals(0, api.logoutCalls)
        assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, repo.state.value.status)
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
