package eu.taxido.customer.core.network

import java.util.UUID

sealed interface PaymentIntentRequest {
    val method: String get() = if (this is Create || this is Reconcile) "POST" else "GET"
    data object Methods : PaymentIntentRequest
    data class Create(val intentId: UUID, val quoteId: UUID, val key: String) : PaymentIntentRequest {
        init { require(key.matches(Regex("[A-Za-z0-9_-]{16,128}"))) }
        override fun toString() = "CreatePaymentIntent[redacted]"
    }
    data class Read(val id: UUID) : PaymentIntentRequest
    data class Reconcile(val id: UUID, val key: String) : PaymentIntentRequest {
        init { require(key.matches(Regex("[A-Za-z0-9_-]{16,128}"))) }
        override fun toString() = "ReconcilePaymentIntent[redacted]"
    }
}
