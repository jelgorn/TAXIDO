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
import eu.taxido.mobile.core.network.DriverFrame
import eu.taxido.mobile.core.network.DriverRealtimeRequest
import eu.taxido.mobile.feature.offers.OfferView
import eu.taxido.mobile.feature.offers.OfferStatus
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
    internal val observationRevision: Long = 0, val transport: DriverTransport = DriverTransport.STOPPED,
    val historyGeneration: Long = 0, internal val checkpoint: DriverCheckpoint? = null, internal val receipt: DriverReceipt? = null, internal val tracked: List<OfferView> = emptyList())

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
    private val mutation = MutableStateFlow<Any?>(null)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var generation = 0L
    private var expiry: Job? = null
    private var inFlight: Deferred<Result<VerifiedReadiness>>? = null
    private class OfferTiming(var deadline: Long, var due: Long, var observedActionable: Boolean)
    private data class DetailKey(val id: UUID, val credential: Long, val projection: Long)
    private class DetailRead(val work: Deferred<OfferView>, var waiters: Int = 0)
    private val details = mutableMapOf<DetailKey, DetailRead>()
    private val offerTiming = mutableMapOf<UUID, OfferTiming>()
    private data class PublicationFence(val readiness: Long, val offers: Long, val offerInvalidation: Long, val command: Long)
    private class ProjectionChanged : Exception()
    private var readinessObservation = 0L
    private var offerObservation = 0L
    private var offerInvalidation = 0L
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
                    withTimeoutOrNull(if (realtimeEnabled && failures == 0) 10_000 else polling.delayMillis(failures)) { wake.receive() }
                }
            }
        }
        scope.launch {
            combine(foreground, service, state, mutation) { ui, fgs, read, command ->
                (ui?.offerPage ?: 0.takeIf { realtimeEnabled && fgs })?.takeIf { command == null && (!realtimeEnabled || read.transport == DriverTransport.REST_FALLBACK) &&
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
                        delay(((nextFallbackNanos - clock.elapsedNanos()).coerceAtLeast(0) + 999_999) / 1_000_000)
                        // Let a due detail start first without waiting for its result.
                        val now = clock.elapsedNanos()
                        if (state.value.tracked.any { (offerTiming[it.offerId]?.due ?: Long.MAX_VALUE) <= now }) yield()
                        if (mutation.value != null || authority()?.snapshot?.offerEligible != true ||
                            state.value.transport != DriverTransport.REST_FALLBACK) return@collectLatest
                        nextFallbackNanos = clock.elapsedNanos() + 5_000_000_000L
                    }
                    val revision = generation
                    val credential = repository.auth.state.value.revision
                    val knownAtStart = state.value.tracked
                    if (realtimeEnabled) realtimeCounters.fallbackPages++
                    val result = try {
                        withTimeoutOrNull(8_000) { if (realtimeEnabled) repository.fallbackOffers(page) else repository.offers(page) } ?: throw AuthException(Failure.NETWORK)
                    } catch (error: AuthException) {
                        if (realtimeEnabled && error.retryAfterMillis > 0) {
                            val now = clock.elapsedNanos()
                            val extra = error.retryAfterMillis.coerceAtMost((Long.MAX_VALUE - now) / 1_000_000)
                            nextFallbackNanos = maxOf(nextFallbackNanos, now + extra * 1_000_000)
                        }
                        if (error.failure == Failure.STALE && credential != repository.auth.state.value.revision) return@collectLatest
                        if (revision == generation && (foreground.value?.offerPage ?: 0.takeIf { realtimeEnabled && service.value }) == page &&
                            credential == repository.auth.state.value.revision) {
                            if (error.failure.deniedRead) {
                                reject(error.failure)
                                return@collectLatest
                            }
                            mutable.update { it.copy(offers = it.offers.takeIf { realtimeEnabled }, offerFailure = error.failure) }
                        }
                        null
                    }
                    if (mutation.value == null && revision == generation && (foreground.value?.offerPage ?: 0.takeIf { realtimeEnabled && service.value }) == page &&
                        credential == repository.auth.state.value.revision && state.value.transport != DriverTransport.HEALTHY && authority()?.snapshot?.offerEligible == true && result != null) {
                        if (!realtimeEnabled) mutable.update { it.copy(offers = result, offerFailure = null) }
                        else publishFallbackOffers(result, knownAtStart)
                    }
                    failures = if (result == null) failures + 1 else 0
                    delay(if (realtimeEnabled && failures == 0) 5_000 else polling.delayMillis(failures))
                }
            }
        }
    }

    private fun publishFallbackOffers(result: OfferPage, knownAtStart: List<OfferView>) {
        val previous = state.value
        val known = previous.tracked.associateBy { it.offerId }
        val removed = knownAtStart.map { it.offerId }.toSet() - known.keys
        val visible = previous.offers?.items.orEmpty().associateBy { it.offerId }
        val items = result.items.mapNotNull { offer ->
            if (offer.status != OfferStatus.OFFERED) offer
            else if (offer.offerId in removed) null
            else visible[offer.offerId]?.takeIf { it.requestStartedNanos > offer.requestStartedNanos } ?: offer
        }
        val tracked = track(items, retained = visible).map { known[it.offerId] ?: it }
        val offers = result.copy(items = visibleOffers(items, tracked))
        offerObservation++
        mutable.value = previous.copy(offers = offers, offerFailure = null, tracked = tracked)
    }

    private fun track(offers: List<OfferView>, retained: Map<UUID, OfferView> = emptyMap()): List<OfferView> {
        val now = clock.elapsedNanos()
        val open = offers.filter { it.status == OfferStatus.OFFERED }
        offerTiming.keys.retainAll(open.map { it.offerId }.toSet())
        return open.filter { offer ->
            val left = offer.remaining(clock.now(), now).toMillis().coerceIn(0, 15_000)
            val deadline = now + left * 1_000_000L
            val timing = offerTiming.getOrPut(offer.offerId) {
                OfferTiming(deadline, minOf(now, offer.requestStartedNanos) + 5_000_000_000L, offer.actionable)
            }
            timing.deadline = minOf(timing.deadline, deadline)
            if (offer !== retained[offer.offerId]) timing.observedActionable = offer.actionable
            timing.deadline > now
        }
    }

    internal suspend fun offerDetail(id: UUID): OfferView {
        if (!realtimeEnabled) return repository.offer(id)
        repository.checkSession()
        val key = DetailKey(id, repository.auth.state.value.revision, state.value.historyGeneration)
        val flight = details.getOrPut(key) {
            DetailRead(scope.async(start = CoroutineStart.LAZY) {
                val offer = repository.offer(id)
                val now = clock.elapsedNanos()
                val deadline = now + offer.remaining(clock.now(), now)
                    .coerceIn(java.time.Duration.ZERO, java.time.Duration.ofSeconds(15)).toNanos()
                offer.copy(actionDeadlineNanos = minOf(deadline, offerTiming[id]?.deadline ?: Long.MAX_VALUE,
                    offer.requestStartedNanos + 5_000_000_000L))
            })
        }
        flight.waiters++
        try {
            val offer = flight.work.await()
            repository.checkSession()
            if (key.credential != repository.auth.state.value.revision || state.value.historyGeneration != key.projection)
                throw AuthException(Failure.STALE)
            return offer
        } finally {
            if (--flight.waiters == 0) {
                details.remove(key)
                flight.work.cancel()
            }
        }
    }

    private suspend fun recoverOffer(initial: OfferView) {
        val revision = repository.auth.state.value.revision
        val id = initial.offerId
        val timing = offerTiming[id] ?: return
        var failures = 0
        fun updateOffer(observedAt: Long? = null, replace: (OfferView) -> OfferView?): Boolean {
            val read = state.value
            if (!repository.auth.state.value.authorizes(repository.epoch, revision) || initial !in read.tracked) return false
            val page = read.offers
            val previous = page?.items?.firstOrNull { it.offerId == id } ?: initial
            if (observedAt != null && previous.requestStartedNanos > observedAt) return false
            val offer = replace(previous)
            if (observedAt != null) {
                offerObservation++
                if (offer != null) timing.observedActionable = offer.actionable
            } else if (offer == null) offerInvalidation++
            mutable.value = read.copy(
                tracked = if (offer == null) read.tracked.filterNot { it.offerId == id } else read.tracked,
                offers = page?.copy(items = page.items.mapNotNull { if (it.offerId == id) offer else it }),
            )
            return true
        }
        while (true) {
            delay(((minOf(timing.due, timing.deadline) - clock.elapsedNanos()).coerceAtLeast(0) + 999_999) / 1_000_000)
            val started = clock.elapsedNanos()
            if (started >= timing.deadline) { updateOffer { null }; return }
            if (initial !in state.value.tracked || authority()?.snapshot?.offerEligible != true ||
                !repository.auth.state.value.authorizes(repository.epoch, revision)) return
            timing.due = started + 5_000_000_000L
            updateOffer { it.copy(actionable = false) }
            try {
                realtimeCounters.offerDetails++
                val detail = withTimeoutOrNull(minOf(5000, (timing.deadline - started + 999_999) / 1_000_000)) {
                    offerDetail(id)
                } ?: throw AuthException(Failure.NETWORK)
                currentCoroutineContext().ensureActive()
                if (!repository.auth.state.value.authorizes(repository.epoch, revision)) return
                val now = clock.elapsedNanos()
                val applied = updateOffer(observedAt = detail.requestStartedNanos) {
                    if (detail.status != OfferStatus.OFFERED) null
                    else {
                        val deadline = now + detail.remaining(clock.now(), now).toMillis().coerceIn(0, 15_000) * 1_000_000L
                        timing.deadline = minOf(timing.deadline, deadline)
                        detail.takeIf { now < timing.deadline }
                            ?.copy(actionDeadlineNanos = minOf(timing.deadline, detail.actionDeadlineNanos))
                    }
                }
                if (applied && (detail.status != OfferStatus.OFFERED || now >= timing.deadline)) return
                failures = 0
                timing.due = started + 5_000_000_000L
            } catch (error: AuthException) {
                if (error.failure == Failure.NOT_FOUND || error.failure.deniedRead) {
                    updateOffer { null }
                    return
                }
                if (!error.failure.retryableRead) return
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

    private fun publicationFence() = PublicationFence(readinessObservation, offerObservation, offerInvalidation, commandRevision)

    private fun offerFacts(offers: List<OfferView>) = offers.filter { it.status == OfferStatus.OFFERED }
        .associate { it.offerId to it.copy(serverNow = null, requestStartedNanos = 0, actionDeadlineNanos = Long.MAX_VALUE) }

    private fun conflictsWithOffers(page: OfferPage?, offers: List<OfferView>): Boolean {
        val observed = page?.items.orEmpty()
        // Local action suppression during detail revalidation does not change server facts.
        val current = observed.map { it.copy(actionable = offerTiming[it.offerId]?.observedActionable ?: it.actionable) }
        val comparable = if (page != null && (page.page != 0 || page.hasNext)) {
            val known = observed.mapTo(mutableSetOf()) { it.offerId }
            known += offerTiming.keys
            offers.filter { it.offerId in known }
        } else offers
        return offerFacts(current) != offerFacts(comparable)
    }

    private suspend fun publish(point: DriverCheckpoint, revision: Long, fence: PublicationFence, receipt: DriverReceipt? = null) {
        currentCoroutineContext().ensureActive()
        current(revision)
        val old = state.value
        val offersChanged = fence.offers != offerObservation || fence.offerInvalidation != offerInvalidation
        if (fence.command != commandRevision || fence.readiness != readinessObservation && old.display != point.readiness ||
            offersChanged && conflictsWithOffers(old.offers, point.offers))
            throw ProjectionChanged()
        val read = old.verified
        val ready = point.readiness
        val matches = read?.snapshot == ready
        generation++
        val tracked = track(point.offers)
        mutable.value = old.copy(checkpoint = point, receipt = receipt ?: old.receipt, tracked = tracked, historyGeneration = old.historyGeneration + 1,
            display = ready, verified = read.takeIf { matches }, observationRevision = old.observationRevision + 1,
            offers = OfferPage(visibleOffers(point.offers, tracked), 0, maxOf(20, point.offers.size), false).takeIf { ready.offerEligible },
            offerFailure = null)
        if (!matches) requestRefresh()
    }

    private fun visibleOffers(offers: List<OfferView>, tracked: List<OfferView>): List<OfferView> {
        val open = tracked.mapTo(mutableSetOf()) { it.offerId }
        return offers.filter { it.status != OfferStatus.OFFERED || it.offerId in open }.map { offer ->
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
                if (state.value.checkpoint == null) {
                    if (failures == 0) mutable.update { it.copy(transport = DriverTransport.BOOTSTRAP) }
                    val started = clock.elapsedNanos()
                    val fence = publicationFence()
                    realtimeCounters.snapshots++
                    val body = repository.auth.realtime(DriverRealtimeRequest.Snapshot, repository.epoch, revision)
                    publish(DriverRealtime.checkpoint(body, repository.identity.accountId, started), revision, fence)
                }
                current(revision)
                if (failures == 0) mutable.update { it.copy(transport = DriverTransport.CONNECTING) }
                val cursor = state.value.checkpoint?.cursor ?: throw AuthException(Failure.CONFLICT)
                if (failures > 0) realtimeCounters.reconnects++
                channelFlow<DriverFrame?> {
                    fun enqueue(frame: DriverFrame?) {
                        if (trySend(frame).isFailure) throw AuthException(Failure.NETWORK)
                    }
                    repository.auth.stream(cursor, repository.epoch, revision, { enqueue(null) }, ::enqueue)
                }.buffer(16).collect { frame ->
                    current(revision)
                    if (frame == null) {
                        realtimeCounters.activeStreams = 1
                        mutable.update { it.copy(transport = DriverTransport.HEALTHY) }
                    } else {
                        applyFrame(frame, revision, receipts)
                        failures = 0
                    }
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
            val wait = maxOf(retryAfter, base + jitter(base / 4))
            if (state.value.transport != DriverTransport.REST_FALLBACK) realtimeCounters.fallbacks++
            mutable.update { it.copy(transport = DriverTransport.REST_FALLBACK) }
            delay(wait)
        }
    }

    private suspend fun applyFrame(frame: DriverFrame, revision: Long, receipts: Channel<DriverReceipt>) {
        if (frame.event == "resync-required") throw AuthException(Failure.CONFLICT)
        val event = DriverRealtime.event(frame, clock.now())
        val prior = state.value.checkpoint ?: throw AuthException(Failure.CONFLICT)
        if (event.id in prior.appliedEvents) {
            realtimeCounters.duplicates++
            if (event.id == prior.lastEvent) return
            // A repeated older position cannot establish the continuation of this prefix.
            throw AuthException(Failure.CONFLICT)
        }
        if (prior.appliedEvents.size >= 4096) throw AuthException(Failure.CONFLICT)
        val started = clock.elapsedNanos()
        val fence = publicationFence()
        realtimeCounters.proofs++
        val body = repository.auth.realtime(DriverRealtimeRequest.Proof(event.id, event.cursor), repository.epoch, revision)
        val point = DriverRealtime.checkpoint(body, repository.identity.accountId, started, prior, event)
        current(revision)
        if (event.expires <= clock.now()) throw AuthException(Failure.CONFLICT)
        val offer = point.offers.firstOrNull { event.key == ("OFFER" to it.offerId) && it.status == OfferStatus.OFFERED }
        val now = clock.elapsedNanos()
        receiptEvents.values.removeAll { it <= now }
        val receipt = offer?.takeIf { event.id !in receiptEvents }?.let {
            val deadline = minOf(offerTiming[it.offerId]?.deadline ?: Long.MAX_VALUE,
                now + it.remaining(clock.now(), now).toMillis().coerceIn(0, 15_000) * 1_000_000L)
            if (deadline > now) DriverReceipt(DriverRealtimeRequest.Receipt(it.offerId, event.id, event.cursor),
                minOf(event.expires, it.expiresAt), deadline) else null
        }
        val previousReceipt = state.value.receipt
        publish(point, revision, fence, receipt)
        if (receipt != null) {
            if (receiptEvents.size < 4096 && receipts.trySend(receipt).isSuccess) receiptEvents[event.id] = receipt.deadlineNanos
            else {
                // A saturated technical queue drops the newest receipt and keeps the applied business checkpoint.
                realtimeCounters.receiptsDropped++
                mutable.update { if (it.receipt === receipt) it.copy(receipt = previousReceipt) else it }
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

    fun beginMutation(owner: Any) {
        if (!lifetime.isActive || !ownsForeground(owner)) throw AuthException(Failure.STALE)
        if (!mutation.compareAndSet(null, owner)) throw AuthException(Failure.CONFLICT)
        commandRevision++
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
        return lifetime.isActive && session.authorizes(repository.epoch, value.credentialRevision) &&
            session.identity == repository.identity &&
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
        readinessObservation++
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
            if (realtimeEnabled) realtimeCounters.readinessRequests++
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
            readinessObservation++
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
