package eu.taxido.customer.feature.booking

import android.os.SystemClock
import eu.taxido.customer.core.auth.authorizes
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.CustomerFrame
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.feature.profile.ProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

class CustomerRealtimeState(val epoch: Long, val healthy: Boolean, val historyGeneration: Long, val retryAt: Long = 0)

/** Application owner. Network input is rendezvous-only while the consumer awaits the active-v2 proof. */
class CustomerRealtime internal constructor(private val auth: AuthRepository, private val profiles: ProfileRepository,
    scope: CoroutineScope, private val elapsed: () -> Long = SystemClock::elapsedRealtime) {
    private val readLock = Mutex()
    internal suspend fun <T> read(block: suspend () -> T): T = readLock.withLock { block() }

    private val foreground = MutableStateFlow(false)
    private val owners = mutableSetOf<Any>()
    private val mutable = MutableStateFlow(CustomerRealtimeState(-1, false, 0))
    val state = mutable.asStateFlow()
    @Volatile private var projection: CustomerProjection? = null
    private var retryAt = 0L
    private var retryEpoch = -1L
    private var history = 0L

    init {
        scope.launch {
            combine(foreground, auth.state) { visible, session ->
                if (visible && session.status == SessionStatus.AUTHENTICATED) session.epoch to session.revision else null
            }.distinctUntilChanged().collectLatest { binding ->
                mutable.value = CustomerRealtimeState(-1, false, ++history)
                if (binding != null) consume(binding.first, binding.second)
            }
        }
    }

    // Activity lifecycle callbacks run on main. Overlapping activities share this owner.
    fun foreground(owner: Any, visible: Boolean) {
        if (visible) owners.add(owner) else owners.remove(owner)
        foreground.value = owners.isNotEmpty()
    }

    private val restRevision = java.util.concurrent.atomic.AtomicLong()
    internal fun now() = elapsed()
    fun cooldown() = (state.value.retryAt - elapsed()).coerceAtLeast(0)

    fun observeRest() {
        restRevision.incrementAndGet()
        projection?.observeRest()
    }

    private suspend fun consume(epoch: Long, revision: Long) {
        if (retryEpoch != epoch) { retryEpoch = epoch; retryAt = 0 }
        var failures = 0
        var bootstrap = true
        var checkpointRest = -1L
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                delay((retryAt - elapsed()).coerceAtLeast(0))
                try {
                    val current = projection ?: CustomerProjection(read { profiles.load(epoch) }?.customerId ?: return).also { projection = it }
                    if (bootstrap || restRevision.get() != checkpointRest) {
                        checkpointRest = restRevision.get()
                        read { current.bootstrap { auth.activeCustomerSnapshot(epoch) } }
                        bootstrap = false
                    }
                    val token = requireNotNull(current.snapshot()).appliedCursor
                    channelFlow<CustomerFrame?> {
                        auth.customerStream(token, epoch, opened = { trySendBlocking(null).getOrThrow() }) { frame ->
                            trySendBlocking(frame).getOrThrow()
                        }
                    }.buffer(0).collect { frame ->
                        if (!auth.state.value.authorizes(epoch, revision)) throw AuthException(Failure.STALE)
                        if (frame == null) {
                            if (restRevision.get() != checkpointRest) throw AuthException(Failure.STALE)
                            mutable.value = CustomerRealtimeState(epoch, true, ++history)
                        } else {
                            val before = current.snapshot()
                            read { current.apply(frame) { id, cursor -> auth.activeCustomerChange(id, cursor, epoch) } }
                            if (!auth.state.value.authorizes(epoch, revision)) throw AuthException(Failure.STALE)
                            if (before?.historyGeneration != current.snapshot()?.historyGeneration) mutable.value = CustomerRealtimeState(epoch, true, ++history)
                            failures = 0
                        }
                    }
                    throw AuthException(Failure.NETWORK)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: AuthException) {
                    // An untouched checkpoint can replay from its applied cursor after disconnect.
                    bootstrap = bootstrap || error.failure !in setOf(Failure.NETWORK, Failure.RATE_LIMITED, Failure.UNAVAILABLE)
                    if (error.failure in setOf(Failure.FORBIDDEN, Failure.UNAUTHORIZED, Failure.NOT_FOUND)) return
                    failures = (failures + 1).coerceAtMost(4)
                    val wait = maxOf((5000L shl (failures - 1)).coerceAtMost(30000) + Random.nextLong(1500), error.retryAfterMillis)
                    val time = elapsed()
                    retryAt = time + minOf(wait, Long.MAX_VALUE - time)
                    mutable.value = CustomerRealtimeState(epoch, false, ++history,
                        time + minOf(error.retryAfterMillis, Long.MAX_VALUE - time))
                }
            }
        } finally {
            projection?.observeRest()
            projection = null
            mutable.value = CustomerRealtimeState(epoch, false, ++history)
        }
    }
}
