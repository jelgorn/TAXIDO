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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

data class BookingResult(val pending: PendingBooking? = null, val booking: BookingView? = null, val failure: Failure? = null, val code: String? = null, val payment: PaymentIntent? = null, val cardAvailable: Boolean = false)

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
        val verified = auth.state.first { it.epoch != epoch || !it.status.checking }
        if (verified.epoch != epoch || owner(epoch) != account) throw AuthException(Failure.STALE)
        return body
    }
    private suspend fun payment(request: PaymentIntentRequest, epoch: Long): String {
        val account = owner(epoch)
        val body = auth.payment(request, epoch)
        val verified = auth.state.first { it.epoch != epoch || !it.status.checking }
        if (verified.epoch != epoch || owner(epoch) != account) throw AuthException(Failure.STALE)
        return body
    }
    private suspend fun cardAvailable(epoch: Long): Boolean = try {
        val root = Json.parseToJsonElement(payment(PaymentIntentRequest.Methods, epoch)).jsonObject
        require(root.getValue("cash").jsonPrimitive.boolean == false && root.text("provider") == "GOPAY")
        root.getValue("card").jsonPrimitive.also { require(!it.isString) }.boolean
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { owner(epoch); false }
    suspend fun detail(id: UUID, epoch: Long): BookingView = BookingJson.view(response(BookingRequest.Detail(id), epoch)).also {
        if (it.id != id) throw AuthException(Failure.PROTOCOL)
    }
    suspend fun page(scope: BookingScope, cursor: String?, epoch: Long) = BookingJson.page(response(BookingRequest.List(scope, cursor), epoch))

    suspend fun photo(id: UUID, epoch: Long): ByteArray {
        val account = owner(epoch)
        val bytes = auth.bookingDriverImage(id, epoch)
        if (owner(epoch) != account) throw AuthException(Failure.STALE)
        return bytes
    }

    /** A new tap verifies the original ride first. A lost receipt never causes a second POST. */
    suspend fun rate(id: UUID, stars: Int, epoch: Long): BookingResult = locked {
        val current = detail(id, epoch)
        if (current.rating != null) return@locked BookingResult(booking = current)
        if (!current.canRate()) return@locked BookingResult(booking = current, failure = Failure.CONFLICT)
        try {
            val receipt = withTimeoutOrNull(25_000) {
                BookingJson.view(response(BookingRequest.Rate(id, stars), epoch))
            } ?: throw AuthException(Failure.NETWORK)
            if (receipt.id == id && receipt.status == BookingStatus.COMPLETED && receipt.rating == stars &&
                receipt.driver?.id == current.driver?.id) return@locked BookingResult(booking = receipt)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: AuthException) { owner(epoch) }
        val verified = detail(id, epoch)
        BookingResult(booking = verified, failure = Failure.UNAVAILABLE.takeIf { verified.rating == null })
    }

    suspend fun assignment(booking: BookingView, epoch: Long): BookingAssignment {
        if (!booking.status.assigned()) throw AuthException(Failure.BAD_REQUEST)
        return BookingJson.assignment(response(BookingRequest.Assignment(booking.id), epoch)).also {
            if (it.bookingId != booking.id || it.status != booking.status) throw AuthException(Failure.PROTOCOL)
        }
    }
    /** Exactly one explicit mutation. Every ambiguous outcome is reconciled by GET, never retried. */
    suspend fun cancel(id: UUID, epoch: Long): BookingResult = cancel(id, epoch) { it() }

    internal suspend fun cancel(id: UUID, epoch: Long,
        reconcile: suspend (suspend () -> BookingView) -> BookingView): BookingResult = locked {
        owner(epoch)
        var failure: AuthException? = null
        try {
            val receipt = BookingJson.view(response(BookingRequest.Cancel(id), epoch))
            if (receipt.id != id || receipt.status != BookingStatus.CANCELLED) throw AuthException(Failure.PROTOCOL)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: AuthException) { failure = error }
        try { BookingResult(booking = reconcile { detail(id, epoch) }, failure = failure?.failure, code = failure?.code) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: AuthException) { owner(epoch); BookingResult(failure = error.failure, code = error.code) }
    }

    suspend fun restore(epoch: Long): BookingResult = locked {
        val account = owner(epoch)
        val pending = store.load(account) ?: return@locked BookingResult(cardAvailable = cardAvailable(epoch))
        reconcile(pending, epoch)
    }
    suspend fun create(quote: QuoteView, draft: RouteDraft, profile: CustomerProfile, epoch: Long): BookingResult = locked {
        val account = owner(epoch)
        if (quote.owner != account || profile.accountId != account || !profile.formValid() || draft.error() != null ||
            draft.quoteReference != quote.quoteId || draft.vehicleCategory != quote.category || quote.expired(now())) throw AuthException(Failure.BAD_REQUEST, "QUOTE_EXPIRED")
        if (store.load(account) != null) throw AuthException(Failure.CONFLICT)
        if (!cardAvailable(epoch)) throw AuthException(Failure.UNAVAILABLE, "GOPAY_CHECKOUT_DISABLED")
        if (quote.expired(now())) throw AuthException(Failure.BAD_REQUEST, "QUOTE_EXPIRED")
        val intent = PendingBooking(account, quote.quoteId, UUID.randomUUID().toString(), now(),
            intentId = UUID.randomUUID(), customerId = profile.customerId, amount = quote.grossTotal)
        store.save(intent)
        owner(epoch)
        send(intent, epoch, firstAttempt = true, profile = profile)
    }
    suspend fun replay(epoch: Long): BookingResult = locked {
        val account = owner(epoch)
        val intent = store.load(account) ?: throw AuthException(Failure.STALE)
        // Read-only first, including for explicit replay. A found booking must never be posted again.
        val found = reconcile(intent, epoch)
        if (found.pending == null || intent.bookingId != null) found
        else if (intent.intentId != null && found.payment?.status in setOf(PaymentIntentStatus.UNKNOWN, PaymentIntentStatus.AUTHORIZED, PaymentIntentStatus.EXPIRED, PaymentIntentStatus.REJECTED)) {
            try { acceptPayment(payment(PaymentIntentRequest.Reconcile(intent.intentId, intent.key), epoch), intent, epoch) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: AuthException) { reconcile(intent, epoch) }
        } else send(intent, epoch, firstAttempt = false,
            missingIntent = intent.intentId != null && found.failure == Failure.NOT_FOUND && found.code == "INTENT_NOT_FOUND")
    }
    private suspend fun send(intent: PendingBooking, epoch: Long, firstAttempt: Boolean, profile: CustomerProfile? = null, missingIntent: Boolean = false): BookingResult {
        try {
            if (intent.intentId != null) return acceptPayment(payment(PaymentIntentRequest.Create(intent.intentId, intent.quoteId, intent.key), epoch), intent, epoch)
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
            if (firstAttempt && (error.failure in setOf(Failure.BAD_REQUEST, Failure.FORBIDDEN, Failure.UNPROCESSABLE, Failure.RATE_LIMITED) ||
                error.failure == Failure.NOT_FOUND && (intent.intentId == null || error.code in setOf("QUOTE_NOT_FOUND", "CUSTOMER_NOT_FOUND")) ||
                error.failure == Failure.CONFLICT && error.code in setOf("QUOTE_ALREADY_USED", "QUOTE_EXPIRED", "GOPAY_ADMISSION_DENIED", "PAYMENT_RECOVERY_REQUIRED")) ||
                missingIntent && error.failure == Failure.CONFLICT && error.code == "QUOTE_EXPIRED") {
                store.clear(intent.accountId)
                return BookingResult(failure = error.failure, code = error.code)
            }
            return reconcile(store.load(intent.accountId) ?: intent, epoch).let {
                if (it.pending != null) it.copy(failure = error.failure, code = error.code) else it
            }
        }
    }
    private fun requireMatch(booking: BookingView, intent: PendingBooking) {
        if (booking.quoteId != intent.quoteId || intent.bookingId != null && intent.bookingId != booking.id ||
            booking.paymentMethod != (if (intent.intentId == null) "CASH" else "CARD") ||
            intent.customerId != null && booking.customerId != intent.customerId || intent.amount != null && booking.price.gross.compareTo(intent.amount) != 0) throw AuthException(Failure.PROTOCOL)
    }
    private suspend fun acceptPayment(body: String, intent: PendingBooking, epoch: Long): BookingResult {
        val value = PaymentIntentJson.view(body, requireNotNull(intent.intentId), intent.quoteId)
        if (value.amount.compareTo(requireNotNull(intent.amount)) != 0) throw AuthException(Failure.PROTOCOL)
        if (intent.bookingId != null && value.bookingId != intent.bookingId) throw AuthException(Failure.PROTOCOL)
        if (owner(epoch) != intent.accountId) throw AuthException(Failure.STALE)
        if (value.status == PaymentIntentStatus.BOOKING_CREATED) {
            val received = intent.copy(bookingId = requireNotNull(value.bookingId), status = BookingCommandStatus.RECEIVED)
            store.save(received)
            val booking = detail(received.bookingId!!, epoch); requireMatch(booking, received)
            store.clear(intent.accountId)
            return BookingResult(booking = booking, payment = value)
        }
        if (value.checkoutResolved && value.status in setOf(PaymentIntentStatus.REJECTED, PaymentIntentStatus.EXPIRED)) {
            store.clear(intent.accountId)
            return BookingResult(payment = value)
        }
        return BookingResult(pending = intent, payment = value)
    }
    private suspend fun reconcile(intent: PendingBooking, epoch: Long): BookingResult {
        try {
            if (owner(epoch) != intent.accountId) throw AuthException(Failure.STALE)
            if (intent.intentId != null) return acceptPayment(payment(PaymentIntentRequest.Read(intent.intentId), epoch), intent, epoch)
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
