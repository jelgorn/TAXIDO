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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
)

/** One instance per Application. Auth mutations share one mutex, including refresh and logout. */
class AuthRepository(private val api: AuthApi, private val store: SessionStore) {
    private class Active(val tokens: Tokens, val identity: Identity, val epoch: Long)
    private class Verification(val tokens: Tokens, val epoch: Long, val previous: Active?, val afterRotation: Boolean)
    private val operations = Mutex()
    private val guard = Any()
    private var epoch = 0L
    private var revision = 0L
    private var active: Active? = null
    private var verification: Verification? = null
    private val mutable = MutableStateFlow(SessionState())
    val state = mutable.asStateFlow()
    internal var revokePushDevice: (suspend (String?, Long) -> Unit)? = null

    private fun checkEpoch(expected: Long) { if (epoch != expected) throw AuthException(Failure.STALE) }
    private fun begin(status: SessionStatus, busy: Boolean = false): Long = synchronized(guard) {
        epoch++
        active = null
        verification = null
        mutable.value = SessionState(status, epoch = epoch, busy = busy)
        api.cancelBefore(epoch)
        epoch
    }
    private fun update(expected: Long, block: () -> Unit) = synchronized(guard) { checkEpoch(expected); block() }
    private fun snapshot(): Active = synchronized(guard) {
        (active ?: throw AuthException(Failure.UNAUTHORIZED)).also {
            if (Role.CUSTOMER !in it.identity.roles) throw AuthException(Failure.FORBIDDEN)
            if (mutable.value.status != SessionStatus.AUTHENTICATED) throw AuthException(Failure.STALE)
        }
    }
    private fun commit(tokens: Tokens, identity: Identity, expected: Long) = update(expected) {
        verification = null
        active = Active(tokens, identity, epoch)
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
    private fun Exception.failure() = if (this is AuthException) failure else Failure.STORAGE
    private fun Failure.transientMe() = this == Failure.NETWORK || this == Failure.UNAVAILABLE || this == Failure.RATE_LIMITED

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
                        expire(expected, Failure.UNAUTHORIZED, if (saved.recovery == Recovery.ROTATING)
                            SessionStatus.ROTATION_UNCERTAIN else SessionStatus.SESSION_EXPIRED)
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
                val tokens = api.login(email.trim(), password, expected)
                // Persist only the refresh credential, before any protected content is exposed.
                update(expected) { store.save(StoredRefresh(tokens.refresh, tokens.refreshExpiresAt, Recovery.READY)) }
                val identity = api.me(tokens.access, expected)
                commit(tokens, identity, expected)
            } catch (error: Exception) {
                synchronized(guard) {
                    if (epoch == expected) {
                        active = null
                        mutable.value = SessionState(SessionStatus.ANONYMOUS, epoch = epoch, failure = error.failure(), failureCode = (error as? AuthException)?.code)
                    }
                }
            }
        }
    }

    private suspend fun rotate(saved: StoredRefresh, expected: Long, old: Active?) {
        update(expected) {
            verification = null
            mutable.value = SessionState(SessionStatus.REFRESHING, epoch = epoch)
            // This durable record MUST succeed before the one-use token is sent.
            store.save(saved.withRecovery(Recovery.ROTATING))
        }
        val tokens = try { api.refresh(saved.token, expected) }
        catch (error: AuthException) {
            if (error.failure.transientMe() || error.failure == Failure.PROTOCOL) {
                expire(expected, error.failure, SessionStatus.ROTATION_UNCERTAIN)
            }
            throw error
        }
        val check = Verification(tokens, expected, old, afterRotation = true)
        update(expected) {
            store.save(StoredRefresh(tokens.refresh, tokens.refreshExpiresAt, Recovery.READY))
            verification = check
        }
        verify(check, retryNetwork = false)
    }

    private suspend fun recover(original: Active): Active = withContext(NonCancellable) { operations.withLock {
        try {
            synchronized(guard) {
                checkEpoch(original.epoch)
                if (verification?.afterRotation == true || active == null) throw AuthException(Failure.STALE)
                active?.takeIf { it.tokens.access != original.tokens.access }?.let { return@withLock snapshot() }
            }
            val saved = synchronized(guard) { checkEpoch(original.epoch); store.load() }
            if (saved == null || saved.recovery != Recovery.READY || !saved.expiresAt.isAfter(Instant.now())) {
                throw AuthException(Failure.UNAUTHORIZED)
            }
            rotate(saved, original.epoch, original)
            snapshot()
        } catch (error: Exception) {
            if (error.failure() != Failure.STALE) expire(original.epoch, error.failure())
            throw error
        }
    } }

    /** Only safe GET may be replayed, once, after refresh + a stable server identity. */
    suspend fun request(method: String, path: String, body: String? = null, expectedEpoch: Long? = null): String =
        authorized(method, expectedEpoch) { access, epoch -> api.request(method, path, body, access, epoch) }

    suspend fun booking(request: BookingRequest, expectedEpoch: Long): String =
        authorized(request.method, expectedEpoch, replay = request !is BookingRequest.DriverLocation) { access, epoch -> api.booking(request, access, epoch) }
    suspend fun bookingDriverImage(id: java.util.UUID, expectedEpoch: Long): ByteArray =
        authorized("GET", expectedEpoch) { access, epoch -> api.bookingDriverImage(id, access, epoch) }

    suspend fun payment(request: eu.taxido.customer.core.network.PaymentIntentRequest, expectedEpoch: Long): String =
        authorized(request.method, expectedEpoch) { access, epoch -> api.payment(request, access, epoch) }

    private suspend fun <T> authorized(method: String, expectedEpoch: Long?, replay: Boolean = true, send: suspend (String, Long) -> T): T {
        val original = snapshot()
        if (expectedEpoch != null && original.epoch != expectedEpoch) throw AuthException(Failure.STALE)
        try {
            val result = send(original.tokens.access, original.epoch)
            synchronized(guard) { checkEpoch(original.epoch) }
            return result
        } catch (error: AuthException) {
            if (error.failure != Failure.UNAUTHORIZED) throw error
            // Tracking is cancelled on REFRESHING. Complete the existing one-use rotation safely,
            // but leave the next location GET to the foreground budget rather than replaying it.
            val recovered = recover(original)
            if (!replay) throw AuthException(Failure.STALE)
            if (method != "GET" || recovered.epoch != original.epoch || recovered.identity != original.identity) throw error
            try {
                val result = send(recovered.tokens.access, recovered.epoch)
                synchronized(guard) { checkEpoch(recovered.epoch) }
                return result
            } catch (second: AuthException) {
                if (second.failure == Failure.UNAUTHORIZED) synchronized(guard) {
                    if (active === recovered && verification?.afterRotation != true) expire(recovered.epoch, second.failure)
                }
                throw second
            }
        }
    }

    /** Used on foreground return and explicitly by Home; roles always come from a fresh /me. */
    suspend fun revalidate() {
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
                try { recover(check.previous) }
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
                commit(check.tokens, identity, epoch)
            }
        } catch (error: AuthException) {
            if (!error.failure.transientMe()) throw error
            unavailable(check, error.failure)
        }
    }

    private fun unavailable(check: Verification, failure: Failure) = synchronized(guard) {
        if (verification === check) {
            mutable.value = SessionState(SessionStatus.UNAVAILABLE, epoch = check.epoch, revision = revision, failure = failure)
        }
    }

    suspend fun logout() {
        val (access, expected) = synchronized(guard) { active?.tokens?.access to begin(SessionStatus.LOGGING_OUT) }
        operations.withLock {
            try {
                val saved = synchronized(guard) { checkEpoch(expected); store.load() }
                if (saved == null) {
                    update(expected) { mutable.value = SessionState(SessionStatus.ANONYMOUS, epoch = epoch, logoutResult = LogoutResult.LOCAL_ONLY) }
                    return@withLock
                }
                update(expected) {
                    try { store.save(saved.withRecovery(Recovery.LOGOUT_PENDING)) }
                    catch (error: Exception) {
                        // A failed pending-marker write must not leave a READY credential to
                        // resurrect protected UI at next boot. Deletion needs no replacement space.
                        store.clear()
                        throw error
                    }
                }
                revokePushDevice?.invoke(access, expected)
                api.logout(saved.token, expected)
                finishLogout(expected, LogoutResult.CONFIRMED)
            } catch (error: Exception) {
                if (error is AuthException && error.failure == Failure.UNAUTHORIZED) {
                    try { finishLogout(expected, LogoutResult.CREDENTIAL_REJECTED) } catch (storage: Exception) { unconfirmed(expected, storage.failure()) }
                } else unconfirmed(expected, error.failure())
            }
        }
    }
    private fun finishLogout(expected: Long, result: LogoutResult) = update(expected) {
        store.clear()
        epoch++
        api.cancelBefore(epoch)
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
