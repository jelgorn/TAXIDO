package eu.taxido.customer.core.network

import java.util.UUID

enum class BookingScope { ACTIVE, HISTORY }

/** No caller-provided URL, method or headers. Only Create can carry one idempotency key. */
sealed interface BookingRequest {
    val method: String get() = if (this is Cancel || this is Rate) "POST" else "GET"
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
