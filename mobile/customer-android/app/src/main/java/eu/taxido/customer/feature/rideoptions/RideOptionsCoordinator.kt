package eu.taxido.customer.feature.rideoptions

import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.feature.quote.QuoteView
import eu.taxido.customer.feature.quote.quoteMessage
import eu.taxido.customer.feature.route.VehicleCategory
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Obtains the authoritative quote for ONE category of the current route (production: existing authorized POST /api/v1/quotes). */
fun interface OfferSource { suspend fun obtain(category: VehicleCategory): QuoteView }

/**
 * Drives [RideOfferModel] with coroutines for a single confirmed A->B route. It owns no UI or HTTP: the (future) route
 * ViewModel hands it a scope, the public [RideOptionsClient] and an [OfferSource] and renders [state].
 *
 * Guarantees: at most one estimate request and one quote request in flight (duplicates are dropped, never queued);
 * a route change or category change cancels the matching request and late results are discarded by revision;
 * nothing retries or refreshes on its own.
 */
class RideOptionsCoordinator(private val scope: CoroutineScope, private val client: RideOptionsClient,
    private val offers: OfferSource? = null, private val now: () -> Instant = { Instant.now() }) {
    private val mutable = MutableStateFlow(RideOfferModel())
    val state: StateFlow<RideOfferModel> = mutable.asStateFlow()

    private var request: RideOptionsRequest? = null
    private var requestBody: String? = null
    private var estimateJob: Job? = null
    private var offerJob: Job? = null

    /** Sets the confirmed route (null = no complete route). An unchanged route is a no-op; a changed one voids estimates and quote. */
    fun routeChanged(route: RideOptionsRequest?) {
        val body = route?.let { runCatching { it.json() }.getOrNull() }
        if (body != null && body == requestBody) return
        estimateJob?.cancel(); offerJob?.cancel(); estimateJob = null; offerJob = null
        request = if (body == null) null else route
        requestBody = body
        val revision = mutable.value.routeRevision + 1
        mutable.update { it.routeChanged(revision) }
        if (request != null) loadEstimates()
        else if (route != null) mutable.update { it.estimateRequested(revision).estimateFailed(revision, RideOptionsFailure.REJECTED) }
    }

    /** User-initiated price refresh (also after expiry). Ignored while a refresh is already running. */
    fun refresh() {
        if (request == null) return
        // An expired offer would otherwise outrank the refreshed estimates forever; a still-valid one is kept.
        if (mutable.value.offer?.expired(now()) == true) dropOffer()
        loadEstimates()
    }

    private fun loadEstimates() {
        if (estimateJob?.isActive == true) return
        val route = request ?: return
        val revision = mutable.value.routeRevision
        mutable.update { it.estimateRequested(revision) }
        estimateJob = scope.launch {
            val result = try { client.estimate(route) } catch (cancelled: CancellationException) { throw cancelled }
            mutable.update {
                when (result) {
                    is RideOptionsResult.Loaded -> it.estimateLoaded(revision, result.snapshot)
                    is RideOptionsResult.Failed -> it.estimateFailed(revision, result.failure)
                }
            }
        }
    }

    fun select(category: VehicleCategory) {
        val before = mutable.value
        mutable.update { it.select(category, now()) }
        if (mutable.value.selected != before.selected) { offerJob?.cancel(); offerJob = null }
    }

    /** Requests the binding quote for the selected category. Ignored if one is already running. */
    fun requestOffer() {
        if (offerJob?.isActive == true) return
        val source = offers ?: return
        val model = mutable.value
        val category = model.selected ?: return
        val revision = model.routeRevision
        mutable.update { it.offerRequested(category, now()) }
        if (mutable.value.offerPhase != OfferPhase.REQUESTING) return
        offerJob = scope.launch {
            val outcome = try { source.obtain(category).toAuthoritativeOffer() } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: AuthException) { error.quoteMessage() } catch (_: Exception) { GENERIC_FAILURE }
            mutable.update {
                if (outcome is AuthoritativeOffer) it.offerLoaded(revision, outcome, now()) else it.offerFailed(revision, category, outcome as String)
            }
        }
    }

    /** The route ViewModel obtained the binding quote itself; keep the offer lifecycle (price change, expiry) in this single model. */
    fun recordOffer(quote: QuoteView) { val offer = quote.toAuthoritativeOffer(); mutable.update { it.offerAcquired(it.routeRevision, offer, now()) } }
    fun dropOffer() = mutable.update { it.offerDropped() }

    fun confirmPriceChange() = mutable.update { it.confirmPriceChange() }
    fun declinePriceChange() = mutable.update { it.declinePriceChange() }

    /** Maps the panel's single contextual action onto the coordinator. */
    fun perform(action: VehicleAction) {
        when (action) {
            VehicleAction.RETRY, VehicleAction.REFRESH_PRICE -> refresh()
            VehicleAction.REQUEST_OFFER -> requestOffer()
            VehicleAction.CONFIRM_PRICE_CHANGE -> confirmPriceChange()
            VehicleAction.EDIT_ROUTE, VehicleAction.CONTINUE, VehicleAction.NONE -> Unit // owned by navigation
        }
    }

    fun cancelAll() { estimateJob?.cancel(); offerJob?.cancel(); estimateJob = null; offerJob = null }

    private companion object { const val GENERIC_FAILURE = "Záväznú cenu sa nepodarilo získať." }
}