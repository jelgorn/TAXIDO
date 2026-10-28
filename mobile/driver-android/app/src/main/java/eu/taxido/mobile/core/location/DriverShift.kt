package eu.taxido.mobile.core.location

import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.DriverCommands
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class ShiftStatus { STOPPED, STARTING, RUNNING, NETWORK, SERVICE_INTERRUPTED, ACTIVE_RIDE, SESSION_INVALID }
data class ShiftState(val status: ShiftStatus = ShiftStatus.STOPPED, val reason: String? = null) {
    val active get() = status in setOf(ShiftStatus.STARTING, ShiftStatus.RUNNING, ShiftStatus.NETWORK)
}

/** Application/session lifetime, main-thread confined. UI and FGS share this one upload owner. */
class DriverShift(val repository: DriverRepository, source: ForegroundLocationSource, private val clock: LocationClock,
    private val commands: DriverCommands, private val scope: CoroutineScope,
    private val environment: () -> LocationStatus? = { null }, private val revalidationMillis: Long = 10_000) {
    init { require(revalidationMillis in 5_000..10_000) }
    val location = DriverLocationOwner(source, clock, repository, scope, ::uploadAllowed)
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
    private var closed = false
    var onStop: () -> Unit = {}
    private val sessionJob = scope.launch {
        repository.auth.state.collect { session ->
            if (session.epoch != repository.epoch || (session.status != SessionStatus.REFRESHING &&
                    (session.status != SessionStatus.AUTHENTICATED || session.identity != repository.identity))) {
                stop(ShiftStatus.SESSION_INVALID, "Session sa zmenila; prihláste sa znovu.")
            } else if (session.status == SessionStatus.REFRESHING) {
                verifiedUntil = 0
                location.configure(false, null, granted, approximate)
            }
        }
    }

    fun configureUi(value: DriverState, resumed: Boolean, permission: Boolean, approximateOnly: Boolean) {
        ui = value; visible = resumed; granted = permission; approximate = approximateOnly
        if (value.active != null && (state.value.active || location.state.value.consent)) {
            stop(ShiftStatus.ACTIVE_RIDE, "Zber pre nové jazdy sa skončil.")
        } else if (state.value.active) {
            if (!permission) stop(ShiftStatus.SERVICE_INTERRUPTED, "Prístup k polohe bol odobratý.")
        }
        configure()
    }
    private fun uiDriver(): java.util.UUID? {
        val p = ui.profile; val v = ui.vehicle
        return p?.driverId?.takeIf { ui.fresh && !ui.busy && ui.pending == null && ui.active == null &&
            p.approvalStatus == Approval.APPROVED && p.online && v?.approvalStatus == Approval.APPROVED && v.active &&
            ui.assignments.any { it.endedAt == null && it.vehicle.vehicleId == v.vehicleId } }
    }
    private fun configure() {
        if (closed) return
        if (state.value.active) {
            val ready = serviceStarted && clock.elapsedNanos() < verifiedUntil
            location.configure(ready, verifiedDriver.takeIf { ready }, granted, approximate)
        } else location.configure(visible, uiDriver(), granted, approximate)
    }
    // A Doze-delayed watchdog cannot authorize one more sample after its server lease expired.
    private fun uploadAllowed() = granted && if (state.value.active)
        serviceStarted && clock.elapsedNanos() < verifiedUntil else visible && uiDriver() != null
    fun consentUi(enabled: Boolean) {
        if (state.value.active) { if (!enabled) stop(); return }
        if (enabled && ui.active != null) return
        location.consent(enabled); configure()
    }
    /** Called only by the explicit visible Activity action; no persisted start ticket. */
    fun requestStart(resumed: Boolean): Boolean {
        if (closed || state.value.active) return false
        val problem = environment()
        if (!resumed || !visible || !granted || uiDriver() == null || problem != null) {
            location.close()
            mutable.value = ShiftState(ShiftStatus.SERVICE_INTERRUPTED,
                "Štart vyžaduje viditeľnú aplikáciu, ONLINE, overený profil/vozidlo, povolenie a zapnutú polohu.")
            return false
        }
        try { repository.checkSession() } catch (_: AuthException) { stop(ShiftStatus.SESSION_INVALID); return false }
        location.stopConsent() // Handoff cancels the Activity stream before service promotion.
        verifiedDriver = null; verifiedUntil = 0; serviceStarted = false
        mutable.value = ShiftState(ShiftStatus.STARTING)
        startup = scope.launch { delay(4_000); if (!serviceStarted) stop(ShiftStatus.SERVICE_INTERRUPTED, "Služba sa nespustila včas.") }
        return true
    }
    /** Only a live in-memory start ticket permits collection, including null-intent/process recreation. */
    fun activate(): Boolean {
        if (closed || state.value.status != ShiftStatus.STARTING || serviceStarted) return false
        if (!visible || !granted || environment() != null) { stop(ShiftStatus.SERVICE_INTERRUPTED); return false }
        startup?.cancel(); serviceStarted = true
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
                    if (environment() in setOf(LocationStatus.DENIED, LocationStatus.DISABLED, LocationStatus.UNAVAILABLE)) {
                        stop(ShiftStatus.SERVICE_INTERRUPTED, "Poloha zariadenia nie je dostupná."); return@launch
                    }
                    if (clock.elapsedNanos() >= verifiedUntil) {
                        mutable.value = ShiftState(ShiftStatus.NETWORK, "Čaká sa na nové serverové overenie."); configure()
                    }
                }
            }
            var failures = 0
            while (isActive) {
                try {
                    withTimeout(8_000) {
                        repository.auth.verifyIdentity(repository.epoch)
                        repository.checkSession()
                        val p = repository.profile()
                        val v = repository.vehicle()
                        val assignments = repository.vehicles()
                        val active = p?.let { repository.active(it.driverId) }
                        if (active != null) { stop(ShiftStatus.ACTIVE_RIDE, "Aktívna jazda: zber pre dispatch bol ukončený."); return@withTimeout }
                        if (p?.approvalStatus != Approval.APPROVED || !p.online || v?.approvalStatus != Approval.APPROVED || !v.active ||
                            assignments.none { it.endedAt == null && it.vehicle.vehicleId == v.vehicleId } || commands.hasPending(repository)) {
                            stop(ShiftStatus.SERVICE_INTERRUPTED, "Server nepotvrdil podmienky služby alebo čaká pôvodný príkaz."); return@withTimeout
                        }
                        repository.checkSession()
                        verifiedDriver = p.driverId; verifiedUntil = clock.elapsedNanos() + 15_000_000_000L
                        mutable.value = ShiftState(ShiftStatus.RUNNING)
                        configure(); location.consent(true)
                        failures = 0
                    }
                } catch (_: TimeoutCancellationException) {
                    failures++; unavailable()
                } catch (error: AuthException) {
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
        configure()
    }
    fun stop(status: ShiftStatus = ShiftStatus.STOPPED, reason: String? = null) {
        startup?.cancel(); startup = null
        serviceJob?.cancel(); serviceJob = null; serviceStarted = false
        verifiedDriver = null; verifiedUntil = 0
        location.close() // Includes in-flight cancellation and receipt/consent erasure; no fallback restart.
        mutable.value = ShiftState(status, reason)
        onStop()
    }
    fun close() { stop(ShiftStatus.SESSION_INVALID); closed = true; sessionJob.cancel() }
}
