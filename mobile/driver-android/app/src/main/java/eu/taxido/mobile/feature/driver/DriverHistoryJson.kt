package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.network.parseContractObject
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.*

data class DriverHistoryStop(val position: Int, val kind: String, val name: String?, val formattedAddress: String?) {
    override fun toString() = "DriverHistoryStop[redacted]"
}

data class DriverHistoryRide(
    val bookingId: UUID, val status: String, val createdAt: Instant, val arrivedAt: Instant?,
    val startedAt: Instant?, val endedAt: Instant, val vehicleCategory: String, val grossTotal: BigDecimal,
    val currency: String, val paymentMethod: String, val stops: List<DriverHistoryStop>,
)

data class DriverHistoryPage(val items: List<DriverHistoryRide>, val page: Int, val size: Int, val hasMore: Boolean)
data class DriverHistoryVehicle(val description: String, val registrationNumber: String) {
    override fun toString() = "DriverHistoryVehicle[redacted]"
}

data class DriverHistoryPayment(val status: String, val mode: String, val environment: String?, val reconciliation: String?)
data class DriverHistoryDetail(val ride: DriverHistoryRide, val vehicle: DriverHistoryVehicle?, val payment: DriverHistoryPayment)

object DriverHistoryJson {
    private val order = compareByDescending<DriverHistoryRide> { it.endedAt }.thenByDescending { it.bookingId.toString() }
    private val demoStatuses = setOf("UNSETTLED", "DEMO_AUTHORIZED", "DEMO_SUCCEEDED", "DEMO_REJECTED", "UNKNOWN")
    private val goPayStatuses = setOf("UNSETTLED", "AUTHORIZED", "CAPTURED", "VOIDED", "REFUNDED", "RECONCILIATION_REQUIRED")

    fun page(body: String, page: Int, size: Int): DriverHistoryPage = parse(body) { value ->
        require(value.number("page").int == page && value.number("size").int == size)
        val items = value.getValue("items").jsonArray.map { ride(it.jsonObject) }
        val more = value.number("hasMore").boolean
        require(items.size <= size && (!more || page < 10000))
        require(items.distinctBy { it.bookingId }.size == items.size && items.zipWithNext().all { (a,b) -> order.compare(a,b) < 0 })
        DriverHistoryPage(items, page, size, more)
    }

    fun detail(body: String, bookingId: UUID): DriverHistoryDetail = parse(body) { value ->
        val ride = ride(value.getValue("ride").jsonObject)
        require(ride.bookingId == bookingId)
        val vehicle = value.getValue("vehicle").takeUnless { it == JsonNull }?.jsonObject?.let {
            DriverJson.uuid(it.text("vehicleId"))
            VehicleCategory.valueOf(it.text("category"))
            DriverHistoryVehicle(listOfNotNull(it.text("brand"), it.text("model"), it.optional("color")).joinToString(" "),
                it.text("registrationNumber"))
        }
        DriverHistoryDetail(ride, vehicle, payment(value.getValue("payment").jsonObject))
    }

    internal fun payment(payment: JsonObject): DriverHistoryPayment {
        val receipt = DriverHistoryPayment(payment.text("status"), payment.text("mode"),
            payment.optional("environment"), payment.optional("reconciliation"))
        require(when (receipt.mode) {
            "NONE" -> receipt.status == "UNRECORDED" && receipt.environment == null && receipt.reconciliation == null
            "DEMO" -> receipt.status in demoStatuses && receipt.environment == null && receipt.reconciliation == null
            "GOPAY" -> receipt.status in goPayStatuses && receipt.environment in setOf("SANDBOX", "PRODUCTION") &&
                receipt.reconciliation in setOf(null, "REVIEW", "UNKNOWN")
            else -> false
        })
        return receipt
    }

    private fun ride(value: JsonObject): DriverHistoryRide {
        require("contact" !in value && "phoneNumber" !in value)
        val status = value.text("status").also { require(it in setOf("COMPLETED", "ABORTED")) }
        val stops = value.getValue("stops").jsonArray.map { row ->
            val stop = row.jsonObject
            DriverHistoryStop(stop.number("position").int, stop.text("kind"), stop.optional("name"), stop.optional("formattedAddress"))
        }
        require(stops.size in 2..10 && stops.first().kind == "PICKUP" && stops.last().kind == "DROPOFF")
        require(stops.drop(1).dropLast(1).all { it.kind == "VIA" } && stops.zipWithNext().all { (a,b) -> a.position < b.position })
        val amount = value.number("grossTotal").content.toBigDecimal().also {
            require(it.signum() > 0 && it.precision() <= 18 && it.scale() in 0..2)
        }
        return DriverHistoryRide(DriverJson.uuid(value.text("bookingId")), status, DriverJson.instant(value.text("createdAt")),
            value.optional("arrivedAt")?.let(DriverJson::instant), value.optional("startedAt")?.let(DriverJson::instant),
            DriverJson.instant(value.text("endedAt")),
            VehicleCategory.valueOf(value.text("vehicleCategory")).name, amount,
            value.text("currency").also { require(it == "EUR") },
            value.text("paymentMethod").also { require(it in setOf("CASH", "CARD")) }, stops)
    }

    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.also { require(!it.isString) }
    private fun JsonObject.text(key: String) = requireNotNull(optional(key))
    private fun JsonObject.optional(key: String) = getValue(key).takeUnless { it == JsonNull }?.jsonPrimitive?.let {
        require(it.isString && it.content.codePointCount(0, it.content.length) in 1..500 && it.content.none(Char::isISOControl))
        it.content
    }
    private inline fun <T> parse(body: String, read: (JsonObject) -> T): T = try {
        read(parseContractObject(body))
    } catch (_: IllegalArgumentException) {
        throw AuthException(Failure.PROTOCOL)
    } catch (_: IllegalStateException) {
        throw AuthException(Failure.PROTOCOL)
    } catch (_: NoSuchElementException) {
        throw AuthException(Failure.PROTOCOL)
    } catch (_: java.time.DateTimeException) {
        throw AuthException(Failure.PROTOCOL)
    }
}
