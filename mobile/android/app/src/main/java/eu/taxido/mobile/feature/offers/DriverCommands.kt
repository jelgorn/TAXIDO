package eu.taxido.mobile.feature.offers

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.ride.*
import kotlinx.coroutines.sync.Mutex

data class CommandResult(val pending: PendingCommand? = null, val profile: DriverView? = null,
    val accepted: AcceptanceView? = null, val active: ActiveBooking? = null, val declined: OfferView? = null,
    val failure: Failure? = null, val ride: ActiveRide? = null, val completion: CompletionView? = null)

/** The single process-wide DRIVER command lock. Bootstrap/recovery only reads server state. */
class DriverCommands(private val store: PendingCommandStore) {
    private val lock = Mutex()
    fun hasPending(repository: DriverRepository): Boolean {
        repository.checkSession()
        return lock.isLocked || store.load() != null
    }
    private suspend fun locked(block: suspend () -> CommandResult): CommandResult {
        if (!lock.tryLock()) throw AuthException(Failure.CONFLICT)
        return try { block() } finally { lock.unlock() }
    }
    private fun own(repository: DriverRepository): PendingCommand? {
        repository.checkSession()
        return store.load()?.takeIf { it.accountId == repository.identity.accountId }
    }
    suspend fun restore(repository: DriverRepository): CommandResult = locked {
        val pending = own(repository) ?: return@locked CommandResult()
        reconcile(repository, pending)
    }
    suspend fun execute(repository: DriverRepository, intent: PendingCommand, retryOriginal: Boolean = false): CommandResult = locked {
        repository.checkSession()
        require(intent.accountId == repository.identity.accountId)
        if (store.load()?.let { it.accountId != intent.accountId } == true) throw AuthException(Failure.STORAGE)
        // A different account's encrypted intent is never surfaced and does not authorize commands.
        val previous = own(repository)
        if (previous != null && (!retryOriginal || previous != intent)) return@locked CommandResult(pending = previous)
        if (retryOriginal && previous != intent) throw AuthException(Failure.STALE)
        // Mandatory durable preflight; even an exception/cancellation after this point keeps the original intent.
        store.save(intent)
        repository.checkSession()
        val result = try {
            when (intent.operation) {
                DriverOperation.PRESENCE -> CommandResult(profile = repository.presence(intent))
                DriverOperation.ACCEPT -> CommandResult(accepted = repository.accept(intent))
                DriverOperation.DECLINE -> CommandResult(declined = repository.decline(intent))
                DriverOperation.ARRIVE, DriverOperation.START -> {
                    val snapshot = repository.ride(intent.driverId)
                    if (!retryable(intent, snapshot)) throw AuthException(Failure.CONFLICT)
                    CommandResult(ride = repository.rideCommand(intent))
                }
                DriverOperation.COMPLETE -> CommandResult(completion = repository.complete(intent))
            }
        } catch (error: AuthException) {
            repository.checkSession()
            // A first definitive rejection is not an uncertain commit. A prior lost response remains pending.
            if (!retryOriginal && error.failure in setOf(Failure.BAD_REQUEST, Failure.FORBIDDEN, Failure.NOT_FOUND,
                    Failure.CONFLICT, Failure.UNPROCESSABLE, Failure.RATE_LIMITED, Failure.UNAUTHORIZED)) {
                store.clear()
                return@locked CommandResult(failure = error.failure)
            }
            return@locked try { reconcile(repository, intent).let { if (it.pending != null) it.copy(failure = error.failure) else it } }
                catch (read: AuthException) { repository.checkSession(); CommandResult(pending = intent, failure = read.failure) }
        }
        repository.checkSession()
        store.clear()
        result
    }
    private suspend fun reconcile(repository: DriverRepository, intent: PendingCommand): CommandResult {
        return try {
            val profile = repository.profile()
            if (profile == null || profile.driverId != intent.driverId) return CommandResult(pending = intent, failure = Failure.PROTOCOL)
            val result = when (intent.operation) {
                DriverOperation.PRESENCE -> CommandResult(pending = intent.takeUnless { profile.online == intent.online }, profile = profile)
                DriverOperation.DECLINE -> {
                    val offer = repository.offer(requireNotNull(intent.offerId))
                    requireOffer(offer, intent)
                    if (offer.status == OfferStatus.DECLINED) CommandResult(profile = profile, declined = offer) else CommandResult(pending = intent, profile = profile)
                }
                DriverOperation.ACCEPT -> {
                    val offer = repository.offer(requireNotNull(intent.offerId))
                    requireOffer(offer, intent)
                    val active = repository.active(intent.driverId)
                    if (offer.status == OfferStatus.ACCEPTED && offer.respondedAt != null && active != null && active.bookingId == intent.bookingId &&
                        active.driverId == intent.driverId && active.vehicleId == intent.vehicleId) {
                        CommandResult(profile = profile, active = active, accepted = AcceptanceView(active.bookingId, offer.offerId,
                            "ASSIGNED", active.driverId, active.vehicleId, offer.respondedAt))
                    } else CommandResult(pending = intent, profile = profile, active = active)
                }
                DriverOperation.ARRIVE, DriverOperation.START, DriverOperation.COMPLETE -> {
                    val ride = repository.ride(intent.driverId)
                    val same = ride?.bookingId == intent.bookingId && ride?.vehicleId == intent.vehicleId && ride?.driverId == intent.driverId
                    val reached = same && when (intent.operation) {
                        DriverOperation.ARRIVE -> ride.status in setOf(RideStatus.ARRIVED, RideStatus.IN_PROGRESS)
                        DriverOperation.START -> ride.status == RideStatus.IN_PROGRESS
                        else -> false // Neither active 404 nor a new B proves COMPLETE A.
                    }
                    CommandResult(pending = intent.takeUnless { reached }, profile = profile, ride = ride)
                }
            }
            repository.checkSession()
            if (result.pending == null) store.clear()
            result
        } catch (error: AuthException) { repository.checkSession(); CommandResult(pending = intent, failure = error.failure) }
    }
    private fun requireOffer(offer: OfferView, intent: PendingCommand) {
        if (offer.bookingId != intent.bookingId || offer.vehicleId != intent.vehicleId) throw AuthException(Failure.PROTOCOL)
    }
    private fun retryable(intent: PendingCommand, ride: ActiveRide?): Boolean =
        ride != null && ride.bookingId == intent.bookingId && ride.driverId == intent.driverId && ride.vehicleId == intent.vehicleId &&
            when (intent.operation) {
                DriverOperation.ARRIVE -> ride.status == RideStatus.ASSIGNED || ride.status == RideStatus.ARRIVED
                DriverOperation.START -> ride.status == RideStatus.ARRIVED || ride.status == RideStatus.IN_PROGRESS
                else -> false
            }
}
