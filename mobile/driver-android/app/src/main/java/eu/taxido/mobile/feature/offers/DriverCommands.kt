package eu.taxido.mobile.feature.offers

import eu.taxido.mobile.core.auth.authorizes
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.ride.*
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class DecisionOutcome { CONFIRMED_COMMITTED, CONFIRMED_NOT_COMMITTED, UNKNOWN, INCONSISTENT, TERMINAL_WITHOUT_PROOF }

internal sealed interface ActiveRideObservation {
    data object Unknown : ActiveRideObservation
    // A confirmed null is the owned active-booking endpoint's explicit absence result.
    data class Confirmed(val driverId: UUID, val ride: ActiveRide?, val fence: RideObservationFence?) : ActiveRideObservation
}

internal data class CommandResult(val pending: PendingCommand? = null, val profile: DriverView? = null,
    val accepted: AcceptanceView? = null, val active: ActiveBooking? = null, val declined: OfferView? = null,
    val failure: Failure? = null, val rideReceipt: ActiveRide? = null, val completion: CompletionView? = null,
    val decisionOutcome: DecisionOutcome? = null, val aborted: AbortView? = null,
    val activeRideObservation: ActiveRideObservation = ActiveRideObservation.Unknown,
    val recoveredRideCommand: PendingCommand? = null, val terminalBookingId: UUID? = null,
    val arrivalRejection: ArrivalOutcome? = null) {
    val ride get() = rideReceipt ?: (activeRideObservation as? ActiveRideObservation.Confirmed)?.ride
}

