package eu.taxido.mobile.core.auth

import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.model.Tokens
import eu.taxido.mobile.core.network.AuthApi
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.network.OfferQuery
import eu.taxido.mobile.core.security.Recovery
import eu.taxido.mobile.core.security.SessionStore
import eu.taxido.mobile.core.security.StoredRefresh
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class SessionStatus { BOOTSTRAPPING, ANONYMOUS, AUTHENTICATED, REFRESHING, SESSION_EXPIRED, LOGGING_OUT, LOGOUT_UNCONFIRMED }
enum class LogoutResult { CONFIRMED, CREDENTIAL_REJECTED, LOCAL_ONLY }
data class SessionState(
    val status: SessionStatus = SessionStatus.BOOTSTRAPPING,
    val identity: Identity? = null,
    val epoch: Long = 0,
    val busy: Boolean = false,
    val failure: Failure? = null,
    val logoutResult: LogoutResult? = null,
    val revision: Long = 0,
)

/** One instance per Application. Auth mutations share one mutex, including refresh and logout. */
class AuthRepository(private val api: AuthApi, private val store: SessionStore) {
    private val requests = AtomicLong()
    val httpRequests get() = requests.get()
    private suspend fun <T> http(call: suspend () -> T): T { requests.incrementAndGet(); return call() }
    // Installed by the Application; uses the captured bearer once, without refresh/replay.
    var revokeDevice: (suspend (String, Long) -> Unit)? = null
    private class Active(val tokens: Tokens, val identity: Identity, val epoch: Long, val revision: Long)
    private val operations = Mutex()
    private val guard = Any()
    private var epoch = 0L
    private var revision = 0L
    private var credentialRevision = 0L
    private var active: Active? = null
    private val mutable = MutableStateFlow(SessionState())
    val state = mutable.asStateFlow()

    private fun checkEpoch(expected: Long) { if (epoch != expected) throw AuthException(Failure.STALE) }
    private fun begin(status: SessionStatus, busy: Boolean = false): Long = synchronized(guard) {
        epoch++
        active = null
        api.cancelBefore(epoch)
        mutable.value = SessionState(status, epoch = epoch, busy = busy)
        epoch
    }
    private fun update(expected: Long, block: () -> Unit) = synchronized(guard) { checkEpoch(expected); block() }
    private fun snapshot(): Active = synchronized(guard) {
        active ?: throw AuthException(Failure.UNAUTHORIZED)
    }
    private fun commit(tokens: Tokens, identity: Identity, expected: Long) = update(expected) {
        active = Active(tokens, identity, epoch, ++revision)
        mutable.value = SessionState(SessionStatus.AUTHENTICATED, identity, epoch, revision = ++credentialRevision)
    }
    private fun expire(expected: Long, failure: Failure) = synchronized(guard) {
        if (epoch != expected) return@synchronized
        active = null
        epoch++
        api.cancelBefore(epoch)
        mutable.value = SessionState(SessionStatus.SESSION_EXPIRED, epoch = epoch, failure = failure)
    }
    private fun Exception.failure() = when (this) {
        is AuthException -> failure
        is TimeoutCancellationException -> Failure.NETWORK
        else -> Failure.STORAGE
    }

    suspend fun bootstrap() {
        val expected = begin(SessionStatus.BOOTSTRAPPING)
        operations.withLock {
            try {
                val saved = synchronized(guard) { checkEpoch(expected); store.load() }
                when {
                    saved == null -> update(expected) { mutable.value = SessionState(SessionStatus.ANONYMOUS, epoch = epoch) }
                    saved.recovery == Recovery.LOGOUT_PENDING -> update(expected) {
                        mutable.value = SessionState(SessionStatus.LOGOUT_UNCONFIRMED, epoch = epoch)
                    }
                    saved.recovery == Recovery.ROTATING || !saved.expiresAt.isAfter(Instant.now()) -> {
                        update(expected) { store.clear() }
                        expire(expected, Failure.UNAUTHORIZED)
                    }
                    else -> rotate(saved, expected, null)
                }
            } catch (error: Exception) { expire(expected, error.failure()) }
        }
    }

    suspend fun login(email: String, password: String) {
        val expected = synchronized(guard) {
            if (mutable.value.status in setOf(SessionStatus.LOGGING_OUT, SessionStatus.LOGOUT_UNCONFIRMED)) return
            begin(SessionStatus.ANONYMOUS, busy = true)
        }
        operations.withLock {
            try {
                update(expected) { store.clear() }
                val tokens = http { api.login(email.trim(), password, expected) }
                // Persist only the refresh credential, before any protected content is exposed.
                update(expected) { store.save(StoredRefresh(tokens.refresh, tokens.refreshExpiresAt, Recovery.READY)) }
                val identity = http { api.me(tokens.access, expected) }
                commit(tokens, identity, expected)
            } catch (error: Exception) {
                synchronized(guard) {
                    if (epoch == expected) {
                        active = null
                        mutable.value = SessionState(SessionStatus.ANONYMOUS, epoch = epoch, failure = error.failure())
                    }
                }
            }
        }
    }

