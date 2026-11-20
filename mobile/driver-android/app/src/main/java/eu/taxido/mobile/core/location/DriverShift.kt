package eu.taxido.mobile.core.location

import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.DriverCommands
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
    private val environment: () -> LocationStatus? = { null }, private val revalidationMillis: Long = 10_000,
    private val rideTrackingEnabled: Boolean = false, pipeline: Mutex = Mutex(), mapPreviewEnabled: Boolean = false,
    private val trace: ((String) -> Unit)? = null) {
    init { require(revalidationMillis in 5_000..10_000) }
    val location: DriverLocationOwner = DriverLocationOwner(source, clock, repository, scope, ::uploadAllowed, pipeline, mapPreviewEnabled, trace, ::refreshRecoveryAllowed)
    private var continuousShift = false
    private var customerSharing = false
    private var currentBooking: ActiveBooking? = null
    private var requestedPurpose = TrackingPurpose.DISPATCH
    val purpose get() = location.purpose ?: requestedPurpose
    private var rideDriver: java.util.UUID? = null
    private var rideBooking: java.util.UUID? = null
    private var pendingRideBooking: java.util.UUID? = null
    private var activationGeneration = 0L
    private var rideRevision = 0L
    private var ridePaused = false
    private val mutable = MutableStateFlow(ShiftState())
    val state = mutable.asStateFlow()
    private var ui = DriverState()
    private var visible = false
    private var granted = false
    private var approximate = false
    private var verifiedDriver: java.util.UUID? = null
    private var verifiedUntil = 0L
    private var serviceJob: Job? = null
    private var startup: Job? = null
    private var serviceStarted = false
    private var startingUntil = 0L
    private var closed = false
    var onStop: () -> Unit = {}
    private val sessionJob = scope.launch {
        repository.auth.state.collect { session ->
            if (continuousShift && state.value.active) {
                if (session.epoch != repository.epoch || (session.status != SessionStatus.REFRESHING &&
                        (session.status != SessionStatus.AUTHENTICATED || session.identity != repository.identity))) stop(ShiftStatus.SESSION_INVALID)
                else if (session.status == SessionStatus.REFRESHING || session.revision != rideRevision) {
                    trace?.invoke("event=SESSION_REVALIDATION atNs=${clock.elapsedNanos()} status=${session.status}")
                    if (purpose == TrackingPurpose.ACTIVE_RIDE) {
                        verifiedUntil = 0; ridePaused = true; location.pauseRide()
                    } else {
                        // Keep the provider warm only within the existing lease; uploads require fresh credentials and reads.
                        location.pauseConfirmation()
                        mutable.value = ShiftState(ShiftStatus.NETWORK, "Session sa overuje; odosielanie polohy je pozastavené.")
                        configure()
                    }
                }
            } else if (requestedPurpose == TrackingPurpose.ACTIVE_RIDE && state.value.active) {
                if (session.epoch != repository.epoch || (session.status != SessionStatus.REFRESHING &&
                        (session.status != SessionStatus.AUTHENTICATED || session.identity != repository.identity))) {
                    stop(ShiftStatus.SESSION_INVALID)
                } else if (session.status == SessionStatus.REFRESHING) {
                    ridePaused = true; location.pauseRide()
                    mutable.value = ShiftState(ShiftStatus.NETWORK, "Session sa obnovuje; zdieľanie je pozastavené.")
                } else if (ridePaused || session.revision != rideRevision) {
                    resumeRideSession(session.revision)
                }
            } else if (session.epoch != repository.epoch || (session.status != SessionStatus.REFRESHING &&
                    (session.status != SessionStatus.AUTHENTICATED || session.identity != repository.identity))) {
                stop(ShiftStatus.SESSION_INVALID, "Session sa zmenila; prihláste sa znovu.")
            } else if (session.status == SessionStatus.REFRESHING) {
                verifiedUntil = 0
                location.configure(false, null, granted, approximate)
            }
        }
    }
    private fun rideAllowed() = !closed && serviceStarted && granted && !approximate && environment() == null
    private suspend fun resumeRideSession(revision: Long) {
        ridePaused = true; location.pauseRide()
        val expected = activationGeneration
        val driver = rideDriver; val booking = rideBooking
        try {
            val active = withTimeout(8_000) {
                val profile = repository.profile()
                if (profile?.approvalStatus != Approval.APPROVED || profile.driverId != driver) throw AuthException(Failure.FORBIDDEN)
                repository.trackingActive(profile.driverId)
            }
            currentCoroutineContext().ensureActive(); repository.checkSession()
            if (expected != activationGeneration || !state.value.active || requestedPurpose != TrackingPurpose.ACTIVE_RIDE) return
            if (!rideAllowed() || driver == null || booking == null || active == null || active.bookingId != booking || active.driverId != driver ||
                repository.auth.state.value.revision != revision) { stop(ShiftStatus.SESSION_INVALID); return }
            rideRevision = revision; ridePaused = false
            location.resumeRide(driver, booking, ::rideAllowed)
            mutable.value = ShiftState(ShiftStatus.RUNNING)
        } catch (_: TimeoutCancellationException) { if (expected == activationGeneration) stop(ShiftStatus.SESSION_INVALID) }
        catch (_: AuthException) { if (expected == activationGeneration) stop(ShiftStatus.SESSION_INVALID) }
    }

    fun configureUi(value: DriverState, resumed: Boolean, permission: Boolean, approximateOnly: Boolean) {
        if (visible && !resumed && !(serviceStarted && requestedPurpose == TrackingPurpose.ACTIVE_RIDE)) activationGeneration++
        ui = value; visible = resumed; granted = permission; approximate = approximateOnly
        if (continuousShift && state.value.active) {
            if (!permission || approximateOnly) stop(ShiftStatus.SERVICE_INTERRUPTED, "Služba potrebuje presnú polohu. Skontrolujte povolenie v Androide.")
            else if (value.fresh && value.profile?.online == false) stop()
            return
        }
        if (purpose == TrackingPurpose.ACTIVE_RIDE && state.value.active) {
            if (!permission || approximateOnly) stop(ShiftStatus.SERVICE_INTERRUPTED, "Prístup k polohe bol odobratý.")
            return // Background/section changes do not reinterpret ride consent as dispatch consent.
        }
        if (value.active != null && (state.value.active || location.state.value.consent)) {
            stop(ShiftStatus.ACTIVE_RIDE, "Zber pre nové jazdy sa skončil.")
        } else if (state.value.active) {
            if (!permission) stop(ShiftStatus.SERVICE_INTERRUPTED, "Prístup k polohe bol odobratý.")
        }
        configure()
    }
    private fun uiDriver(allowActive: Boolean = false): java.util.UUID? {
        val p = ui.profile; val v = ui.vehicle
        return p?.driverId?.takeIf { ui.fresh && !ui.busy && ui.pending == null && (allowActive || ui.active == null) &&
            p.approvalStatus == Approval.APPROVED && p.online && v?.approvalStatus == Approval.APPROVED && v.active &&
            ui.assignments.any { it.endedAt == null && it.vehicle.vehicleId == v.vehicleId } }
    }
    private fun configure() {
        if (closed) return
        if (purpose == TrackingPurpose.ACTIVE_RIDE && state.value.active) return
        if (continuousShift && currentBooking != null) { location.close(); return }
        if (state.value.active) {
            val ready = serviceStarted && clock.elapsedNanos() < verifiedUntil
            location.configure(ready, verifiedDriver.takeIf { ready }, granted, approximate)
        } else location.configure(visible, uiDriver(), granted, approximate)
    }
    private fun refreshRecoveryAllowed(): Boolean = continuousShift && state.value.active && purpose == TrackingPurpose.DISPATCH &&
        serviceStarted && granted && !approximate && environment() == null && clock.elapsedNanos() < verifiedUntil
    // A Doze-delayed watchdog cannot authorize one more sample after its server lease expired.
    private fun uploadAllowed() = !closed && granted && !approximate && environment() == null && if (state.value.active)
        serviceStarted && clock.elapsedNanos() < verifiedUntil && repository.auth.state.value.let {
            it.status == SessionStatus.AUTHENTICATED && it.epoch == repository.epoch &&
                it.identity == repository.identity && it.revision == rideRevision
        } else visible && uiDriver() != null
    fun consentUi(enabled: Boolean) {
        if (state.value.active) { if (!enabled) stop(); return }
        if (enabled && ui.active != null) return
        location.consent(enabled); configure()
    }
    /** Called only by the explicit visible Activity action; no persisted start ticket. */
    fun requestStart(resumed: Boolean, shareWithCustomer: Boolean = false): Boolean {
        if (closed || state.value.active) return false
        val problem = environment()
        if (!resumed || !visible || !granted || approximate || uiDriver(true) == null || problem != null) {
            location.close()
            mutable.value = ShiftState(ShiftStatus.SERVICE_INTERRUPTED,
                "Štart vyžaduje viditeľnú aplikáciu, ONLINE, overený profil/vozidlo, povolenie a zapnutú polohu.")
            return false
        }
        try { repository.checkSession() } catch (_: AuthException) { stop(ShiftStatus.SESSION_INVALID); return false }
        location.stopConsent() // Handoff cancels the Activity stream before service promotion.
        continuousShift = true; customerSharing = shareWithCustomer && rideTrackingEnabled; currentBooking = null
        rideRevision = repository.auth.state.value.revision
        requestedPurpose = TrackingPurpose.DISPATCH
        verifiedDriver = null; verifiedUntil = 0; serviceStarted = false
        mutable.value = ShiftState(ShiftStatus.STARTING)
        startingUntil = clock.elapsedNanos() + 4_000_000_000L
        startup = scope.launch { delay(4_000); if (!serviceStarted) stop(ShiftStatus.SERVICE_INTERRUPTED, "Služba sa nespustila včas.") }
        return true
    }
    /** Separate explicit consent for the displayed booking, visible Activity, then the same FGS. */
    suspend fun requestRideStart(resumed: Boolean, explicitRideConsent: Boolean, bookingId: java.util.UUID): Boolean {
        if (!rideTrackingEnabled || !explicitRideConsent || closed || !resumed || !visible || !granted || environment() != null ||
            pendingRideBooking != null || (state.value.active && purpose == TrackingPurpose.ACTIVE_RIDE)) return false
        pendingRideBooking = bookingId
        val expected = ++activationGeneration
        val revision = repository.auth.state.value.revision
        location.counters.beginHttp { repository.auth.httpRequests }
        try {
            val active = withTimeout(8_000) {
                repository.auth.verifyIdentity(repository.epoch)
                val profile = repository.profile()
                if (profile?.approvalStatus != Approval.APPROVED) throw AuthException(Failure.FORBIDDEN)
                repository.trackingActive(profile.driverId) ?: throw AuthException(Failure.NOT_FOUND)
            }
            currentCoroutineContext().ensureActive(); repository.checkSession()
            if (expected != activationGeneration) return false
            if (active.bookingId != bookingId || revision != repository.auth.state.value.revision || !visible || !granted || closed || environment() != null) {
                stop(ShiftStatus.SERVICE_INTERRUPTED, "Jazda alebo podmienky zdieľania sa zmenili. Overte ich a skúste znovu.")
                return false
            }
            // Quiesce dispatch without creating another service. A live FGS is re-promoted with truthful text.
            startup?.cancel(); serviceJob?.cancel(); serviceJob = null; serviceStarted = false
            location.close(); verifiedDriver = null; verifiedUntil = 0
            rideDriver = active.driverId; rideBooking = active.bookingId; rideRevision = revision
            requestedPurpose = TrackingPurpose.ACTIVE_RIDE
            mutable.value = ShiftState(ShiftStatus.STARTING)
            startingUntil = clock.elapsedNanos() + 4_000_000_000L
            startup = scope.launch { delay(4_000); if (!serviceStarted) stop(ShiftStatus.SERVICE_INTERRUPTED) }
            return true
        } catch (_: TimeoutCancellationException) { if (expected == activationGeneration) stop(ShiftStatus.SERVICE_INTERRUPTED); return false }
        catch (_: AuthException) { if (expected == activationGeneration) stop(ShiftStatus.SESSION_INVALID, "Zdieľanie sa nepodarilo overiť. Skontrolujte pripojenie a jazdu."); return false }
        finally { pendingRideBooking = null }
    }
    /** Existing successful I21/I22 reads and command receipts share authority; no extra polling. */
    fun observeActive(profile: DriverView?, active: ActiveBooking?) {
        if (continuousShift && state.value.active) {
            if (profile?.approvalStatus != Approval.APPROVED || !profile.online) { stop(ShiftStatus.SERVICE_INTERRUPTED); return }
            if (active?.bookingId != currentBooking?.bookingId) {
                verifiedUntil = 0 // A new binding needs the service's authoritative verification.
                requestedPurpose = TrackingPurpose.DISPATCH
                location.close(); currentBooking = active
            } else if (active != null && purpose == TrackingPurpose.ACTIVE_RIDE && !ridePaused &&
                repository.auth.state.value.revision == rideRevision) {
                // Reuse existing authorized UI reads; do not add a second foreground ride polling loop.
                verifiedUntil = clock.elapsedNanos() + 15_000_000_000L
                location.reconcileRide(profile.driverId, active.bookingId, true)
            }
            return
        }
        if (pendingRideBooking != null && (profile?.approvalStatus != Approval.APPROVED || active == null || active.bookingId != pendingRideBooking)) {
            stop(ShiftStatus.ACTIVE_RIDE)
        }
        if (purpose == TrackingPurpose.ACTIVE_RIDE && state.value.active) {
            if (profile?.approvalStatus != Approval.APPROVED || active == null || active.driverId != rideDriver || active.bookingId != rideBooking) stop(ShiftStatus.ACTIVE_RIDE)
            else location.reconcileRide(profile.driverId, active.bookingId, true)
        }
    }
    /** Only a live in-memory start ticket permits collection, including null-intent/process recreation. */
    fun activate(): Boolean {
        if (closed || state.value.status != ShiftStatus.STARTING || serviceStarted) return false
        if (clock.elapsedNanos() >= startingUntil) { stop(ShiftStatus.SERVICE_INTERRUPTED); return false }
        if (!visible || !granted || approximate || environment() != null) { stop(ShiftStatus.SERVICE_INTERRUPTED); return false }
        startup?.cancel(); serviceStarted = true
        if (requestedPurpose == TrackingPurpose.ACTIVE_RIDE) {
            mutable.value = ShiftState(ShiftStatus.RUNNING)
            location.activateRide(requireNotNull(rideDriver), requireNotNull(rideBooking), ::rideAllowed)
            serviceJob = scope.launch {
                location.rideState.collect { if (!it.active) stop(ShiftStatus.SERVICE_INTERRUPTED,
                    "Zdieľanie bolo prerušené. Overte GPS, oprávnenie, pripojenie a aktuálnu jazdu; potom ho zapnite znovu.") }
            }
            return true
        }
        serviceJob = scope.launch(start = CoroutineStart.LAZY) {
            launch {
                location.state.collect { value ->
                    if (value.status in setOf(LocationStatus.DENIED, LocationStatus.REJECTED))
                        stop(ShiftStatus.SERVICE_INTERRUPTED, "Zdieľanie polohy bolo prerušené.")
                    else if (value.status == LocationStatus.NETWORK) {
                        verifiedUntil = 0; mutable.value = ShiftState(ShiftStatus.NETWORK, "Serverový stav nie je overený."); configure()
                    }
                }
            }
            launch {
                while (isActive) {
                    delay(1000)
                    if (environment() in setOf(LocationStatus.DENIED, LocationStatus.DISABLED, LocationStatus.UNAVAILABLE, LocationStatus.INACCURATE)) {
                        stop(ShiftStatus.SERVICE_INTERRUPTED, "Poloha zariadenia nie je dostupná."); return@launch
                    }
                    if (continuousShift && currentBooking != null && customerSharing && requestedPurpose == TrackingPurpose.ACTIVE_RIDE &&
                        !location.rideState.value.active) {
                        stop(ShiftStatus.SERVICE_INTERRUPTED, "Zdieľanie jazdy bolo prerušené. Overte GPS a aktuálnu jazdu; službu spustite vedome znovu."); return@launch
                    }
                    if (clock.elapsedNanos() >= verifiedUntil) {
                        mutable.value = ShiftState(ShiftStatus.NETWORK, "Čaká sa na nové serverové overenie."); configure()
                    }
                }
            }
            var failures = 0
            while (isActive) {
                if (continuousShift && visible && purpose == TrackingPurpose.ACTIVE_RIDE &&
                    clock.elapsedNanos() + 5_000_000_000L < verifiedUntil) {
                    delay(revalidationMillis); continue
                }
                try {
                    trace?.invoke("event=PREFLIGHT_START atNs=${clock.elapsedNanos()}")
                    withTimeout(8_000) {
                        repository.auth.verifyIdentity(repository.epoch)
                        repository.checkSession()
                        val p = repository.profile()
                        val active = p?.let { repository.active(it.driverId) }
                        val v = if (active == null) repository.vehicle() else null
                        val assignments = if (active == null) repository.vehicles() else emptyList()
                        if (active != null && !continuousShift) { stop(ShiftStatus.ACTIVE_RIDE); return@withTimeout }
                        if (p?.approvalStatus != Approval.APPROVED || !p.online || (active == null && (v?.approvalStatus != Approval.APPROVED || !v.active ||
                            assignments.none { it.endedAt == null && it.vehicle.vehicleId == v.vehicleId })) || commands.hasPending(repository)) {
                            stop(ShiftStatus.SERVICE_INTERRUPTED, "Server nepotvrdil podmienky služby alebo čaká pôvodný príkaz."); return@withTimeout
                        }
                        repository.checkSession()
                        verifiedDriver = p.driverId; verifiedUntil = clock.elapsedNanos() + 15_000_000_000L
                        trace?.invoke("event=PREFLIGHT_OK atNs=${clock.elapsedNanos()}")
                        rideRevision = repository.auth.state.value.revision
                        currentBooking = active
                        mutable.value = ShiftState(ShiftStatus.RUNNING,
                            "Poloha počas jazdy sa nezdieľa podľa vášho nastavenia.".takeIf { active != null && !customerSharing })
                        if (active != null) {
                            if (customerSharing) {
                                if (location.purpose != TrackingPurpose.ACTIVE_RIDE || rideBooking != active.bookingId || ridePaused) {
                                    location.close(); rideDriver = p.driverId; rideBooking = active.bookingId; ridePaused = false
                                    requestedPurpose = TrackingPurpose.ACTIVE_RIDE
                                    location.activateRide(p.driverId, active.bookingId, ::uploadAllowed)
                                } else location.reconcileRide(p.driverId, active.bookingId, true)
                            } else location.close()
                        } else {
                            if (location.purpose == TrackingPurpose.ACTIVE_RIDE || requestedPurpose == TrackingPurpose.ACTIVE_RIDE) location.close()
                            requestedPurpose = TrackingPurpose.DISPATCH; rideDriver = null; rideBooking = null
                            configure(); location.consent(true)
                        }
                        failures = 0
                    }
                } catch (_: TimeoutCancellationException) {
                    trace?.invoke("event=PREFLIGHT_ERROR atNs=${clock.elapsedNanos()} reason=TIMEOUT")
                    failures++; unavailable()
                } catch (error: AuthException) {
                    trace?.invoke("event=PREFLIGHT_ERROR atNs=${clock.elapsedNanos()} reason=${error.failure}")
                    if (error.failure !in setOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.RATE_LIMITED)) {
                        stop(ShiftStatus.SESSION_INVALID, "Server nepotvrdil oprávnenie služby."); return@launch
                    }
                    failures++; unavailable()
                }
                delay(if (failures == 0) revalidationMillis else minOf(60_000L, 5_000L * (1L shl failures.coerceAtMost(4))))
            }
        }
        serviceJob?.start()
        return true
    }
    private fun unavailable() {
        verifiedUntil = 0
        mutable.value = ShiftState(ShiftStatus.NETWORK, "Sieť nedostupná; GPS upload je pozastavený.")
        if (continuousShift && purpose == TrackingPurpose.ACTIVE_RIDE) { ridePaused = true; location.pauseRide() } else configure()
    }
    fun stop(status: ShiftStatus = ShiftStatus.STOPPED, reason: String? = null) {
        activationGeneration++
        continuousShift = false; customerSharing = false; currentBooking = null
        startup?.cancel(); startup = null
        serviceJob?.cancel(); serviceJob = null; serviceStarted = false
        verifiedDriver = null; verifiedUntil = 0
        location.close() // Includes in-flight cancellation and receipt/consent erasure; no fallback restart.
        rideDriver = null; rideBooking = null; ridePaused = false; requestedPurpose = TrackingPurpose.DISPATCH
        mutable.value = ShiftState(status, reason)
        onStop()
    }
    fun close() { stop(ShiftStatus.SESSION_INVALID); closed = true; sessionJob.cancel() }
}
