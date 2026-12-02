package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.location.LocationClock
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.offers.OfferPage
import eu.taxido.mobile.feature.offers.PendingCommand
import eu.taxido.mobile.feature.ride.ActiveRide
import eu.taxido.mobile.feature.ride.scope
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

data class DriverReadiness(val profile: DriverView, val vehicle: VehicleView?, val ride: ActiveRide?) {
    val offerEligible get() = profile.approvalStatus == Approval.APPROVED && profile.online && ride == null
    val dispatchReady get() = profile.approvalStatus == Approval.APPROVED && profile.online &&
        vehicle?.let { it.active && it.approvalStatus == Approval.APPROVED } == true && ride == null
}

class VerifiedReadiness internal constructor(val snapshot: DriverReadiness, internal val startedNanos: Long,
    internal val credentialRevision: Long, internal val invalidation: Long)

data class DriverReadState(val display: DriverReadiness? = null, val verified: VerifiedReadiness? = null,
    val failure: Failure? = null, val offers: OfferPage? = null, val offerFailure: Failure? = null,
    internal val observationRevision: Long = 0)

internal class RideObservationFence(val owner: Any, val accountId: UUID, val epoch: Long, val credentials: Long,
    val projection: Long)

internal val Failure.retryableRead get() = this in setOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.RATE_LIMITED)
internal val Failure.deniedRead get() = this in setOf(Failure.UNAUTHORIZED, Failure.FORBIDDEN, Failure.STALE)

