package eu.taxido.mobile.core.location

import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.auth.authorizes
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.DriverCommands
import eu.taxido.mobile.feature.offers.OfferAnnouncements
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex

enum class ShiftStatus { STOPPED, STARTING, RUNNING, NETWORK, SERVICE_INTERRUPTED, ACTIVE_RIDE, SESSION_INVALID }
data class ShiftState(val status: ShiftStatus = ShiftStatus.STOPPED, val reason: String? = null) {
    val active get() = status in setOf(ShiftStatus.STARTING, ShiftStatus.RUNNING, ShiftStatus.NETWORK)
}

/** Application/session lifetime, main-thread confined. UI and FGS share this one upload owner. */
class DriverShift(val repository: DriverRepository, source: ForegroundLocationSource, private val clock: LocationClock,
    private val commands: DriverCommands, private val scope: CoroutineScope,
    private val environment: () -> LocationStatus? = { null }, revalidationMillis: Long = 5_000,
    private val rideTrackingEnabled: Boolean = false, pipeline: Mutex = Mutex(), mapPreviewEnabled: Boolean = false,
    private val trace: ((String) -> Unit)? = null, private val trackingGrantEnabled: Boolean = false,
    private val adaptiveGpsEnabled: Boolean = false, private val announceOffer: () -> Unit = {}) {
    init { require(revalidationMillis in 5_000..10_000) }
    val coordinator = DriverSessionCoordinator(repository, clock, scope, OfferPollingPolicy(revalidationMillis))
    val location = DriverLocationOwner(source, clock, repository, scope, ::uploadAllowed, pipeline, mapPreviewEnabled,
        trace, ::refreshRecoveryAllowed, coordinator::invalidate, trackingGrantEnabled, ::recoverGrant, adaptiveGpsEnabled)
    internal val automaticTracking = rideTrackingEnabled && trackingGrantEnabled
    private var continuousShift = false
    private var legacyCustomerSharing = false
    private var boundDriver: UUID? = null
    private var boundBooking: UUID? = null
    private var pendingRideBooking: UUID? = null
    private var checked: VerifiedReadiness? = null
    private var activationGeneration = 0L
    private var rideRevision = 0L
    private var ridePaused = false
    private var rideRequested = false
    val purpose get() = if (rideRequested) TrackingPurpose.ACTIVE_RIDE else TrackingPurpose.DISPATCH
    private val mutable = MutableStateFlow(ShiftState())
    val state = mutable.asStateFlow()
    private var ui = DriverState()
    private var visible = false
    private var granted = false
    private var approximate = false
    private var serviceJob: Job? = null
    private var startup: Job? = null
    private var serviceStarted = false
    private var startingUntil = 0L
    private var closed = false
    var onStop: () -> Unit = {}
    /** The driver ended sharing on purpose; nothing restarts it until they start it again. */
    var stoppedByDriver = false
        private set
    fun stopByDriver() { stoppedByDriver = true; stop() }

    /** Session lifetime, not the screen's: an offer received in the background is heard too, once. */
    private val offerJob = scope.launch {
        val announcements = OfferAnnouncements(clock)
        coordinator.state.collect { read ->
            if (coordinator.authority()?.snapshot?.offerEligible == true &&
                announcements.admit(read.offers?.items.orEmpty())) announceOffer()
        }
    }

    private val sessionJob = scope.launch(start = CoroutineStart.LAZY) {
        repository.auth.state.collect { session ->
            if (session.epoch != repository.epoch || (session.status != SessionStatus.REFRESHING &&
                    (session.status != SessionStatus.AUTHENTICATED || session.identity != repository.identity))) {
                close()
            } else if (session.status == SessionStatus.REFRESHING ||
                (serviceStarted && checked?.credentialRevision != session.revision)) {
                if (serviceStarted) {
                    if (keepProviderWarm()) pauseDispatchConfirmation() else unavailable()
                } else configure()
            }
        }
    }

    init { sessionJob.start() }

    fun configureUi(value: DriverState, resumed: Boolean, permission: Boolean, approximateOnly: Boolean) {
        if (closed) return
        if (visible && !resumed && !(serviceStarted && rideRequested)) activationGeneration++
        ui = value; visible = resumed; granted = permission; approximate = approximateOnly
        if (state.value.active && (!permission || approximateOnly)) {
            stop(ShiftStatus.SERVICE_INTERRUPTED, "Prístup k presnej polohe bol odobratý.")
        } else if (continuousShift && value.fresh && value.profile?.online == false) {
            stop()
        } else if (!state.value.active && value.active != null && location.state.value.consent) {
            stop(ShiftStatus.ACTIVE_RIDE, "Zber pre nové jazdy sa skončil.")
        } else configure()
    }

    private fun uiDriver(allowActive: Boolean = false): UUID? {
        val p = ui.profile
        return p?.driverId?.takeIf { ui.fresh && !ui.busy && (ui.pending == null || allowActive && !ui.pendingBlocksLocation()) &&
            (allowActive || ui.active == null) &&
            p.approvalStatus == Approval.APPROVED && p.online && ui.vehicleReady() }
    }

    private fun configure() {
        if (closed || rideRequested && state.value.active) return
        if (state.value.active) {
            val session = repository.auth.state.value
            val driver = checked?.takeIf { read ->
                // A newer read may reach the UI before applyRead adopts it; an equivalent one must not drop GPS.
                val current = coordinator.authority()
                read.snapshot.dispatchReady && (current != null && current.snapshot.dispatchReady &&
                    current.credentialRevision == read.credentialRevision &&
                    current.snapshot.profile.driverId == read.snapshot.profile.driverId ||
                    keepProviderWarm() && (!session.authorizes(repository.epoch, read.credentialRevision) ||
                        current == null && rereading()) || cutOff())
            }?.snapshot?.profile?.driverId
            location.configure(serviceStarted && driver != null, driver, granted, approximate)
        } else location.configure(visible, uiDriver(), granted, approximate)
    }

    internal fun bookingEnded(bookingId: UUID) {
        if (automaticTracking && boundBooking == bookingId) endRideSharing()
    }

    private fun environmentAllows() = !closed && granted && !approximate && environment() == null
    internal fun canAcceptOffer(): Boolean = !automaticTracking ||
        serviceStarted && environmentAllows() &&
            coordinator.authority()?.snapshot?.dispatchReady == true && checked?.let { read ->
                repository.auth.state.value.authorizes(repository.epoch, read.credentialRevision)
            } == true &&
            location.hasFreshDispatchFix()

    internal suspend fun recoverOfferLocation(remainingMillis: Long): Boolean {
        if (location.hasFreshDispatchFix() && canAcceptOffer()) return true
        if (!visible || !serviceStarted || !continuousShift || rideRequested || !environmentAllows() || !uploadAllowed()) return false
        return location.recoverDispatchFix(minOf(6_000, remainingMillis)) && canAcceptOffer()
    }
    private fun keepProviderWarm() = continuousShift && serviceStarted && !rideRequested && environmentAllows() &&
        repository.auth.state.value.let { session ->
            session.epoch == repository.epoch && (session.status == SessionStatus.REFRESHING ||
                session.status == SessionStatus.AUTHENTICATED && session.identity == repository.identity)
        } && checked?.let { clock.elapsedNanos() - it.startedNanos in 0 until 15_000_000_000L } == true

    /** Authority is only being read again: no failure and no known change of profile, vehicle or ride. */
    private fun rereading() = keepProviderWarm() && coordinator.state.value.let { read ->
        read.failure == null && read.display == checked?.snapshot
    }

    /**
     * Only the transport is missing. The position the server already confirmed keeps its own expiry, while
     * uploads and decisions stay blocked for lack of authority. Denial, sign-out or a known change of
     * profile, vehicle or ride is not an outage.
     */
    private fun cutOff(): Boolean {
        if (!continuousShift || !serviceStarted || rideRequested || !environmentAllows() || !location.hasFreshDispatchFix())
            return false
        val read = checked ?: return false
        val reads = coordinator.state.value
        val session = repository.auth.state.value
        return session.authorizes(repository.epoch, read.credentialRevision) && session.identity == repository.identity &&
            reads.failure?.retryableRead == true && reads.display == read.snapshot
    }

    private fun awaitConnection() {
        mutable.value = ShiftState(ShiftStatus.NETWORK, "Čaká sa na obnovenie spojenia.")
    }

    private fun refreshRecoveryAllowed(): Boolean {
        if (!serviceStarted || !continuousShift || !environmentAllows()) return false
        if (keepProviderWarm()) pauseDispatchConfirmation() else unavailable()
        return true
    }

    private fun pauseDispatchConfirmation() {
        location.pauseConfirmation()
        mutable.value = ShiftState(ShiftStatus.NETWORK, "Overujeme prihlásenie. Poloha sa zatiaľ neposiela.")
    }

    private fun uploadAllowed(): Boolean {
        if (!environmentAllows()) return false
        val read = coordinator.gpsAuthority() ?: return false
        if (!state.value.active) return visible && read.snapshot.dispatchReady && read.snapshot.profile.driverId == uiDriver()
        if (!serviceStarted || read != checked || read.snapshot.profile.driverId != boundDriver) return false
        return if (rideRequested) read.snapshot.ride?.bookingId == boundBooking
            else read.snapshot.dispatchReady
    }

    fun consentUi(enabled: Boolean) {
        if (state.value.active) { if (!enabled) stop(); return }
        if (enabled && ui.active != null) return
        location.consent(enabled); configure()
    }

    /** Called only by the explicit visible Activity action; no persisted start ticket. */
    fun requestStart(resumed: Boolean, shareWithCustomer: Boolean = false): Boolean {
        if (closed || state.value.active) return false
        if (!resumed || !visible || !environmentAllows() || uiDriver(true) == null) {
            location.close()
            mutable.value = ShiftState(ShiftStatus.SERVICE_INTERRUPTED,
                "Štart vyžaduje viditeľnú aplikáciu, ONLINE, overený profil/vozidlo, povolenie a zapnutú polohu.")
            return false
        }
        try { repository.checkSession() } catch (_: AuthException) { stop(ShiftStatus.SESSION_INVALID); return false }
        location.stopConsent()
        stoppedByDriver = false
        continuousShift = true
        legacyCustomerSharing = !automaticTracking && shareWithCustomer && rideTrackingEnabled
        startTicket()
        return true
    }

    /** Legacy ride-only path while the booking-specific grant feature is off. */
    suspend fun requestRideStart(resumed: Boolean, explicitRideConsent: Boolean, bookingId: UUID): Boolean {
        if (trackingGrantEnabled || !rideTrackingEnabled || !explicitRideConsent || !resumed || !visible || !environmentAllows() ||
            pendingRideBooking != null || state.value.active && rideRequested) return false
        pendingRideBooking = bookingId
        val expected = ++activationGeneration
        location.counters.beginHttp { repository.auth.httpRequests }
        try {
            val verified = coordinator.revalidate()
            val active = verified.snapshot.ride
            if (expected != activationGeneration) return false
            if (verified.snapshot.profile.approvalStatus != Approval.APPROVED || active?.bookingId != bookingId ||
                !visible || !environmentAllows()) {
                stop(ShiftStatus.SERVICE_INTERRUPTED, "Jazda alebo podmienky zdieľania sa zmenili. Overte ich a skúste znovu.")
                return false
            }
            startup?.cancel(); serviceJob?.cancel(); serviceJob = null; serviceStarted = false
            location.close()
            boundDriver = active.driverId; boundBooking = bookingId
            rideRequested = true
            startTicket()
            return true
        } catch (_: AuthException) {
            if (expected == activationGeneration) stop(ShiftStatus.SESSION_INVALID, "Zdieľanie sa nepodarilo overiť.")
            return false
        } finally { pendingRideBooking = null }
    }

    private fun startTicket() {
        checked = null
        mutable.value = ShiftState(ShiftStatus.STARTING)
        startingUntil = clock.elapsedNanos() + 4_000_000_000L
        startup = scope.launch { delay(4_000); if (!serviceStarted) stop(ShiftStatus.SERVICE_INTERRUPTED) }
    }

    /** A UI hint can invalidate a binding. Only a new network read can authorize uploads. */
    fun observeActive(profile: DriverView?, active: ActiveBooking?) {
        if (pendingRideBooking != null && (profile?.approvalStatus != Approval.APPROVED || active?.bookingId != pendingRideBooking)) {
            stop(ShiftStatus.ACTIVE_RIDE)
        }
        val known = coordinator.state.value.display
        if (known?.profile != profile || known?.ride?.summary() != active) {
            // A different booking or profile ends collection at once, not at the lease. Pause first: invalidation
            // can finish a new read inline on the main thread, and its result must not be overwritten.
            unavailable()
            coordinator.invalidate()
        }
    }

    /** Only a live in-memory start ticket permits collection, including null-intent/process recreation. */
    fun activate(): Boolean {
        if (closed || state.value.status != ShiftStatus.STARTING || serviceStarted) return false
        if (clock.elapsedNanos() >= startingUntil || !visible || !environmentAllows()) {
            stop(ShiftStatus.SERVICE_INTERRUPTED); return false
        }
        startup?.cancel(); serviceStarted = true
        serviceJob = scope.launch(start = CoroutineStart.LAZY) {
            launch {
                coordinator.state.map { it.verified to it.failure }.distinctUntilChanged().collectLatest { (read, failure) ->
                    if (failure?.deniedRead == true || failure == Failure.NOT_FOUND) {
                        stop(ShiftStatus.SESSION_INVALID, "Službu sa nepodarilo overiť. Spustite ju znova.")
                    } else if (read == null) {
                        if (failure != null) { if (cutOff()) awaitConnection() else unavailable() }
                        else if (checked != null) {
                            // A re-read without a failure blocks uploads, but keeps the provider
                            // and the server-confirmed position until the existing read lease ends.
                            if (!keepProviderWarm()) unavailable()
                            else if (checked?.credentialRevision != repository.auth.state.value.revision)
                                pauseDispatchConfirmation()
                            else if (!rereading()) unavailable()
                        }
                    } else if (coordinator.authority() == read) {
                        applyRead(read)
                    }
                }
            }
            launch {
                location.state.collect { value ->
                    if (value.status in setOf(LocationStatus.DENIED, LocationStatus.REJECTED)) {
                        stop(ShiftStatus.SERVICE_INTERRUPTED, "Zdieľanie polohy bolo prerušené.")
                    }
                }
            }
            launch {
                location.rideState.collect {
                    if (!it.active && rideRequested && checked != null && !ridePaused) {
                        stop(ShiftStatus.SERVICE_INTERRUPTED, if (automaticTracking)
                            "Polohu sa nepodarilo zdieľať. Overte GPS a pripojenie a obnovte službu." else null)
                    }
                }
            }
            launch {
                while (isActive) {
                    delay(1_000)
                    if (!environmentAllows()) {
                        stop(ShiftStatus.SERVICE_INTERRUPTED, "Poloha zariadenia nie je dostupná."); return@launch
                    }
                    if (checked != null && coordinator.authority() == null && !keepProviderWarm()) {
                        if (cutOff()) awaitConnection() else unavailable()
                    }
                }
            }
        }
        serviceJob?.start()
        coordinator.service(true)
        return true
    }

    private suspend fun applyRead(read: VerifiedReadiness) {
        if (coordinator.gpsAuthority() !== read) return
        val snapshot = read.snapshot
        val profile = snapshot.profile
        val active = snapshot.ride
        if (continuousShift && !profile.online) {
            stop()
            return
        }
        if (automaticTracking && boundBooking != active?.bookingId) endRideSharing()
        var rideCommand = false
        val pending = try { if (continuousShift) commands.pendingIfIdle(repository) { rideCommand = it.operation.isLifecycle } else false }
            catch (error: AuthException) {
                if (coordinator.gpsAuthority() === read && !error.failure.deniedRead) stop(ShiftStatus.SERVICE_INTERRUPTED)
                return
            }
        if (coordinator.gpsAuthority() !== read || !serviceStarted) return
        val activeService = active != null && active.driverId == profile.driverId
        // The command store is busy with recovery. Unknown is not a reason to restart the provider, nor to stop
        // sharing a ride the server reports: the screen rechecks an unconfirmed command on every read.
        if (pending == null && !activeService) { if (!keepProviderWarm()) unavailable(); return }
        if (profile.approvalStatus != Approval.APPROVED || pending == true && !rideCommand ||
            boundDriver?.let { it != profile.driverId } == true ||
            continuousShift && active == null && !snapshot.dispatchReady ||
            !continuousShift && (active == null || active.bookingId != boundBooking || active.driverId != boundDriver)) {
            stop(ShiftStatus.SERVICE_INTERRUPTED, "Podmienky služby sa nepodarilo overiť. Skúste to znova.")
            return
        }
        // An unconfirmed ride command keeps sharing the ride the server still reports. Without that ride it blocks
        // uploads, but must not end the shift the driver already started.
        if (rideCommand && !activeService) { unavailable(); return }
        // A warm provider may deliver a fix acquired during the gap after authority returns.
        if (snapshot.dispatchReady && (checked?.let { it.credentialRevision != read.credentialRevision } == true ||
                adaptiveGpsEnabled && (state.value.status != ShiftStatus.RUNNING || !keepProviderWarm() ||
                    checked?.invalidation != read.invalidation)))
            location.pauseConfirmation(keepReceipt = checked?.credentialRevision == read.credentialRevision)
        checked = read
        boundDriver = profile.driverId
        val sharesRide = !continuousShift || if (automaticTracking) {
            activeService
        } else legacyCustomerSharing
        if (active == null || !sharesRide) {
            if (rideRequested || active != null) location.close()
            rideRequested = false
            if (!automaticTracking) boundBooking = null
            rideRevision = 0
            configure()
            if (active == null) location.consent(true)
        } else {
            val changed = !rideRequested || active.bookingId != boundBooking
            val credentialsChanged = rideRevision != read.credentialRevision
            rideRequested = true
            boundBooking = active.bookingId
            rideRevision = read.credentialRevision
            if (changed || location.purpose != TrackingPurpose.ACTIVE_RIDE) {
                ridePaused = true
                location.activateRide(profile.driverId, active.bookingId, ::environmentAllows)
            } else if (ridePaused || credentialsChanged) {
                location.resumeRide(profile.driverId, active.bookingId, ::environmentAllows)
            }
        }
        // An immediate grant response can already have invalidated this read during resumeRide.
        if (checked !== read) return
        ridePaused = false
        running(active != null)
        trace?.invoke("event=PREFLIGHT_OK atNs=" + clock.elapsedNanos())
    }

    private fun running(hasActiveRide: Boolean) {
        mutable.value = ShiftState(ShiftStatus.RUNNING,
            if (!hasActiveRide || rideRequested) null
            else if (automaticTracking) "Zdieľanie polohy počas jazdy je pozastavené."
            else "Poloha počas jazdy sa nezdieľa podľa vášho nastavenia.")
    }

    private fun endRideSharing() {
        boundBooking = null
        if (rideRequested) {
            rideRequested = false; ridePaused = false; rideRevision = 0
            location.close()
        }
    }

    private fun unavailable() {
        checked = null
        mutable.value = ShiftState(ShiftStatus.NETWORK, "Čaká sa na overenie služby.")
        if (rideRequested) { ridePaused = true; location.pauseRide() } else configure()
    }

    private fun recoverGrant() {
        unavailable()
        coordinator.invalidate()
    }

    fun stop(status: ShiftStatus = ShiftStatus.STOPPED, reason: String? = null) {
        activationGeneration++
        continuousShift = false; legacyCustomerSharing = false
        startup?.cancel(); startup = null
        serviceJob?.cancel(); serviceJob = null; serviceStarted = false
        coordinator.service(false)
        checked = null
        location.close()
        boundDriver = null; boundBooking = null; ridePaused = false; rideRequested = false; rideRevision = 0
        mutable.value = ShiftState(status, reason)
        onStop()
    }

    fun close() {
        if (closed) return
        closed = true
        ui = DriverState()
        stop(ShiftStatus.SESSION_INVALID)
        coordinator.close()
        sessionJob.cancel()
        offerJob.cancel()
    }
}
