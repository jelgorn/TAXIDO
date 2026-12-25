package eu.taxido.customer.feature.booking

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.*
import eu.taxido.customer.feature.profile.ProfileState
import eu.taxido.customer.feature.route.RouteState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BookingState(val pending: PendingBooking? = null, val booking: BookingView? = null,
    val busy: Boolean = false, val ready: Boolean = false, val failure: Failure? = null, val code: String? = null, val epoch: Long = -1, val payment: PaymentIntent? = null, val cardAvailable: Boolean = false,
    /** True only while a create/replay command is in flight; a background restore is not a payment. */
    val committing: Boolean = false) {
    /** The route screen hands over to the checkout only for a real, current-session payment/booking command. */
    fun paymentInProgress(sessionEpoch: Long) = epoch == sessionEpoch && booking == null &&
        (pending != null || ready && busy && committing || !ready && failure != null)
    override fun toString() = "BookingState[redacted]"
}

class BookingViewModel(private val auth: AuthRepository, private val commands: BookingCommands, private val io: CoroutineDispatcher = Dispatchers.IO) : ViewModel() {
    private val mutable = MutableStateFlow(BookingState())
    val state = mutable.asStateFlow()
    private var generation = 0L
    private var job: Job? = null
    private var recoveryRequested = false
    private var retry: Job? = null
    private var attempts = 0

    /** A check of the original order that failed for a passing reason repeats itself, a bounded number of times. */
    private fun retryLater(failure: Failure?, retryAfterMillis: Long = 0) {
        if (failure?.transient != true) { attempts = 0; return }
        if (attempts >= 6) return
        val wait = retryDelay(attempts++, retryAfterMillis)
        retry = viewModelScope.launch { delay(wait); restore() }
    }
    init {
        viewModelScope.launch {
            auth.state.collect { session ->
                if (session.epoch == mutable.value.epoch && session.status.keepsOwner) return@collect
                if (session.epoch != mutable.value.epoch || session.status != SessionStatus.AUTHENTICATED) {
                    generation++; job?.cancel(); retry?.cancel()
                    recoveryRequested = false
                    mutable.value = BookingState(epoch = session.epoch)
                }
                if (session.status == SessionStatus.AUTHENTICATED) {
                    attempts = 0
                    if (mutable.value.busy) recoveryRequested = true else restore()
                }
            }
        }
    }
    private fun run(commits: Boolean = false, block: suspend (Long) -> BookingResult) {
        val current = mutable.value
        if (current.busy || auth.state.value.status != SessionStatus.AUTHENTICATED || current.epoch != auth.state.value.epoch) return
        val ticket = ++generation; val epoch = current.epoch
        retry?.cancel()
        // The checkout reads a pending payment every few seconds: its last error stays until that read has a result.
        val background = !commits && current.pending != null
        mutable.value = current.copy(busy = true, committing = commits,
            failure = current.failure.takeIf { background }, code = current.code.takeIf { background })
        job = viewModelScope.launch {
            try {
                val result = withContext(io) { withTimeout(60_000) { block(epoch) } }
                if (ticket == generation && auth.state.value.epoch == epoch) {
                    // An outage does not erase what the server last confirmed about this payment.
                    val known = current.payment.takeIf { result.failure?.transient == true && it != null && it.id == result.pending?.intentId }
                    mutable.value = BookingState(result.pending, result.booking, ready = true, failure = result.failure,
                        code = result.code, epoch = epoch, payment = result.payment ?: known, cardAvailable = result.cardAvailable)
                    if (!commits) retryLater(result.failure)
                }
            } catch (_: TimeoutCancellationException) {
                if (ticket == generation) {
                    mutable.value = current.copy(busy = false, ready = false, failure = Failure.NETWORK)
                    if (!commits) retryLater(Failure.NETWORK)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: AuthException) {
                if (ticket == generation && auth.state.value.epoch == epoch) {
                    mutable.value = current.copy(busy = false, ready = false, failure = error.failure, code = error.code)
                    if (!commits) retryLater(error.failure, error.retryAfterMillis)
                }
            } finally {
                if (ticket == generation && recoveryRequested) {
                    recoveryRequested = false
                    restore()
                }
            }
        }
    }
    fun restore() {
        val known = mutable.value.booking
        run { epoch ->
            val result = commands.restore(epoch)
            if (result.pending == null && result.booking == null && known != null) BookingResult(booking = commands.detail(known.id, epoch)) else result
        }
    }
    fun create(route: RouteState, profile: ProfileState) {
        val current = mutable.value
        val quote = route.quote ?: return
        if (!current.ready || !current.cardAvailable || current.pending != null || current.booking != null || route.epoch != current.epoch || route.expired ||
            profile.epoch != current.epoch || !profile.loaded || profile.busy || profile.profile == null) return
        run(commits = true) { commands.create(quote, route.draft, profile.profile, it) }
    }
    fun replay() = run(commits = true) { commands.replay(it) }
    fun prepare() {
        val current = mutable.value
        if (current.pending != null || current.busy && current.booking == null) return
        // Invalidate an in-flight read of the previous confirmed ride before preparing another quote.
        generation++; job?.cancel(); retry?.cancel()
        recoveryRequested = false
        attempts = 0
        mutable.value = BookingState(epoch = current.epoch)
        restore()
    }
}
