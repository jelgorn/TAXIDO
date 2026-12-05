package eu.taxido.mobile.core.location

import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.DriverCommands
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
    private val trace: ((String) -> Unit)? = null, private val trackingGrantEnabled: Boolean = false) {
    init { require(revalidationMillis in 5_000..10_000) }
    val coordinator = DriverSessionCoordinator(repository, clock, scope, OfferPollingPolicy(revalidationMillis))
    val location = DriverLocationOwner(source, clock, repository, scope, ::uploadAllowed, pipeline, mapPreviewEnabled,
        trace, ::refreshRecoveryAllowed, coordinator::invalidate, trackingGrantEnabled)
    private var continuousShift = false
    private var customerSharing = false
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

    private val sessionJob = scope.launch(start = CoroutineStart.LAZY) {
        repository.auth.state.collect { session ->
            if (session.epoch != repository.epoch || (session.status != SessionStatus.REFRESHING &&
                    (session.status != SessionStatus.AUTHENTICATED || session.identity != repository.identity))) {
                close()
            } else if (session.status == SessionStatus.REFRESHING ||
                (serviceStarted && checked?.credentialRevision != session.revision)) {
                if (state.value.active) {
                    if (trackingGrantEnabled && !continuousShift && rideRequested) {
                        stop(ShiftStatus.SERVICE_INTERRUPTED)
                    } else {
                        if (trackingGrantEnabled && (customerSharing || rideRequested)) endRideSharing()
                        if (keepProviderWarm()) pauseDispatchConfirmation() else unavailable()
                    }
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
        return p?.driverId?.takeIf { ui.fresh && !ui.busy && ui.pending == null && (allowActive || ui.active == null) &&
            p.approvalStatus == Approval.APPROVED && p.online && ui.vehicleReady() }
    }

    private fun configure() {
        if (closed || rideRequested && state.value.active) return
        if (state.value.active) {
            val driver = coordinator.authority()?.takeIf { it == checked && it.snapshot.dispatchReady }?.snapshot?.profile?.driverId
            location.configure(serviceStarted && driver != null, driver, granted, approximate)
        } else location.configure(visible, uiDriver(), granted, approximate)
    }

    private fun environmentAllows() = !closed && granted && !approximate && environment() == null
    private fun keepProviderWarm() = continuousShift && serviceStarted && !rideRequested && environmentAllows() &&
        checked?.let { clock.elapsedNanos() - it.startedNanos in 0 until 15_000_000_000L } == true

    private fun refreshRecoveryAllowed(): Boolean {
        if (!keepProviderWarm()) return false
        pauseDispatchConfirmation()
        return true
    }

    private fun pauseDispatchConfirmation() {
        location.pauseConfirmation()
        mutable.value = ShiftState(ShiftStatus.NETWORK, "Session sa overuje; odosielanie polohy je pozastavené.")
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
        continuousShift = true
        customerSharing = shareWithCustomer && rideTrackingEnabled && (!trackingGrantEnabled || ui.active == null)
        if (trackingGrantEnabled && customerSharing) rideRevision = repository.auth.state.value.revision
        startTicket()
        return true
    }

    /** Separate explicit consent for the displayed booking, visible Activity, then the same FGS. */
    suspend fun requestRideStart(resumed: Boolean, explicitRideConsent: Boolean, bookingId: UUID): Boolean {
        if (!rideTrackingEnabled || !explicitRideConsent || !resumed || !visible || !environmentAllows() ||
            pendingRideBooking != null || state.value.active && rideRequested) return false
        pendingRideBooking = bookingId
        val expected = ++activationGeneration
        val credentialRevision = repository.auth.state.value.revision
        val keepShift = trackingGrantEnabled && continuousShift && serviceStarted
        location.counters.beginHttp { repository.auth.httpRequests }
        try {
            val verified = coordinator.revalidate()
            val active = verified.snapshot.ride
            if (expected != activationGeneration ||
                trackingGrantEnabled && verified.credentialRevision != credentialRevision) return false
            if (verified.snapshot.profile.approvalStatus != Approval.APPROVED || active?.bookingId != bookingId ||
                !visible || !environmentAllows()) {
                if (!keepShift) stop(ShiftStatus.SERVICE_INTERRUPTED, "Jazda alebo podmienky zdieľania sa zmenili. Overte ich a skúste znovu.")
                return false
            }
            if (keepShift) {
                applyRead(verified, expected)
                return expected == activationGeneration && rideRequested && boundBooking == bookingId &&
                    location.rideState.value.active
            }
            startup?.cancel(); serviceJob?.cancel(); serviceJob = null; serviceStarted = false
            location.close()
            if (trackingGrantEnabled) {
                continuousShift = false; customerSharing = false
                rideRevision = verified.credentialRevision
            }
            boundDriver = active.driverId; boundBooking = bookingId
            rideRequested = true
            startTicket()
            return true
        } catch (_: AuthException) {
            if (expected == activationGeneration && !keepShift) stop(ShiftStatus.SESSION_INVALID, "Zdieľanie sa nepodarilo overiť.")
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
            if (trackingGrantEnabled && continuousShift && serviceStarted) activationGeneration++ else stop(ShiftStatus.ACTIVE_RIDE)
        }
        val known = coordinator.state.value.display
        if (known?.profile != profile || known?.ride?.summary() != active) coordinator.invalidate()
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
                        stop(ShiftStatus.SESSION_INVALID, "Server nepotvrdil oprávnenie služby.")
                    } else if (read == null) {
                        if (failure != null) unavailable()
                        else if (checked != null) {
                            if (keepProviderWarm() && checked?.credentialRevision != repository.auth.state.value.revision)
                                pauseDispatchConfirmation()
                            else unavailable()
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
                    } else if (value.status == LocationStatus.NETWORK && checked != null) {
                        coordinator.invalidate()
                        unavailable()
                    }
                }
            }
            launch {
                location.rideState.collect {
                    if (!it.active && rideRequested && checked != null && !ridePaused) {
                        if (trackingGrantEnabled && continuousShift) {
                            endRideSharing()
                            running(checked?.snapshot?.ride != null)
                        } else stop(ShiftStatus.SERVICE_INTERRUPTED)
                    }
                }
            }
            launch {
                while (isActive) {
                    delay(1_000)
                    if (!environmentAllows()) {
                        stop(ShiftStatus.SERVICE_INTERRUPTED, "Poloha zariadenia nie je dostupná."); return@launch
                    }
                    if (checked != null && coordinator.authority() == null && !keepProviderWarm()) unavailable()
                }
            }
        }
        serviceJob?.start()
        coordinator.service(true)
        return true
    }

    private suspend fun applyRead(read: VerifiedReadiness, explicitConsent: Long? = null) {
        if (coordinator.gpsAuthority() !== read) return
        val snapshot = read.snapshot
        val profile = snapshot.profile
        val active = snapshot.ride
        if (trackingGrantEnabled && continuousShift &&
            (boundBooking != null && boundBooking != active?.bookingId ||
                (customerSharing || rideRequested) && rideRevision != read.credentialRevision)) endRideSharing()
        val pending = try { if (continuousShift) commands.pendingIfIdle(repository) else false }
            catch (error: AuthException) { if (!error.failure.deniedRead) stop(ShiftStatus.SERVICE_INTERRUPTED); return }
        if (coordinator.gpsAuthority() !== read || !serviceStarted) return
        if (explicitConsent != null && (explicitConsent != activationGeneration || !visible || !environmentAllows())) return
        if (pending == null) { unavailable(); return }
        if (profile.approvalStatus != Approval.APPROVED || pending ||
            continuousShift && (!profile.online || active == null && !snapshot.dispatchReady) ||
            !continuousShift && (active == null || active.bookingId != boundBooking || active.driverId != boundDriver)) {
            stop(ShiftStatus.SERVICE_INTERRUPTED, "Server nepotvrdil podmienky služby alebo čaká pôvodný príkaz.")
            return
        }
        checked = read
        boundDriver = profile.driverId
        if (trackingGrantEnabled && rideRequested && rideRevision != 0L && read.credentialRevision != rideRevision) {
            stop(ShiftStatus.SERVICE_INTERRUPTED)
            return
        }
        val sharesRide = !continuousShift || customerSharing || trackingGrantEnabled &&
            (explicitConsent != null || rideRequested && boundBooking == active?.bookingId)
        if (active == null || !sharesRide) {
            if (rideRequested || active != null) location.close()
            rideRequested = false; boundBooking = null
            if (!trackingGrantEnabled || !customerSharing) rideRevision = 0
            configure()
            if (active == null) location.consent(true)
        } else {
            val changed = !rideRequested || active.bookingId != boundBooking
            val credentialsChanged = rideRevision != read.credentialRevision
            if (trackingGrantEnabled) customerSharing = false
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
        ridePaused = false
        running(active != null)
        trace?.invoke("event=PREFLIGHT_OK atNs=" + clock.elapsedNanos())
    }

    private fun running(hasActiveRide: Boolean) {
        mutable.value = ShiftState(ShiftStatus.RUNNING,
            "Poloha počas jazdy sa nezdieľa podľa vášho nastavenia.".takeIf { hasActiveRide && !rideRequested })
    }

    private fun endRideSharing() {
        customerSharing = false
        if (rideRequested) {
            rideRequested = false; boundBooking = null; ridePaused = false
            location.close()
        }
        rideRevision = 0
    }

    private fun unavailable() {
        checked = null
        mutable.value = ShiftState(ShiftStatus.NETWORK, "Čaká sa na nové serverové overenie.")
        if (rideRequested) { ridePaused = true; location.pauseRide() } else configure()
    }

    fun stop(status: ShiftStatus = ShiftStatus.STOPPED, reason: String? = null) {
        activationGeneration++
        continuousShift = false; customerSharing = false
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
    }
}
