package eu.taxido.customer.feature.route

import eu.taxido.customer.core.network.Failure

/** Derived presentation only. RouteState remains the sole authority for requests and TTL. */
enum class QuotePresentation { NOT_REQUESTED, LOADING, VALID, EXPIRED, REQUEST_UNKNOWN, UNAVAILABLE, PROTOCOL_ERROR, SESSION_CHANGED }

fun RouteState.quotePresentation(): QuotePresentation = when {
    busy -> QuotePresentation.LOADING
    // An older price stays on screen; the order renews it when the customer continues.
    quote != null -> QuotePresentation.VALID
    expired || quoteFailureCode == "QUOTE_EXPIRED" -> QuotePresentation.EXPIRED
    quoteFailure == Failure.NETWORK -> QuotePresentation.REQUEST_UNKNOWN
    quoteFailure == Failure.PROTOCOL -> QuotePresentation.PROTOCOL_ERROR
    quoteFailure in listOf(Failure.STALE, Failure.UNAUTHORIZED) -> QuotePresentation.SESSION_CHANGED
    quoteFailure != null -> QuotePresentation.UNAVAILABLE
    else -> QuotePresentation.NOT_REQUESTED
}

fun RouteState.stepTitle(): String = when (step) {
    1 -> "Kam cestujete?"
    2 -> "Vyberte vozidlo"
    else -> "Zhrnutie jazdy"
}

/** Null means Home. Never requests a quote when moving backwards. */
fun RouteState.previousStep(): Int? = if (step > 1) step - 1 else null
