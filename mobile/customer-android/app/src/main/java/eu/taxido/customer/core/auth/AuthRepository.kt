package eu.taxido.customer.core.auth

import eu.taxido.customer.core.model.Role
import eu.taxido.customer.core.model.Identity
import eu.taxido.customer.core.model.Tokens
import eu.taxido.customer.core.network.AuthApi
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.network.BookingRequest
import eu.taxido.customer.core.security.Recovery
import eu.taxido.customer.core.security.SessionStore
import eu.taxido.customer.core.security.StoredRefresh
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import eu.taxido.customer.core.network.retryDelay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

enum class SessionStatus {
    BOOTSTRAPPING, ANONYMOUS, ROLE_DENIED, AUTHENTICATED, REVALIDATING, REFRESHING, UNAVAILABLE,
    SESSION_EXPIRED, ROTATION_UNCERTAIN, LOGGING_OUT, LOGOUT_UNCONFIRMED;

    val checking get() = this == REVALIDATING || this == REFRESHING
    val keepsOwner get() = checking || this == UNAVAILABLE
}
enum class LogoutResult { CONFIRMED, CREDENTIAL_REJECTED, LOCAL_ONLY }
data class SessionState(
    val status: SessionStatus = SessionStatus.BOOTSTRAPPING,
    val identity: Identity? = null,
    val epoch: Long = 0,
    val busy: Boolean = false,
    val failure: Failure? = null,
    val logoutResult: LogoutResult? = null,
    val revision: Long = 0,
    val failureCode: String? = null,
    val retryAfterMillis: Long = 0,
)

/** Authority for data captured under a specific session and authorization revision. */
internal fun SessionState.authorizes(expectedEpoch: Long, expectedRevision: Long): Boolean =
    status == SessionStatus.AUTHENTICATED && epoch == expectedEpoch && revision == expectedRevision &&
        identity?.roles?.contains(Role.CUSTOMER) == true

