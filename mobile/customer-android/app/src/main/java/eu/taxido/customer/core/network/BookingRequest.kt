package eu.taxido.customer.core.network

import java.util.UUID

enum class BookingScope { ACTIVE, HISTORY }
enum class RideAction(val path: String) { REPLACEMENT("replacement"), END_REQUEST("end-request"), PROBLEM("problem") }
enum class ProblemCategory(val label: String) { SAFETY("Bezpečnosť"), ROUTE("Trasa"), DRIVER("Vodič"), VEHICLE("Vozidlo"), PAYMENT("Platba"), OTHER("Iné") }

/** No caller-provided URL, method or headers. Only Create can carry one idempotency key. */
sealed interface BookingRequest {
    val method: String get() = if (this is Cancel || this is Rate || this is Command) "POST" else "GET"
    data class Cancel(val id: UUID) : BookingRequest
    /** Customer self-service on an unfinished ride: replacement driver, early end or a problem report. */
    data class Command(val id: UUID, val action: RideAction, val category: ProblemCategory? = null) : BookingRequest {
        init { require((action == RideAction.PROBLEM) == (category != null)) }
    }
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
