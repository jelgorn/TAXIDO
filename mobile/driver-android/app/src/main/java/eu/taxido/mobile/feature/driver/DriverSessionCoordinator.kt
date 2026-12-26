package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.auth.authorizes
import eu.taxido.mobile.core.location.LocationClock
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.offers.OfferPage
import eu.taxido.mobile.feature.offers.PendingCommand
import eu.taxido.mobile.feature.ride.ActiveRide
import eu.taxido.mobile.feature.ride.scope
import eu.taxido.mobile.BuildConfig
import eu.taxido.mobile.core.network.DriverRealtimeRequest
import eu.taxido.mobile.feature.offers.OfferView
import eu.taxido.mobile.feature.offers.OfferStatus
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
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
    internal val observationRevision: Long = 0, val transport: DriverTransport = DriverTransport.STOPPED,
    val historyGeneration: Long = 0, internal val snapshotGeneration: Long = 0, internal val offerProjectionRevision: Long = 0,
    internal val checkpoint: DriverCheckpoint? = null, internal val receipt: DriverReceipt? = null, internal val tracked: List<OfferView> = emptyList())

internal class RideObservationFence(val owner: Any, val accountId: UUID, val epoch: Long, val credentials: Long,
    val projection: Long)

internal val Failure.retryableRead get() = this in setOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.RATE_LIMITED)
internal val Failure.deniedRead get() = this in setOf(Failure.UNAUTHORIZED, Failure.FORBIDDEN, Failure.STALE)

