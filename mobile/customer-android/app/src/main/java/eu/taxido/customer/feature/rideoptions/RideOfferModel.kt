package eu.taxido.customer.feature.rideoptions

import eu.taxido.customer.feature.quote.QuoteView
import eu.taxido.customer.feature.route.VehicleCategory
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/** Authoritative, bookable server offer for exactly one category (from the existing authorized POST /api/v1/quotes). */
class AuthoritativeOffer(val quoteId: UUID, val category: VehicleCategory, val grossTotal: BigDecimal, val expiresAt: Instant) {
    fun expired(now: Instant): Boolean = !now.isBefore(expiresAt)
    override fun toString() = "AuthoritativeOffer[redacted]"
}

fun QuoteView.toAuthoritativeOffer() = AuthoritativeOffer(quoteId, category, grossTotal, expiresAt)

/** The binding price differs from the estimate the user saw; the user must confirm it before checkout. */
class PriceChange(val category: VehicleCategory, val estimated: BigDecimal, val authoritative: BigDecimal) {
    val increased: Boolean get() = authoritative > estimated
    override fun toString() = "PriceChange[redacted]"
}

enum class EstimatePhase { IDLE, LOADING, READY, FAILED }
enum class OfferPhase { NONE, REQUESTING, FAILED }

/**
 * Pure, immutable lifecycle of "estimates -> chosen category -> authoritative offer" for ONE route revision.
 * Every transition names the route revision it belongs to, so late results of an older route are ignored.
 * It owns no coroutines, networking or UI; the (future) ViewModel feeds it and renders [presentation].
 */
