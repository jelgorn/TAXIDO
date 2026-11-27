package eu.taxido.customer.core.network

import java.util.UUID

enum class BookingScope { ACTIVE, HISTORY }

/** No caller-provided URL, method or headers. Only Create can carry one idempotency key. */
sealed interface BookingRequest {
    val method: String get() = if (this is Create || this is Cancel || this is Rate) "POST" else "GET"
    data class Create(val quoteId: UUID, val key: String) : BookingRequest {
        init { require(key.matches(Regex("[A-Za-z0-9_-]{16,128}"))) }
        override fun toString() = "CreateBooking[redacted]"
    }
    data class Cancel(val id: UUID) : BookingRequest
    data class Rate(val id: UUID, val stars: Int) : BookingRequest {
        init { require(stars in 1..5) }
    }
    data class Assignment(val id: UUID) : BookingRequest
    data class Detail(val id: UUID) : BookingRequest
    data class DriverLocation(val id: UUID) : BookingRequest
    data class List(val scope: BookingScope, val cursor: String? = null) : BookingRequest {
        init { require(cursor == null || cursor.length in 1..512 && cursor.all { it in '!'..'~' }) }
        override fun toString() = "BookingList[redacted]"
    }
}