/** Main-thread confined. Waiters can cancel without cancelling the session's shared read. */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverSessionCoordinator(private val repository: DriverRepository, private val clock: LocationClock,
    parent: CoroutineScope, private val polling: OfferPollingPolicy = OfferPollingPolicy()) {
    private val lifetime = SupervisorJob(parent.coroutineContext[Job])
    private val scope = CoroutineScope(parent.coroutineContext + lifetime)
    private val mutable = MutableStateFlow(DriverReadState())
    val state = mutable.asStateFlow()
    private data class Foreground(val owner: Any, val offerPage: Int?)
    private val foreground = MutableStateFlow<Foreground?>(null)
    internal val foregroundOwner = foreground.map { it?.owner }.distinctUntilChanged()
    private val service = MutableStateFlow(false)
    private val mutation = MutableStateFlow<Any?>(null)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var generation = 0L
    private var expiry: Job? = null
    private var inFlight: Deferred<Result<VerifiedReadiness>>? = null
    private var fetching = false
    private var credentialRevision = repository.auth.state.value.revision

    init {
        scope.launch {
            repository.auth.state.collect { session ->
                if (session.epoch != repository.epoch || (session.status != SessionStatus.REFRESHING &&
                        (session.status != SessionStatus.AUTHENTICATED || session.identity != repository.identity))) {
                    close()
                } else if (session.status == SessionStatus.AUTHENTICATED && credentialRevision != session.revision) {
                    credentialRevision = session.revision
                    if (state.value.verified?.credentialRevision != session.revision) invalidate()
                } else if (session.status == SessionStatus.REFRESHING) {
                    mutable.update { it.copy(verified = null, offers = null, offerFailure = null) }
                }
            }
        }
        scope.launch {
            combine(foreground, service, mutation) { ui, fgs, command ->
                (ui != null || fgs) && command == null
            }.distinctUntilChanged().collectLatest { needed ->
                if (!needed) return@collectLatest
                var failures = 0
                while (isActive && mutation.value == null) {
                    wake.tryReceive()
                    val failure = read(scheduled = true).exceptionOrNull() as? AuthException
                    if (failure?.failure?.deniedRead == true && failure.failure != Failure.STALE) {
                        wake.receive()
                        continue
                    }
                    failures = if (failure?.failure?.retryableRead == true) failures + 1 else 0
                    withTimeoutOrNull(polling.delayMillis(failures)) { wake.receive() }
                }
            }
        }
        scope.launch {
            combine(foreground, state, mutation) { ui, read, command ->
                ui?.offerPage?.takeIf { command == null &&
                    read.verified?.let { allowed(it) && it.snapshot.offerEligible } == true }
            }.distinctUntilChanged().collectLatest { page ->
                mutable.update { it.copy(offers = null, offerFailure = null) }
                if (page == null) return@collectLatest
                var failures = 0
                while (isActive && mutation.value == null) {
                    if (authority()?.snapshot?.offerEligible != true || state.value.failure?.deniedRead == true) {
                        delay(polling.intervalMillis)
                        continue
                    }
                    val revision = generation
                    val credential = repository.auth.state.value.revision
                    val result = try {
                        withTimeoutOrNull(8_000) { repository.offers(page) } ?: throw AuthException(Failure.NETWORK)
                    } catch (error: AuthException) {
                        if (revision == generation && foreground.value?.offerPage == page &&
                            credential == repository.auth.state.value.revision) {
                            if (error.failure.deniedRead) {
                                reject(error.failure)
                                return@collectLatest
                            }
                            mutable.update { it.copy(offers = null, offerFailure = error.failure) }
                        }
                        null
                    }
                    if (mutation.value == null && revision == generation && foreground.value?.offerPage == page &&
                        credential == repository.auth.state.value.revision && authority()?.snapshot?.offerEligible == true && result != null) {
                        mutable.update { it.copy(offers = result, offerFailure = null) }
                    }
                    failures = if (result == null) failures + 1 else 0
                    delay(polling.delayMillis(failures))
                }
            }
        }
    }

    fun foreground(owner: Any, visible: Boolean, offerPage: Int?) {
        if (!lifetime.isActive) return
        if (visible) foreground.value = Foreground(owner, offerPage)
        else if (ownsForeground(owner)) foreground.value = null
    }

    fun ownsForeground(owner: Any) = foreground.value?.owner === owner
    fun service(active: Boolean) { service.value = active }

    fun beginMutation(owner: Any) {
        if (!lifetime.isActive || !ownsForeground(owner)) throw AuthException(Failure.STALE)
        if (!mutation.compareAndSet(null, owner)) throw AuthException(Failure.CONFLICT)
    }
    fun endMutation(owner: Any) {
        if (mutation.value !== owner) return
        invalidate()
        mutation.value = null
    }

    fun gpsAuthority(): VerifiedReadiness? = authority().takeIf { mutation.value == null }

    fun authority(): VerifiedReadiness? = state.value.verified?.takeIf(::allowed)

    private fun allowed(value: VerifiedReadiness): Boolean {
        val session = repository.auth.state.value
        return lifetime.isActive && session.status == SessionStatus.AUTHENTICATED && session.epoch == repository.epoch &&
            session.identity == repository.identity && session.revision == value.credentialRevision &&
            clock.elapsedNanos() - value.startedNanos in 0 until 15_000_000_000L
    }

    /** Push hints and command receipts revoke authority until the next successful REST read. */
    fun requestRefresh() { wake.trySend(Unit) }

    fun invalidate() = invalidateBooking(null)

    fun invalidateBooking(bookingId: UUID?) {
        val display = state.value.display
        invalidateDisplay(if (bookingId != null && display?.ride?.bookingId == bookingId) display.copy(ride = null) else display)
    }

    /** Captured in the command's I/O context immediately before its active-booking GET. */
    internal fun beginRideObservation(owner: Any): RideObservationFence {
        val session = repository.auth.state.value
        val projection = state.value.observationRevision
        repository.checkSession()
        if (!ownsForeground(owner)) throw AuthException(Failure.STALE)
        return RideObservationFence(owner, repository.identity.accountId, repository.epoch, session.revision, projection)
    }

    internal fun projectRideObservation(owner: Any, driverId: UUID, observed: ActiveRide?, fence: RideObservationFence) {
        repository.checkSession()
        if (!lifetime.isActive || !ownsForeground(owner) || fence.owner !== owner ||
            fence.accountId != repository.identity.accountId || fence.epoch != repository.epoch ||
            fence.credentials != repository.auth.state.value.revision) return
        val reads = state.value
        val display = reads.display
        if (display != null && display.profile.driverId != driverId || observed != null && observed.driverId != driverId) return
        val current = display?.ride
        val regresses = current != null && observed != null && current.scope == observed.scope && observed.regresses(current)
        // A later publication makes a conflicting overlap ambiguous. Keep its display and revalidate.
        if (fence.projection != reads.observationRevision || regresses) {
            if (observed != current) invalidate()
            return
        }
        // Even an equivalent observation can fence an outstanding read that has not published yet.
        if (observed != current || fetching) invalidateDisplay(display?.copy(ride = observed))
        else mutable.update { it.copy(observationRevision = it.observationRevision + 1) }
    }

    /** A business receipt is scoped to its intent and never issues readiness. */
    internal fun projectRideReceipt(owner: Any, intent: PendingCommand, observed: ActiveRide) {
        repository.checkSession()
        if (!ownsForeground(owner) || intent.accountId != repository.identity.accountId) throw AuthException(Failure.STALE)
        val display = state.value.display
        if (display == null) {
            if (fetching) invalidateDisplay(null)
            return
        }
        val current = display.ride ?: return
        if (display.profile.driverId != intent.driverId || current.driverId != intent.driverId ||
            current.bookingId != intent.bookingId || current.vehicleId != intent.vehicleId) return
        if (observed.scope != current.scope || observed.regresses(current)) return
        if (observed != current) invalidateDisplay(display.copy(ride = observed))
    }

    private fun ActiveRide.regresses(current: ActiveRide) = status < current.status ||
        current.arrivedAt != null && current.arrivedAt != arrivedAt ||
        current.startedAt != null && current.startedAt != startedAt

    private fun invalidateDisplay(display: DriverReadiness?) {
        generation++
        expiry?.cancel()
        mutable.update { it.copy(display = display, verified = null, offers = null, offerFailure = null,
            observationRevision = it.observationRevision + 1) }
        wake.trySend(Unit)
    }

    fun requireAuthority(read: VerifiedReadiness) {
        val latest = authority()
        if (!allowed(read) || latest?.invalidation != read.invalidation || latest.snapshot != read.snapshot)
            throw AuthException(Failure.STALE)
    }

    fun reject(failure: Failure) {
        generation++
        expiry?.cancel()
        mutable.update { DriverReadState(failure = failure, observationRevision = it.observationRevision + 1) }
        if (failure == Failure.FORBIDDEN) checkDeniedIdentity()
    }

    private fun checkDeniedIdentity() {
        scope.launch {
            withTimeoutOrNull(8_000) {
                try { repository.auth.verifyIdentity(repository.epoch) } catch (_: AuthException) { }
            }
        }
    }

    fun close() {
        lifetime.cancel()
        foreground.value = null
        service.value = false
        mutation.value = null
        inFlight = null
        expiry = null
        mutable.update { DriverReadState(observationRevision = it.observationRevision + 1) }
    }

    suspend fun refresh(): VerifiedReadiness = read().getOrThrow().also(::requireAuthority)

    /** A pre-command read may join a request started after this call, never one already in flight. */
    suspend fun revalidate(): VerifiedReadiness {
        val previous = inFlight
        if (previous?.isCompleted == false) previous.join()
        return refresh()
    }

    private suspend fun read(scheduled: Boolean = false): Result<VerifiedReadiness> {
        if (!lifetime.isActive) return Result.failure(AuthException(Failure.STALE))
        inFlight?.takeUnless { it.isCompleted }?.let { return it.await() }
        val request = scope.async(start = CoroutineStart.LAZY) {
            if (scheduled && mutation.value != null) Result.failure(AuthException(Failure.STALE)) else fetch()
        }
        inFlight = request
        request.start()
        return request.await()
    }

    private suspend fun fetch(): Result<VerifiedReadiness> {
        val expected = generation
        val started = clock.elapsedNanos()
        val session = repository.auth.state.value
        if (session.status == SessionStatus.REFRESHING) return Result.failure(AuthException(Failure.STALE))
        val credentials = session.revision
        return try {
            fetching = true
            val snapshot = try {
                withTimeoutOrNull(8_000) { repository.readiness() } ?: throw AuthException(Failure.NETWORK)
            } finally { fetching = false }
            currentCoroutineContext().ensureActive()
            repository.checkSession()
            if (expected != generation || !allowed(VerifiedReadiness(snapshot, started, credentials, expected))) {
                if (expected == generation) mutable.update { it.copy(verified = null, offers = null) }
                return Result.failure(AuthException(Failure.STALE))
            }
            val previous = state.value.display
            if (previous?.ride?.scope != snapshot.ride?.scope || previous?.profile?.driverId != snapshot.profile.driverId ||
                previous.profile.approvalStatus != snapshot.profile.approvalStatus) generation++
            val verified = VerifiedReadiness(snapshot, started, credentials, generation)
            mutable.update { it.copy(display = snapshot, verified = verified, failure = null,
                offers = it.offers.takeIf { snapshot.offerEligible },
                offerFailure = it.offerFailure.takeIf { snapshot.offerEligible },
                observationRevision = it.observationRevision + 1) }
            expiry?.cancel()
            expiry = scope.launch {
                val remaining = (15_000_000_000L - (clock.elapsedNanos() - started)).coerceAtLeast(0)
                delay((remaining + 999_999) / 1_000_000)
                mutable.update { if (it.verified === verified) it.copy(verified = null, offers = null) else it }
            }
            Result.success(verified)
        } catch (error: AuthException) {
            if (expected == generation && lifetime.isActive && repository.auth.state.value.epoch == repository.epoch &&
                credentials == repository.auth.state.value.revision) {
                val denied = error.failure.deniedRead || error.failure == Failure.NOT_FOUND
                mutable.update { it.copy(display = it.display.takeUnless { denied },
                    verified = null, failure = error.failure, offers = null, offerFailure = null,
                    observationRevision = it.observationRevision + if (denied) 1 else 0) }
                if (error.failure == Failure.FORBIDDEN) checkDeniedIdentity()
            }
            Result.failure(error)
        }
    }
}
