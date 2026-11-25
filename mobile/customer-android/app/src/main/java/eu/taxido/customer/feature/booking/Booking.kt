package eu.taxido.customer.feature.booking

import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.feature.route.Coordinates
import eu.taxido.customer.feature.route.VehicleCategory
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.*

enum class BookingStatus { SEARCHING, ASSIGNED, ARRIVED, IN_PROGRESS, COMPLETED, CANCELLED, EXPIRED, ABORTED, WAITING_PAYMENT, UNKNOWN }
data class BookingPrice(val tariffVersionId: UUID, val category: VehicleCategory, val net: BigDecimal, val vat: BigDecimal, val gross: BigDecimal)
data class BookingStop(val position: Int, val kind: String, val coordinates: Coordinates, val name: String? = null, val formattedAddress: String? = null) { override fun toString() = "BookingStop[redacted]" }
data class BookingRouteLabel(val position: Int, val kind: String, val name: String?, val formattedAddress: String?) {
    override fun toString() = "BookingRouteLabel[redacted]"
}
data class BookingContact(val name: String, val phone: String) { override fun toString() = "BookingContact[redacted]" }
data class BookingView(val id: UUID, val customerId: UUID, val quoteId: UUID, val status: BookingStatus, val createdAt: Instant,
    val contact: BookingContact, val price: BookingPrice, val stops: List<BookingStop>, val arrivedAt: Instant? = null,
    val startedAt: Instant? = null, val completedAt: Instant? = null, val abortedAt: Instant? = null, val paymentMethod: String = "CASH") {
    override fun toString() = "BookingView[redacted]"
}
data class BookingListItem(val id: UUID, val quoteId: UUID, val status: BookingStatus, val createdAt: Instant, val category: VehicleCategory, val gross: BigDecimal, val paymentMethod: String = "CASH", val stops: List<BookingRouteLabel> = emptyList()) {
    override fun toString() = "BookingListItem[redacted]"
}
data class BookingPage(val items: List<BookingListItem>, val nextCursor: String?) { override fun toString() = "BookingPage[redacted]" }

