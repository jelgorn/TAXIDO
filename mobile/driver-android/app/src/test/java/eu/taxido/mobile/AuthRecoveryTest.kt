package eu.taxido.mobile

import eu.taxido.mobile.core.auth.AuthRepository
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
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** DRIVER-RECOVERY-02: an outage never signs the driver out; a possibly consumed token is never replayed. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AuthRecoveryTest {
    private val driver = Identity(UUID.randomUUID(), "driver@example.test", setOf(Role.DRIVER))
    private class Store : SessionStore {
        var value: StoredRefresh? = null
        override fun load() = value
        override fun save(value: StoredRefresh) { this.value = value }
        override fun clear() { value = null }
    }
    private inner class Api : AuthApi {
        var issued = 0
        var refreshFailure: AuthException? = null
        var meFailure: AuthException? = null
        var requestUnauthorized = false
        var me = driver
        val sent = mutableListOf<String>()
        private fun tokens() = (++issued).let { Tokens("a".repeat(40) + it.toString().padStart(3, '0'), Instant.now().plusSeconds(900),
            "r".repeat(40) + it.toString().padStart(3, '0'), Instant.now().plusSeconds(86_400)) }
        override suspend fun login(email: String, password: String, epoch: Long) = tokens()
        override suspend fun refresh(token: String, epoch: Long): Tokens {
            refreshFailure?.let { if (!it.unsent) sent += token; throw it }
            sent += token
            return tokens()
        }
        override suspend fun me(access: String, epoch: Long): Identity { meFailure?.let { throw it }; return me }
        override suspend fun logout(token: String, epoch: Long) = Unit
        override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?): String {
            if (requestUnauthorized) { requestUnauthorized = false; throw AuthException(Failure.UNAUTHORIZED) }
            return "{}"
        }
        override fun cancelBefore(epoch: Long) = Unit
    }
    private val unsent = AuthException(Failure.NETWORK, unsent = true)
    private suspend fun signedIn(api: Api, store: Store): AuthRepository {
        val auth = AuthRepository(api, store, currentCoroutineContext()[ContinuationInterceptor] as CoroutineDispatcher)
        auth.login(driver.email, "synthetic")
        return auth
    }
    private fun restarted(api: Api, store: Store, dispatcher: CoroutineDispatcher) = AuthRepository(api, store, dispatcher)

    @Test fun startingWithoutInternetKeepsTheSessionAndRecoversByItself() = runTest {
        val api = Api(); val store = Store(); signedIn(api, store)
        val auth = restarted(api, store, currentCoroutineContext()[ContinuationInterceptor] as CoroutineDispatcher)
        api.refreshFailure = unsent
        auth.bootstrap()
        assertEquals(SessionStatus.BOOTSTRAPPING, auth.state.value.status)
        assertEquals(Failure.NETWORK, auth.state.value.failure)
        assertEquals(Recovery.READY, store.value?.recovery)
        val job = launch { auth.recoverWhenUnavailable() }
        advanceTimeBy(5_000); runCurrent()
        api.refreshFailure = null
        advanceTimeBy(40_000); runCurrent()
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        assertEquals(1, api.sent.size)
        job.cancel()
    }

    @Test fun expiredAccessDuringAnOutageKeepsTheOwnerAndResumes() = runTest {
        val api = Api(); val store = Store(); val auth = signedIn(api, store)
        val epoch = auth.state.value.epoch
        api.requestUnauthorized = true; api.refreshFailure = unsent
        try { auth.request("GET", "/api/v1/drivers/me"); fail() } catch (e: AuthException) { assertEquals(Failure.NETWORK, e.failure) }
        assertEquals(SessionStatus.REFRESHING, auth.state.value.status)
        assertEquals(epoch, auth.state.value.epoch)
        try { auth.request("GET", "/api/v1/drivers/me"); fail() } catch (e: AuthException) { assertEquals(Failure.NETWORK, e.failure) }
        api.refreshFailure = null
        auth.retryInterrupted()
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        assertEquals(epoch, auth.state.value.epoch)
    }

    @Test fun aLostRefreshReplyAsksToSignInAndNeverReplaysTheToken() = runTest {
        val api = Api(); val store = Store(); val auth = signedIn(api, store)
        api.requestUnauthorized = true; api.refreshFailure = AuthException(Failure.NETWORK)
        try { auth.request("GET", "/api/v1/drivers/me"); fail() } catch (_: AuthException) { }
        assertEquals(SessionStatus.SESSION_EXPIRED, auth.state.value.status)
        // The consumed token stays marked; a later start discards it without sending it.
        assertEquals(Recovery.ROTATING, store.value?.recovery)
        api.refreshFailure = null
        auth.retryInterrupted()
        assertEquals(1, api.sent.size)
    }

    @Test fun profileFailureAfterRotationKeepsTheNewToken() = runTest {
        val api = Api(); val store = Store(); val auth = signedIn(api, store)
        api.requestUnauthorized = true; api.meFailure = AuthException(Failure.UNAVAILABLE)
        try { auth.request("GET", "/api/v1/drivers/me"); fail() } catch (_: AuthException) { }
        assertEquals(SessionStatus.REFRESHING, auth.state.value.status)
        assertEquals("r".repeat(40) + "002", store.value?.token)
        api.meFailure = null
        auth.retryInterrupted()
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        assertEquals(api.sent.size, api.sent.toSet().size)
    }

    @Test fun processDeathDuringRotationRequiresSigningIn() = runTest {
        val api = Api(); val store = Store(); signedIn(api, store)
        store.value = store.value!!.withRecovery(Recovery.ROTATING)
        val auth = restarted(api, store, currentCoroutineContext()[ContinuationInterceptor] as CoroutineDispatcher)
        auth.bootstrap()
        assertEquals(SessionStatus.SESSION_EXPIRED, auth.state.value.status)
        assertTrue(api.sent.isEmpty())
    }

    @Test fun concurrentRequestsRotateOnce() = runTest {
        val api = Api(); val store = Store(); val auth = signedIn(api, store)
        api.requestUnauthorized = true
        (1..5).map { async { runCatching { auth.request("GET", "/api/v1/drivers/me") } } }.awaitAll()
        assertEquals(1, api.sent.size)
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
    }

    @Test fun aRevokedSessionIsSignedOut() = runTest {
        val api = Api(); val store = Store(); val auth = signedIn(api, store)
        api.requestUnauthorized = true; api.refreshFailure = AuthException(Failure.UNAUTHORIZED)
        try { auth.request("GET", "/api/v1/drivers/me"); fail() } catch (_: AuthException) { }
        assertEquals(SessionStatus.SESSION_EXPIRED, auth.state.value.status)
        assertEquals(Recovery.ROTATING, store.value?.recovery)
    }

    @Test fun logoutDuringRecoveryWinsAndAnotherAccountStartsClean() = runTest {
        val api = Api(); val store = Store(); val auth = signedIn(api, store)
        api.requestUnauthorized = true; api.refreshFailure = unsent
        try { auth.request("GET", "/api/v1/drivers/me"); fail() } catch (_: AuthException) { }
        val job = launch { auth.recoverWhenUnavailable() }
        api.refreshFailure = null
        auth.logout()
        advanceTimeBy(40_000); runCurrent()
        assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status)
        assertNull(store.value)
        val other = Identity(UUID.randomUUID(), "other@example.test", setOf(Role.DRIVER))
        api.me = other
        auth.login(other.email, "synthetic")
        assertEquals(other, auth.state.value.identity)
        job.cancel()
    }
}
