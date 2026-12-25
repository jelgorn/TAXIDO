package eu.taxido.mobile.feature.driver

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.auth.authorizes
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
data class DriverState(val section: DriverSection = DriverSection.PROFILE, val profile: DriverView? = null,
    val assignments: List<AssignedVehicleView> = emptyList(), val vehicle: VehicleView? = null,
    val active: ActiveBooking? = null, val offers: OfferPage? = null, val selectedId: UUID? = null, val detail: OfferView? = null,
    val page: Int = 0, val fresh: Boolean = false, val refreshing: Boolean = false, val busy: Boolean = false,
    val pending: PendingCommand? = null, val accepted: AcceptanceView? = null,
    val declined: OfferView? = null, val failure: Failure? = null, val newOffer: Boolean = false,
    val ride: ActiveRide? = null, val rideFresh: Boolean = false, val contact: CustomerContact? = null,
    val contactFailure: Failure? = null, val contactLoading: Boolean = false, val rideDecision: RideDecision? = null,
    val lifecycleReceipt: ActiveBooking? = null, val completion: CompletionView? = null,
    val decisionOutcome: DecisionOutcome? = null, val aborted: AbortView? = null,
    val recoveredRideCommand: PendingCommand? = null, val arrivalRejection: Pair<UUID, ArrivalOutcome>? = null,
    val arrivalSubmitting: Boolean = false, val offerFailure: Failure? = null, val operationError: OperationError? = null)

/** A write that did not happen. A successful read does not remove it; only its own cause does. */
data class OperationError(val operation: DriverOperation?, val failure: Failure, val bookingId: UUID? = null,
    val online: Boolean? = null, val incident: Boolean = false) {
    /** The journal that failed is cleared by a later journal access, never by server reads. */
    internal fun resolvedBy(read: DriverReadiness): Boolean {
        if (failure == Failure.STORAGE) return false
        val ride = read.ride?.takeIf { it.bookingId == bookingId }
        return when (operation) {
            null, DriverOperation.DECLINE -> false
            DriverOperation.PRESENCE -> read.profile.online == online
            DriverOperation.ACCEPT -> ride != null
            DriverOperation.ARRIVE -> ride?.status != RideStatus.ASSIGNED
            DriverOperation.START -> ride?.status != RideStatus.ARRIVED
            DriverOperation.COMPLETE -> ride == null
            DriverOperation.ABORT -> ride?.status != RideStatus.ASSIGNED && ride?.status != RideStatus.ARRIVED &&
                (!incident || ride == null)
        }
    }
}

class OfferPollingPolicy(val intervalMillis: Long = 5000) {
    init { require(intervalMillis in 2000..15000) }
    fun delayMillis(failures: Int): Long = if (failures <= 0) intervalMillis else
        minOf(60000, intervalMillis * (1L shl failures.coerceAtMost(4)))
}