class RideOfferModel(
    val routeRevision: Long = 0,
    val estimatePhase: EstimatePhase = EstimatePhase.IDLE,
    val snapshot: RideEstimateSnapshot? = null,
    /** True while a price refresh is in flight and an older snapshot is still held. */
    val refreshing: Boolean = false,
    val failure: RideOptionsFailure? = null,
    /** User's category choice. Kept across refreshes and route edits as a preference; effective only if priced. */
    val selected: VehicleCategory? = null,
    val offerPhase: OfferPhase = OfferPhase.NONE,
    val offer: AuthoritativeOffer? = null,
    val priceChange: PriceChange? = null,
    /** Slovak message from the existing quote error mapping when [offerPhase] is FAILED. */
    val offerFailure: String? = null,
) {
    private fun copy(
        routeRevision: Long = this.routeRevision, estimatePhase: EstimatePhase = this.estimatePhase,
        snapshot: RideEstimateSnapshot? = this.snapshot, refreshing: Boolean = this.refreshing,
        failure: RideOptionsFailure? = this.failure, selected: VehicleCategory? = this.selected,
        offerPhase: OfferPhase = this.offerPhase, offer: AuthoritativeOffer? = this.offer,
        priceChange: PriceChange? = this.priceChange, offerFailure: String? = this.offerFailure,
    ) = RideOfferModel(routeRevision, estimatePhase, snapshot, refreshing, failure, selected, offerPhase, offer, priceChange, offerFailure)

    private fun clearedOffer() = copy(offerPhase = OfferPhase.NONE, offer = null, priceChange = null, offerFailure = null)

    /** Any change of the pickup or drop-off point: estimates and the quote of the old route are void. Category preference stays. */
    fun routeChanged(revision: Long): RideOfferModel = RideOfferModel(revision, selected = selected)

    fun estimateRequested(revision: Long): RideOfferModel {
        if (revision != routeRevision) return this
        val held = snapshot != null
        return copy(estimatePhase = if (held) EstimatePhase.READY else EstimatePhase.LOADING, refreshing = held, failure = null)
    }

    fun estimateLoaded(revision: Long, loaded: RideEstimateSnapshot): RideOfferModel {
        if (revision != routeRevision) return this
        val keep = selected?.takeIf { loaded.estimate.option(it).priced }
        val base = copy(estimatePhase = EstimatePhase.READY, snapshot = loaded, refreshing = false, failure = null, selected = keep)
        // A refresh keeps a still-valid offer of the kept category; anything else is void.
        return if (offer != null && offer.category == keep) base else base.clearedOffer()
    }

    fun estimateFailed(revision: Long, reason: RideOptionsFailure): RideOfferModel {
        if (revision != routeRevision) return this
        return copy(estimatePhase = EstimatePhase.FAILED, refreshing = false, failure = reason)
    }

    /** Selects a priced category of a still-valid estimate. Changing category voids an incompatible offer. */
    fun select(category: VehicleCategory, now: Instant): RideOfferModel {
        val held = snapshot ?: return this
        if (held.expired(now) || refreshing || !held.estimate.option(category).priced) return this
        if (category == selected) return this
        val base = copy(selected = category)
        return if (offer != null && offer.category == category) base else base.clearedOffer()
    }

    fun offerRequested(category: VehicleCategory, now: Instant): RideOfferModel {
        val held = snapshot ?: return this
        if (category != selected || held.expired(now) || offerPhase == OfferPhase.REQUESTING) return this
        return clearedOffer().copy(offerPhase = OfferPhase.REQUESTING)
    }

    /** Result of the authorized quote call. Ignored if the route, category or request state moved on meanwhile. */
    fun offerLoaded(revision: Long, loaded: AuthoritativeOffer, now: Instant): RideOfferModel {
        if (revision != routeRevision || loaded.category != selected || offerPhase != OfferPhase.REQUESTING) return this
        if (loaded.expired(now)) return copy(offerPhase = OfferPhase.FAILED, offer = null, priceChange = null, offerFailure = EXPIRED_ON_ARRIVAL)
        val estimated = snapshot?.estimate?.option(loaded.category)?.grossTotal
        val change = if (estimated == null || estimated.compareTo(loaded.grossTotal) != 0)
            PriceChange(loaded.category, estimated ?: BigDecimal.ZERO, loaded.grossTotal) else null
        return copy(offerPhase = OfferPhase.NONE, offer = loaded, priceChange = change, offerFailure = null)
    }

    fun offerFailed(revision: Long, category: VehicleCategory, message: String): RideOfferModel {
        if (revision != routeRevision || category != selected || offerPhase != OfferPhase.REQUESTING) return this
        return copy(offerPhase = OfferPhase.FAILED, offer = null, priceChange = null, offerFailure = message)
    }

    /**
     * Records a binding quote that the route ViewModel obtained through its existing authorized quote flow. The price is compared
     * with the estimate the customer saw (even if that estimate has meanwhile expired); a difference requires an explicit confirmation.
     */
    fun offerAcquired(revision: Long, loaded: AuthoritativeOffer, now: Instant): RideOfferModel {
        if (revision != routeRevision || loaded.expired(now)) return this
        val estimated = snapshot?.estimate?.option(loaded.category)?.takeIf { it.priced }?.grossTotal
        val change = if (estimated != null && estimated.compareTo(loaded.grossTotal) != 0)
            PriceChange(loaded.category, estimated, loaded.grossTotal) else null
        return copy(selected = loaded.category, offerPhase = OfferPhase.NONE, offer = loaded, priceChange = change, offerFailure = null)
    }

    /** The offer is no longer usable (quote removed, expired or declined); the category preference stays. */
    fun offerDropped(): RideOfferModel = clearedOffer()

    /** The user accepts the new binding price. */
    fun confirmPriceChange(): RideOfferModel = if (priceChange == null || offer == null) this else copy(priceChange = null)

    /** The user rejects the new binding price; the offer is dropped, the category stays selected. */
    fun declinePriceChange(): RideOfferModel = if (priceChange == null) this else clearedOffer()

    /** The only value checkout may receive: confirmed, for the selected category, not expired. */
    fun checkoutOffer(now: Instant): AuthoritativeOffer? =
        offer?.takeIf { priceChange == null && it.category == selected && !it.expired(now) }

    /** True when a fresh estimate is needed (nothing held, or the held one has run out). */
    fun needsEstimate(now: Instant): Boolean = snapshot?.expired(now) ?: (estimatePhase != EstimatePhase.LOADING)

    fun presentation(now: Instant): VehicleSelectionUi = buildVehicleSelectionUi(this, now)

    companion object { const val EXPIRED_ON_ARRIVAL = "Cenová ponuka už neplatí. Vyžiadajte novú cenu." }
}