/** Main-thread confined. Waiters can cancel without cancelling the session's shared read. */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverSessionCoordinator(private val repository: DriverRepository, private val clock: LocationClock,
    parent: CoroutineScope, private val polling: OfferPollingPolicy = OfferPollingPolicy(),
    private val realtimeEnabled: Boolean = BuildConfig.DRIVER_SSE_ENABLED,
    private val jitter: (Long) -> Long = { kotlin.random.Random.nextLong(it + 1) }) {
    val realtimeCounters = DriverRealtimeCounters()
    private val lifetime = SupervisorJob(parent.coroutineContext[Job])
    private val scope = CoroutineScope(parent.coroutineContext + lifetime)
    private val mutable = MutableStateFlow(DriverReadState())
    val state = mutable.asStateFlow()
    private data class Foreground(val owner: Any, val offerPage: Int?)
    private val foreground = MutableStateFlow<Foreground?>(null)
    internal val foregroundOwner = foreground.map { it?.owner }.distinctUntilChanged()
    private val service = MutableStateFlow(false)
    private data class Mutation(val owner: Any, val directAuthority: Boolean)
    private val mutation = MutableStateFlow<Mutation?>(null)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var generation = 0L
    private val endedBookings = mutableSetOf<UUID>()
    private var expiry: Job? = null
    private var inFlight: Deferred<Result<VerifiedReadiness>>? = null
    private var inFlightRevision = 0L
    private var readinessRetryAt = 0L
    private val lastSuccessfulRead = MutableStateFlow<VerifiedReadiness?>(null)
    private val manualReadRequests = MutableStateFlow(0L)
    private class OfferTiming(var deadline: Long, var due: Long)
    private class OfferRead(val started: Long, val epoch: Long, val command: Long)
    private enum class FallbackOutcome { SUCCESS, FAILURE, DISCARDED }
    private data class OfferObservation(val fact: OfferView, val deadline: Long, val retainUntil: Long,
        val revision: Long, val unavailableAt: Long? = null)
    private class CompleteOfferRead(val revision: Long, val openIds: Set<UUID>)
    private val offerReads = mutableSetOf<OfferRead>()
    private val offerObservations = mutableMapOf<UUID, OfferObservation>()
    private val offerRecovery = Channel<Unit>(Channel.CONFLATED)
    private var offerEpoch = 0L
    private var offerPausedUntil = 0L
    private var needsOfferSnapshot = false
    private var completeOfferRead = CompleteOfferRead(0, emptySet())

    private companion object {
        const val OFFER_OBSERVATION_LIMIT = 1024
        const val READINESS_LEASE_NANOS = 15_000_000_000L
        const val READINESS_REFRESH_RESERVE_NANOS = 5_000_000_000L
        const val OFFER_TTL_NANOS = 15_000_000_000L
        const val STREAM_IDLE_NANOS = 9_000_000_000L
        const val PROOF_TIMEOUT_MILLIS = 3_000L
        const val SNAPSHOT_TIMEOUT_MILLIS = 4_000L
    }
    private data class DetailKey(val id: UUID, val credential: Long, val projection: Long, val command: Long)
    private class DetailRead(val work: Deferred<OfferView>, var waiters: Int = 0)
    private val details = mutableMapOf<DetailKey, DetailRead>()
    private val offerTiming = mutableMapOf<UUID, OfferTiming>()
    private data class PublicationFence(val readiness: Long, val offers: Long, val command: Long)
    private class ProjectionChanged : Exception()
    private sealed interface StreamSignal {
        data object Opened : StreamSignal
        data object Heartbeat : StreamSignal
        data class Frame(val event: Result<DriverRealtime.Event>) : StreamSignal
    }
    private var readinessObservation = 0L
    private var offerObservation = 0L
    private var commandRevision = 0L
    private var receiptRevision: Long? = null
    private val receiptEvents = mutableMapOf<UUID, Long>()
    private val deniedRevision = MutableStateFlow<Long?>(null)
    private var nextFallbackNanos = 0L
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
        if (realtimeEnabled) scope.launch {
            val recovery = mutableMapOf<OfferView, Job>()
            state.map { read ->
                read.tracked.takeIf { read.transport in setOf(DriverTransport.HEALTHY, DriverTransport.REST_FALLBACK) &&
                    read.verified?.let { allowed(it) && it.snapshot.offerEligible } == true }.orEmpty()
            }.distinctUntilChanged().collect { tracked ->
                recovery.entries.removeAll { (offer, work) ->
                    (offer !in tracked).also { if (it) work.cancel() }
                }
                for (offer in tracked) recovery.getOrPut(offer) { launch { recoverOffer(offer) } }
            }
        }
        if (realtimeEnabled) scope.launch {
            combine(foreground, service, mutation, repository.auth.state, deniedRevision) { ui, fgs, command, session, denied ->
                session.revision.takeIf { (ui != null || fgs) && command == null && session.revision != denied &&
                    session.authorizes(repository.epoch, session.revision) && session.identity == repository.identity }
            }.distinctUntilChanged().collectLatest { revision ->
                offerTiming.clear()
                mutable.update { it.copy(checkpoint = null, receipt = null, tracked = emptyList(), transport = DriverTransport.STOPPED, offers = null) }
                if (revision != null) try { runRealtime(revision) }
                catch (error: AuthException) { if (error.failure != Failure.STALE) throw error }
            }
        }
        scope.launch {
            combine(foreground, service, mutation, repository.auth.state) { ui, fgs, command, session ->
                session.revision.takeIf { (ui != null || fgs) && command == null &&
                    session.authorizes(repository.epoch, session.revision) && session.identity == repository.identity }
            }.distinctUntilChanged().collectLatest { credentials ->
                if (credentials == null) return@collectLatest
                var failures = 0
                while (isActive && mutation.value == null) {
                    delay(millisUntil(readinessRetryAt))
                    wake.tryReceive()
                    val previous = lastSuccessfulRead.value
                    val manual = manualReadRequests.value
                    val result = read(scheduled = true)
                    val read = result.getOrNull()
                    if (read != null) {
                        failures = 0
                        awaitReadinessRefresh(read)
                        continue
                    }
                    val failure = (result.exceptionOrNull() as? AuthException)?.failure
                    if (failure?.deniedRead == true && failure != Failure.STALE) {
                        wake.receive()
                        continue
                    }
                    failures = if (failure?.retryableRead == true) (failures + 1).coerceAtMost(4) else 0
                    val retryMillis = if (failure == Failure.STALE) 1_000 else polling.delayMillis(failures)
                    // Invalidation hints respect backoff; explicit UI refresh can retry transient errors.
                    val recovered = withTimeoutOrNull(maxOf(retryMillis, millisUntil(readinessRetryAt))) {
                        combine(lastSuccessfulRead, manualReadRequests) { latest, manualRequests ->
                            latest?.takeIf { it !== previous && it.credentialRevision == credentials } to manualRequests
                        }.first { (latest, requests) -> latest != null || requests != manual }.first
                    }
                    if (recovered != null) {
                        failures = 0
                        awaitReadinessRefresh(recovered)
                    }
                }
            }
        }
        scope.launch {
            // The running shift service keeps reading offers off screen, so a new one can be announced there.
            combine(foreground, service, state, mutation) { ui, fgs, read, command ->
                (ui?.offerPage ?: 0.takeIf { fgs })?.takeIf { command == null && (!realtimeEnabled || read.transport == DriverTransport.REST_FALLBACK) &&
                    read.verified?.let { allowed(it) && it.snapshot.offerEligible } == true }
            }.distinctUntilChanged().collectLatest { page ->
                if (!realtimeEnabled) mutable.update { it.copy(offers = null, offerFailure = null) }
                if (page == null) return@collectLatest
                var failures = 0
                while (isActive && mutation.value == null) {
                    if (authority()?.snapshot?.offerEligible != true || state.value.failure?.deniedRead == true) {
                        delay(polling.intervalMillis)
                        continue
                    }
                    if (realtimeEnabled) {
                        delay(((maxOf(nextFallbackNanos, offerPausedUntil) - clock.elapsedNanos()).coerceAtLeast(0) + 999_999) / 1_000_000)
                        // Let a due detail start first without waiting for its result.
                        val now = clock.elapsedNanos()
                        if (state.value.tracked.any { (offerTiming[it.offerId]?.due ?: Long.MAX_VALUE) <= now }) yield()
                        if (mutation.value != null || authority()?.snapshot?.offerEligible != true ||
                            state.value.transport != DriverTransport.REST_FALLBACK) return@collectLatest
                        if (clock.elapsedNanos() < offerPausedUntil) continue
                        nextFallbackNanos = clock.elapsedNanos() + 5_000_000_000L
                    }
                    val revision = generation
                    val credential = repository.auth.state.value.revision
                    val outcome = withOfferRead { offerRead ->
                        if (realtimeEnabled) realtimeCounters.fallbackPages++
                        val result = try {
                            withTimeoutOrNull(8_000) { if (realtimeEnabled) repository.fallbackOffers(page) else repository.offers(page) } ?: throw AuthException(Failure.NETWORK)
                        } catch (error: AuthException) {
                            currentCoroutineContext().ensureActive()
                            val session = repository.auth.state.value
                            if (error.failure == Failure.STALE && credential != session.revision) return@collectLatest
                            if (revision == generation && (foreground.value?.offerPage ?: 0.takeIf { service.value }) == page &&
                                credential == session.revision && isCurrentOfferRead(offerRead) &&
                                (!realtimeEnabled || state.value.transport == DriverTransport.REST_FALLBACK &&
                                    session.authorizes(repository.epoch, credential) && session.identity == repository.identity)) {
                                if (realtimeEnabled && error.retryAfterMillis > 0) {
                                    val now = clock.elapsedNanos()
                                    val extra = error.retryAfterMillis.coerceAtMost((Long.MAX_VALUE - now) / 1_000_000)
                                    nextFallbackNanos = maxOf(nextFallbackNanos, now + extra * 1_000_000)
                                }
                                if (error.failure.deniedRead) {
                                    reject(error.failure)
                                    return@collectLatest
                                }
                                mutable.update { it.copy(offers = it.offers.takeIf { realtimeEnabled }, offerFailure = error.failure) }
                            } else if (realtimeEnabled) {
                                return@withOfferRead FallbackOutcome.DISCARDED
                            }
                            return@withOfferRead FallbackOutcome.FAILURE
                        }
                        currentCoroutineContext().ensureActive()
                        if (mutation.value == null && revision == generation && (foreground.value?.offerPage ?: 0.takeIf { service.value }) == page &&
                            credential == repository.auth.state.value.revision &&
                            isCurrentOfferRead(offerRead) && (!realtimeEnabled || state.value.transport == DriverTransport.REST_FALLBACK) &&
                            authority()?.snapshot?.offerEligible == true) {
                            if (allowsOffers(offerRead)) publishFallbackOffers(result)
                        } else if (realtimeEnabled) {
                            return@withOfferRead FallbackOutcome.DISCARDED
                        }
                        FallbackOutcome.SUCCESS
                    }
                    failures = when (outcome) {
                        FallbackOutcome.SUCCESS -> 0
                        FallbackOutcome.FAILURE -> failures + 1
                        // The next iteration uses the existing GET deadline and capacity pause.
                        FallbackOutcome.DISCARDED -> continue
                    }
                    delay(if (realtimeEnabled && failures == 0) 5_000 else polling.delayMillis(failures))
                }
            }
        }
    }

    private inline fun <T> withOfferRead(block: (OfferRead) -> T): T {
        pruneOfferObservations()
        val read = OfferRead(clock.elapsedNanos(), offerEpoch, commandRevision)
        offerReads += read
        try {
            return block(read)
        } finally {
            offerReads -= read
            pruneOfferObservations()
        }
    }

    private fun isCurrentOfferRead(read: OfferRead) =
        read.epoch == offerEpoch && read.command == commandRevision && mutation.value == null

    private fun allowsOffers(read: OfferRead, recoverySnapshot: Boolean = false) =
        isCurrentOfferRead(read) && clock.elapsedNanos() >= offerPausedUntil && (!needsOfferSnapshot || recoverySnapshot)

    private fun pruneOfferObservations() {
        val now = clock.elapsedNanos()
        val oldest = offerReads.asSequence().filter { it.epoch == offerEpoch && it.command == commandRevision }.minOfOrNull { it.started }
        offerObservations.values.removeAll { it.retainUntil <= now && (oldest == null || oldest > it.retainUntil) }
    }

    private fun reserveOffers(offers: List<OfferView>): Boolean {
        if (offerObservations.size + offers.count { it.offerId !in offerObservations } <= OFFER_OBSERVATION_LIMIT) return true
        // Fence every overlapping reader before waiting out the maximum lifetime of unrecorded offers.
        offerEpoch++
        offerPausedUntil = clock.elapsedNanos() + OFFER_TTL_NANOS
        needsOfferSnapshot = realtimeEnabled
        mutable.update { it.copy(offers = null, tracked = emptyList()) }
        offerRecovery.trySend(Unit)
        return false
    }

    private fun deadline(offer: OfferView, now: Long) =
        now + offer.remaining(clock.now(), now)
            .coerceIn(java.time.Duration.ZERO, java.time.Duration.ofSeconds(15)).toMillis() * 1_000_000L

    private fun recordOffer(offer: OfferView, revision: Long): OfferObservation {
        val now = clock.elapsedNanos()
        val previous = offerObservations[offer.offerId]
        if (previous != null && (previous.fact.terminal || previous.unavailableAt != null ||
                !offer.terminal && previous.fact.requestStartedNanos > offer.requestStartedNanos)) return previous
        // The server sample precedes receipt. Keep the fence through the latest possible expiry,
        // even when subtracting the full request time gives an earlier local action deadline.
        val serverRemaining = java.time.Duration.between(offer.serverNow ?: clock.now(), offer.expiresAt)
            .coerceIn(java.time.Duration.ZERO, java.time.Duration.ofSeconds(15)).toNanos()
        return OfferObservation(offer, minOf(previous?.deadline ?: Long.MAX_VALUE, deadline(offer, now)),
            minOf(previous?.retainUntil ?: Long.MAX_VALUE, now + serverRemaining), revision)
            .also { offerObservations[offer.offerId] = it }
    }

    private fun OfferObservation.open(now: Long) =
        !fact.terminal && unavailableAt == null && deadline > now

    private fun publishFallbackOffers(result: OfferPage) {
        if (!reserveOffers(result.items)) return
        val previous = state.value
        val known = previous.tracked.associateBy { it.offerId }
        val revision = ++offerObservation
        val partial = result.page != 0 || result.hasNext
        val now = clock.elapsedNanos()
        val items = result.items.mapNotNull { offer ->
            val observed = recordOffer(offer, revision)
            if (offer.terminal) observed.fact else observed.fact.takeIf { observed.open(now) }
        }
        if (!partial) completeOfferRead = CompleteOfferRead(revision,
            items.filterNot { it.terminal }.mapTo(mutableSetOf()) { it.offerId })
        val listed = result.items.mapTo(mutableSetOf()) { it.offerId }
        val outsidePage = previous.tracked.filter { partial && it.offerId !in listed }
        val tracked = if (realtimeEnabled) track(items + outsidePage).map { known[it.offerId] ?: it } else emptyList()
        val offers = result.copy(items = if (realtimeEnabled) visibleOffers(items, tracked) else items)
        mutable.value = previous.copy(offers = offers, offerFailure = null, tracked = tracked,
            offerProjectionRevision = offerObservation)
    }

    private fun track(offers: List<OfferView>): List<OfferView> {
        val now = clock.elapsedNanos()
        val open = offers.filter { offerObservations[it.offerId]?.open(now) == true && it.status == OfferStatus.OFFERED }
        offerTiming.keys.retainAll(open.map { it.offerId }.toSet())
        return open.onEach { offer ->
            val deadline = offerObservations.getValue(offer.offerId).deadline
            val timing = offerTiming.getOrPut(offer.offerId) {
                OfferTiming(deadline, minOf(now, offer.requestStartedNanos) + 5_000_000_000L)
            }
            timing.deadline = minOf(timing.deadline, deadline)
        }
    }

    internal fun appliedOffer(id: UUID): OfferView? =
        state.value.offers?.items?.firstOrNull { it.offerId == id }
            .takeIf { realtimeEnabled && authority()?.snapshot?.offerEligible == true }

    internal fun offerDeadlineNanos(id: UUID): Long = offerObservations[id]?.deadline ?: Long.MAX_VALUE

    internal fun endedOffer(id: UUID): Boolean = offerObservations[id]?.let {
        it.fact.terminal || it.unavailableAt != null
    } == true

    internal fun observedOffer(id: UUID): OfferView? = offerObservations[id]?.let(::offerDetailView)

    internal fun recordClosedOffer(offer: OfferView) {
        if (!offer.terminal || !reserveOffers(listOf(offer))) return
        recordOffer(offer, ++offerObservation)
        projectOfferDetail(offer.offerId, null)
    }

    internal suspend fun offerDetail(id: UUID): OfferView {
        repository.checkSession()
        val key = DetailKey(id, repository.auth.state.value.revision, state.value.historyGeneration, commandRevision)
        val flight = details.getOrPut(key) {
            DetailRead(scope.async(start = CoroutineStart.LAZY) {
                withOfferRead { read ->
                    if (clock.elapsedNanos() < offerPausedUntil) throw AuthException(Failure.UNAVAILABLE)
                    val offer = try {
                        repository.offer(id)
                    } catch (error: AuthException) {
                        if (error.failure == Failure.NOT_FOUND || error.failure == Failure.FORBIDDEN) {
                            currentCoroutineContext().ensureActive()
                            checkDetail(key)
                            val observed = offerObservations[id]
                            if (allowsOffers(read) && observed?.fact?.status == OfferStatus.OFFERED &&
                                observed.fact.requestStartedNanos <= read.started) {
                                offerObservations[id] = observed.copy(revision = ++offerObservation, unavailableAt = clock.elapsedNanos())
                                projectOfferDetail(id, null)
                            }
                        }
                        throw error
                    }
                    currentCoroutineContext().ensureActive()
                    checkDetail(key)
                    if (!allowsOffers(read)) throw AuthException(Failure.STALE)
                    if (!reserveOffers(listOf(offer))) throw AuthException(Failure.UNAVAILABLE)
                    val observed = recordOffer(offer, ++offerObservation)
                    val detail = offerDetailView(observed)
                    offerTiming[id]?.let { it.deadline = minOf(it.deadline, observed.deadline) }
                    projectOfferDetail(id, detail.takeIf { observed.open(clock.elapsedNanos()) })
                    detail
                }
            })
        }
        flight.waiters++
        try {
            return withOfferRead { read ->
                val offer = flight.work.await()
                checkDetail(key)
                if (!allowsOffers(read)) throw AuthException(Failure.STALE)
                offerObservations[id]?.let(::offerDetailView) ?: offer
            }
        } finally {
            if (--flight.waiters == 0) {
                details.remove(key)
                flight.work.cancel()
            }
        }
    }

    private fun offerDetailView(observed: OfferObservation) = observed.fact.let { offer ->
        offer.copy(actionable = offer.actionable && observed.open(clock.elapsedNanos()),
            actionDeadlineNanos = if (realtimeEnabled)
                minOf(observed.deadline, offer.requestStartedNanos + 5_000_000_000L) else observed.deadline)
    }

    private fun checkDetail(key: DetailKey) {
        repository.checkSession()
        if (!lifetime.isActive || key.credential != repository.auth.state.value.revision ||
            state.value.historyGeneration != key.projection || commandRevision != key.command)
            throw AuthException(Failure.STALE)
    }

    private fun projectOfferDetail(id: UUID, open: OfferView?) {
        val read = state.value
        if (open == null) offerTiming.remove(id)
        mutable.value = read.copy(
            offerProjectionRevision = offerObservation,
            tracked = if (open == null) read.tracked.filterNot { it.offerId == id } else read.tracked,
            offers = read.offers?.let { page ->
                page.copy(items = page.items.mapNotNull { if (it.offerId != id) it else open })
            },
        )
    }

    private suspend fun recoverOffer(initial: OfferView) {
        val revision = repository.auth.state.value.revision
        val id = initial.offerId
        val timing = offerTiming[id] ?: return
        var failures = 0
        while (true) {
            delay(((minOf(timing.due, timing.deadline) - clock.elapsedNanos()).coerceAtLeast(0) + 999_999) / 1_000_000)
            val started = clock.elapsedNanos()
            if (started >= timing.deadline) {
                if (initial in state.value.tracked && repository.auth.state.value.authorizes(repository.epoch, revision))
                    projectOfferDetail(id, null)
                pruneOfferObservations()
                return
            }
            if (initial !in state.value.tracked || authority()?.snapshot?.offerEligible != true ||
                !repository.auth.state.value.authorizes(repository.epoch, revision)) return
            timing.due = started + 5_000_000_000L
            mutable.update { read -> read.copy(offers = read.offers?.let { page ->
                page.copy(items = page.items.map { if (it.offerId != id) it else it.copy(actionable = false) })
            }) }
            try {
                realtimeCounters.offerDetails++
                withTimeoutOrNull(minOf(5000, (timing.deadline - started + 999_999) / 1_000_000)) {
                    offerDetail(id)
                } ?: throw AuthException(Failure.NETWORK)
                if (initial !in state.value.tracked) return
                failures = 0
            } catch (error: AuthException) {
                if (!error.failure.retryableRead && error.failure != Failure.NOT_FOUND) return
                if (initial !in state.value.tracked) return
                failures = (failures + 1).coerceAtMost(3)
                val wait = maxOf(minOf(5000L, 1000L shl failures), error.retryAfterMillis).coerceAtMost(15000)
                timing.due = maxOf(started + 5_000_000_000L, clock.elapsedNanos() + wait * 1_000_000L)
            }
        }
    }

    private fun current(revision: Long) {
        repository.checkSession()
        val session = repository.auth.state.value
        if (!lifetime.isActive || (foreground.value == null && !service.value) || mutation.value != null ||
            deniedRevision.value == revision || !session.authorizes(repository.epoch, revision) || session.identity != repository.identity)
            throw AuthException(Failure.STALE)
    }

    private fun publicationFence() = PublicationFence(readinessObservation, offerObservation, commandRevision)

    private fun offerFact(offer: OfferView) =
        offer.copy(serverNow = null, requestStartedNanos = 0, actionDeadlineNanos = Long.MAX_VALUE)

    private fun conflictsWithOffers(offers: List<OfferView>, fence: Long): Boolean {
        val now = clock.elapsedNanos()
        val open = offers.filterNot { it.terminal }.associateBy { it.offerId }
        if (open.keys.any { id ->
                val observed = offerObservations[id]
                observed?.let { it.fact.terminal || it.deadline <= now ||
                    it.unavailableAt != null } == true ||
                    completeOfferRead.revision > fence && id !in completeOfferRead.openIds &&
                    (observed?.revision ?: 0) < completeOfferRead.revision
            }) return true
        return offerObservations.any { (id, observed) ->
            observed.revision > fence &&
                (observed.revision >= completeOfferRead.revision || id in completeOfferRead.openIds) && observed.open(now) &&
                open[id]?.let(::offerFact) != offerFact(observed.fact)
        }
    }

    private suspend fun publish(point: DriverCheckpoint, revision: Long, read: OfferRead, fence: PublicationFence,
        receipt: DriverReceipt? = null, recoverySnapshot: Boolean = false, snapshot: Boolean = false) {
        currentCoroutineContext().ensureActive()
        current(revision)
        val old = state.value
        if (point.readiness.ride?.bookingId in endedBookings || !allowsOffers(read, recoverySnapshot) || fence.command != commandRevision ||
            fence.readiness != readinessObservation && old.display != point.readiness ||
            conflictsWithOffers(point.offers, fence.offers) || !reserveOffers(point.offers))
            throw ProjectionChanged()
        val offerRevision = ++offerObservation
        val present = point.offers.mapTo(mutableSetOf()) { it.offerId }
        val received = clock.elapsedNanos()
        // The active projection contains all live offers, including temporarily ineligible ones.
        // A proven omission fences old detail, polling and stream responses through the offer's TTL.
        offerObservations.replaceAll { id, previous ->
            if (id !in present && previous.open(received) && previous.revision <= fence.offers)
                previous.copy(revision = offerRevision, unavailableAt = received) else previous
        }
        point.offers.forEach { recordOffer(it, offerRevision) }
        val verified = old.verified
        val ready = point.readiness
        val matches = verified?.snapshot == ready
        generation++
        val tracked = track(point.offers)
        if (recoverySnapshot) {
            needsOfferSnapshot = false
            offerRecovery.tryReceive()
        }
        mutable.value = old.copy(checkpoint = point, receipt = receipt ?: old.receipt, tracked = tracked, historyGeneration = old.historyGeneration + 1,
            snapshotGeneration = old.snapshotGeneration + if (snapshot) 1 else 0,
            display = ready, verified = verified.takeIf { matches }, observationRevision = old.observationRevision + 1,
            offers = OfferPage(visibleOffers(point.offers, tracked), 0, maxOf(20, point.offers.size), false).takeIf { ready.offerEligible },
            offerFailure = null, offerProjectionRevision = offerObservation,
            transport = if (recoverySnapshot) DriverTransport.CONNECTING else old.transport)
        if (!matches) requestRefresh()
    }

    private fun visibleOffers(offers: List<OfferView>, tracked: List<OfferView>): List<OfferView> {
        val open = tracked.mapTo(mutableSetOf()) { it.offerId }
        return offers.filter { it.terminal || it.offerId in open }.map { offer ->
            offerTiming[offer.offerId]?.let {
                offer.copy(actionDeadlineNanos = minOf(offer.actionDeadlineNanos, it.deadline, offer.requestStartedNanos + 5_000_000_000L))
            } ?: offer
        }
    }

    private suspend fun runRealtime(revision: Long) = coroutineScope {
        if (receiptRevision != revision) {
            receiptRevision = revision
            receiptEvents.clear()
        }
        val receipts = Channel<DriverReceipt>(16)
        val worker = launch {
            for (receipt in receipts) {
                try { confirmReceipt(receipt, revision) }
                catch (error: AuthException) {
                    if (error.failure == Failure.STALE) break
                    current(revision)
                    reject(error.failure)
                    break
                }
            }
        }
        try { maintainStream(revision, receipts) }
        finally {
            receipts.cancel()
            worker.cancel()
        }
    }

    private suspend fun maintainStream(revision: Long, receipts: Channel<DriverReceipt>) {
        var failures = 0
        while (currentCoroutineContext().isActive) {
            var retryAfter = 0L
            try {
                current(revision)
                val recoverySnapshot = needsOfferSnapshot
                if (state.value.checkpoint == null || recoverySnapshot) {
                    if (failures == 0) mutable.update { it.copy(transport = DriverTransport.BOOTSTRAP) }
                    if (clock.elapsedNanos() < offerPausedUntil) throw ProjectionChanged()
                    withOfferRead { activeRead ->
                        val read = requireNotNull(activeRead)
                        val fence = publicationFence()
                        realtimeCounters.snapshots++
                        val point = readProjection(DriverRealtimeRequest.Snapshot, revision, read.started, SNAPSHOT_TIMEOUT_MILLIS) {
                            DriverRealtime.checkpoint(it, repository.identity.accountId, read.started)
                        }
                        publish(point, revision, read, fence, recoverySnapshot = recoverySnapshot, snapshot = true)
                    }
                }
                current(revision)
                if (failures == 0) mutable.update { it.copy(transport = DriverTransport.CONNECTING) }
                val cursor = state.value.checkpoint?.cursor ?: throw AuthException(Failure.CONFLICT)
                if (failures > 0) realtimeCounters.reconnects++
                val lastActivity = AtomicLong(clock.elapsedNanos())
                channelFlow<StreamSignal> {
                    val recovery = launch {
                        offerRecovery.receive()
                        throw ProjectionChanged()
                    }
                    val watchdog = launch {
                        while (true) {
                            val observed = lastActivity.get()
                            val remaining = millisUntil(observed + STREAM_IDLE_NANOS)
                            if (remaining == 0L) {
                                if (lastActivity.get() != observed) continue
                                realtimeCounters.transportStalls++
                                throw AuthException(Failure.NETWORK)
                            }
                            delay(remaining)
                        }
                    }
                    fun enqueue(signal: StreamSignal) {
                        if (trySend(signal).isFailure) throw AuthException(Failure.NETWORK)
                    }
                    try {
                        repository.auth.stream(cursor, repository.epoch, revision,
                            { enqueue(StreamSignal.Opened) },
                            {
                                lastActivity.accumulateAndGet(clock.elapsedNanos(), ::maxOf)
                                enqueue(StreamSignal.Heartbeat)
                            },
                            { frame ->
                                val received = clock.elapsedNanos()
                                val event = runCatching {
                                    if (frame.event == "resync-required") throw AuthException(Failure.CONFLICT)
                                    DriverRealtime.event(frame, clock.now())
                                }
                                if (event.isSuccess) lastActivity.accumulateAndGet(received, ::maxOf)
                                enqueue(StreamSignal.Frame(event))
                            })
                    } finally {
                        recovery.cancel()
                        watchdog.cancel()
                    }
                }.buffer(16).collect { signal ->
                    current(revision)
                    when (signal) {
                        StreamSignal.Opened -> {
                            realtimeCounters.activeStreams = 1
                            realtimeCounters.streamOpens++
                            return@collect
                        }
                        StreamSignal.Heartbeat -> realtimeCounters.heartbeats++
                        is StreamSignal.Frame -> applyFrame(signal.event.getOrThrow(), revision, receipts)
                    }
                    failures = 0
                    mutable.update { it.copy(transport = DriverTransport.HEALTHY) }
                }
            } catch (_: ProjectionChanged) {
                // Retry from the last applied position after overlapping REST and realtime reads disagree.
                realtimeCounters.staleDrops++
            } catch (error: AuthException) {
                if (error.failure == Failure.STALE) { realtimeCounters.staleDrops++; return }
                current(revision)
                if (error.failure == Failure.FORBIDDEN || error.failure == Failure.UNAUTHORIZED) {
                    reject(error.failure)
                    return
                }
                if (error.failure in setOf(Failure.CONFLICT, Failure.PROTOCOL, Failure.NOT_FOUND)) {
                    realtimeCounters.resyncs++
                    mutable.update { it.copy(checkpoint = null) }
                }
                retryAfter = error.retryAfterMillis
            } finally { realtimeCounters.activeStreams = 0 }
            current(revision)
            failures = (failures + 1).coerceAtMost(7)
            val cap = (1_500L shl (failures - 1)).coerceAtMost(60_000L)
            if (failures == 1) mutable.update { it.copy(transport = DriverTransport.BACKOFF) }
            val base = minOf(cap, 48_000L)
            val offerPause = ((offerPausedUntil - clock.elapsedNanos()).coerceAtLeast(0) + 999_999) / 1_000_000
            val wait = maxOf(retryAfter, offerPause, base + jitter(base / 4))
            if (state.value.transport != DriverTransport.REST_FALLBACK) realtimeCounters.fallbacks++
            mutable.update { it.copy(transport = DriverTransport.REST_FALLBACK) }
            delay(wait)
        }
    }

    private suspend fun readProjection(request: DriverRealtimeRequest, revision: Long, started: Long, timeout: Long,
        decode: (String) -> DriverCheckpoint): DriverCheckpoint {
        val deadline = started + timeout * 1_000_000
        val point = withTimeoutOrNull(millisUntil(deadline)) {
            val body = repository.auth.realtime(request, repository.epoch, revision)
            currentCoroutineContext().ensureActive()
            decode(body)
        }
        if (point == null || clock.elapsedNanos() >= deadline) {
            realtimeCounters.projectionTimeouts++
            throw AuthException(Failure.NETWORK)
        }
        return point
    }

    private suspend fun applyFrame(event: DriverRealtime.Event, revision: Long, receipts: Channel<DriverReceipt>) {
        val prior = state.value.checkpoint ?: throw AuthException(Failure.CONFLICT)
        if (event.id in prior.appliedEvents) {
            realtimeCounters.duplicates++
            if (event.id == prior.lastEvent) return
            // A repeated older position cannot establish the continuation of this prefix.
            throw AuthException(Failure.CONFLICT)
        }
        if (prior.appliedEvents.size >= 4096) throw AuthException(Failure.CONFLICT)
        withOfferRead { activeRead ->
            val read = requireNotNull(activeRead)
            val fence = publicationFence()
            realtimeCounters.proofs++
            val point = readProjection(DriverRealtimeRequest.Proof(event.id, event.cursor), revision, read.started, PROOF_TIMEOUT_MILLIS) {
                DriverRealtime.checkpoint(it, repository.identity.accountId, read.started, prior, event)
            }
            current(revision)
            if (event.expires <= clock.now()) throw AuthException(Failure.CONFLICT)
            val offer = point.offers.firstOrNull { event.key == ("OFFER" to it.offerId) && it.status == OfferStatus.OFFERED }
            val now = clock.elapsedNanos()
            receiptEvents.values.removeAll { it <= now }
            val receipt = offer?.takeIf { event.id !in receiptEvents }?.let {
                val deadline = minOf(offerObservations[it.offerId]?.deadline ?: Long.MAX_VALUE,
                    now + it.remaining(clock.now(), now).toMillis().coerceIn(0, 15_000) * 1_000_000L)
                if (deadline > now) DriverReceipt(DriverRealtimeRequest.Receipt(it.offerId, event.id, event.cursor),
                    minOf(event.expires, it.expiresAt), deadline) else null
            }
            val previousReceipt = state.value.receipt
            publish(point, revision, read, fence, receipt)
            if (receipt != null) {
                if (receiptEvents.size < 4096 && receipts.trySend(receipt).isSuccess) receiptEvents[event.id] = receipt.deadlineNanos
                else {
                    // A saturated technical queue drops the newest receipt and keeps the applied business checkpoint.
                    realtimeCounters.receiptsDropped++
                    mutable.update { if (it.receipt === receipt) it.copy(receipt = previousReceipt) else it }
                }
            }
        }
    }

    private suspend fun confirmReceipt(receipt: DriverReceipt, revision: Long) {
        try {
            for (attempt in 0..1) {
                currentCoroutineContext().ensureActive()
                current(revision)
                val remaining = receiptRemainingMillis(receipt)
                if (remaining <= 0) return
                try {
                    withTimeoutOrNull(remaining) {
                        repository.auth.realtime(receipt.request, repository.epoch, revision)
                    } ?: throw AuthException(Failure.NETWORK)
                    current(revision)
                    realtimeCounters.receiptsConfirmed++
                    return
                } catch (error: AuthException) {
                    realtimeCounters.receiptFailures++
                    if (error.failure.deniedRead) throw error
                    if (!error.failure.retryableRead || attempt == 1) return
                    val wait = maxOf(1500L, error.retryAfterMillis)
                    if (wait >= receiptRemainingMillis(receipt)) return
                    delay(wait)
                }
            }
        } finally {
            mutable.update { if (it.receipt === receipt) it.copy(receipt = null) else it }
        }
    }

    private fun receiptRemainingMillis(receipt: DriverReceipt) = minOf(
        java.time.Duration.between(clock.now(), receipt.until).toMillis(),
        (receipt.deadlineNanos - clock.elapsedNanos()) / 1_000_000,
    )

    fun foreground(owner: Any, visible: Boolean, offerPage: Int?) {
        if (!lifetime.isActive) return
        if (visible) foreground.value = Foreground(owner, offerPage)
        else if (ownsForeground(owner)) foreground.value = null
    }

    fun ownsForeground(owner: Any) = foreground.value?.owner === owner
    fun service(active: Boolean) { service.value = active }

    fun beginMutation(owner: Any, directAuthority: Boolean = false) {
        if (!lifetime.isActive || !ownsForeground(owner)) throw AuthException(Failure.STALE)
        if (!mutation.compareAndSet(null, Mutation(owner, directAuthority))) throw AuthException(Failure.CONFLICT)
        commandRevision++
    }
    fun endMutation(owner: Any) {
        if (mutation.value?.owner !== owner) return
        invalidate()
        mutation.value = null
    }

    fun gpsAuthority(): VerifiedReadiness? = authority().takeIf { mutation.value == null }

    fun authority(): VerifiedReadiness? = state.value.verified?.takeIf(::allowed)

    private fun allowed(value: VerifiedReadiness): Boolean {
        val session = repository.auth.state.value
        return lifetime.isActive && session.authorizes(repository.epoch, value.credentialRevision) &&
            session.identity == repository.identity &&
            clock.elapsedNanos() - value.startedNanos in 0 until READINESS_LEASE_NANOS
    }

    private suspend fun awaitReadinessRefresh(read: VerifiedReadiness) {
        val cadence = if (realtimeEnabled) 10_000L else polling.intervalMillis
        val refreshAt = read.startedNanos + minOf(cadence * 1_000_000L,
            READINESS_LEASE_NANOS - READINESS_REFRESH_RESERVE_NANOS)
        withTimeoutOrNull(millisUntil(refreshAt)) { wake.receive() }
    }

    private fun millisUntil(deadline: Long): Long {
        val remaining = (deadline - clock.elapsedNanos()).coerceAtLeast(0)
        return remaining / 1_000_000 + if (remaining % 1_000_000 == 0L) 0 else 1
    }

    private var reconnectedNanos: Long? = null

    /**
     * The platform reports a usable network again. Only a failing read is retried early, at most once per
     * five seconds; single flight, Retry-After and the backoff of further failures still apply.
     */
    fun connectivityRestored() {
        if (state.value.failure?.retryableRead != true) return
        val now = clock.elapsedNanos()
        if (reconnectedNanos?.let { now - it < 5_000_000_000L } == true) return
        reconnectedNanos = now
        requestRefresh(manual = true)
    }

    /** Command receipts revoke authority until the next successful REST read. */
    fun requestRefresh(manual: Boolean = false) {
        if (manual) manualReadRequests.value++
        wake.trySend(Unit)
    }

    fun invalidate() = invalidateBooking(null)

    fun invalidateBooking(bookingId: UUID?, terminal: Boolean = false) {
        if (terminal && bookingId != null) endedBookings.add(bookingId)
        val reads = state.value
        val display = reads.display
        if (bookingId != null && reads.checkpoint?.readiness?.ride?.bookingId == bookingId)
            mutable.update { it.copy(checkpoint = null) }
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
        if (observed?.bookingId in endedBookings || !lifetime.isActive || !ownsForeground(owner) || fence.owner !== owner ||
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
        if (observed.bookingId in endedBookings || observed.scope != current.scope || observed.regresses(current)) return
        if (observed != current) invalidateDisplay(display.copy(ride = observed))
    }

    private fun ActiveRide.regresses(current: ActiveRide) = status < current.status ||
        current.arrivedAt != null && current.arrivedAt != arrivedAt ||
        current.startedAt != null && current.startedAt != startedAt

    private fun invalidateDisplay(display: DriverReadiness?) {
        generation++
        readinessObservation++
        expiry?.cancel()
        mutable.update { it.copy(display = display, verified = null, offers = null, offerFailure = null,
            observationRevision = it.observationRevision + 1) }
        wake.trySend(Unit)
    }

    fun requireAuthority(read: VerifiedReadiness) {
        val latest = authority()
        if (!allowed(read) || latest?.invalidation != read.invalidation || latest.snapshot != read.snapshot) {
            if (mutation.value != null) eu.taxido.mobile.feature.offers.CommandDiagnostics.record("authority.stale allowed=${allowed(read)} " +
                "latest=${latest != null} invalidation=${latest?.invalidation == read.invalidation} snapshot=${latest?.snapshot == read.snapshot}")
            throw AuthException(Failure.STALE)
        }
    }

    fun reject(failure: Failure) {
        if (realtimeEnabled && failure.deniedRead) deniedRevision.value = repository.auth.state.value.revision
        generation++
        expiry?.cancel()
        mutable.update { DriverReadState(failure = failure, observationRevision = it.observationRevision + 1,
            historyGeneration = it.historyGeneration + if (realtimeEnabled) 1 else 0) }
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
        lastSuccessfulRead.value = null
        expiry = null
        offerObservations.clear()
        completeOfferRead = CompleteOfferRead(0, emptySet())
        offerTiming.clear()
        offerRecovery.close()
        mutable.update { DriverReadState(observationRevision = it.observationRevision + 1) }
    }

    suspend fun refresh(): VerifiedReadiness = read().getOrThrow().also(::requireAuthority)

    /** A pre-command read may join a request started after this call, never one already in flight. */
    suspend fun revalidate(): VerifiedReadiness {
        val previous = inFlight
        if (previous?.isCompleted == false) previous.join()
        val revision = repository.auth.state.value.revision
        val result = read(retryNetwork = true)
        // The access token expired during this read: the same session rotated it (same epoch and identity) and the
        // answer belongs to the previous credentials. Read once more under the rotated credentials instead of
        // failing the caller's command as stale.
        val session = repository.auth.state.value
        val rotated = (result.exceptionOrNull() as? AuthException)?.failure == Failure.STALE && session.revision != revision &&
            session.authorizes(repository.epoch, session.revision) && session.identity == repository.identity
        if (rotated) eu.taxido.mobile.feature.offers.CommandDiagnostics.record("revalidate.rotatedReread")
        return (if (rotated) read(retryNetwork = true) else result).getOrThrow().also(::requireAuthority)
    }

    private suspend fun read(scheduled: Boolean = false, retryNetwork: Boolean = false): Result<VerifiedReadiness> {
        if (!lifetime.isActive) return Result.failure(AuthException(Failure.STALE))
        // Rotation can finish before the request that triggered it unwinds.
        if (scheduled && inFlightRevision != repository.auth.state.value.revision) inFlight?.join()
        inFlight?.takeUnless { it.isCompleted }?.let { return it.await() }
        val remaining = millisUntil(readinessRetryAt)
        if (remaining > 0) return Result.failure(AuthException(Failure.RATE_LIMITED, retryAfterMillis = remaining))
        inFlightRevision = repository.auth.state.value.revision
        val request = scope.async(start = CoroutineStart.LAZY) {
            if (scheduled && mutation.value != null) Result.failure(AuthException(Failure.STALE)) else fetch(retryNetwork)
        }
        inFlight = request
        request.start()
        return request.await()
    }

    private suspend fun fetch(retryNetwork: Boolean): Result<VerifiedReadiness> {
        val expected = generation
        val started = clock.elapsedNanos()
        val session = repository.auth.state.value
        val credentials = session.revision
        if (!session.authorizes(repository.epoch, credentials) || session.identity != repository.identity)
            return Result.failure(AuthException(Failure.STALE))
        return try {
            if (realtimeEnabled) realtimeCounters.readinessRequests++
            fetching = true
            val snapshot = try {
                withTimeoutOrNull(8_000) { repository.readiness(retryNetwork) } ?: throw AuthException(Failure.NETWORK)
            } finally { fetching = false }
            currentCoroutineContext().ensureActive()
            repository.checkSession()
            if (snapshot.ride?.bookingId in endedBookings || expected != generation ||
                !allowed(VerifiedReadiness(snapshot, started, credentials, expected))) {
                return Result.failure(AuthException(Failure.STALE))
            }
            val previous = state.value.display
            readinessObservation++
            if (previous?.ride?.scope != snapshot.ride?.scope || previous?.profile?.driverId != snapshot.profile.driverId ||
                previous.profile.approvalStatus != snapshot.profile.approvalStatus) generation++
            val verified = VerifiedReadiness(snapshot, started, credentials, generation)
            mutable.update { it.copy(display = snapshot, verified = verified, failure = null,
                checkpoint = it.checkpoint?.takeUnless { point ->
                    point.readiness.ride != null && point.readiness.ride.scope != snapshot.ride?.scope
                },
                offers = it.offers.takeIf { snapshot.offerEligible },
                offerFailure = it.offerFailure.takeIf { snapshot.offerEligible },
                observationRevision = it.observationRevision + 1) }
            expiry?.cancel()
            expiry = scope.launch {
                delay(millisUntil(started + READINESS_LEASE_NANOS))
                mutable.update { if (it.verified === verified) it.copy(verified = null, offers = null) else it }
            }
            lastSuccessfulRead.value = verified
            Result.success(verified)
        } catch (error: AuthException) {
            // An overlapping transport failure must not discard the authority or GPS receipt of an admitted command.
            if (error.failure == Failure.NETWORK && mutation.value?.directAuthority == true)
                return Result.failure(error)
            val current = repository.auth.state.value
            if (lifetime.isActive && current.epoch == repository.epoch && current.identity == repository.identity &&
                error.failure == Failure.RATE_LIMITED) {
                val now = clock.elapsedNanos()
                val wait = maxOf(polling.delayMillis(1), error.retryAfterMillis)
                readinessRetryAt = now + wait.coerceAtMost((Long.MAX_VALUE - now) / 1_000_000) * 1_000_000
            }
            if (expected == generation && lifetime.isActive && current.authorizes(repository.epoch, credentials) &&
                current.identity == repository.identity) {
                val denied = error.failure.deniedRead || error.failure == Failure.NOT_FOUND
                if (realtimeEnabled && denied) deniedRevision.value = credentials
                mutable.update { it.copy(display = it.display.takeUnless { denied },
                    verified = null, failure = error.failure, offers = null, offerFailure = null,
                    observationRevision = it.observationRevision + if (denied) 1 else 0) }
                if (error.failure == Failure.FORBIDDEN) checkDeniedIdentity()
            }
            Result.failure(error)
        }
    }
}
