package eu.taxido.mobile.feature.driver

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.ride.*
import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.core.push.PushCorrection
import eu.taxido.mobile.core.push.PushCorrectionType
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class DriverSection(val title: String) { PROFILE("Môj profil"), VEHICLE("Vozidlo"), PRESENCE("Dostupnosť"),
    LOCATION("Poloha"), OFFERS("Ponuky jázd"), ACTIVE("Aktívna jazda") }
data class OfferDecision(val offer: OfferView, val operation: DriverOperation)
data class DriverState(val section: DriverSection = DriverSection.PROFILE, val profile: DriverView? = null,
    val assignments: List<AssignedVehicleView> = emptyList(), val vehicle: VehicleView? = null,
    val active: ActiveBooking? = null, val offers: OfferPage? = null, val selectedId: UUID? = null, val detail: OfferView? = null,
    val page: Int = 0, val fresh: Boolean = false, val refreshing: Boolean = false, val busy: Boolean = false,
    val decision: OfferDecision? = null, val pending: PendingCommand? = null, val accepted: AcceptanceView? = null,
    val declined: OfferView? = null, val failure: Failure? = null, val newOffer: Boolean = false,
    val ride: ActiveRide? = null, val rideFresh: Boolean = false, val contact: CustomerContact? = null,
    val contactFailure: Failure? = null, val rideDecision: RideDecision? = null,
    val lifecycleReceipt: ActiveBooking? = null, val completion: CompletionView? = null,
    val decisionOutcome: DecisionOutcome? = null, val aborted: AbortView? = null)

class OfferPollingPolicy(val intervalMillis: Long = 5000) {
    init { require(intervalMillis in 2000..15000) }
    fun delayMillis(failures: Int): Long = if (failures <= 0) intervalMillis else
        minOf(60000, intervalMillis * (1L shl failures.coerceAtMost(4)))
}