/** One instance per Application. Auth mutations share one mutex, including refresh and logout. */
class AuthRepository(private val api: AuthApi, private val store: SessionStore,
    private val storageDispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private class Active(val tokens: Tokens, val identity: Identity, val epoch: Long, val credentialRevision: Long)
    private class Verification(val tokens: Tokens, val epoch: Long, val previous: Active?, val afterRotation: Boolean)
    private val operations = Mutex()
    // Owned by operations, in case fallback deletion removed the disk token before a failed revocation.
    private var pendingRevocation: String? = null
    private val guard = Any()
    private var epoch = 0L
    private var revision = 0L
    private var credentialRevision = 0L
    private var active: Active? = null
    private var verification: Verification? = null
    private val mutable = MutableStateFlow(SessionState())
    val state = mutable.asStateFlow()

    private fun checkEpoch(expected: Long) { if (epoch != expected) throw AuthException(Failure.STALE) }
    private fun begin(status: SessionStatus, busy: Boolean = false): Long = synchronized(guard) {
        epoch++
        active = null
        verification = null
        api.cancelBefore(epoch)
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
        (active ?: throw AuthException(Failure.UNAUTHORIZED)).also {
            if (Role.CUSTOMER !in it.identity.roles) throw AuthException(Failure.FORBIDDEN)
            if (mutable.value.status != SessionStatus.AUTHENTICATED) throw AuthException(Failure.STALE)
        }
    }
    private fun commit(tokens: Tokens, identity: Identity, expected: Long, credentialsChanged: Boolean = true) = update(expected) {
        verification = null
        if (credentialsChanged) credentialRevision++
        active = Active(tokens, identity, epoch, credentialRevision)
        revision++
        mutable.value = SessionState(if (Role.CUSTOMER in identity.roles) SessionStatus.AUTHENTICATED else SessionStatus.ROLE_DENIED, identity, epoch, revision = revision)
    }
    private fun expire(expected: Long, failure: Failure, status: SessionStatus = SessionStatus.SESSION_EXPIRED) = synchronized(guard) {
        if (epoch != expected) return@synchronized
        active = null
        verification = null
        epoch++
        api.cancelBefore(epoch)
        mutable.value = SessionState(status, epoch = epoch, failure = failure)
    }
    private fun Exception.failure() = when (this) {
        is AuthException -> failure
        is CancellationException -> Failure.NETWORK
        else -> Failure.STORAGE
    }
    /** The interrupted rotation can be repeated, so the session waits instead of ending. */
    private fun waiting(expected: Long) = synchronized(guard) { epoch == expected && mutable.value.status == SessionStatus.UNAVAILABLE }
    private fun Failure.transientMe() = this == Failure.NETWORK || this == Failure.UNAVAILABLE || this == Failure.RATE_LIMITED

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
                        expire(expected, Failure.UNAUTHORIZED, if (!saved.usable)
                            SessionStatus.ROTATION_UNCERTAIN else SessionStatus.SESSION_EXPIRED)
                    }
                    else -> withContext(NonCancellable) { rotate(saved, expected, null) }
                }
            } catch (cancelled: CancellationException) {
                expire(expected, Failure.NETWORK)
                throw cancelled
            } catch (error: Exception) { if (!waiting(expected)) expire(expected, error.failure()) }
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
                val tokens = credentials(expected)
                // Persist only the refresh credential, before any protected content is exposed.
                saveReady(tokens, expected)
                val identity = api.me(tokens.access, expected)
                commit(tokens, identity, expected)
            }
        } catch (error: Exception) {
            synchronized(guard) {
                if (epoch == expected) {
                    active = null
                    mutable.value = SessionState(SessionStatus.ANONYMOUS, epoch = epoch, failure = error.failure(), failureCode = (error as? AuthException)?.code,
                        retryAfterMillis = (error as? AuthException)?.retryAfterMillis ?: 0)
                }
            }
            if (error is CancellationException) throw error
        }
    }

    private suspend fun rotate(saved: StoredRefresh, expected: Long, old: Active?) {
        update(expected) {
            verification = null
            mutable.value = SessionState(SessionStatus.REFRESHING, epoch = epoch)
        }
        // This durable record MUST succeed before the one-use token is sent. Its secret stays the same for every repeat.
        val pending = saved.withAttempt()
        storage(expected) { store.save(pending.withRecovery(Recovery.ROTATING)) }
        val tokens = try { api.refresh(pending.token, checkNotNull(pending.attempt), expected) }
        catch (error: AuthException) {
            if (error.unsent || error.failure.transientMe()) {
                // Unsent, the token is still unused. Sent, the stored secret lets this device repeat the rotation.
                if (error.unsent) storage(expected) { store.save(pending.withRecovery(Recovery.READY)) }
                update(expected) {
                    mutable.value = SessionState(SessionStatus.UNAVAILABLE, epoch = epoch, revision = revision, failure = error.failure,
                        retryAfterMillis = error.retryAfterMillis)
                }
                throw error
            }
            if (error.failure == Failure.UNAUTHORIZED) try { storage(expected) { store.save(pending.refused()) } } catch (_: AuthException) { }
            if (error.failure == Failure.PROTOCOL) {
                expire(expected, error.failure, SessionStatus.ROTATION_UNCERTAIN)
            }
            throw error
        }
        val check = Verification(tokens, expected, old, afterRotation = true)
        saveReady(tokens, expected)
        update(expected) { verification = check }
        verify(check, retryNetwork = false)
    }

    private suspend fun recover(original: Active): Active = operations.withLock {
        synchronized(guard) {
            checkEpoch(original.epoch)
            if (verification?.afterRotation == true || active == null) throw AuthException(Failure.STALE)
            active?.takeIf { it.credentialRevision != original.credentialRevision }?.let { return@withLock snapshot() }
        }
        withContext(NonCancellable) {
            try {
                val saved = storage(original.epoch, store::load)
                if (saved == null || !saved.usable || !saved.expiresAt.isAfter(Instant.now())) {
                    throw AuthException(Failure.UNAUTHORIZED)
                }
                rotate(saved, original.epoch, original)
                snapshot()
            } catch (error: Exception) {
                if (error.failure() != Failure.STALE && !waiting(original.epoch)) expire(original.epoch, error.failure())
                throw error
            }
        }
    }

    /** Only safe GET may be replayed, once, after refresh + a stable server identity. */
    suspend fun request(method: String, path: String, body: String? = null, expectedEpoch: Long? = null): String =
        authorized(method, expectedEpoch) { access, epoch -> api.request(method, path, body, access, epoch) }

    suspend fun booking(request: BookingRequest, expectedEpoch: Long): String =
        authorized(request.method, expectedEpoch, replay = request !is BookingRequest.DriverLocation) { access, epoch -> api.booking(request, access, epoch) }
    suspend fun bookingDriverImage(id: java.util.UUID, expectedEpoch: Long): ByteArray =
        authorized("GET", expectedEpoch) { access, epoch -> api.bookingDriverImage(id, access, epoch) }

    suspend fun payment(request: eu.taxido.customer.core.network.PaymentIntentRequest, expectedEpoch: Long): String =
        authorized(request.method, expectedEpoch) { access, epoch -> api.payment(request, access, epoch) }

    suspend fun activeCustomerSnapshot(expectedEpoch: Long): String =
        authorized("GET", expectedEpoch) { access, epoch -> api.activeCustomerSnapshot(access, epoch) }

    suspend fun activeCustomerChange(eventId: java.util.UUID, cursor: String, expectedEpoch: Long): String =
        authorized("GET", expectedEpoch, replay = false) { access, epoch -> api.activeCustomerChange(eventId, cursor, access, epoch) }

    suspend fun customerStream(cursor: String, expectedEpoch: Long, trackingBooking: java.util.UUID?, opened: () -> Unit, acceptFrame: (eu.taxido.customer.core.network.CustomerFrame) -> Unit) {
        val revision = state.value.revision
        authorized("GET", expectedEpoch, replay = false) { access, epoch ->
            api.customerStream(cursor, access, epoch, trackingBooking, opened) { frame ->
                if (!state.value.authorizes(epoch, revision)) throw AuthException(Failure.STALE)
                acceptFrame(frame)
            }
        }
    }

    private suspend fun <T> authorized(method: String, expectedEpoch: Long?, replay: Boolean = true, send: suspend (String, Long) -> T): T {
        val original = snapshot()
        if (expectedEpoch != null && original.epoch != expectedEpoch) throw AuthException(Failure.STALE)
        try {
            val result = send(original.tokens.access, original.epoch)
            synchronized(guard) { checkEpoch(original.epoch) }
            return result
        } catch (error: AuthException) {
            synchronized(guard) { checkEpoch(original.epoch) }
            if (error.failure != Failure.UNAUTHORIZED) throw error
            // Tracking is cancelled on REFRESHING. Complete the existing one-use rotation safely,
            // but leave the next location GET to the foreground budget rather than replaying it.
            val recovered = recover(original)
            currentCoroutineContext().ensureActive()
            if (!replay) throw AuthException(Failure.STALE)
            if (method != "GET" || recovered.epoch != original.epoch || recovered.identity != original.identity) throw error
            try {
                val result = send(recovered.tokens.access, recovered.epoch)
                synchronized(guard) { checkEpoch(recovered.epoch) }
                return result
            } catch (second: AuthException) {
                synchronized(guard) {
                    checkEpoch(recovered.epoch)
                    if (second.failure == Failure.UNAUTHORIZED && active?.credentialRevision == recovered.credentialRevision &&
                        verification?.afterRotation != true) expire(recovered.epoch, second.failure)
                }
                throw second
            }
        }
    }

    /** Used on foreground return and explicitly by Home; roles always come from a fresh /me. */
    suspend fun revalidate() {
        // A cold start that never reached the server has no tokens in memory; it starts over from the stored one.
        if (synchronized(guard) { mutable.value.status == SessionStatus.UNAVAILABLE && verification == null && active == null }) {
            bootstrap()
            return
        }
        val check = synchronized(guard) {
            val status = mutable.value.status
            if (status != SessionStatus.AUTHENTICATED && status != SessionStatus.UNAVAILABLE) return
            val current = verification ?: active?.let { Verification(it.tokens, it.epoch, it, afterRotation = false) } ?: return
            verification = current
            mutable.value = SessionState(SessionStatus.REVALIDATING, epoch = epoch, revision = revision)
            current
        }
        try {
            verify(check, retryNetwork = true)
        } catch (cancelled: CancellationException) {
            unavailable(check, Failure.NETWORK)
            throw cancelled
        } catch (error: AuthException) {
            if (error.failure == Failure.UNAUTHORIZED && !check.afterRotation && check.previous != null) {
                if (synchronized(guard) { verification !== check }) return
                try {
                    recover(check.previous)
                    currentCoroutineContext().ensureActive()
                }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Recovery published the failure. */ }
            } else synchronized(guard) {
                if (verification === check) expire(check.epoch, error.failure)
            }
        }
    }

    private suspend fun verify(check: Verification, retryNetwork: Boolean) {
        suspend fun read() = api.me(check.tokens.access, check.epoch)
        try {
            val identity = try { read() } catch (error: AuthException) {
                if (!retryNetwork || error.failure != Failure.NETWORK) throw error
                if (synchronized(guard) { verification !== check }) return
                read()
            }
            update(check.epoch) {
                if (verification !== check) return@update
                if (check.previous != null && check.previous.identity != identity) { epoch++; api.cancelBefore(epoch) }
                commit(check.tokens, identity, epoch, credentialsChanged = check.afterRotation)
            }
        } catch (error: AuthException) {
            if (!error.failure.transientMe()) throw error
            unavailable(check, error.failure, error.retryAfterMillis)
        }
    }

    private fun unavailable(check: Verification, failure: Failure, retryAfterMillis: Long = 0) = synchronized(guard) {
        if (verification === check) {
            mutable.value = SessionState(SessionStatus.UNAVAILABLE, epoch = check.epoch, revision = revision, failure = failure,
                retryAfterMillis = retryAfterMillis)
        }
    }

    /** Re-checks an unavailable session with backoff until it is confirmed. The caller cancels it outside the foreground. */
    suspend fun recoverWhenUnavailable() {
        var attempt = 0
        while (true) {
            val waiting = state.first { it.status == SessionStatus.UNAVAILABLE }
            delay(retryDelay(attempt++, waiting.retryAfterMillis))
            if (state.value.status == SessionStatus.UNAVAILABLE) revalidate()
            if (state.value.status == SessionStatus.AUTHENTICATED) attempt = 0
        }
    }

    suspend fun logout(): Unit = withContext(NonCancellable) {
        val (original, expected) = synchronized(guard) {
            if (mutable.value.status == SessionStatus.LOGGING_OUT) return@withContext
            (verification?.tokens ?: active?.tokens) to begin(SessionStatus.LOGGING_OUT)
        }
        operations.withLock {
            var localFailure: Exception? = null
            try {
                var refreshToken = original?.refresh ?: pendingRevocation
                val saved = try { storage(expected, store::load) }
                catch (error: Exception) {
                    try { storage(expected, store::clear) }
                    catch (_: Exception) { localFailure = error }
                    if (refreshToken == null) throw error
                    null
                }
                if (saved != null) {
                    refreshToken = saved.token
                    storage(expected) {
                        try { store.save(saved.withRecovery(Recovery.LOGOUT_PENDING)) }
                        catch (error: Exception) {
                            try { store.clear() }
                            catch (_: Exception) { localFailure = error }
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
                    withTimeout(30_000) { api.logout(token, expected) }
                    LogoutResult.CONFIRMED
                } catch (error: AuthException) {
                    if (error.failure != Failure.UNAUTHORIZED) throw error
                    LogoutResult.CREDENTIAL_REJECTED
                }
                pendingRevocation = null
                finishLogout(expected, result)
            } catch (error: Exception) {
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