class DriverViewModel(private val repository: DriverRepository, private val commands: DriverCommands,
    source: ForegroundLocationSource, private val clock: LocationClock, private val polling: OfferPollingPolicy = OfferPollingPolicy(),
    val shift: DriverShift? = null, private val navigation: DriverNavigationOwner? = null,
    sessionCoordinator: DriverSessionCoordinator? = null) : ViewModel() {
    private val mutable = MutableStateFlow(DriverState())
    val state = mutable.asStateFlow()
    private val coordinator = shift?.coordinator ?: sessionCoordinator ?: DriverSessionCoordinator(repository, clock, viewModelScope, polling)
    internal val readState get() = coordinator.state
    val location = shift?.location ?: DriverLocationOwner(source, clock, repository, viewModelScope,
        { coordinator.gpsAuthority()?.snapshot?.dispatchReady == true })
    private var visible = false
    private var granted = false
    private var approximate = false
    private var observer: Job? = null
    private var assignmentRead: Job? = null
    private var action: Job? = null
    private var generation = 0L
    private var rideGeneration = 0L
    private var restored = false
    private var previousOfferIds: Set<UUID>? = null
    private var contactScope: RideScope? = null
    private var contactInvalidation: Long? = null
    private var contactRead: Job? = null

    init {
        viewModelScope.launch {
            combine(coordinator.state, coordinator.foregroundOwner, repository.auth.state, state) { _, _, _, _ -> Unit }
                .collect {
                    val session = repository.auth.state.value
                    if (session.epoch != repository.epoch || session.status != SessionStatus.REFRESHING &&
                        (session.status != SessionStatus.AUTHENTICATED || session.identity != repository.identity) ||
                        visible && !coordinator.ownsForeground(this@DriverViewModel)) {
                        observer?.cancel()
                        assignmentRead?.cancel()
                        action?.cancel()
                        clearContact()
                        if (session.epoch != repository.epoch) confirmedContact = null
                        mutable.value = DriverState(section = mutable.value.section)
                        return@collect
                    }
                    val reads = coordinator.state.value
                    val displayed = mutable.value
                    val denied = reads.failure?.deniedRead == true || reads.failure == Failure.NOT_FOUND
                    val ride = reads.display?.ride
                    if (denied && reads.failure != Failure.STALE) confirmedContact = null
                    if (visible && (denied || displayed.ride != null && displayed.ride.scope != ride?.scope)) {
                        mutable.value = displayed.copy(
                            profile = displayed.profile.takeUnless { denied }, vehicle = displayed.vehicle.takeUnless { denied },
                            active = displayed.active?.takeUnless { denied || it.bookingId == displayed.ride?.bookingId },
                            ride = null, fresh = false, rideFresh = false, rideDecision = null,
                            contact = null, contactFailure = null, contactLoading = false)
                    }
                    syncContact()
                }
        }
    }

    private fun currentRideAuthority(ride: ActiveRide): VerifiedReadiness? = coordinator.authority()?.takeIf {
        val snapshot = it.snapshot
        coordinator.ownsForeground(this) && snapshot.profile.approvalStatus == Approval.APPROVED &&
            snapshot.profile.driverId == ride.driverId && ride.sameRideDetails(snapshot.ride)
    }

    private fun contactRide(snapshot: DriverReadiness?): ActiveRide? {
        val value = mutable.value
        snapshot ?: return null
        return snapshot.ride?.takeIf {
            visible && coordinator.ownsForeground(this) && value.section == DriverSection.ACTIVE && value.pending == null &&
                snapshot.profile.approvalStatus == Approval.APPROVED && snapshot.profile.driverId == it.driverId &&
                value.ride?.scope == it.scope
        }
    }

    /**
     * The last contact the server gave for a ride, in memory only, so an outage, a locked phone or a pending command
     * does not take the customer away from the driver. Dropped when the ride ends, access is denied or the owner changes.
     */
    private var confirmedContact: Pair<RideScope, CustomerContact>? = null
    private fun confirmedFor(ride: ActiveRide?) = confirmedContact?.takeIf { it.first == ride?.scope }?.second
    private fun restoreContact() = mutable.update { it.copy(contact = confirmedFor(it.ride)) }

    private fun clearContact() {
        contactRead?.cancel()
        contactRead = null
        contactScope = null
        contactInvalidation = null
        mutable.update { it.copy(contact = null, contactFailure = null, contactLoading = false) }
    }

    private fun syncContact() {
        val proof = coordinator.authority()
        val ride = contactRide(proof?.snapshot)
        val key = ride?.scope
        if (key == contactScope && proof?.invalidation == contactInvalidation) return restoreContact()
        clearContact()
        restoreContact()
        if (ride == null || !mutable.value.fresh || mutable.value.busy || mutable.value.refreshing) return
        contactScope = key
        contactInvalidation = proof?.invalidation
        mutable.update { it.copy(contactLoading = true) }
        contactRead = viewModelScope.launch {
            val result = try {
                Result.success(withTimeoutOrNull(8_000) { repository.contact(ride) } ?: throw AuthException(Failure.NETWORK))
            } catch (error: AuthException) {
                Result.failure(error)
            }
            ensureActive()
            val latest = coordinator.authority()
            if (contactRide(latest?.snapshot)?.scope != key || latest?.invalidation != proof?.invalidation) {
                clearContact()
                return@launch
            }
            val failure = (result.exceptionOrNull() as? AuthException)?.failure
            result.getOrNull()?.let { confirmedContact = key!! to it }
            if (failure?.deniedRead == true || failure == Failure.NOT_FOUND) confirmedContact = null
            mutable.update { it.copy(contact = confirmedFor(it.ride), contactLoading = false,
                contactFailure = failure.takeIf { _ -> confirmedFor(it.ride) == null }) }
        }
    }

    internal fun visibleContact(expected: RideScope): CustomerContact? {
        val value = mutable.value
        val ride = value.ride ?: return null
        // Dialling is not a server operation; the last confirmed contact of this ride stays usable during an outage.
        return value.visibleRideContact()?.takeIf { ride.scope == expected && coordinator.ownsForeground(this) }
    }

    fun foreground(value: Boolean, permission: Boolean, approximateOnly: Boolean) {
        if (value == visible && (!value || coordinator.ownsForeground(this))) {
            if (value) permission(permission, approximateOnly)
            return
        }
        if (!value) {
            navigation?.stop()
            if (mutable.value.busy && coordinator.ownsForeground(this)) coordinator.invalidate()
        }
        val configureShift = value || coordinator.ownsForeground(this)
        visible = value; granted = permission; approximate = approximateOnly
        restored = false
        generation++; observer?.cancel(); action?.cancel()
        clearContact()
        coordinator.foreground(this, value, mutable.value.page)
        mutable.value = mutable.value.copy(fresh = false, refreshing = false, busy = false, detail = null,
            ride = null, rideFresh = false, contact = null, contactFailure = null, rideDecision = null, assignments = emptyList())
        if (configureShift) configureLocation()
        if (value) observeReads()
        loadAssignments()
    }
    fun permission(grant: Boolean, approximateOnly: Boolean) {
        if (!grant || approximateOnly) navigation?.stop(NavigationStatus.LOCATION_UNAVAILABLE)
        granted = grant; approximate = approximateOnly
        if (!visible || coordinator.ownsForeground(this)) configureLocation()
    }
    private fun configureLocation() {
        val s = mutable.value
        if (shift != null) { shift.configureUi(s, visible, granted, approximate); return }
        val driver = s.profile
        val v = s.vehicle
        val ready = s.fresh && !s.busy && driver?.approvalStatus == Approval.APPROVED && driver.online &&
            v?.approvalStatus == Approval.APPROVED && v.active
        location.configure(visible, driver?.driverId?.takeIf { ready }, granted, approximate)
    }
    private fun observeReads(skip: VerifiedReadiness? = null) {
        if (!visible || !coordinator.ownsForeground(this) || mutable.value.busy) return
        observer?.cancel()
        val expected = ++generation
        observer = viewModelScope.launch {
            val initialRecovery = if (restored) null else launch {
                try { recover(expected) }
                catch (error: AuthException) {
                    current(expected)
                    if (error.failure.deniedRead) coordinator.reject(error.failure)
                    mutable.value = mutable.value.copy(failure = error.failure,
                        operationError = mutable.value.operationError.takeIf { it?.operation != null }
                            ?: OperationError(null, error.failure).takeIf { error.failure == Failure.STORAGE })
                }
            }
            launch {
                coordinator.state.map { Triple(it.offers, it.offerFailure, it.offerProjectionRevision) }
                    .distinctUntilChanged().collect { (page, failure) ->
                    if (!coordinator.ownsForeground(this@DriverViewModel)) return@collect
                    val current = mutable.value
                    val ids = page?.items?.filter { it.actionable }?.map { it.offerId }?.toSet().orEmpty()
                    val newOffer = previousOfferIds?.let { (ids - it).isNotEmpty() } ?: ids.isNotEmpty()
                    if (page != null) previousOfferIds = ids
                    val detail = current.selectedId?.let { selected ->
                        if (coordinator.endedOffer(selected)) coordinator.observedOffer(selected)
                        else if (current.detail == null) coordinator.appliedOffer(selected)
                        else page?.items?.firstOrNull { it.offerId == selected }
                    }
                    mutable.value = current.copy(offers = page, newOffer = current.active == null && (current.newOffer || newOffer),
                        detail = detail ?: current.detail,
                        offerFailure = failure)
                }
            }
            coordinator.state.map { Triple(it.display, it.verified, it.failure) }.distinctUntilChanged().collect { (display, read, failure) ->
                if (!coordinator.ownsForeground(this@DriverViewModel)) {
                    if (repository.auth.state.value.epoch != repository.epoch) mutable.value = DriverState()
                    return@collect
                }
                if (skip != null && read === skip) return@collect
                project(expected, display, read?.takeIf { it == coordinator.authority() }, failure, initialRecovery)
            }
        }
    }

    private fun current(expected: Long) {
        if (!visible || !coordinator.ownsForeground(this) || generation != expected) throw CancellationException()
        try { repository.checkSession() } catch (_: AuthException) { throw CancellationException() }
    }

    private fun requireCommandAuthority(read: VerifiedReadiness) {
        if (!coordinator.ownsForeground(this)) throw AuthException(Failure.STALE)
        coordinator.requireAuthority(read)
    }

    private fun beginRideObservation() = coordinator.beginRideObservation(this)

    private suspend fun recover(expected: Long) {
        val recovered = commands.restore(repository, ::beginRideObservation)
        current(expected)
        if (mutable.value.failure != null && recovered.failure != mutable.value.failure)
            CommandDiagnostics.record("recover.replacesFailure ${mutable.value.failure?.name}->${recovered.failure?.name}")
        if (recovered != CommandResult() || mutable.value.pending != null) applyResult(recovered, invalidateReads = false)
        // The journal could be read again.
        if (mutable.value.operationError?.operation == null) mutable.value = mutable.value.copy(operationError = null)
        restored = true
    }

    private suspend fun project(expected: Long, display: DriverReadiness?, read: VerifiedReadiness?, failure: Failure?,
        initialRecovery: Job?) {
        val prior = mutable.value
        if (prior.pending != null && prior.failure != null && prior.failure != failure)
            CommandDiagnostics.record("project.replacesFailure ${prior.failure.name}->${failure?.name}")
        val displayRide = display?.ride?.takeUnless {
            it.bookingId == prior.completion?.bookingId || it.bookingId == prior.aborted?.bookingId
        }
        val active = displayRide?.summary()
        val ride = displayRide?.takeIf { prior.section == DriverSection.ACTIVE }
        val sameRide = ride != null && ride.scope == prior.ride?.scope
        val readiness = read != null
        val denied = failure?.deniedRead == true && failure != Failure.STALE || failure == Failure.NOT_FOUND
        if (denied || read != null && (read.snapshot.profile.approvalStatus != Approval.APPROVED ||
                read.snapshot.ride?.bookingId != confirmedContact?.second?.bookingId)) confirmedContact = null
        mutable.value = prior.copy(profile = display?.profile, vehicle = display?.vehicle,
            active = active ?: prior.active.takeIf { display == null && !readiness && failure?.deniedRead != true && failure != Failure.NOT_FOUND },
            assignments = prior.assignments.takeUnless { failure?.deniedRead == true || failure == Failure.NOT_FOUND }.orEmpty(),
            selectedId = prior.selectedId.takeIf { active == null && display?.profile?.online == true },
            detail = prior.detail.takeIf { active == null && display?.profile?.online == true && readiness },
            fresh = readiness && restored, refreshing = failure == null && (display == null || readiness && !restored),
            failure = failure,
            ride = ride, rideFresh = readiness && sameRide && prior.rideFresh,
            contact = confirmedFor(ride), contactFailure = prior.contactFailure.takeIf { sameRide },
            contactLoading = prior.contactLoading && sameRide && readiness,
            operationError = prior.operationError?.takeUnless { error -> read != null && error.resolvedBy(read.snapshot) },
            rideDecision = prior.rideDecision?.takeIf { readiness && it.ride.sameRideDetails(ride) })
        if (!readiness) {
            // An outage keeps the running guidance; only denied access or a ride that is gone ends it.
            if (denied || display != null && display.ride == null) navigation?.stop()
            if (failure?.deniedRead == true || failure == Failure.NOT_FOUND) location.stopConsent()
            configureLocation()
            return
        }
        try {
            val starting = initialRecovery?.isCompleted == false
            initialRecovery?.join()
            if (!starting && (!restored || mutable.value.pending != null)) recover(expected)
            current(expected)
            if (display == null || coordinator.authority()?.snapshot != display) return
            val profile = display.profile
            var detail = mutable.value.detail
            val id = mutable.value.selectedId
            if (id != null && detail == null) {
                detail = coordinator.appliedOffer(id)
                if (detail == null && coordinator.state.value.transport != DriverTransport.HEALTHY) {
                    try { detail = coordinator.offerDetail(id) }
                    catch (error: AuthException) { if (error.failure != Failure.NOT_FOUND) throw error }
                }
            }
            current(expected)
            if (coordinator.authority()?.snapshot != display) return
            rideGeneration++
            navigation?.reconcile(ride?.takeIf { profile.approvalStatus == Approval.APPROVED && it.status != RideStatus.ARRIVED }
                ?.let { navigationPlan(it) })
            val value = mutable.value
            mutable.value = value.copy(profile = profile, vehicle = display.vehicle, active = active ?: value.active.takeIf { !prior.fresh },
                selectedId = detail?.offerId, detail = detail, fresh = true, refreshing = false,
                failure = Failure.NOT_FOUND.takeIf { id != null && detail == null },
                ride = ride, rideFresh = value.section == DriverSection.ACTIVE && ride != null,
                arrivalRejection = value.arrivalRejection?.takeIf { ride != null && ride.bookingId == it.first && ride.arrival == null },
                rideDecision = value.rideDecision?.takeIf { it.ride.sameRideDetails(ride) })
            if (profile.approvalStatus != Approval.APPROVED || !profile.online && shift?.purpose != TrackingPurpose.ACTIVE_RIDE)
                location.stopConsent()
            configureLocation()
        } catch (error: AuthException) {
            current(expected)
            if (error.failure.deniedRead) coordinator.reject(error.failure)
            navigation?.stop()
            mutable.value = mutable.value.copy(fresh = false, refreshing = false, detail = null,
                failure = error.failure, rideFresh = false, rideDecision = null)
            configureLocation()
        }
    }

    private fun loadAssignments() {
        assignmentRead?.cancel()
        if (!visible || !coordinator.ownsForeground(this) || mutable.value.section != DriverSection.VEHICLE) return
        assignmentRead = viewModelScope.launch {
            try {
                val assignments = repository.vehicles()
                ensureActive()
                if (coordinator.ownsForeground(this@DriverViewModel) && mutable.value.section == DriverSection.VEHICLE &&
                    coordinator.state.value.failure?.deniedRead != true) mutable.update { it.copy(assignments = assignments) }
            } catch (error: AuthException) {
                ensureActive()
                if (!coordinator.ownsForeground(this@DriverViewModel) || mutable.value.section != DriverSection.VEHICLE) return@launch
                if (error.failure.deniedRead) coordinator.reject(error.failure)
                else mutable.update { it.copy(failure = error.failure) }
            }
        }
    }

    fun refresh() {
        if (!visible || !coordinator.ownsForeground(this) || mutable.value.busy) return
        if (mutable.value.contactFailure?.retryableRead == true) clearContact()
        // A repeated failure may leave the coordinator projection identical. Keep its visible error
        // while retrying, so waiting for a changed projection cannot leave an endless spinner.
        mutable.value = mutable.value.copy(refreshing = mutable.value.failure == null, rideFresh = false)
        coordinator.requestRefresh(manual = true)
        if (mutable.value.section == DriverSection.VEHICLE) loadAssignments()
    }

    /** Read for a push tap without restarting offer polling, navigation or location. */
    suspend fun verifyPushOffer(id: UUID): OfferView? = try { coordinator.offerDetail(id) }
        catch (_: AuthException) { null }

    fun showPushOffer(offer: OfferView) {
        val current = mutable.value
        if (visible && !current.busy && !current.refreshing && current.pending == null && current.active == null)
            mutable.value = current.moveTo(DriverSection.OFFERS).copy(selectedId = offer.offerId,
                detail = coordinator.observedOffer(offer.offerId) ?: offer)
    }

    internal suspend fun recoverOfferLocation(id: UUID, remainingMillis: Long) {
        if (!ownsOpenOffer(id) || remainingMillis <= 0) return
        withTimeoutOrNull(remainingMillis) {
            if (shift?.recoverOfferLocation(remainingMillis) != true || !ownsOpenOffer(id)) return@withTimeoutOrNull
            val detail = withTimeoutOrNull(3_000) { verifyPushOffer(id) } ?: return@withTimeoutOrNull
            currentCoroutineContext().ensureActive()
            if (ownsOpenOffer(id)) mutable.update { it.copy(detail = coordinator.observedOffer(id) ?: detail) }
        }
    }

    private fun ownsOpenOffer(id: UUID) = mutable.value.let {
        visible && coordinator.ownsForeground(this) && it.selectedId == id && it.pending == null &&
            !it.busy && it.active == null && !coordinator.endedOffer(id)
    }

    suspend fun applyPushCorrection(signal: PushCorrection) {
        val snapshot = mutable.value
        if (!visible || !coordinator.ownsForeground(this) || !snapshot.fresh || snapshot.busy || snapshot.pending != null) return
        if (signal.type == PushCorrectionType.OFFER_UNAVAILABLE) {
            val visibleOffer = snapshot.selectedId == signal.subject || snapshot.offers?.items?.any { it.offerId == signal.subject } == true
            if (!visibleOffer) return
            val confirmed = verifyPushOffer(signal.subject) ?: return
            if (!confirmed.terminal) return
            val current = mutable.value
            if (!visible || !coordinator.ownsForeground(this) || current.busy || current.pending != null) return
            mutable.value = current.copy(offers = current.offers?.let { page ->
                page.copy(items = page.items.map { if (it.offerId == signal.subject) confirmed else it })
            }, detail = if (current.selectedId == signal.subject) confirmed else current.detail)
        } else if (snapshot.active?.bookingId == signal.subject) {
            val status = try { repository.historyDetail(signal.subject).ride.status } catch (_: AuthException) { return }
            if ("DRIVER_RIDE_$status" != signal.type.name) return
            val current = mutable.value
            if (visible && coordinator.ownsForeground(this) && current.active?.scope == snapshot.active.scope) {
                navigation?.stop()
                coordinator.invalidateBooking(signal.subject, terminal = true)
                clearContact()
                mutable.value = mutable.value.copy(active = null, ride = null, rideFresh = false, rideDecision = null)
            }
        }
    }
    private fun DriverState.moveTo(section: DriverSection): DriverState {
        if (this.section == section) return this
        if (this.section == DriverSection.VEHICLE) assignmentRead?.cancel()
        if (section != DriverSection.ACTIVE) {
            navigation?.stop()
            clearContact()
        }
        return copy(section = section, newOffer = false, assignments = emptyList(),
            ride = null, contact = null, contactFailure = null, contactLoading = false, rideFresh = false, rideDecision = null)
    }
    fun section(section: DriverSection) {
        val current = mutable.value
        if (current.busy || current.section == section) return
        mutable.value = current.moveTo(section)
        if (section == DriverSection.VEHICLE) loadAssignments()
        if (section == DriverSection.ACTIVE) {
            val previous = coordinator.authority()
            coordinator.requestRefresh()
            observeReads(skip = previous)
        } else if (current.section == DriverSection.ACTIVE) observeReads()
    }
    fun selectOffer(id: UUID?) {
        val current = mutable.value
        if (current.busy || current.pending != null || id != null && current.active != null) return
        val reuse = id != null && current.selectedId == id && (current.refreshing || current.detail != null)
        val target = if (id == null) current else current.moveTo(DriverSection.OFFERS)
        if (reuse && target === current) return
        mutable.value = target.copy(selectedId = id, detail = current.detail.takeIf { reuse },
            operationError = target.operationError?.takeUnless { it.operation?.isOfferDecision == true && id != current.selectedId })
        if (!reuse || current.section == DriverSection.ACTIVE) observeReads()
    }
    fun page(value: Int) {
        if (value !in 0..10000 || mutable.value.busy || mutable.value.pending != null) return
        mutable.value = mutable.value.copy(page = value, offers = null, selectedId = null, detail = null)
        if (coordinator.ownsForeground(this)) coordinator.foreground(this, true, value)
        observeReads()
    }
    private fun command(mutates: Boolean = false, arrival: Boolean = false, offerDecision: Boolean = false,
        directAuthority: Boolean = offerDecision, attempt: OperationError? = null, block: suspend () -> Unit) {
        if (!visible || !coordinator.ownsForeground(this) || mutable.value.busy) {
            CommandDiagnostics.record("cmd.drop visible=$visible owner=${coordinator.ownsForeground(this)} busy=${mutable.value.busy}")
            return
        }
        navigation?.stop()
        observer?.cancel(); generation++
        if (mutates) {
            restored = false
            clearContact()
        }
        mutable.value = mutable.value.copy(busy = true, arrivalSubmitting = arrival, failure = null, refreshing = false,
            rideFresh = false, rideDecision = null, operationError = mutable.value.operationError.takeUnless { mutates })
        configureLocation()
        val expected = generation
        action = viewModelScope.launch {
            try {
                if (mutates) coordinator.beginMutation(this@DriverViewModel, directAuthority)
                block()
                current(expected)
            } catch (error: AuthException) {
                CommandDiagnostics.record("cmd.fail ${error.failure.name} current=${generation == expected && visible && coordinator.ownsForeground(this@DriverViewModel)}")
                current(expected)
                mutable.value = mutable.value.copy(failure = error.failure, fresh = false, rideFresh = false, rideDecision = null,
                    operationError = attempt?.copy(failure = error.failure) ?: mutable.value.operationError)
                if (error.failure == Failure.STORAGE) restored = false
            } catch (cancelled: CancellationException) {
                CommandDiagnostics.record("cmd.cancelled scopeActive=${viewModelScope.isActive}")
                throw cancelled
            } finally {
                if (mutates) coordinator.endMutation(this@DriverViewModel)
                if (generation == expected && visible && coordinator.ownsForeground(this@DriverViewModel)) {
                    mutable.value = mutable.value.copy(busy = false, arrivalSubmitting = false)
                    configureLocation(); observeReads()
                }
            }
        }
    }
    fun presence(online: Boolean) {
        val s = mutable.value; val profile = s.profile ?: return
        if (!s.canChangePresence() || profile.online == online) return
        val intent = PendingCommand(repository.identity.accountId, profile.driverId, DriverOperation.PRESENCE, Instant.now(), online = online)
        command(mutates = true, attempt = attemptOf(intent)) {
            val read = coordinator.revalidate()
            val profile = read.snapshot.profile
            val vehicle = read.snapshot.vehicle
            if (read.snapshot.ride != null || profile.driverId != intent.driverId || profile.online == online ||
                online && (profile.approvalStatus != Approval.APPROVED || vehicle?.active != true || vehicle.approvalStatus != Approval.APPROVED))
                throw AuthException(Failure.CONFLICT)
            val result = commands.execute(repository, intent) { requireCommandAuthority(read) }
            if (!online && result.profile?.online == false) {
                shift?.stop(); location.stopConsent()
            }
            applyResult(result, attempted = intent)
        }
    }
    private fun attemptOf(intent: PendingCommand) =
        OperationError(intent.operation, Failure.PROTOCOL, intent.bookingId, intent.online, intent.incident)
    fun prepareRide(operation: DriverOperation) {
        val s = mutable.value; val ride = s.ride ?: return
        if (operation != DriverOperation.ABORT || !s.canPrepareRide() || currentRideAuthority(ride) == null ||
            !permitted(ride, operation)) return
        mutable.value = s.copy(rideDecision = RideDecision(ride, operation))
    }
    fun cancelRideDecision() { mutable.value = mutable.value.copy(rideDecision = null) }
    private fun navigationPlan(ride: ActiveRide) = runCatching {
        NavigationPlan.from(ride, repository.identity.accountId, repository.epoch, rideGeneration,
            ride.bookingId, requireNotNull(mutable.value.profile).driverId, ride.vehicleId)
    }.getOrNull()
    /** True when a start was attempted, so an automatic caller does not repeat it against a failing provider. */
    fun navigate(): Boolean {
        val owner = navigation ?: return false
        val s = mutable.value; val expected = s.ride ?: return false
        if (!s.canPrepareRide() || currentRideAuthority(expected) == null ||
            expected.status == RideStatus.ARRIVED || owner.state.value.plan != null) return false
        command {
            val read = coordinator.revalidate()
            val snapshot = read.snapshot
            val profile = snapshot.profile
            val fresh = snapshot.ride
            currentCoroutineContext().ensureActive()
            requireCommandAuthority(read)
            if (profile.approvalStatus != Approval.APPROVED || profile.driverId != expected.driverId || fresh == null ||
                !expected.sameRideDetails(fresh))
                throw AuthException(Failure.CONFLICT)
            rideGeneration++
            val plan = navigationPlan(fresh) ?: throw AuthException(Failure.PROTOCOL)
            owner.start(plan)
        }
        return true
    }
    fun confirmArrival(bookingId: UUID, mode: ArrivalMode) {
        val s = mutable.value; val expected = s.ride ?: return
        if (expected.bookingId != bookingId || !s.canSubmitRide(expected, DriverOperation.ARRIVE) ||
            s.arrivalOutcome(expected).mode != mode) return
        val authority = currentRideAuthority(expected) ?: return
        // A manual exception stays refused while the latest verified projection puts the driver inside the zone.
        if (mode == ArrivalMode.MANUAL && authority.snapshot.ride?.arrival?.outcome == ArrivalOutcome.INSIDE_ZONE) return
        // The geofence decision belongs to the server, under the booking lock; no read precedes the POST.
        executeRide(expected, DriverOperation.ARRIVE, authority = authority, arrivalMode = mode)
    }
    fun submitRide(bookingId: UUID, operation: DriverOperation) {
        val state = mutable.value
        val expected = state.ride ?: return
        if (operation != DriverOperation.START && operation != DriverOperation.COMPLETE) return
        if (bookingId != expected.bookingId || !state.canSubmitRide(expected, operation)) return
        val authority = currentRideAuthority(expected) ?: return
        executeRide(expected, operation, authority = authority)
    }

    fun confirmRide(abortReason: AbortReason) {
        val s = mutable.value; val decision = s.rideDecision ?: return
        if (!s.fresh || (!s.rideFresh && !s.refreshing) || s.pending != null ||
            s.section != DriverSection.ACTIVE || !decision.ride.sameRideDetails(s.ride) || currentRideAuthority(decision.ride) == null ||
            decision.operation != DriverOperation.ABORT) return
        executeRide(decision.ride, decision.operation, abortReason)
    }

    private fun executeRide(expected: ActiveRide, operation: DriverOperation, abortReason: AbortReason? = null,
        authority: VerifiedReadiness? = null, arrivalMode: ArrivalMode? = null) {
        command(mutates = true, arrival = operation == DriverOperation.ARRIVE, directAuthority = authority != null,
            attempt = OperationError(operation, Failure.PROTOCOL, expected.bookingId,
                incident = operation == DriverOperation.ABORT && expected.status == RideStatus.IN_PROGRESS)) {
            val read = authority ?: coordinator.revalidate()
            if (authority != null) requireCommandAuthority(read)
            val ride = if (authority == null) requireRide(read.snapshot, expected, operation) else expected
            val intent = PendingCommand(repository.identity.accountId, ride.driverId, operation, Instant.now(),
                bookingId = ride.bookingId, vehicleId = ride.vehicleId, abortReason = abortReason, arrivalMode = arrivalMode,
                incident = operation == DriverOperation.ABORT && ride.status == RideStatus.IN_PROGRESS)
            applyResult(commands.execute(repository, intent, beginRideObservation = ::beginRideObservation) {
                requireCommandAuthority(read)
            }, rideIntent = intent)
        }
    }
    private fun permitted(ride: ActiveRide, operation: DriverOperation) = when (operation) {
        DriverOperation.ARRIVE -> ride.status == RideStatus.ASSIGNED
        DriverOperation.START -> ride.status == RideStatus.ARRIVED
        DriverOperation.COMPLETE -> ride.status == RideStatus.IN_PROGRESS
        DriverOperation.ABORT -> ride.status == RideStatus.ASSIGNED || ride.status == RideStatus.ARRIVED ||
            ride.status == RideStatus.IN_PROGRESS
        else -> false
    }
    private fun requireRide(snapshot: DriverReadiness, expected: ActiveRide, operation: DriverOperation): ActiveRide {
        val profile = snapshot.profile
        if (profile.driverId != expected.driverId || profile.approvalStatus != Approval.APPROVED) throw AuthException(Failure.CONFLICT)
        val fresh = snapshot.ride
        if (fresh == null || fresh.bookingId != expected.bookingId || fresh.vehicleId != expected.vehicleId ||
            fresh.arrivedAt != expected.arrivedAt || fresh.startedAt != expected.startedAt || !permitted(fresh, operation))
            throw AuthException(Failure.CONFLICT)
        return fresh
    }
    fun decideOffer(offerId: UUID, operation: DriverOperation) {
        val state = mutable.value
        val offer = state.detail ?: return
        val driver = state.profile ?: return
        if (!operation.isOfferDecision || state.section != DriverSection.OFFERS || !state.canDecideOffer() || offer.offerId != offerId ||
            !canRespond(offer, operation, clock.elapsedNanos()) || !hasOfferLocation(operation) ||
            coordinator.endedOffer(offerId)) return
        val scope = coordinator.authority() ?: return
        val deadline = coordinator.offerDeadlineNanos(offerId)
        if (!scope.snapshot.dispatchReady || scope.snapshot.profile.driverId != driver.driverId ||
            scope.snapshot.vehicle?.vehicleId != offer.vehicleId || coordinator.observedOffer(offerId) == null) return

        command(mutates = true, offerDecision = true,
            attempt = OperationError(operation, Failure.PROTOCOL, offer.bookingId)) {
            val expected = generation
            val intent = PendingCommand(repository.identity.accountId, driver.driverId, operation, Instant.now(),
                offerId, offer.bookingId, offer.vehicleId)
            val result = commands.execute(repository, intent, beginRideObservation = ::beginRideObservation) {
                val session = repository.auth.state.value
                val latest = coordinator.state.value.display
                val selected = mutable.value
                if (!visible || !coordinator.ownsForeground(this) || generation != expected ||
                    !session.authorizes(repository.epoch, scope.credentialRevision) || session.identity != repository.identity ||
                    selected.section != DriverSection.OFFERS || selected.selectedId != offerId ||
                    latest?.profile?.driverId != driver.driverId || latest.vehicle?.vehicleId != offer.vehicleId ||
                    !latest.dispatchReady) throw AuthException(Failure.STALE)
                val observed = coordinator.observedOffer(offerId)
                val elapsed = clock.elapsedNanos()
                if (observed?.bookingId != offer.bookingId || observed.vehicleId != offer.vehicleId ||
                    observed.expiresAt != offer.expiresAt || coordinator.endedOffer(offerId) ||
                    elapsed >= minOf(deadline, coordinator.offerDeadlineNanos(offerId)) ||
                    !canRespond(offer, operation, elapsed) || !hasOfferLocation(operation))
                    throw AuthException(Failure.CONFLICT)
            }
            current(expected)
            applyResult(result, attempted = intent)
        }
    }

    private fun hasOfferLocation(operation: DriverOperation) = operation != DriverOperation.ACCEPT || shift?.canAcceptOffer() != false

    private fun canRespond(offer: OfferView, operation: DriverOperation, elapsed: Long) =
        if (operation == DriverOperation.DECLINE) offer.canDecline(clock.now(), elapsed)
        else offer.canRespond(clock.now(), elapsed)

    fun retryPending() {
        val intent = mutable.value.pending ?: run { CommandDiagnostics.record("retry.noPending"); return }
        CommandDiagnostics.record("retry.enter ${intent.operation.name}")
        if (intent.operation.isOfferDecision) { reconcile(); return }
        command(mutates = true, attempt = attemptOf(intent)) {
            val read = coordinator.revalidate()
            if (read.snapshot.profile.driverId != intent.driverId) throw AuthException(Failure.STALE)
            CommandDiagnostics.record("retry.execute")
            applyResult(commands.execute(repository, intent, retryOriginal = true, beginRideObservation = ::beginRideObservation) {
                requireCommandAuthority(read)
            },
                rideIntent = intent.takeIf { it.operation.isLifecycle }, attempted = intent)
        }
    }
    fun reconcile() { command { applyResult(commands.restore(repository, ::beginRideObservation), invalidateReads = false) } }
    private suspend fun applyResult(result: CommandResult, invalidateReads: Boolean = true, rideIntent: PendingCommand? = null,
        attempted: PendingCommand? = rideIntent ?: mutable.value.pending) {
        currentCoroutineContext().ensureActive()
        repository.checkSession()
        if (!coordinator.ownsForeground(this)) throw CancellationException()
        result.declined?.let(coordinator::recordClosedOffer)
        val deniedId = rideIntent?.bookingId.takeIf {
            result.pending == null && result.failure in setOf(Failure.NOT_FOUND, Failure.FORBIDDEN, Failure.UNAUTHORIZED)
        }
        val terminalId = result.aborted?.bookingId ?: result.completion?.bookingId ?: result.terminalBookingId ?: deniedId
        val observation = result.activeRideObservation
        if (observation is ActiveRideObservation.Confirmed &&
            (terminalId == null || observation.ride?.bookingId?.let { it != terminalId } == true)) {
            observation.fence?.let { coordinator.projectRideObservation(this, observation.driverId, observation.ride, it) }
        }
        if (terminalId != null) {
            if (terminalId == mutable.value.ride?.bookingId) navigation?.stop()
            coordinator.invalidateBooking(terminalId, terminal = deniedId == null)
            shift?.bookingEnded(terminalId)
        } else {
            if (observation == ActiveRideObservation.Unknown && rideIntent != null && result.rideReceipt != null)
                coordinator.projectRideReceipt(this, rideIntent, result.rideReceipt)
            if (invalidateReads) coordinator.invalidate()
        }
        val reads = coordinator.state.value
        val displayedRide = reads.display?.ride
        val lifecycleResult = terminalId != null || rideIntent != null || result.pending?.operation?.isLifecycle == true ||
            result.activeRideObservation != ActiveRideObservation.Unknown
        val nextActive = when {
            lifecycleResult -> displayedRide?.summary()
            !invalidateReads && reads.display != null -> displayedRide?.summary()
            !invalidateReads && (reads.failure?.deniedRead == true || reads.failure == Failure.NOT_FOUND) -> null
            else -> result.active ?: mutable.value.active
        }
        val projectedRide = displayedRide?.takeIf { mutable.value.section == DriverSection.ACTIVE && nextActive?.scope == it.scope }
        if (projectedRide == null || projectedRide.scope != mutable.value.ride?.scope) clearContact()
        // A definitive rejection. An unknown outcome stays in `pending` instead.
        val rejected = result.failure?.takeIf { result.pending == null }?.let { failure -> attempted?.let { attemptOf(it).copy(failure = failure) } }
        mutable.value = mutable.value.copy(pending = result.pending, operationError = rejected ?: mutable.value.operationError,
            accepted = if (result.decisionOutcome != null) result.accepted else result.accepted ?: mutable.value.accepted,
            declined = if (result.decisionOutcome != null) result.declined else result.declined ?: mutable.value.declined,
            // An inconclusive read cannot erase contradictory evidence for the same unresolved intent.
            decisionOutcome = if (result.pending != null && result.pending == mutable.value.pending &&
                mutable.value.decisionOutcome == DecisionOutcome.INCONSISTENT &&
                result.decisionOutcome in setOf(null, DecisionOutcome.UNKNOWN)) DecisionOutcome.INCONSISTENT else result.decisionOutcome,
            profile = (if (lifecycleResult) reads.display?.profile else result.profile) ?: mutable.value.profile,
            active = nextActive,
            failure = result.failure, fresh = false, detail = null,
            ride = projectedRide, rideFresh = false, rideDecision = null,
            lifecycleReceipt = result.ride?.summary()?.takeIf {
                terminalId == null && result.pending == null && (result.rideReceipt != null || result.recoveredRideCommand != null)
            } ?: mutable.value.lifecycleReceipt,
            recoveredRideCommand = result.recoveredRideCommand,
            arrivalRejection = result.arrivalRejection?.let { outcome -> rideIntent?.bookingId?.let { it to outcome } },
            completion = result.completion ?: mutable.value.completion,
            aborted = result.aborted ?: mutable.value.aborted)
    }
    override fun onCleared() {
        CommandDiagnostics.record("vm.cleared busy=${mutable.value.busy}")
        navigation?.stop()
        mutable.value = DriverState()
        if (shift == null) { coordinator.close(); location.close() }
        else if (coordinator.ownsForeground(this)) {
            coordinator.foreground(this, false, null)
            shift.configureUi(DriverState(), false, granted, approximate)
        }
    }
}