internal fun JsonObject.text(key: String) = (getValue(key) as JsonPrimitive).also { require(it.isString) }.content
internal fun JsonObject.uuid(key: String): UUID {
    val raw = text(key); require(raw.matches(Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")))
    return UUID.fromString(raw)
}
private fun JsonObject.amount(key: String): BigDecimal {
    val raw = getValue(key) as JsonPrimitive; require(!raw.isString && raw.content.length <= 40)
    val number = raw.content.toBigDecimal().stripTrailingZeros()
    require(number.signum() >= 0 && number <= "9999999999999999.99".toBigDecimal() && number.scale() <= 2)
    // Canonical money also bounds zero with an extreme exponent before UI formatting/arithmetic.
    return number.setScale(2)
}
private fun JsonObject.status(): BookingStatus {
    val value = text("status"); require(value.matches(Regex("[A-Z_]{1,64}")))
    return BookingStatus.entries.firstOrNull { it.name == value } ?: BookingStatus.UNKNOWN
}
private fun JsonObject.instant(key: String) = Instant.parse(text(key))
private fun JsonObject.optionalInstant(key: String) = if (this[key] == null || this[key] == JsonNull) null else instant(key)
private fun JsonObject.placeText(key: String): String? = if (this[key] == null || this[key] == JsonNull) null else
    text(key).also { require(it.length <= 2048 && it.none(Character::isISOControl)) }.trim().takeIf { it.isNotEmpty() }
private inline fun <T> parsed(block: () -> T): T = try { block() } catch (_: Exception) { throw AuthException(Failure.PROTOCOL) }

fun BookingStatus.active() = this in setOf(BookingStatus.SEARCHING, BookingStatus.ASSIGNED, BookingStatus.ARRIVED, BookingStatus.IN_PROGRESS)
fun BookingStatus.assigned() = this in setOf(BookingStatus.ASSIGNED, BookingStatus.ARRIVED, BookingStatus.IN_PROGRESS)
data class BookingAssignment(val bookingId: UUID, val status: BookingStatus, val driverId: UUID, val vehicleId: UUID,
    val registration: String, val brand: String, val model: String, val category: VehicleCategory) {
    override fun toString() = "BookingAssignment[redacted]"
}

object BookingJson {
    fun assignment(body: String): BookingAssignment = parsed {
        val root = Json.parseToJsonElement(body).jsonObject
        val status = root.status(); require(status.assigned())
        val vehicle = root.getValue("vehicle").jsonObject
        fun label(key: String, max: Int) = vehicle.text(key).also { require(it.isNotBlank() && it.length <= max && it.none(Character::isISOControl)) }
        BookingAssignment(root.uuid("bookingId"), status, root.uuid("driverId"), vehicle.uuid("vehicleId"),
            label("registrationNumber", 32), label("brand", 100), label("model", 100), VehicleCategory.valueOf(vehicle.text("category")))
    }
    fun view(body: String): BookingView = parsed {
        val root = Json.parseToJsonElement(body).jsonObject
        require(root.text("paymentMethod") in setOf("CASH", "CARD"))
        val price = root.getValue("price").jsonObject
        require(price.text("currency") == "EUR")
        val money = BookingPrice(price.uuid("tariffVersionId"), VehicleCategory.valueOf(price.text("vehicleCategory")),
            price.amount("netTotal"), price.amount("vatTotal"), price.amount("grossTotal"))
        require((money.net + money.vat).compareTo(money.gross) == 0)
        val contact = root.getValue("contact").jsonObject
        val name = contact.text("name"); val phone = contact.text("phoneNumber")
        require(name.isNotBlank() && name.length <= 201 && name.none { Character.isISOControl(it) } && phone.matches(Regex("\\+[1-9][0-9]{6,14}")))
        val points = root.getValue("stops").jsonArray; require(points.size in 2..10)
        val stops = points.mapIndexed { index, item ->
            val stop = item.jsonObject; val position = stop.getValue("position") as JsonPrimitive
            require(!position.isString && position.int == index)
            val kind = stop.text("kind"); require(kind == if (index == 0) "PICKUP" else if (index == points.lastIndex) "DROPOFF" else "VIA")
            fun coordinate(key: String): String {
                val p = stop.getValue(key) as JsonPrimitive; require(!p.isString && p.content.length <= 32)
                val number = p.content.toBigDecimal(); require(number.precision() <= 18 && number.stripTrailingZeros().scale() <= 7)
                require(number.abs() <= (if (key == "latitude") 90 else 180).toBigDecimal())
                return number.stripTrailingZeros().toPlainString()
            }
            BookingStop(index, kind, requireNotNull(Coordinates.parse(coordinate("latitude"), coordinate("longitude"))), stop.placeText("name"), stop.placeText("formattedAddress"))
        }
        val status = root.status(); val created = root.instant("createdAt")
        val arrived = root.optionalInstant("arrivedAt"); val started = root.optionalInstant("startedAt")
        val completed = root.optionalInstant("completedAt"); val aborted = root.optionalInstant("abortedAt")
        if (status in setOf(BookingStatus.ARRIVED, BookingStatus.IN_PROGRESS, BookingStatus.COMPLETED)) require(arrived != null)
        if (status in setOf(BookingStatus.IN_PROGRESS, BookingStatus.COMPLETED)) require(started != null)
        if (status == BookingStatus.COMPLETED) require(completed != null)
        if (status == BookingStatus.ABORTED) require(aborted != null)
        if (status in setOf(BookingStatus.SEARCHING, BookingStatus.ASSIGNED, BookingStatus.CANCELLED, BookingStatus.EXPIRED))
            require(arrived == null && started == null && completed == null && aborted == null)
        if (status == BookingStatus.ARRIVED) require(started == null && completed == null && aborted == null)
        if (status == BookingStatus.IN_PROGRESS) require(completed == null && aborted == null)
        if (status == BookingStatus.COMPLETED) require(aborted == null)
        if (status == BookingStatus.ABORTED) require(completed == null && (started == null || arrived != null))
        val times = listOfNotNull(created, arrived, started, completed, aborted)
        require(times.zipWithNext().all { (a, b) -> !b.isBefore(a) })
        BookingView(root.uuid("bookingId"), root.uuid("customerId"), root.uuid("quoteId"), status, created,
            BookingContact(name, phone), money, stops, arrived, started, completed, aborted, root.text("paymentMethod"))
    }
    fun page(body: String): BookingPage = parsed {
        val root = Json.parseToJsonElement(body).jsonObject
        val cursor = root.getValue("nextCursor").let { value -> if (value == JsonNull) null else (value as JsonPrimitive).also {
            require(it.isString && it.content.length in 1..512 && it.content.all { c -> c in '!'..'~' }) }.content }
        val items = root.getValue("items").jsonArray; require(items.size <= 20)
        val parsed = items.map { element ->
            val item = element.jsonObject; require(item.text("paymentMethod") in setOf("CASH", "CARD") && item.text("currency") == "EUR")
            val stops = item["stops"]?.takeUnless { it == JsonNull }?.jsonArray?.let { points ->
                require(points.isEmpty() || points.size in 2..10)
                points.mapIndexed { index, point ->
                    val stop = point.jsonObject
                    val position = stop.getValue("position").jsonPrimitive
                    require(!position.isString && position.int == index)
                    val kind = stop.text("kind")
                    require(kind == if (index == 0) "PICKUP" else if (index == points.lastIndex) "DROPOFF" else "VIA")
                    BookingRouteLabel(index, kind, stop.placeText("name"), stop.placeText("formattedAddress"))
                }
            }.orEmpty()
            BookingListItem(item.uuid("bookingId"), item.uuid("quoteId"), item.status(), item.instant("createdAt"), VehicleCategory.valueOf(item.text("vehicleCategory")), item.amount("grossTotal"), item.text("paymentMethod"), stops)
        }
        require(parsed.map { it.id }.distinct().size == parsed.size)
        BookingPage(parsed, cursor)
    }
}