/** Serializes Driver command admission and access to the durable intent. */
class DriverCommands(private val storeFor: (UUID) -> PendingCommandStore,
    private val storageContext: CoroutineContext = Dispatchers.IO) {
    constructor(store: PendingCommandStore, storageContext: CoroutineContext = Dispatchers.IO) : this({ store }, storageContext)
    private val operations = Mutex()
    private val lock = Mutex()
    suspend fun hasPending(repository: DriverRepository): Boolean = pendingIfIdle(repository) != false

    suspend fun pendingIfIdle(repository: DriverRepository, found: (PendingCommand) -> Unit = {}): Boolean? = withContext(storageContext) {
        repository.checkSession()
        if (operations.isLocked || !lock.tryLock()) return@withContext null
        try {
            if (operations.isLocked) return@withContext null
            val intent = own(repository)
            repository.checkSession()
            intent?.let(found)
            intent != null
        } finally { lock.unlock() }
    }
    private suspend fun locked(block: suspend () -> CommandResult): CommandResult = withContext(storageContext) {
        if (!operations.tryLock()) {
            CommandDiagnostics.record("commands.mutexBusy")
            throw AuthException(Failure.CONFLICT)
        }
        // An admitted command can wait for an earlier read-only GPS store check.
        try { lock.withLock { block() } } finally { operations.unlock() }
    }
    private fun own(repository: DriverRepository): PendingCommand? {
        repository.checkSession()
        return storeFor(repository.identity.accountId).load()?.takeIf { it.accountId == repository.identity.accountId }
    }
    internal suspend fun restore(repository: DriverRepository,
        beginRideObservation: (() -> RideObservationFence)? = null): CommandResult = withContext(storageContext) {
        operations.withLock {
            lock.withLock {
                val pending = own(repository)
                if (pending == null) CommandResult() else reconcile(repository, pending, beginRideObservation)
            }
        }
    }
    internal suspend fun execute(repository: DriverRepository, intent: PendingCommand, retryOriginal: Boolean = false,
        beginRideObservation: (() -> RideObservationFence)? = null,
        checkAuthority: (() -> Unit)? = null): CommandResult = locked {
        repository.checkSession()
        require(intent.accountId == repository.identity.accountId)
        val store = storeFor(intent.accountId)
        if (store.load()?.let { it.accountId != intent.accountId } == true) throw AuthException(Failure.STORAGE)
        // A different account's encrypted intent is never surfaced and does not authorize commands.
        val previous = own(repository)
        if (previous != null && (!retryOriginal || previous != intent)) {
            if (retryOriginal) CommandDiagnostics.record("execute.previousDiffers")
            return@locked CommandResult(pending = previous, decisionOutcome = previous.outcome(DecisionOutcome.UNKNOWN))
        }
        if (retryOriginal && previous != intent) { CommandDiagnostics.record("execute.noStoredIntent"); throw AuthException(Failure.STALE) }
        if (retryOriginal) CommandDiagnostics.record("execute.retryAdmitted ${intent.operation.name}")
        if (retryOriginal && intent.operation.isOfferDecision)
            return@locked reconcile(repository, intent, beginRideObservation)
        // Mandatory durable preflight; even an exception/cancellation after this point keeps the original intent.
        store.save(intent)
        currentCoroutineContext().ensureActive()
        repository.checkSession()
        try {
            checkAuthority?.invoke()
        } catch (error: AuthException) {
            if (!retryOriginal) store.clear()
            throw error
        }
        val revision = repository.auth.state.value.revision
        val result = try {
            when (intent.operation) {
                DriverOperation.PRESENCE -> CommandResult(profile = repository.presence(intent, checkAuthority))
                DriverOperation.ACCEPT -> CommandResult(accepted = repository.accept(intent, checkAuthority), decisionOutcome = DecisionOutcome.CONFIRMED_COMMITTED)
                DriverOperation.DECLINE -> CommandResult(declined = repository.decline(intent, checkAuthority), decisionOutcome = DecisionOutcome.CONFIRMED_COMMITTED)
                DriverOperation.ARRIVE, DriverOperation.START -> {
                    if (retryOriginal || checkAuthority == null) {
                        val snapshot = repository.ride(intent.driverId)
                        if (!retryable(intent, snapshot)) throw AuthException(Failure.CONFLICT)
                    }
                    checkAuthority?.invoke()
                    CommandResult(rideReceipt = repository.rideCommand(intent, checkAuthority))
                }
                DriverOperation.COMPLETE -> CommandResult(completion = repository.complete(intent, checkAuthority))
                DriverOperation.ABORT -> CommandResult(aborted = repository.abort(intent, checkAuthority))
            }
        } catch (error: AuthException) {
            if (retryOriginal) CommandDiagnostics.record("execute.retryFailed ${error.failure.name}")
            repository.checkSession()
            if (intent.operation == DriverOperation.ARRIVE && error.failure == Failure.CONFLICT) {
                ArrivalOutcome.rejection(error.arrivalRejectionCode)?.let { outcome ->
                    // This rejection is issued only from ASSIGNED under the booking lock.
                    store.clear()
                    return@locked CommandResult(arrivalRejection = outcome)
                }
            }
            // A first definitive rejection is not an uncertain commit. A prior lost response remains pending.
            if (!retryOriginal && (error.failure != Failure.NOT_FOUND || !intent.usesRecoveryProof) &&
                error.failure in setOf(Failure.BAD_REQUEST, Failure.FORBIDDEN, Failure.NOT_FOUND,
                    Failure.CONFLICT, Failure.UNPROCESSABLE, Failure.RATE_LIMITED, Failure.UNAUTHORIZED)) {
                store.clear()
                return@locked CommandResult(failure = error.failure, decisionOutcome = intent.outcome(DecisionOutcome.CONFIRMED_NOT_COMMITTED))
            }
            return@locked try { reconcile(repository, intent, beginRideObservation).let { if (it.pending != null && it.failure == null) it.copy(failure = error.failure) else it } }
                catch (read: AuthException) { repository.checkSession(); CommandResult(pending = intent, failure = read.failure,
                    decisionOutcome = intent.outcome(if (read.failure == Failure.PROTOCOL) DecisionOutcome.INCONSISTENT else DecisionOutcome.UNKNOWN)) }
        }
        if (retryOriginal) CommandDiagnostics.record("execute.retryAnswered")
        repository.checkSession()
        if (intent.operation.isOfferDecision) {
            currentCoroutineContext().ensureActive()
            if (!repository.auth.state.value.authorizes(repository.epoch, revision))
                return@locked CommandResult(pending = intent, failure = Failure.STALE, decisionOutcome = DecisionOutcome.UNKNOWN)
        }
        store.clear()
        result
    }
    private suspend fun reconcile(repository: DriverRepository, intent: PendingCommand,
        beginRideObservation: (() -> RideObservationFence)?): CommandResult {
        val store = storeFor(intent.accountId)
        val revision = repository.auth.state.value.revision
        var observation: ActiveRideObservation = ActiveRideObservation.Unknown
        suspend fun readCurrentRide(driverId: UUID): ActiveRide? {
            val fence = beginRideObservation?.invoke()
            val ride = repository.recoveryRide(driverId)
            if (ride != null && ride.bookingId == intent.bookingId && ride.vehicleId != intent.vehicleId)
                throw AuthException(Failure.PROTOCOL)
            observation = ActiveRideObservation.Confirmed(driverId, ride, fence)
            return ride
        }
        return try {
            val profile = repository.profile()
            if (profile == null || profile.driverId != intent.driverId) return CommandResult(pending = intent, failure = Failure.PROTOCOL,
                decisionOutcome = intent.outcome(DecisionOutcome.INCONSISTENT))
            val result = when (intent.operation) {
                DriverOperation.PRESENCE -> CommandResult(pending = intent.takeUnless { profile.online == intent.online }, profile = profile)
                DriverOperation.ACCEPT, DriverOperation.DECLINE -> {
                    val offer = repository.offer(requireNotNull(intent.offerId))
                    requireOffer(offer, intent)
                    val outcome = offer.outcome(intent.operation)
                    when (outcome) {
                        DecisionOutcome.UNKNOWN -> CommandResult(pending = intent, profile = profile, decisionOutcome = outcome)
                        DecisionOutcome.INCONSISTENT -> CommandResult(pending = intent, profile = profile,
                            failure = Failure.PROTOCOL, decisionOutcome = outcome)
                        DecisionOutcome.CONFIRMED_NOT_COMMITTED -> CommandResult(profile = profile,
                            failure = Failure.CONFLICT, decisionOutcome = outcome)
                        DecisionOutcome.CONFIRMED_COMMITTED -> if (intent.operation == DriverOperation.DECLINE)
                            CommandResult(profile = profile, declined = offer, decisionOutcome = outcome)
                        else {
                            // The immutable ACCEPTED row proves the historical decision, not a current ASSIGNED ride.
                            var readFailure: Failure? = null
                            val active = try { readCurrentRide(intent.driverId)?.summary() }
                            catch (error: AuthException) {
                                if (error.failure !in setOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.RATE_LIMITED, Failure.NOT_FOUND)) throw error
                                readFailure = error.failure
                                null
                            }?.takeIf { it.bookingId == intent.bookingId }
                            CommandResult(profile = profile, active = active,
                                accepted = active?.let {
                                    AcceptanceView(it.bookingId, offer.offerId, "ASSIGNED", it.driverId, it.vehicleId, requireNotNull(offer.respondedAt))
                                }, failure = readFailure, decisionOutcome = outcome)
                        }
                        DecisionOutcome.TERMINAL_WITHOUT_PROOF -> error("Expected an offer outcome")
                    }
                }
                DriverOperation.ARRIVE, DriverOperation.START -> {
                    val ride = try { readCurrentRide(profile.driverId) }
                    catch (error: AuthException) {
                        if (error.failure != Failure.NOT_FOUND) throw error
                        null // The terminal read stands on its own even if the active read gave an opaque 404.
                    }
                    val reached = ride?.bookingId == intent.bookingId && when (intent.operation) {
                        DriverOperation.ARRIVE -> ride?.status in setOf(RideStatus.ARRIVED, RideStatus.IN_PROGRESS)
                        else -> ride?.status == RideStatus.IN_PROGRESS
                    }
                    if (reached) CommandResult(profile = profile, decisionOutcome = DecisionOutcome.CONFIRMED_COMMITTED,
                        recoveredRideCommand = intent)
                    else {
                        val confirmed = repository.terminalArrivalStartConfirmed(intent)
                        if (confirmed == null) CommandResult(pending = intent, profile = profile, decisionOutcome = DecisionOutcome.UNKNOWN)
                        else CommandResult(profile = profile, recoveredRideCommand = intent, terminalBookingId = intent.bookingId,
                            decisionOutcome = if (confirmed) DecisionOutcome.CONFIRMED_COMMITTED else DecisionOutcome.TERMINAL_WITHOUT_PROOF)
                    }
                }
                DriverOperation.COMPLETE -> {
                    val ride = try { readCurrentRide(profile.driverId) }
                    catch (error: AuthException) {
                        if (error.failure != Failure.NOT_FOUND) throw error
                        null // The history read stands on its own even if the active read gave an opaque 404.
                    }
                    val booking = requireNotNull(intent.bookingId)
                    // A missing active ride proves nothing; only this booking's own finished history does.
                    val ended = if (ride?.bookingId == booking) null else repository.finishedRide(booking)
                    when (ended?.status) {
                        "COMPLETED" -> CommandResult(profile = profile, completion = CompletionView(booking, ended.status,
                            ended.arrivedAt ?: throw AuthException(Failure.PROTOCOL),
                            ended.startedAt ?: throw AuthException(Failure.PROTOCOL),
                            ended.endedAt, intent.driverId, requireNotNull(intent.vehicleId), true))
                        // Ended early instead: this command did not commit and never will.
                        "ABORTED" -> CommandResult(profile = profile, terminalBookingId = booking, failure = Failure.CONFLICT)
                        else -> CommandResult(pending = intent, profile = profile)
                    }
                }
                DriverOperation.ABORT -> {
                    val receipt = repository.abortReceipt(intent)
                    if (receipt != null) CommandResult(profile = profile, aborted = receipt)
                    else {
                        val ride = readCurrentRide(profile.driverId)
                        val booking = requireNotNull(intent.bookingId)
                        val superseded = if (ride?.bookingId == booking) {
                            if (ride.vehicleId != intent.vehicleId) throw AuthException(Failure.PROTOCOL)
                            !intent.incident && ride.status == RideStatus.IN_PROGRESS
                        } else repository.endedInHistory(booking) || repository.releasedBy(booking) != null
                        // Our own abort may have committed between the two reads; its receipt then exists.
                        val late = if (superseded) repository.abortReceipt(intent) else null
                        if (late != null) CommandResult(profile = profile, aborted = late)
                        else CommandResult(pending = intent.takeUnless { superseded }, profile = profile,
                            failure = Failure.CONFLICT.takeIf { superseded })
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            repository.checkSession()
            if ((intent.usesRecoveryProof || intent.operation.isOfferDecision) && !repository.auth.state.value.authorizes(repository.epoch, revision))
                throw AuthException(Failure.STALE)
            if (result.pending == null) store.clear()
            result.copy(activeRideObservation = observation)
        } catch (error: AuthException) { repository.checkSession(); CommandResult(pending = intent, failure = error.failure,
            activeRideObservation = if (error.failure == Failure.STALE) ActiveRideObservation.Unknown else observation,
            decisionOutcome = intent.outcome(if (error.failure == Failure.PROTOCOL) DecisionOutcome.INCONSISTENT else DecisionOutcome.UNKNOWN)) }
    }
    private fun requireOffer(offer: OfferView, intent: PendingCommand) {
        if (offer.bookingId != intent.bookingId || offer.vehicleId != intent.vehicleId) throw AuthException(Failure.PROTOCOL)
    }
    private val PendingCommand.usesRecoveryProof get() =
        operation == DriverOperation.ACCEPT || operation == DriverOperation.ARRIVE || operation == DriverOperation.START
    private fun PendingCommand.outcome(value: DecisionOutcome) =
        value.takeIf { usesRecoveryProof || operation == DriverOperation.DECLINE }
    // V12/V13 bind the single exit to this owned offer; V19 makes that exit immutable even for late POSTs.
    private fun OfferView.outcome(operation: DriverOperation): DecisionOutcome {
        if (status == OfferStatus.OFFERED) return if (respondedAt == null && reasonCode == null)
            DecisionOutcome.UNKNOWN else DecisionOutcome.INCONSISTENT
        if (actionable || effectiveStatus != status || unavailabilityReason != null) return DecisionOutcome.INCONSISTENT
        val valid = when (status) {
            OfferStatus.ACCEPTED, OfferStatus.DECLINED -> respondedAt?.let { it >= createdAt && it < expiresAt } == true &&
                reasonCode == if (status == OfferStatus.ACCEPTED) "DRIVER_ACCEPTED" else "DRIVER_DECLINED"
            OfferStatus.EXPIRED -> respondedAt == null && reasonCode == "OFFER_TTL_ELAPSED"
            OfferStatus.REVOKED -> respondedAt == null && reasonCode in setOf("BOOKING_NOT_READY", "CANDIDATE_NOT_ELIGIBLE", "BOOKING_ASSIGNED", "CAPACITY_UNAVAILABLE")
        }
        if (!valid) return DecisionOutcome.INCONSISTENT
        return if (status == OfferStatus.ACCEPTED && operation == DriverOperation.ACCEPT ||
            status == OfferStatus.DECLINED && operation == DriverOperation.DECLINE) DecisionOutcome.CONFIRMED_COMMITTED
        else DecisionOutcome.CONFIRMED_NOT_COMMITTED
    }
    private fun retryable(intent: PendingCommand, ride: ActiveRide?): Boolean =
        ride != null && ride.bookingId == intent.bookingId && ride.driverId == intent.driverId && ride.vehicleId == intent.vehicleId &&
            when (intent.operation) {
                DriverOperation.ARRIVE -> ride.status == RideStatus.ASSIGNED
                DriverOperation.START -> ride.status == RideStatus.ARRIVED
                else -> false
            }
}
