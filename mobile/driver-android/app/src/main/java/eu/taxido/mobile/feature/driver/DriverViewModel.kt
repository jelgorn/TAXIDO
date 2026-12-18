package eu.taxido.mobile.feature.driver

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.auth.SessionStatus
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
    val contactFailure: Failure? = null, val contactLoading: Boolean = false, val rideDecision: RideDecision? = null,
    val lifecycleReceipt: ActiveBooking? = null, val completion: CompletionView? = null,
    val decisionOutcome: DecisionOutcome? = null, val aborted: AbortView? = null,
    val recoveredRideCommand: PendingCommand? = null, val arrivalRejection: Pair<UUID, ArrivalOutcome>? = null,
    val arrivalSubmitting: Boolean = false)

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
                        mutable.value = DriverState(section = mutable.value.section)
                        return@collect
                    }
                    val reads = coordinator.state.value
                    val displayed = mutable.value
                    val denied = reads.failure?.deniedRead == true || reads.failure == Failure.NOT_FOUND
                    val ride = reads.display?.ride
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

    private fun currentRideAuthority(ride: ActiveRide): DriverReadiness? = coordinator.authority()?.snapshot?.takeIf {
        coordinator.ownsForeground(this) && it.profile.approvalStatus == Approval.APPROVED &&
            it.profile.driverId == ride.driverId && ride.sameRideDetails(it.ride)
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
        if (key == contactScope && proof?.invalidation == contactInvalidation) return
        clearContact()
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
            mutable.update { it.copy(contact = result.getOrNull(), contactLoading = false,
                contactFailure = (result.exceptionOrNull() as? AuthException)?.failure) }
        }
    }

    internal fun visibleContact(expected: RideScope): CustomerContact? {
        val value = mutable.value
        val ride = value.ride ?: return null
        return value.visibleRideContact()?.takeIf { ride.scope == expected && currentRideAuthority(ride) != null }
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
        mutable.value = mutable.value.copy(fresh = false, refreshing = false, busy = false, decision = null, detail = null,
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
    fun shareLocation(enabled: Boolean) { if (shift != null) shift.consentUi(enabled) else location.consent(enabled) }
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
                    mutable.value = mutable.value.copy(failure = error.failure)
                }
            }
            launch {
                coordinator.state.map { it.offers to it.offerFailure }.distinctUntilChanged().collect { (page, failure) ->
                    if (!coordinator.ownsForeground(this@DriverViewModel)) return@collect
                    val current = mutable.value
                    val ids = page?.items?.filter { it.actionable }?.map { it.offerId }?.toSet().orEmpty()
                    val newOffer = previousOfferIds?.let { (ids - it).isNotEmpty() } ?: ids.isNotEmpty()
                    if (page != null) previousOfferIds = ids
                    val detail = current.selectedId?.let { selected ->
                        if (current.detail == null) coordinator.appliedOffer(selected)
                        else page?.items?.firstOrNull { it.offerId == selected }
                    }
                    mutable.value = current.copy(offers = page, newOffer = current.active == null && (current.newOffer || newOffer),
                        detail = detail ?: current.detail?.takeUnless { coordinator.state.value.transport == DriverTransport.HEALTHY },
                        decision = current.decision?.takeUnless { detail?.actionable == false ||
                            detail == null && coordinator.state.value.transport == DriverTransport.HEALTHY },
                        failure = failure ?: current.failure)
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
        if (recovered != CommandResult() || mutable.value.pending != null) applyResult(recovered, invalidateReads = false)
        restored = true
    }

    private suspend fun project(expected: Long, display: DriverReadiness?, read: VerifiedReadiness?, failure: Failure?,
        initialRecovery: Job?) {
        val prior = mutable.value
        val displayRide = display?.ride?.takeUnless {
            it.bookingId == prior.completion?.bookingId || it.bookingId == prior.aborted?.bookingId
        }
        val active = displayRide?.summary()
        val ride = displayRide?.takeIf { prior.section == DriverSection.ACTIVE }
        val sameRide = ride != null && ride.scope == prior.ride?.scope
        val readiness = read != null
        val contactAllowed = sameRide && readiness && display?.profile?.approvalStatus == Approval.APPROVED
        mutable.value = prior.copy(profile = display?.profile, vehicle = display?.vehicle,
            active = active ?: prior.active.takeIf { display == null && !readiness && failure?.deniedRead != true && failure != Failure.NOT_FOUND },
            assignments = prior.assignments.takeUnless { failure?.deniedRead == true || failure == Failure.NOT_FOUND }.orEmpty(),
            selectedId = prior.selectedId.takeIf { active == null && display?.profile?.online == true },
            detail = prior.detail.takeIf { active == null && display?.profile?.online == true && readiness },
            fresh = readiness && restored, refreshing = failure == null && (display == null || readiness && !restored),
            failure = failure,
            decision = prior.decision.takeIf { readiness && active == null && display?.profile?.online == true },
            ride = ride, rideFresh = readiness && sameRide && prior.rideFresh,
            contact = prior.contact.takeIf { contactAllowed }, contactFailure = prior.contactFailure.takeIf { contactAllowed },
            contactLoading = prior.contactLoading && contactAllowed,
            rideDecision = prior.rideDecision?.takeIf { readiness && it.ride.sameRideDetails(ride) })
        if (!readiness) {
            navigation?.stop()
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
                failure = Failure.NOT_FOUND.takeIf { id != null && detail == null } ?: coordinator.state.value.offerFailure,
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
            mutable.value = mutable.value.copy(fresh = false, refreshing = false, detail = null, decision = null,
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
        mutable.value = mutable.value.copy(refreshing = true, rideFresh = false)
        coordinator.requestRefresh(manual = true)
        if (mutable.value.section == DriverSection.VEHICLE) loadAssignments()
    }

    /** Read for a push tap without restarting offer polling, navigation or location. */
    suspend fun verifyPushOffer(id: UUID): OfferView? = try { coordinator.offerDetail(id) }
        catch (_: AuthException) { null }

    fun showPushOffer(offer: OfferView) {
        val current = mutable.value
        if (visible && !current.busy && !current.refreshing && current.pending == null && current.active == null)
            mutable.value = current.moveTo(DriverSection.OFFERS).copy(selectedId = offer.offerId, detail = offer, decision = null)
    }

    suspend fun applyPushCorrection(signal: PushCorrection) {
        val snapshot = mutable.value
        if (!visible || !coordinator.ownsForeground(this) || !snapshot.fresh || snapshot.busy || snapshot.pending != null) return
        if (signal.type == PushCorrectionType.OFFER_UNAVAILABLE) {
            val visibleOffer = snapshot.selectedId == signal.subject || snapshot.offers?.items?.any { it.offerId == signal.subject } == true
            if (!visibleOffer) return
            val confirmed = verifyPushOffer(signal.subject) ?: return
            if (confirmed.actionable || confirmed.effectiveStatus.name !in setOf("REVOKED", "EXPIRED")) return
            val current = mutable.value
            if (!visible || !coordinator.ownsForeground(this) || current.busy || current.pending != null) return
            mutable.value = current.copy(offers = current.offers?.let { page ->
                page.copy(items = page.items.map { if (it.offerId == signal.subject) confirmed else it })
            }, detail = if (current.selectedId == signal.subject) confirmed else current.detail,
                decision = current.decision?.takeUnless { it.offer.offerId == signal.subject })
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
        return copy(section = section, decision = null, newOffer = false, assignments = emptyList(),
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
        mutable.value = target.copy(selectedId = id, detail = current.detail.takeIf { reuse }, decision = null)
        if (!reuse || current.section == DriverSection.ACTIVE) observeReads()
    }
    fun page(value: Int) {
        if (value !in 0..10000 || mutable.value.busy || mutable.value.pending != null) return
        mutable.value = mutable.value.copy(page = value, offers = null, selectedId = null, detail = null, decision = null)
        if (coordinator.ownsForeground(this)) coordinator.foreground(this, true, value)
        observeReads()
    }
    private fun command(mutates: Boolean = false, arrival: Boolean = false, block: suspend () -> Unit) {
        if (!visible || !coordinator.ownsForeground(this) || mutable.value.busy) return
        navigation?.stop()
        observer?.cancel(); generation++
        if (mutates) {
            restored = false
            clearContact()
        }
        mutable.value = mutable.value.copy(busy = true, arrivalSubmitting = arrival, decision = null, failure = null, refreshing = false,
            rideFresh = false, rideDecision = null)
        configureLocation()
        val expected = generation
        action = viewModelScope.launch {
            try {
                if (mutates) coordinator.beginMutation(this@DriverViewModel)
                block()
                current(expected)
            } catch (error: AuthException) {
                current(expected)
                mutable.value = mutable.value.copy(failure = error.failure, fresh = false, rideFresh = false, rideDecision = null)
                if (error.failure == Failure.STORAGE) restored = false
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
        command(mutates = true) {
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
            applyResult(result)
        }
    }
    fun prepare(operation: DriverOperation) {
        val s = mutable.value; val detail = s.detail ?: return
        if (operation !in setOf(DriverOperation.ACCEPT, DriverOperation.DECLINE) || !s.fresh || !detail.canRespond(clock.now(), clock.elapsedNanos()) || s.pending != null) return
        if (!visible || !coordinator.ownsForeground(this) || s.busy || !hasOfferLocation(operation)) return
        val applied = coordinator.appliedOffer(detail.offerId)
        if (applied != null) {
            if (applied.canRespond(clock.now(), clock.elapsedNanos()))
                mutable.value = s.copy(detail = applied, decision = OfferDecision(applied, operation))
            return
        }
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
        if (!s.canPrepareRide() || currentRideAuthority(ride) == null ||
            !permitted(ride, operation)) return
        if (operation == DriverOperation.ABORT) {
            if (!s.busy && s.section == DriverSection.ACTIVE) mutable.value = s.copy(rideDecision = RideDecision(ride, operation))
            return
        }
        command {
            val read = coordinator.revalidate()
            val fresh = requireRide(read.snapshot, ride, operation)
            currentCoroutineContext().ensureActive()
            requireCommandAuthority(read)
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
            currentRideAuthority(expected) == null || expected.status == RideStatus.ARRIVED || navigation?.state?.value?.plan != null) return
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
            navigation?.start(plan)
        }
    }
    fun confirmArrival(bookingId: UUID, mode: ArrivalMode) {
        val s = mutable.value; val expected = s.ride ?: return
        if (expected.bookingId != bookingId || !s.canPrepareRide() || !permitted(expected, DriverOperation.ARRIVE) ||
            s.arrivalOutcome(expected).mode != mode || currentRideAuthority(expected) == null) return
        command(mutates = true, arrival = true) {
            val read = coordinator.revalidate()
            val fresh = requireRide(read.snapshot, expected, DriverOperation.ARRIVE)
            val intent = PendingCommand(repository.identity.accountId, fresh.driverId, DriverOperation.ARRIVE, Instant.now(),
                bookingId = fresh.bookingId, vehicleId = fresh.vehicleId, arrivalMode = mode)
            applyResult(commands.execute(repository, intent, beginRideObservation = ::beginRideObservation) {
                requireCommandAuthority(read)
            }, rideIntent = intent)
        }
    }
    fun confirmRide(abortReason: AbortReason? = null) {
        val s = mutable.value; val decision = s.rideDecision ?: return
        if (!s.fresh || (!s.rideFresh && !s.refreshing) || s.pending != null ||
            s.section != DriverSection.ACTIVE || !decision.ride.sameRideDetails(s.ride) || currentRideAuthority(decision.ride) == null ||
            (decision.operation == DriverOperation.ABORT) != (abortReason != null)) return
        // Confirmation requires a new read even when the previous ride is still displayed.
        command(mutates = true) {
            val read = coordinator.revalidate()
            val fresh = requireRide(read.snapshot, decision.ride, decision.operation)
            val intent = PendingCommand(repository.identity.accountId, fresh.driverId, decision.operation, Instant.now(),
                bookingId = fresh.bookingId, vehicleId = fresh.vehicleId, abortReason = abortReason)
            applyResult(commands.execute(repository, intent, beginRideObservation = ::beginRideObservation) {
                requireCommandAuthority(read)
            }, rideIntent = intent)
        }
    }
    private fun permitted(ride: ActiveRide, operation: DriverOperation) = when (operation) {
        DriverOperation.ARRIVE -> ride.status == RideStatus.ASSIGNED
        DriverOperation.START -> ride.status == RideStatus.ARRIVED
        DriverOperation.COMPLETE -> ride.status == RideStatus.IN_PROGRESS
        DriverOperation.ABORT -> ride.status == RideStatus.ASSIGNED || ride.status == RideStatus.ARRIVED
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
    fun confirm() {
        val s = mutable.value; val decision = s.decision ?: return; val driver = s.profile ?: return
        if (s.pending != null || s.selectedId != decision.offer.offerId || !decision.offer.canRespond(clock.now(), clock.elapsedNanos()) ||
            !hasOfferLocation(decision.operation)) return
        val originalDeadline = coordinator.offerDeadlineNanos(decision.offer.offerId)
        fun originalOfferOpen() = clock.elapsedNanos() < originalDeadline &&
            decision.offer.remaining(clock.now(), clock.elapsedNanos()) > java.time.Duration.ZERO
        command(mutates = true) {
            val readiness = coordinator.revalidate()
            if (!readiness.snapshot.dispatchReady || readiness.snapshot.profile.driverId != driver.driverId ||
                readiness.snapshot.vehicle?.vehicleId != decision.offer.vehicleId || !originalOfferOpen())
                throw AuthException(Failure.CONFLICT)
            val fresh = repository.offer(decision.offer.offerId)
            requireCommandAuthority(readiness)
            if (!hasOfferLocation(decision.operation)) throw AuthException(Failure.CONFLICT)
            if (!fresh.canRespond(clock.now(), clock.elapsedNanos()) || !originalOfferOpen() ||
                fresh.bookingId != decision.offer.bookingId || fresh.vehicleId != decision.offer.vehicleId ||
                fresh.expiresAt != decision.offer.expiresAt) throw AuthException(Failure.CONFLICT)
            val intent = PendingCommand(repository.identity.accountId, driver.driverId, decision.operation, Instant.now(),
                fresh.offerId, fresh.bookingId, fresh.vehicleId)
            applyResult(commands.execute(repository, intent, beginRideObservation = ::beginRideObservation) {
                requireCommandAuthority(readiness)
                if (!fresh.canRespond(clock.now(), clock.elapsedNanos()) || !originalOfferOpen() || !hasOfferLocation(intent.operation))
                    throw AuthException(Failure.CONFLICT)
            })
        }
    }
    private fun hasOfferLocation(operation: DriverOperation) = operation != DriverOperation.ACCEPT || shift?.canAcceptOffer() != false

    fun retryPending() {
        val intent = mutable.value.pending ?: return
        if (intent.operation == DriverOperation.ACCEPT) { reconcile(); return }
        command(mutates = true) {
            val read = coordinator.revalidate()
            if (read.snapshot.profile.driverId != intent.driverId) throw AuthException(Failure.STALE)
            applyResult(commands.execute(repository, intent, retryOriginal = true, beginRideObservation = ::beginRideObservation) {
                requireCommandAuthority(read)
            },
                rideIntent = intent.takeIf { it.operation.isLifecycle })
        }
    }
    fun reconcile() { command { applyResult(commands.restore(repository, ::beginRideObservation), invalidateReads = false) } }
    private suspend fun applyResult(result: CommandResult, invalidateReads: Boolean = true, rideIntent: PendingCommand? = null) {
        currentCoroutineContext().ensureActive()
        repository.checkSession()
        if (!coordinator.ownsForeground(this)) throw CancellationException()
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
        mutable.value = mutable.value.copy(pending = result.pending,
            accepted = if (result.decisionOutcome != null) result.accepted else result.accepted ?: mutable.value.accepted,
            declined = if (result.decisionOutcome != null) result.declined else result.declined ?: mutable.value.declined,
            // An inconclusive read cannot erase contradictory evidence for the same unresolved intent.
            decisionOutcome = if (result.pending != null && result.pending == mutable.value.pending &&
                mutable.value.decisionOutcome == DecisionOutcome.INCONSISTENT &&
                result.decisionOutcome in setOf(null, DecisionOutcome.UNKNOWN)) DecisionOutcome.INCONSISTENT else result.decisionOutcome,
            profile = (if (lifecycleResult) reads.display?.profile else result.profile) ?: mutable.value.profile,
            active = nextActive,
            failure = result.failure, fresh = false, detail = null, decision = null,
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
        navigation?.stop()
        mutable.value = DriverState()
        if (shift == null) { coordinator.close(); location.close() }
        else if (coordinator.ownsForeground(this)) {
            coordinator.foreground(this, false, null)
            shift.configureUi(DriverState(), false, granted, approximate)
        }
    }
}
