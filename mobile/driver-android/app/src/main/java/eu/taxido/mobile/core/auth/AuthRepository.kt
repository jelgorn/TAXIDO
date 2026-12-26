package eu.taxido.mobile.core.auth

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
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
    val retryAfterMillis: Long = 0,
)

/** Authority for data captured under a specific session and credential revision. */
internal fun SessionState.authorizes(expectedEpoch: Long, expectedRevision: Long): Boolean =
    status == SessionStatus.AUTHENTICATED && epoch == expectedEpoch && revision == expectedRevision &&
        identity?.roles?.contains(Role.DRIVER) == true

/** One instance per Application. Auth mutations share one mutex, including refresh and logout. */
class AuthRepository(private val api: AuthApi, private val store: SessionStore,
    private val storageDispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private val requests = AtomicLong()
    val httpRequests get() = requests.get()
    private suspend fun <T> http(call: suspend () -> T): T { requests.incrementAndGet(); return call() }
    private class Active(val tokens: Tokens, val identity: Identity, val epoch: Long, val revision: Long)
    private val operations = Mutex()
    // Owned by operations, in case fallback deletion removed the disk token before a failed revocation.
    private var pendingRevocation: String? = null
    private val guard = Any()
    private var epoch = 0L
    private var credentialRevision = 0L
    private var active: Active? = null
    private val mutable = MutableStateFlow(SessionState())
    val state = mutable.asStateFlow()

    private fun checkEpoch(expected: Long) { if (epoch != expected) throw AuthException(Failure.STALE) }
    // An interrupted rotation that this device can repeat is retried; nobody is signed out for an outage.
    private var waiting = false
    private var interrupted: Active? = null
    private fun await(expected: Long, old: Active?, failure: Failure): Unit = synchronized(guard) {
        if (epoch != expected) return@synchronized // Logout or another account already took over.
        active = null; waiting = true; interrupted = old
        mutable.value = SessionState(if (old == null) SessionStatus.BOOTSTRAPPING else SessionStatus.REFRESHING,
            epoch = epoch, failure = failure)
    }
    private fun Failure.temporary() = this == Failure.NETWORK || this == Failure.UNAVAILABLE || this == Failure.RATE_LIMITED

    private fun begin(status: SessionStatus, busy: Boolean = false): Long = synchronized(guard) {
        epoch++
        active = null
        api.cancelBefore(epoch)
        waiting = false; interrupted = null
        mutable.value = SessionState(status, epoch = epoch, busy = busy)
        epoch
    }
    private fun update(expected: Long, block: () -> Unit) = synchronized(guard) { checkEpoch(expected); block() }
    // Every store access owns operations. Invalidation can advance the epoch while I/O is
    // running, but the next owner's disk operation cannot overtake the current operation.
    private suspend fun <T> storage(expected: Long, action: () -> T): T = withContext(storageDispatcher) {
        synchronized(guard) { checkEpoch(expected) }
        val result = action()
        synchronized(guard) { checkEpoch(expected) }
        result
    }
    private suspend fun saveReady(tokens: Tokens, expected: Long) {
        val caller = currentCoroutineContext()
        storage(expected) {
            store.save(StoredRefresh(tokens.refresh, tokens.refreshExpiresAt, Recovery.READY)) {
                // Commit permission and epoch invalidation are ordered here. The operations
                // mutex still owns the file until this publication attempt completes.
                synchronized(guard) {
                    checkEpoch(expected)
                    caller.ensureActive()
                }
            }
        }
    }
    private fun snapshot(): Active = synchronized(guard) {
        active ?: throw AuthException(if (waiting) Failure.NETWORK else Failure.UNAUTHORIZED)
    }
    private fun commit(tokens: Tokens, identity: Identity, expected: Long) = update(expected) {
        active = Active(tokens, identity, epoch, ++credentialRevision)
        mutable.value = SessionState(SessionStatus.AUTHENTICATED, identity, epoch, revision = credentialRevision)
    }
    private fun expire(expected: Long, failure: Failure) = synchronized(guard) {
        if (epoch != expected) return@synchronized
        active = null
        epoch++
        api.cancelBefore(epoch)
        waiting = false; interrupted = null
        mutable.value = SessionState(SessionStatus.SESSION_EXPIRED, epoch = epoch, failure = failure)
    }
    private fun Exception.failure() = when (this) {
        is AuthException -> failure
        is TimeoutCancellationException -> Failure.NETWORK
        else -> Failure.STORAGE
    }

    suspend fun bootstrap() {
        val expected = synchronized(guard) {
            val current = mutable.value
            if (current.busy || current.status in setOf(SessionStatus.LOGGING_OUT, SessionStatus.LOGOUT_UNCONFIRMED)) return
            begin(SessionStatus.BOOTSTRAPPING)
        }
        operations.withLock {
            try {
                val saved = storage(expected, store::load)
                when {
                    saved == null -> update(expected) { mutable.value = SessionState(SessionStatus.ANONYMOUS, epoch = epoch) }
                    saved.recovery == Recovery.LOGOUT_PENDING -> update(expected) {
                        mutable.value = SessionState(SessionStatus.LOGOUT_UNCONFIRMED, epoch = epoch)
                    }
                    !saved.usable || !saved.expiresAt.isAfter(Instant.now()) -> {
                        storage(expected, store::clear)
                        expire(expected, Failure.UNAUTHORIZED)
                    }
                    else -> withContext(NonCancellable) { rotate(saved, expected, null) }
                }
            } catch (cancelled: CancellationException) {
                expire(expected, Failure.NETWORK)
                throw cancelled
            } catch (error: Exception) { if (!synchronized(guard) { waiting }) expire(expected, error.failure()) }
        }
    }

    /** One more attempt at an interrupted rotation, from the stored token and its secret. */
    suspend fun retryInterrupted() {
        val expected = synchronized(guard) { if (!waiting) return; epoch }
        operations.withLock {
            if (synchronized(guard) { !waiting || epoch != expected }) return@withLock
            withContext(NonCancellable) {
                try {
                    val saved = storage(expected, store::load)
                    if (saved == null || !saved.usable || !saved.expiresAt.isAfter(Instant.now())) {
                        expire(expected, Failure.UNAUTHORIZED)
                    } else rotate(saved, expected, interrupted)
                } catch (error: Exception) {
                    if (synchronized(guard) { epoch == expected && !waiting }) expire(expected, error.failure())
                }
            }
        }
    }

    /** Runs for the life of the process, so a locked phone on a ride recovers too. */
    suspend fun recoverWhenUnavailable() {
        var attempt = 0
        while (true) {
            state.first { it.failure != null && (it.status == SessionStatus.BOOTSTRAPPING || it.status == SessionStatus.REFRESHING) }
            delay(minOf(30_000L, 1_000L shl minOf(attempt++, 5)))
            retryInterrupted()
            if (state.value.status == SessionStatus.AUTHENTICATED) attempt = 0
        }
    }

    suspend fun login(email: String, password: String) = signIn { epoch -> api.login(email.trim(), password, epoch) }

    /** The proven address becomes an account and this device is signed in to it. */
    suspend fun completeRegistration(token: String, completionToken: String, email: String, password: String) =
        signIn { epoch -> api.completeRegistration(token, completionToken, email, password, epoch) }

    private suspend fun signIn(credentials: suspend (Long) -> Tokens) {
        currentCoroutineContext().ensureActive()
        val expected = synchronized(guard) {
            if (mutable.value.status in setOf(SessionStatus.LOGGING_OUT, SessionStatus.LOGOUT_UNCONFIRMED)) return
            begin(SessionStatus.ANONYMOUS, busy = true)
        }
        try {
            // An accepted account switch must clear the previous durable owner even if the form closes.
            withContext(NonCancellable) {
                operations.withLock { storage(expected, store::clear) }
            }
        } catch (error: Exception) {
            unconfirmed(expected, error.failure())
            if (error is CancellationException) throw error
            return
        }
        try {
            currentCoroutineContext().ensureActive()
            operations.withLock {
                synchronized(guard) { checkEpoch(expected) }
                val tokens = http { credentials(expected) }
                // Persist only the refresh credential, before any protected content is exposed.
                saveReady(tokens, expected)
                val identity = http { api.me(tokens.access, expected) }
                commit(tokens, identity, expected)
            }
        } catch (error: Exception) {
            synchronized(guard) {
                if (epoch == expected) {
                    active = null
                    mutable.value = SessionState(SessionStatus.ANONYMOUS, epoch = epoch, failure = error.failure(),
                        retryAfterMillis = (error as? AuthException)?.retryAfterMillis ?: 0)
                }
            }
            if (error is CancellationException) throw error
        }
    }

    private suspend fun rotate(saved: StoredRefresh, expected: Long, old: Active?): Active {
        update(expected) {
            active = null
            // A retry keeps the outage visible until it succeeds.
            mutable.value = SessionState(SessionStatus.REFRESHING, epoch = epoch, failure = mutable.value.failure)
        }
        // This durable record MUST succeed before the one-use token is sent. Its secret stays the same for every repeat.
        val pending = saved.withAttempt()
        storage(expected) { store.save(pending.withRecovery(Recovery.ROTATING)) }
        val tokens = try { http { api.refresh(pending.token, checkNotNull(pending.attempt), expected) } }
        catch (error: AuthException) {
            // Unsent, the token is still unused. Sent, the stored secret lets this device repeat the rotation.
            if (error.unsent) storage(expected) { store.save(pending.withRecovery(Recovery.READY)) }
            if (error.unsent || error.failure.temporary()) await(expected, old, error.failure)
            if (error.failure == Failure.UNAUTHORIZED) try { storage(expected) { store.save(pending.refused()) } } catch (_: AuthException) { }
            // Any other answer is final: the caller ends the session and asks to sign in again.
            throw error
        }
        saveReady(tokens, expected)
        val identity = try { http { api.me(tokens.access, expected) } }
        catch (error: AuthException) {
            // The new token is stored and unused; only the profile read has to be repeated.
            if (error.failure.temporary()) await(expected, old, error.failure)
            throw error
        }
        var nextEpoch = expected
        update(expected) {
            waiting = false; interrupted = null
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
    private suspend fun recover(original: Active): Active = operations.withLock {
        synchronized(guard) {
            checkEpoch(original.epoch)
            if (waiting) throw AuthException(Failure.NETWORK)
            active?.takeIf { it.revision != original.revision }?.let { return@withLock it }
        }
        withContext(NonCancellable) {
            try {
                val saved = storage(original.epoch, store::load)
                if (saved == null || !saved.usable || !saved.expiresAt.isAfter(Instant.now())) {
                    throw AuthException(Failure.UNAUTHORIZED)
                }
                rotate(saved, original.epoch, original)
            } catch (error: Exception) {
                if (!synchronized(guard) { waiting }) expire(original.epoch, error.failure())
                throw error
            }
        }
    }

    /** Only safe GET may be replayed, once, after refresh + a stable server identity. */
    suspend fun request(method: String, path: String, body: String? = null, query: OfferQuery? = null,
        expectedEpoch: Long? = null, admit: (() -> Unit)? = null): String = authorized(method, expectedEpoch) { access, epoch ->
        if (admit == null) api.request(method, path, body, access, epoch, query)
        else api.requestChecked(method, path, body, access, epoch, query, admit)
    }

    internal suspend fun realtime(request: eu.taxido.mobile.core.network.DriverRealtimeRequest, epoch: Long, revision: Long) =
        authorized(if (request is eu.taxido.mobile.core.network.DriverRealtimeRequest.Receipt) "POST" else "GET", epoch) { access, current ->
            if (!state.value.authorizes(current, revision)) throw AuthException(Failure.STALE)
            api.realtime(request, access, current)
        }

    internal suspend fun stream(cursor: String, epoch: Long, revision: Long, opened: () -> Unit, heartbeat: () -> Unit,
        frame: (eu.taxido.mobile.core.network.DriverFrame) -> Unit) =
        authorized("GET", epoch) { access, current ->
            if (!state.value.authorizes(current, revision)) throw AuthException(Failure.STALE)
            api.stream(cursor, access, current, opened, heartbeat, frame)
        }

    /** Registration and recovery before a session exists; nothing is stored and the session state is untouched. */
    suspend fun anonymous(path: String, body: String): String {
        val expected = synchronized(guard) { epoch }
        return http { api.anonymous(path, body, expected) }
    }

    suspend fun upload(path: String, jpeg: ByteArray, expectedEpoch: Long, progress: (Float) -> Unit): String =
        authorized("PUT", expectedEpoch) { access, epoch -> api.upload(path, jpeg, access, epoch, progress) }

    suspend fun registrationImage(path: String, expectedEpoch: Long): ByteArray =
        authorized("GET", expectedEpoch) { access, epoch -> api.registrationImage(path, access, epoch) }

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
            synchronized(guard) { checkEpoch(original.epoch) }
            if (error.failure != Failure.UNAUTHORIZED || !recoverUnauthorized) throw error
            val recovered = recover(original)
            currentCoroutineContext().ensureActive()
            if (method != "GET" || recovered.epoch != original.epoch || recovered.identity != original.identity) throw error
            try {
                val result = http { send(recovered.tokens.access, recovered.epoch) }
                synchronized(guard) { checkEpoch(recovered.epoch) }
                return result
            } catch (second: AuthException) {
                synchronized(guard) {
                    checkEpoch(recovered.epoch)
                    if (second.failure == Failure.UNAUTHORIZED && active?.revision == recovered.revision) {
                        expire(recovered.epoch, second.failure)
                    }
                }
                throw second
            }
        }
    }

    /** FGS read-only lease: transient outage is unknown, not a reason to consume a refresh token. */
    suspend fun verifyIdentity(expectedEpoch: Long) {
        val original = snapshot()
        if (original.epoch != expectedEpoch) throw AuthException(Failure.STALE)
        val (identity, checkedRevision) = try {
            http { api.me(original.tokens.access, original.epoch) } to original.revision
        } catch (error: AuthException) {
            if (error.failure != Failure.UNAUTHORIZED) throw error
            val recovered = recover(original)
            currentCoroutineContext().ensureActive()
            recovered.identity to recovered.revision
        }
        update(expectedEpoch) {
            if (active?.revision != checkedRevision) throw AuthException(Failure.STALE)
            if (identity != original.identity) {
                expire(expectedEpoch, Failure.STALE)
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
                if (!synchronized(guard) { active === original }) return false
                http { api.me(original.tokens.access, original.epoch) }
            }
            var verified = false
            update(original.epoch) {
                if (active !== original) return@update
                if (original.identity != identity) { epoch++; api.cancelBefore(epoch) }
                active = Active(original.tokens, identity, epoch, original.revision)
                mutable.value = SessionState(SessionStatus.AUTHENTICATED, identity, epoch, revision = credentialRevision)
                verified = true
            }
            verified
        } catch (error: AuthException) {
            if (error.failure == Failure.UNAUTHORIZED) {
                try {
                    recover(original)
                    currentCoroutineContext().ensureActive()
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
            } else {
                if (error.failure !in setOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.RATE_LIMITED)) synchronized(guard) {
                    if (active === original) expire(original.epoch, error.failure)
                }
                false
            }
            // A failed safe read does not revoke credentials. Feature reads and the GPS lease still require server verification.
        }
    }

    // Survives owner cancellation, not process death; bound each remote step while holding the mutex.
    suspend fun logout(): Unit = withContext(NonCancellable) {
        val (original, expected) = synchronized(guard) {
            if (mutable.value.status == SessionStatus.LOGGING_OUT) return@withContext
            active to begin(SessionStatus.LOGGING_OUT)
        }
        operations.withLock {
            var localFailure: Exception? = null
            try {
                var refreshToken = original?.tokens?.refresh ?: pendingRevocation
                val saved = try { storage(expected, store::load) }
                catch (error: Exception) {
                    storage(expected) {
                        try { store.clear() }
                        catch (cleanup: Exception) { error.addSuppressed(cleanup); localFailure = error }
                    }
                    if (refreshToken == null) throw error
                    null
                }
                if (saved != null) {
                    refreshToken = saved.token
                    storage(expected) {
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
                pendingRevocation = token
                val result = try {
                    withTimeout(30_000) { http { api.logout(token, expected) } }
                    LogoutResult.CONFIRMED
                } catch (error: AuthException) {
                    if (error.failure != Failure.UNAUTHORIZED) throw error
                    LogoutResult.CREDENTIAL_REJECTED
                }
                pendingRevocation = null
                finishLogout(expected, result)
            } catch (error: Exception) {
                localFailure?.takeUnless { it === error }?.let { error.addSuppressed(it) }
                // If every local mechanism fails and revocation is uncertain, persisted READY can still restore.
                unconfirmed(expected, if (localFailure != null) Failure.STORAGE else error.failure())
            }
        }
    }
    private suspend fun finishLogout(expected: Long, result: LogoutResult) {
        storage(expected, store::clear)
        pendingRevocation = null
        update(expected) {
            epoch++
            api.cancelBefore(epoch)
            mutable.value = SessionState(SessionStatus.ANONYMOUS, epoch = epoch, logoutResult = result)
        }
    }
    private fun unconfirmed(expected: Long, failure: Failure) = synchronized(guard) {
        if (epoch == expected) mutable.value = SessionState(SessionStatus.LOGOUT_UNCONFIRMED, epoch = epoch, failure = failure)
    }
    suspend fun forgetLocal(): Unit = withContext(NonCancellable) {
        val expected = synchronized(guard) {
            if (mutable.value.status == SessionStatus.LOGGING_OUT) return@withContext
            begin(SessionStatus.LOGGING_OUT)
        }
        operations.withLock {
            try { finishLogout(expected, LogoutResult.LOCAL_ONLY) }
            catch (error: Exception) { unconfirmed(expected, error.failure()) }
        }
    }
}