class DriverViewModel(private val repository: DriverRepository, private val commands: DriverCommands,
    source: ForegroundLocationSource, private val clock: LocationClock, private val polling: OfferPollingPolicy = OfferPollingPolicy(),
    val shift: DriverShift? = null, private val navigation: DriverNavigationOwner? = null) : ViewModel() {
    private val mutable = MutableStateFlow(DriverState())
    val state = mutable.asStateFlow()
    val location = shift?.location ?: DriverLocationOwner(source, clock, repository, viewModelScope)
    private var visible = false
    private var granted = false
    private var approximate = false
    private var poll: Job? = null
    private var action: Job? = null
    private var generation = 0L
    private var rideGeneration = 0L
    private var restored = false
    private var previousOfferIds: Set<UUID>? = null

    fun foreground(value: Boolean, permission: Boolean, approximateOnly: Boolean) {
        if (!value) navigation?.stop()
        visible = value; granted = permission; approximate = approximateOnly
        restored = false
        generation++; poll?.cancel(); action?.cancel()
        mutable.value = mutable.value.copy(fresh = false, refreshing = false, busy = false, decision = null, detail = null,
            ride = null, rideFresh = false, contact = null, contactFailure = null, rideDecision = null)
        configureLocation()
        if (value) startPolling()
    }
    fun permission(grant: Boolean, approximateOnly: Boolean) {
        if (!grant || approximateOnly) navigation?.stop(NavigationStatus.LOCATION_UNAVAILABLE)
        granted = grant; approximate = approximateOnly; configureLocation()
    }
    fun shareLocation(enabled: Boolean) { if (shift != null) shift.consentUi(enabled) else location.consent(enabled) }
    private fun configureLocation() {
        val s = mutable.value
        if (shift != null) { shift.configureUi(s, visible, granted, approximate); return }
        val driver = s.profile
        val v = s.vehicle
        val assignment = s.assignments.any { it.endedAt == null && it.vehicle.vehicleId == v?.vehicleId }
        val ready = s.fresh && !s.busy && driver?.approvalStatus == Approval.APPROVED && driver.online &&
            v?.approvalStatus == Approval.APPROVED && v.active && assignment
        location.configure(visible, driver?.driverId?.takeIf { ready }, granted, approximate)
    }
    private fun startPolling() {
        if (!visible || mutable.value.busy) return
        poll?.cancel()
        mutable.value = mutable.value.copy(contact = null, contactFailure = null, rideFresh = false)
        val expected = ++generation
        poll = viewModelScope.launch {
            var failures = 0
            while (isActive && visible) {
                val result = read(expected)
                failures = if (result in setOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.RATE_LIMITED)) failures + 1 else 0
                if (result in setOf(Failure.UNAUTHORIZED, Failure.FORBIDDEN, Failure.STALE, Failure.STORAGE)) break
                delay(polling.delayMillis(failures))
            }
        }
    }
    private fun current(expected: Long) {
        if (!visible || generation != expected) throw CancellationException()
        try { repository.checkSession() } catch (_: AuthException) { throw CancellationException() }
    }
    private suspend fun read(expected: Long): Failure? {
        mutable.value = mutable.value.copy(refreshing = true, contact = null, contactFailure = null, rideFresh = false)
        return try {
            if (!restored || mutable.value.pending != null) {
                val recovered = commands.restore(repository)
                current(expected)
                if (recovered != CommandResult() || mutable.value.pending != null) applyResult(recovered)
                restored = true
            }
            val profile = repository.profile()
            val assignments = if (profile != null) repository.vehicles() else emptyList()
            val vehicle = if (profile != null) repository.vehicle() else null
            val readingRide = mutable.value.section == DriverSection.ACTIVE
            val ride = if (readingRide && profile != null) repository.ride(profile.driverId) else null
            val active = if (readingRide) ride?.summary() else profile?.let { repository.active(it.driverId) }
            var contact: CustomerContact? = null
            var contactFailure: Failure? = null
            if (ride != null && profile?.approvalStatus == Approval.APPROVED && mutable.value.pending == null) {
                try { contact = repository.contact(ride) }
                catch (error: AuthException) {
                    if (error.failure in setOf(Failure.UNAUTHORIZED, Failure.FORBIDDEN, Failure.STALE)) throw error
                    contactFailure = error.failure
                }
            }
            val page = if (profile != null && active == null) repository.offers(mutable.value.page) else null
            val id = mutable.value.selectedId.takeIf { active == null }
            val detail = id?.let {
                try { repository.offer(it) }
                catch (error: AuthException) {
                    if (error.failure != Failure.NOT_FOUND) throw error
                    null
                }
            }
            current(expected)
            shift?.observeActive(profile, active)
            rideGeneration++
            navigation?.reconcile(ride?.takeIf { profile?.approvalStatus == Approval.APPROVED && it.status != RideStatus.ARRIVED }
                ?.let { navigationPlan(it) })
            val ids = page?.items?.filter { it.actionable }?.map { it.offerId }?.toSet().orEmpty()
            val newOffer = previousOfferIds?.let { (ids - it).isNotEmpty() } ?: ids.isNotEmpty()
            previousOfferIds = ids
            mutable.value = mutable.value.copy(profile = profile, assignments = assignments, vehicle = vehicle, active = active,
                offers = page, selectedId = detail?.offerId, detail = detail, fresh = true, refreshing = false,
                failure = Failure.NOT_FOUND.takeIf { id != null && detail == null },
                newOffer = active == null && (mutable.value.newOffer || newOffer),
                decision = mutable.value.decision?.takeIf { it.offer.offerId == detail?.offerId && detail.actionable },
                ride = ride, rideFresh = readingRide && contactFailure == null, contact = contact, contactFailure = contactFailure,
                rideDecision = mutable.value.rideDecision?.takeIf { it.ride == ride && contactFailure == null })
            if (profile?.approvalStatus != Approval.APPROVED || (profile.online != true && shift?.purpose != TrackingPurpose.ACTIVE_RIDE)) location.stopConsent()
            configureLocation()
            null
        } catch (error: AuthException) {
            current(expected)
            navigation?.stop()
            mutable.value = mutable.value.copy(fresh = false, refreshing = false, detail = null, decision = null, failure = error.failure,
                rideFresh = false, contact = null, contactFailure = error.failure, rideDecision = null)
            configureLocation()
            if (error.failure == Failure.FORBIDDEN) { location.stopConsent(); repository.auth.revalidate() }
            error.failure
        }
    }
    fun refresh() { if (!mutable.value.busy) startPolling() }
    /** Read for a push tap without restarting offer polling, navigation or location. */
    suspend fun verifyPushOffer(id: UUID): OfferView? = try { repository.offer(id) }
        catch (_: AuthException) { null }

    fun showPushOffer(offer: OfferView) {
        val current = mutable.value
        if (visible && !current.busy && !current.refreshing && current.pending == null && current.active == null)
            mutable.value = current.moveTo(DriverSection.OFFERS).copy(selectedId = offer.offerId, detail = offer, decision = null)
    }

    suspend fun applyPushCorrection(signal: PushCorrection) {
        val snapshot = mutable.value
        if (!visible || !snapshot.fresh || snapshot.busy || snapshot.pending != null) return
        if (signal.type == PushCorrectionType.OFFER_UNAVAILABLE) {
            val visibleOffer = snapshot.selectedId == signal.subject || snapshot.offers?.items?.any { it.offerId == signal.subject } == true
            if (!visibleOffer) return
            val confirmed = verifyPushOffer(signal.subject) ?: return
            if (confirmed.actionable || confirmed.effectiveStatus.name !in setOf("REVOKED", "EXPIRED")) return
            val current = mutable.value
            if (!visible || current.busy || current.pending != null) return
            mutable.value = current.copy(offers = current.offers?.let { page ->
                page.copy(items = page.items.map { if (it.offerId == signal.subject) confirmed else it })
            }, detail = if (current.selectedId == signal.subject) confirmed else current.detail,
                decision = current.decision?.takeUnless { it.offer.offerId == signal.subject })
        } else if (snapshot.active?.bookingId == signal.subject) {
            val status = try { repository.historyDetail(signal.subject).ride.status } catch (_: AuthException) { return }
            if ("DRIVER_RIDE_$status" != signal.type.name) return
            val current = mutable.value
            if (visible && current.active?.bookingId == signal.subject && !current.busy && current.pending == null) {
                navigation?.stop()
                mutable.value = current.copy(active = null, ride = null, rideFresh = false, rideDecision = null, contact = null)
            }
        }
    }
    private fun DriverState.moveTo(section: DriverSection): DriverState {
        if (this.section == section) return this
        if (section != DriverSection.ACTIVE) navigation?.stop()
        return copy(section = section, decision = null, newOffer = false,
            ride = null, contact = null, contactFailure = null, rideFresh = false, rideDecision = null)
    }
    fun section(section: DriverSection) {
        val current = mutable.value
        if (current.busy || current.section == section) return
        mutable.value = current.moveTo(section)
        if (current.section == DriverSection.ACTIVE || section == DriverSection.ACTIVE) startPolling()
    }
    fun selectOffer(id: UUID?) {
        val current = mutable.value
        if (current.busy || current.pending != null || id != null && current.active != null) return
        val reuse = id != null && current.selectedId == id && (current.refreshing || current.detail != null)
        val target = if (id == null) current else current.moveTo(DriverSection.OFFERS)
        if (reuse && target === current) return
        mutable.value = target.copy(selectedId = id, detail = current.detail.takeIf { reuse }, decision = null)
        if (!reuse || current.section == DriverSection.ACTIVE) startPolling()
    }
    fun page(value: Int) {
        if (value !in 0..10000 || mutable.value.busy || mutable.value.pending != null) return
        mutable.value = mutable.value.copy(page = value, offers = null, selectedId = null, detail = null, decision = null)
        startPolling()
    }
    private fun command(block: suspend () -> Unit) {
        if (!visible || mutable.value.busy) return
        navigation?.stop()
        poll?.cancel(); generation++
        restored = false
        mutable.value = mutable.value.copy(busy = true, decision = null, failure = null, refreshing = false,
            contact = null, contactFailure = null, rideFresh = false, rideDecision = null)
        configureLocation()
        val expected = generation
        action = viewModelScope.launch {
            try { block(); current(expected) }
            catch (error: AuthException) {
                current(expected)
                mutable.value = mutable.value.copy(failure = error.failure, fresh = false, contact = null, rideFresh = false, rideDecision = null)
                if (error.failure == Failure.STORAGE) restored = false
            } finally {
                if (generation == expected && visible) {
                    mutable.value = mutable.value.copy(busy = false)
                    configureLocation(); startPolling()
                }
            }
        }
    }
    fun presence(online: Boolean) {
        val s = mutable.value; val profile = s.profile ?: return
        if (!s.canChangePresence() || profile.online == online) return
        if (!online) { shift?.stop(); location.stopConsent() } // Local stop is independent of the server command receipt.
        val intent = PendingCommand(repository.identity.accountId, profile.driverId, DriverOperation.PRESENCE, Instant.now(), online = online)
        command { applyResult(commands.execute(repository, intent)) }
    }
    fun prepare(operation: DriverOperation) {
        val s = mutable.value; val detail = s.detail ?: return
        if (operation !in setOf(DriverOperation.ACCEPT, DriverOperation.DECLINE) || !s.fresh || !detail.canRespond(clock.now(), clock.elapsedNanos()) || s.pending != null) return
        command {
            val fresh = repository.offer(detail.offerId)
            currentCoroutineContext().ensureActive()
            if (!fresh.canRespond(clock.now(), clock.elapsedNanos())) throw AuthException(Failure.CONFLICT)
            mutable.value = mutable.value.copy(detail = fresh, decision = OfferDecision(fresh, operation))
        }
    }
    fun cancelDecision() { mutable.value = mutable.value.copy(decision = null) }
    fun prepareRide(operation: DriverOperation) {
        val s = mutable.value; val ride = s.ride ?: return
        if (!s.rideFresh || !s.fresh || s.contactFailure != null || s.pending != null || s.profile?.approvalStatus != Approval.APPROVED ||
            !permitted(ride, operation)) return
        if (operation == DriverOperation.ABORT) {
            if (!s.busy && s.section == DriverSection.ACTIVE) mutable.value = s.copy(rideDecision = RideDecision(ride, operation))
            return
        }
        command {
            val fresh = requireRide(ride, operation)
            currentCoroutineContext().ensureActive()
            mutable.value = mutable.value.copy(ride = fresh, rideFresh = true, rideDecision = RideDecision(fresh, operation))
        }
    }
    fun cancelRideDecision() { mutable.value = mutable.value.copy(rideDecision = null) }
    private fun navigationPlan(ride: ActiveRide) = runCatching {
        NavigationPlan.from(ride, repository.identity.accountId, repository.epoch, rideGeneration,
            ride.bookingId, requireNotNull(mutable.value.profile).driverId, ride.vehicleId)
    }.getOrNull()
    fun navigate() {
        val s = mutable.value; val expected = s.ride ?: return
        if (!s.fresh || !s.rideFresh || s.section != DriverSection.ACTIVE || s.pending != null ||
            s.profile?.approvalStatus != Approval.APPROVED || expected.status == RideStatus.ARRIVED || navigation?.state?.value?.plan != null) return
        command {
            val profile = repository.profile()
            val fresh = repository.ride(expected.driverId)
            currentCoroutineContext().ensureActive()
            repository.checkSession()
            if (profile?.approvalStatus != Approval.APPROVED || profile.driverId != expected.driverId || fresh != expected)
                throw AuthException(Failure.CONFLICT)
            rideGeneration++
            val plan = navigationPlan(fresh) ?: throw AuthException(Failure.PROTOCOL)
            navigation?.start(plan)
        }
    }
    fun confirmRide(abortReason: AbortReason? = null) {
        val s = mutable.value; val decision = s.rideDecision ?: return
        if (!s.fresh || (!s.rideFresh && !s.refreshing) || s.pending != null ||
            s.section != DriverSection.ACTIVE || s.ride != decision.ride ||
            (decision.operation == DriverOperation.ABORT) != (abortReason != null)) return
        // An in-flight poll can be cancelled because requireRide rechecks the confirmed ride before any mutation.
        command {
            val fresh = requireRide(decision.ride, decision.operation)
            val intent = PendingCommand(repository.identity.accountId, fresh.driverId, decision.operation, Instant.now(),
                bookingId = fresh.bookingId, vehicleId = fresh.vehicleId, abortReason = abortReason)
            applyResult(commands.execute(repository, intent))
        }
    }
    private fun permitted(ride: ActiveRide, operation: DriverOperation) = when (operation) {
        DriverOperation.ARRIVE -> ride.status == RideStatus.ASSIGNED
        DriverOperation.START -> ride.status == RideStatus.ARRIVED
        DriverOperation.COMPLETE -> ride.status == RideStatus.IN_PROGRESS
        DriverOperation.ABORT -> ride.status == RideStatus.ASSIGNED || ride.status == RideStatus.ARRIVED
        else -> false
    }
    private suspend fun requireRide(expected: ActiveRide, operation: DriverOperation): ActiveRide {
        val profile = repository.profile()
        if (profile?.driverId != expected.driverId || profile.approvalStatus != Approval.APPROVED) throw AuthException(Failure.CONFLICT)
        val fresh = repository.ride(expected.driverId)
        if (fresh == null || fresh.bookingId != expected.bookingId || fresh.vehicleId != expected.vehicleId ||
            fresh.arrivedAt != expected.arrivedAt || fresh.startedAt != expected.startedAt || !permitted(fresh, operation))
            throw AuthException(Failure.CONFLICT)
        return fresh
    }
    fun confirm() {
        val s = mutable.value; val decision = s.decision ?: return; val driver = s.profile ?: return
        if (s.pending != null || s.selectedId != decision.offer.offerId || !decision.offer.canRespond(clock.now(), clock.elapsedNanos())) return
        command {
            val fresh = repository.offer(decision.offer.offerId)
            if (!fresh.canRespond(clock.now(), clock.elapsedNanos()) || fresh.bookingId != decision.offer.bookingId || fresh.vehicleId != decision.offer.vehicleId)
                throw AuthException(Failure.CONFLICT)
            val intent = PendingCommand(repository.identity.accountId, driver.driverId, decision.operation, Instant.now(),
                fresh.offerId, fresh.bookingId, fresh.vehicleId)
            applyResult(commands.execute(repository, intent))
        }
    }
    fun retryPending() {
        val intent = mutable.value.pending ?: return
        command { applyResult(commands.execute(repository, intent, retryOriginal = true)) }
    }
    fun reconcile() { command { applyResult(commands.restore(repository)) } }
    private suspend fun applyResult(result: CommandResult) {
        currentCoroutineContext().ensureActive()
        repository.checkSession()
        val abortId = result.aborted?.bookingId
        val abortedActive = abortId != null && mutable.value.active?.bookingId == abortId
        if (result.completion != null) shift?.observeActive(mutable.value.profile, null)
        else if (abortedActive) shift?.observeActive(result.profile ?: mutable.value.profile, null)
        else if (result.ride != null || result.active != null) shift?.observeActive(mutable.value.profile, result.ride?.summary() ?: result.active)
        mutable.value = mutable.value.copy(pending = result.pending,
            accepted = if (result.decisionOutcome != null) result.accepted else result.accepted ?: mutable.value.accepted,
            declined = if (result.decisionOutcome != null) result.declined else result.declined ?: mutable.value.declined,
            // An inconclusive read cannot erase contradictory evidence for the same unresolved intent.
            decisionOutcome = if (result.pending != null && result.pending == mutable.value.pending &&
                mutable.value.decisionOutcome == DecisionOutcome.INCONSISTENT &&
                result.decisionOutcome in setOf(null, DecisionOutcome.UNKNOWN)) DecisionOutcome.INCONSISTENT else result.decisionOutcome,
            profile = result.profile ?: mutable.value.profile,
            active = result.ride?.summary() ?: result.active ?: mutable.value.active.takeUnless { abortedActive },
            failure = result.failure, fresh = false, detail = null, decision = null,
            ride = null, rideFresh = false, contact = null, contactFailure = null, rideDecision = null,
            lifecycleReceipt = result.ride?.summary()?.takeIf { result.pending == null } ?: mutable.value.lifecycleReceipt,
            completion = result.completion ?: mutable.value.completion,
            aborted = result.aborted ?: mutable.value.aborted)
    }
    override fun onCleared() {
        navigation?.stop()
        mutable.value = DriverState()
        if (shift == null) location.close() else shift.configureUi(DriverState(), false, granted, approximate)
    }
}