    private suspend fun rotate(saved: StoredRefresh, expected: Long, old: Active?): Active {
        update(expected) {
            active = null
            mutable.value = SessionState(SessionStatus.REFRESHING, epoch = epoch)
            // This durable record MUST succeed before the one-use token is sent.
            store.save(saved.withRecovery(Recovery.ROTATING))
        }
        val tokens = http { api.refresh(saved.token, expected) }
        update(expected) { store.save(StoredRefresh(tokens.refresh, tokens.refreshExpiresAt, Recovery.READY)) }
        val identity = http { api.me(tokens.access, expected) }
        var nextEpoch = expected
        update(expected) {
            if (old != null && old.identity != identity) {
                epoch++ // Disposes feature state on account, role or email change.
                nextEpoch = epoch
                api.cancelBefore(epoch)
            }
        }
        commit(tokens, identity, nextEpoch)
        return snapshot()
    }

    // A cancelled feature request must not abandon a consumed one-use refresh credential.
    // Epoch invalidation still cancels transport and prevents a stale commit on logout/account change.
    private suspend fun recover(original: Active): Active = withContext(NonCancellable) { operations.withLock {
        try {
            synchronized(guard) {
                checkEpoch(original.epoch)
                active?.takeIf { it.revision != original.revision }?.let { return@withLock it }
            }
            val saved = synchronized(guard) { checkEpoch(original.epoch); store.load() }
            if (saved == null || saved.recovery != Recovery.READY || !saved.expiresAt.isAfter(Instant.now())) {
                throw AuthException(Failure.UNAUTHORIZED)
            }
            rotate(saved, original.epoch, original)
        } catch (error: Exception) {
            expire(original.epoch, error.failure())
            throw error
        }
    } }

    /** Only safe GET may be replayed, once, after refresh + a stable server identity. */
    suspend fun request(method: String, path: String, body: String? = null, query: OfferQuery? = null,
        expectedEpoch: Long? = null, admit: (() -> Unit)? = null): String = authorized(method, expectedEpoch) { access, epoch ->
        if (admit == null) api.request(method, path, body, access, epoch, query)
        else api.requestChecked(method, path, body, access, epoch, query, admit)
    }

    suspend fun profileImage(expectedEpoch: Long): ByteArray = authorized("GET", expectedEpoch, send = api::profileImage)

    internal suspend fun requestOptionalGet(path: String, expectedEpoch: Long): String =
        authorized("GET", expectedEpoch, recoverUnauthorized = false) { access, epoch ->
            api.request("GET", path, null, access, epoch, null)
        }

    private suspend fun <T> authorized(method: String, expectedEpoch: Long?, recoverUnauthorized: Boolean = true,
        send: suspend (String, Long) -> T): T {
        val original = snapshot()
        if (expectedEpoch != null && original.epoch != expectedEpoch) throw AuthException(Failure.STALE)
        try {
            val result = http { send(original.tokens.access, original.epoch) }
            synchronized(guard) { checkEpoch(original.epoch) }
            return result
        } catch (error: AuthException) {
            if (error.failure != Failure.UNAUTHORIZED || !recoverUnauthorized) throw error
            val recovered = recover(original)
            currentCoroutineContext().ensureActive()
            if (method != "GET" || recovered.epoch != original.epoch || recovered.identity != original.identity) throw error
            try {
                val result = http { send(recovered.tokens.access, recovered.epoch) }
                synchronized(guard) { checkEpoch(recovered.epoch) }
                return result
            } catch (second: AuthException) {
                if (second.failure == Failure.UNAUTHORIZED) expire(recovered.epoch, second.failure)
                throw second
            }
        }
    }

    /** FGS read-only lease: transient outage is unknown, not a reason to consume a refresh token. */
    suspend fun verifyIdentity(expectedEpoch: Long) {
        val original = snapshot()
        if (original.epoch != expectedEpoch) throw AuthException(Failure.STALE)
        val identity = try { http { api.me(original.tokens.access, original.epoch) } }
        catch (error: AuthException) {
            if (error.failure != Failure.UNAUTHORIZED) throw error
            recover(original).identity
        }
        update(expectedEpoch) {
            if (identity != original.identity) {
                epoch++; active = null; api.cancelBefore(epoch)
                mutable.value = SessionState(SessionStatus.SESSION_EXPIRED, epoch = epoch, failure = Failure.STALE)
                throw AuthException(Failure.STALE)
            }
        }
    }

