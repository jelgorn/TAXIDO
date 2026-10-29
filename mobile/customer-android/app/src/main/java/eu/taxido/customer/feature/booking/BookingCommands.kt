package eu.taxido.customer.feature.booking

import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.model.Role
import eu.taxido.customer.core.network.*
import eu.taxido.customer.feature.profile.CustomerProfile
import eu.taxido.customer.feature.quote.QuoteView
import eu.taxido.customer.feature.route.RouteDraft
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex

data class BookingResult(val pending: PendingBooking? = null, val booking: BookingView? = null, val failure: Failure? = null, val code: String? = null)

/** One process-wide command owner; never queues a second business POST. */
class BookingCommands(private val auth: AuthRepository, private val store: PendingBookingStore, private val now: () -> Instant = Instant::now) {
    private val lock = Mutex()
    fun owner(epoch: Long): UUID {
        val session = auth.state.value
        if (session.epoch != epoch || session.status != SessionStatus.AUTHENTICATED) throw AuthException(Failure.STALE)
        if (session.identity == null || Role.CUSTOMER !in session.identity.roles) throw AuthException(Failure.FORBIDDEN)
        return session.identity.accountId
    }
    private suspend fun <T> locked(block: suspend () -> T): T {
        if (!lock.tryLock()) throw AuthException(Failure.CONFLICT)
        return try { block() } finally { lock.unlock() }
    }
    private suspend fun response(request: BookingRequest, epoch: Long): String {
        val account = owner(epoch)
        val body = auth.booking(request, epoch)
        val verified = auth.state.first { it.epoch != epoch || it.status != SessionStatus.REFRESHING }
        if (verified.epoch != epoch || owner(epoch) != account) throw AuthException(Failure.STALE)
        return body
    }
    suspend fun detail(id: UUID, epoch: Long): BookingView = BookingJson.view(response(BookingRequest.Detail(id), epoch)).also {
        if (it.id != id) throw AuthException(Failure.PROTOCOL)
    }
    suspend fun page(scope: BookingScope, cursor: String?, epoch: Long) = BookingJson.page(response(BookingRequest.List(scope, cursor), epoch))

    suspend fun assignment(booking: BookingView, epoch: Long): BookingAssignment {
        if (!booking.status.assigned()) throw AuthException(Failure.BAD_REQUEST)
        return BookingJson.assignment(response(BookingRequest.Assignment(booking.id), epoch)).also {
            if (it.bookingId != booking.id || it.status != booking.status) throw AuthException(Failure.PROTOCOL)
        }
    }
    /** Exactly one explicit mutation. Every ambiguous outcome is reconciled by GET, never retried. */
    suspend fun cancel(id: UUID, epoch: Long): BookingResult = locked {
        owner(epoch)
        var failure: AuthException? = null
        try {
            val receipt = BookingJson.view(response(BookingRequest.Cancel(id), epoch))
            if (receipt.id != id || receipt.status != BookingStatus.CANCELLED) throw AuthException(Failure.PROTOCOL)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: AuthException) { failure = error }
        try { BookingResult(booking = detail(id, epoch), failure = failure?.failure, code = failure?.code) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: AuthException) { owner(epoch); BookingResult(failure = error.failure, code = error.code) }
    }