    /** Reports fresh /me verification separately from retaining credentials during a transient outage. */
    suspend fun revalidate(): Boolean {
        val original = synchronized(guard) { active } ?: return false
        return try {
            val identity = try { http { api.me(original.tokens.access, original.epoch) } }
            catch (error: AuthException) {
                if (error.failure != Failure.NETWORK) throw error
                // A resumed connection can have been closed by Doze. Retry this safe read once;
                // never rotate/replay credentials or revive an owner changed during the first attempt.
                if (!synchronized(guard) { epoch == original.epoch && active?.revision == original.revision }) return false
                http { api.me(original.tokens.access, original.epoch) }
            }
            var verified = false
            update(original.epoch) {
                if (active?.revision != original.revision) return@update
                if (original.identity != identity) { epoch++; api.cancelBefore(epoch) }
                active = Active(original.tokens, identity, epoch, ++revision)
                mutable.value = SessionState(SessionStatus.AUTHENTICATED, identity, epoch, revision = credentialRevision)
                verified = true
            }
            verified
        } catch (error: AuthException) {
            if (error.failure == Failure.UNAUTHORIZED) {
                try { recover(original); true } catch (_: Exception) { false }
            } else {
                if (error.failure !in setOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.RATE_LIMITED)) expire(original.epoch, error.failure)
                false
            }
            // A failed safe read does not revoke credentials. Feature reads and the GPS lease still require server verification.
        }
    }

    // Survives owner cancellation, not process death; bound each remote step while holding the mutex.
    suspend fun logout(): Unit = withContext(NonCancellable) {
        val (original, expected) = synchronized(guard) { active to begin(SessionStatus.LOGGING_OUT) }
        operations.withLock {
            var localFailure: Exception? = null
            var deviceFailure: Exception? = null
            try {
                var refreshToken = original?.tokens?.refresh
                val saved = try { synchronized(guard) { checkEpoch(expected); store.load() } }
                catch (error: Exception) {
                    update(expected) {
                        try { store.clear() }
                        catch (cleanup: Exception) { error.addSuppressed(cleanup); localFailure = error }
                    }
                    if (refreshToken == null) throw error
                    null
                }
                if (saved != null) {
                    refreshToken = saved.token
                    update(expected) {
                        try { store.save(saved.withRecovery(Recovery.LOGOUT_PENDING)) }
                        catch (error: Exception) {
                            try { store.clear() }
                            catch (cleanup: Exception) { error.addSuppressed(cleanup); localFailure = error }
                        }
                    }
                }
                val token = refreshToken
                if (token == null) {
                    update(expected) { mutable.value = SessionState(SessionStatus.ANONYMOUS, epoch = epoch, logoutResult = LogoutResult.LOCAL_ONLY) }
                    return@withLock
                }
                try { if (original != null) withTimeout(30_000) { revokeDevice?.invoke(original.tokens.access, expected) } }
                catch (error: Exception) { deviceFailure = error }
                val result = try {
                    withTimeout(30_000) { http { api.logout(token, expected) } }
                    LogoutResult.CONFIRMED
                } catch (error: AuthException) {
                    if (error.failure != Failure.UNAUTHORIZED) throw error
                    LogoutResult.CREDENTIAL_REJECTED
                }
                if (deviceFailure == null) finishLogout(expected, result)
                else {
                    update(expected) { store.clear() }
                    unconfirmed(expected, deviceFailure.failure())
                }
            } catch (error: Exception) {
                localFailure?.takeUnless { it === error }?.let { error.addSuppressed(it) }
                deviceFailure?.takeUnless { it === error }?.let { error.addSuppressed(it) }
                // If every local mechanism fails and revocation is uncertain, persisted READY can still restore.
                unconfirmed(expected, if (localFailure != null) Failure.STORAGE else error.failure())
            }
        }
    }
    private fun finishLogout(expected: Long, result: LogoutResult) = update(expected) {
        store.clear()
        api.cancelBefore(expected + 1)
        mutable.value = SessionState(SessionStatus.ANONYMOUS, epoch = epoch, logoutResult = result)
    }
    private fun unconfirmed(expected: Long, failure: Failure) = synchronized(guard) {
        if (epoch == expected) mutable.value = SessionState(SessionStatus.LOGOUT_UNCONFIRMED, epoch = epoch, failure = failure)
    }
    suspend fun forgetLocal() {
        val expected = begin(SessionStatus.LOGGING_OUT)
        operations.withLock {
            try { finishLogout(expected, LogoutResult.LOCAL_ONLY) }
            catch (error: Exception) { unconfirmed(expected, error.failure()) }
        }
    }
}