    suspend fun restore(epoch: Long): BookingResult = locked {
        val account = owner(epoch)
        val pending = store.load(account) ?: return@locked BookingResult()
        reconcile(pending, epoch)
    }
    suspend fun create(quote: QuoteView, draft: RouteDraft, profile: CustomerProfile, epoch: Long): BookingResult = locked {
        val account = owner(epoch)
        if (quote.owner != account || profile.accountId != account || !profile.formValid() || draft.error() != null ||
            draft.quoteReference != quote.quoteId || draft.vehicleCategory != quote.category || quote.expired(now())) throw AuthException(Failure.BAD_REQUEST, "QUOTE_EXPIRED")
        if (store.load(account) != null) throw AuthException(Failure.CONFLICT)
        // UUID.randomUUID uses the platform cryptographic random generator. Persist before any network call.
        val intent = PendingBooking(account, quote.quoteId, UUID.randomUUID().toString(), now())
        store.save(intent)
        owner(epoch)
        send(intent, epoch, firstAttempt = true, profile = profile)
    }
    suspend fun replay(epoch: Long): BookingResult = locked {
        val account = owner(epoch)
        val intent = store.load(account) ?: throw AuthException(Failure.STALE)
        // Read-only first, including for explicit replay. A found booking must never be posted again.
        val found = reconcile(intent, epoch)
        if (found.pending == null || intent.bookingId != null) found else send(intent, epoch, firstAttempt = false)
    }
    private suspend fun send(intent: PendingBooking, epoch: Long, firstAttempt: Boolean, profile: CustomerProfile? = null): BookingResult {
        try {
            val receipt = BookingJson.view(response(BookingRequest.Create(intent.quoteId, intent.key), epoch))
            requireMatch(receipt, intent)
            if (receipt.status != BookingStatus.SEARCHING || profile != null && receipt.customerId != profile.customerId) throw AuthException(Failure.PROTOCOL)
            val received = intent.copy(bookingId = receipt.id, status = BookingCommandStatus.RECEIVED)
            store.save(received)
            return reconcile(received, epoch)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: AuthException) {
            if (owner(epoch) != intent.accountId) throw AuthException(Failure.STALE)
            // Only an unambiguous FIRST server rejection can resolve the unsent/denied intent.
            if (firstAttempt && (error.failure in setOf(Failure.BAD_REQUEST, Failure.FORBIDDEN, Failure.NOT_FOUND, Failure.UNPROCESSABLE, Failure.RATE_LIMITED) ||
                error.failure == Failure.CONFLICT && error.code in setOf("QUOTE_ALREADY_USED", "QUOTE_EXPIRED"))) {
                store.clear(intent.accountId)
                return BookingResult(failure = error.failure, code = error.code)
            }
            return reconcile(store.load(intent.accountId) ?: intent, epoch).let {
                if (it.pending != null) it.copy(failure = error.failure, code = error.code) else it
            }
        }
    }
    private fun requireMatch(booking: BookingView, intent: PendingBooking) {
        if (booking.quoteId != intent.quoteId || intent.bookingId != null && intent.bookingId != booking.id) throw AuthException(Failure.PROTOCOL)
    }
    private suspend fun reconcile(intent: PendingBooking, epoch: Long): BookingResult {
        try {
            if (owner(epoch) != intent.accountId) throw AuthException(Failure.STALE)
            val id = intent.bookingId ?: run {
                val candidates = mutableSetOf<UUID>()
                for (scope in BookingScope.entries) {
                    var cursor: String? = null
                    val cursors = mutableSetOf<String>()
                    // Bounded foreground read. Incomplete discovery never proves absence.
                    for (pageIndex in 0 until 10) {
                        val page = page(scope, cursor, epoch)
                        page.items.filter { it.quoteId == intent.quoteId }.forEach { candidates += it.id }
                        cursor = page.nextCursor ?: break
                        if (!cursors.add(cursor)) throw AuthException(Failure.PROTOCOL)
                    }
                }
                if (candidates.size != 1) return BookingResult(pending = intent)
                candidates.single()
            }
            val booking = detail(id, epoch); requireMatch(booking, intent)
            if (owner(epoch) != intent.accountId) throw AuthException(Failure.STALE)
            store.clear(intent.accountId)
            return BookingResult(booking = booking)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: AuthException) {
            if (auth.state.value.epoch != epoch || auth.state.value.status != SessionStatus.AUTHENTICATED) throw error
            return BookingResult(pending = intent, failure = error.failure, code = error.code)
        }
    }
}

private fun CustomerProfile.formValid() = eu.taxido.customer.feature.profile.ProfileForm(firstName, lastName, phoneNumber, preferredLanguage).valid()
