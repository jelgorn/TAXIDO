package eu.taxido.customer.feature.booking

import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.feature.quote.decodeRoutePolyline
import eu.taxido.customer.feature.route.Coordinates
import eu.taxido.customer.feature.route.VehicleCategory
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.*

enum class BookingStatus { SEARCHING, ASSIGNED, ARRIVED, IN_PROGRESS, COMPLETED, CANCELLED, EXPIRED, ABORTED, WAITING_PAYMENT, UNKNOWN }
data class BookingPrice(val tariffVersionId: UUID, val category: VehicleCategory, val net: BigDecimal, val vat: BigDecimal, val gross: BigDecimal)
data class BookingStop(val position: Int, val kind: String, val coordinates: Coordinates?, val name: String? = null, val formattedAddress: String? = null) { override fun toString() = "BookingStop[redacted]" }
data class BookingRouteLabel(val position: Int, val kind: String, val name: String?, val formattedAddress: String?) {
    override fun toString() = "BookingRouteLabel[redacted]"
}
data class BookingContact(val name: String, val phone: String) { override fun toString() = "BookingContact[redacted]" }
data class BookingView(val id: UUID, val customerId: UUID, val quoteId: UUID, val status: BookingStatus, val createdAt: Instant,
    val contact: BookingContact, val price: BookingPrice, val stops: List<BookingStop>, val arrivedAt: Instant? = null,
    val startedAt: Instant? = null, val completedAt: Instant? = null, val abortedAt: Instant? = null, val payment: BookingPayment? = null,
    val driver: BookingDriver? = null, val vehicle: BookingVehicle? = null, val rating: Int? = null,
    val abortedByDriver: Boolean = false, val routeGeometry: BookingRouteGeometry? = null,
    val recovery: BookingRecovery? = null) {
    override fun toString() = "BookingView[redacted]"
    fun canRate() = status == BookingStatus.COMPLETED && driver != null && rating == null
}
/** Server-owned reasons why an unfinished ride needs a decision or attention. */
data class BookingRecovery(val replacementPending: Boolean = false, val releaseReason: String? = null,
    val decisionDeadline: Instant? = null, val driverUnreachable: Boolean = false, val endRequested: Boolean = false,
    val underReview: Boolean = false)
fun BookingView.cancellable() = status == BookingStatus.SEARCHING || status == BookingStatus.ASSIGNED || status == BookingStatus.ARRIVED
data class BookingRouteGeometry(val provider: String, val road: List<Coordinates>) {
    override fun toString() = "BookingRouteGeometry[redacted]"
}
data class BookingDriver(val id: UUID, val name: String?, val hasPhoto: Boolean, val average: BigDecimal?, val count: Long) {
    override fun toString() = "BookingDriver[redacted]"
}
data class BookingVehicle(val id: UUID, val brand: String, val model: String, val color: String?,
    val registration: String, val category: VehicleCategory) {
    override fun toString() = "BookingVehicle[redacted]"
}
data class BookingPayment(val mode: String, val status: String, val environment: String?, val reconciliation: String? = null,
    val reservationLost: Boolean = false,
    /** Set when support decides the charge of a completed ride: PENDING, CHARGED or RELEASED. */
    val review: String? = null) {
    override fun toString() = "BookingPayment[redacted]"
}
data class BookingListItem(val id: UUID, val quoteId: UUID, val status: BookingStatus, val createdAt: Instant, val category: VehicleCategory, val gross: BigDecimal, val stops: List<BookingRouteLabel> = emptyList()) {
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
private fun JsonObject.label(key: String, max: Int) = text(key).also {
    require(it.isNotBlank() && it.length <= max && it.none(Character::isISOControl))
}
private fun JsonObject.present(key: String) = this[key]?.takeUnless { it == JsonNull }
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
        val price = root.getValue("price").jsonObject
        require(price.text("currency") == "EUR")
        val money = BookingPrice(price.uuid("tariffVersionId"), VehicleCategory.valueOf(price.text("vehicleCategory")),
            price.amount("netTotal"), price.amount("vatTotal"), price.amount("grossTotal"))
        require((money.net + money.vat).compareTo(money.gross) == 0)
        val contact = root.getValue("contact").jsonObject
        val name = contact.text("name"); val phone = contact.text("phoneNumber")
        require(name.isNotBlank() && name.length <= 201 && name.none { Character.isISOControl(it) } && phone.matches(Regex("\\+[1-9][0-9]{6,14}")))
        val points = root.getValue("stops").jsonArray; require(points.size in 2..10)
        val hasCoordinates = points.any { it.jsonObject.present("latitude") != null }
        val stops = points.mapIndexed { index, item ->
            val stop = item.jsonObject; val position = stop.getValue("position") as JsonPrimitive
            require(!position.isString && position.int == index)
            val kind = stop.text("kind"); require(kind == if (index == 0) "PICKUP" else if (index == points.lastIndex) "DROPOFF" else "VIA")
            fun coordinate(key: String): String? {
                val p = stop.present(key) as JsonPrimitive? ?: return null; require(!p.isString && p.content.length <= 32)
                val number = p.content.toBigDecimal(); require(number.precision() <= 18 && number.stripTrailingZeros().scale() <= 7)
                require(number.abs() <= (if (key == "latitude") 90 else 180).toBigDecimal())
                return number.stripTrailingZeros().toPlainString()
            }
            val lat = coordinate("latitude"); val lng = coordinate("longitude")
            require((lat == null) == (lng == null))
            val coordinates = if (lat == null) null else requireNotNull(Coordinates.parse(lat, requireNotNull(lng)))
            val name = stop.placeText("name"); val address = stop.placeText("formattedAddress")
            require(coordinates != null || name == null && address == null)
            require(coordinates != null || !hasCoordinates || stop.present("source")?.jsonPrimitive?.content == "PLACES")
            BookingStop(index, kind, coordinates, name, address)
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
        val payment = root["payment"]?.takeUnless { it == JsonNull }?.jsonObject?.let { receipt ->
            require(receipt.uuid("bookingId") == root.uuid("bookingId") && receipt.text("currency") == "EUR")
            require(receipt.amount("amount").compareTo(money.gross) == 0)
            val mode = receipt.text("mode"); require(mode in setOf("GOPAY", "DEMO"))
            val environment = receipt["environment"]?.takeUnless { it == JsonNull }?.let { receipt.text("environment") }
            require(if (mode == "GOPAY") environment in setOf("SANDBOX", "PRODUCTION") else environment == null)
            val paymentStatus = receipt.text("status"); require(paymentStatus.matches(Regex("[A-Z_]{1,64}")))
            if (paymentStatus == "CAPTURED") require(mode == "GOPAY" && status == BookingStatus.COMPLETED && receipt.optionalInstant("authorizedAt") != null && receipt.optionalInstant("settledAt") != null)
            val reconciliation = receipt.present("reconciliation")?.let {
                receipt.text("reconciliation").also { require(mode == "GOPAY" && it.matches(Regex("[A-Z_]{1,64}"))) }
            }
            val review = receipt.present("review")?.let {
                receipt.text("review").also { require(mode == "GOPAY" && it in setOf("PENDING", "CHARGED", "RELEASED")) }
            }
            BookingPayment(mode, paymentStatus, environment, reconciliation,
                receipt["reservationLost"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.booleanOrNull == true, review)
        }
        val geometry = root.present("routeGeometry")?.takeIf { status == BookingStatus.COMPLETED }?.jsonObject?.let {
            val provider = it.text("provider").also { tag -> require(tag.matches(Regex("[A-Za-z0-9_-]{1,64}"))) }
            BookingRouteGeometry(provider, requireNotNull(decodeRoutePolyline(it.text("encodedPolyline"))))
        }
        val id = root.uuid("bookingId")
        val assigned = status.assigned() || status in setOf(BookingStatus.COMPLETED, BookingStatus.ABORTED)
        val driver = root.present("driver")?.takeIf { assigned }?.jsonObject?.let {
            val count = it.getValue("ratingCount").jsonPrimitive.also { n -> require(!n.isString) }.long
            val average = it.present("ratingAverage")?.let { _ -> it.amount("ratingAverage") }
            require(count >= 0 && if (count == 0L) average == null else average != null && average >= BigDecimal.ONE && average <= BigDecimal("5"))
            val photo = it.present("profileImageReference")?.let { _ -> it.text("profileImageReference") }
            require(photo == null || photo == "/api/v1/bookings/$id/driver-image")
            BookingDriver(it.uuid("driverId"), it.present("displayName")?.let { _ -> it.label("displayName", 100) }, photo != null, average, count)
        }
        val vehicle = root.present("vehicle")?.takeIf { assigned }?.jsonObject?.let {
            BookingVehicle(it.uuid("vehicleId"), it.label("brand", 100), it.label("model", 100),
                it.present("color")?.let { _ -> it.label("color", 100) }, it.label("registrationNumber", 32),
                VehicleCategory.valueOf(it.text("category")))
        }
        val rating = root.present("rating")?.jsonPrimitive?.let {
            require(status == BookingStatus.COMPLETED && !it.isString && it.int in 1..5)
            it.int
        }
        val abortedByDriver = root.present("abortedByDriver")?.jsonPrimitive?.let {
            require(!it.isString && status == BookingStatus.ABORTED && started == null)
            it.boolean
        } ?: false
        BookingView(id, root.uuid("customerId"), root.uuid("quoteId"), status, created,
            BookingContact(name, phone), money, stops, arrived, started, completed, aborted, payment, driver, vehicle, rating,
            abortedByDriver, geometry, root.present("recovery")?.jsonObject?.let { recovery(it) })
    }
    private fun recovery(item: JsonObject): BookingRecovery {
        fun flag(key: String) = item.getValue(key).jsonPrimitive.also { require(!it.isString) }.boolean
        return BookingRecovery(flag("replacementPending"),
            item.present("releaseReason")?.let { item.text("releaseReason").also { code -> require(code.matches(Regex("[A-Z_]{1,40}"))) } },
            item.optionalInstant("decisionDeadline"), flag("driverUnreachable"), flag("endRequested"), flag("underReview"))
    }
    fun page(body: String): BookingPage = parsed {
        val root = Json.parseToJsonElement(body).jsonObject
        val cursor = root.getValue("nextCursor").let { value -> if (value == JsonNull) null else (value as JsonPrimitive).also {
            require(it.isString && it.content.length in 1..512 && it.content.all { c -> c in '!'..'~' }) }.content }
        val items = root.getValue("items").jsonArray; require(items.size <= 20)
        val parsed = items.map { element ->
            val item = element.jsonObject; require(item.text("currency") == "EUR")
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
            BookingListItem(item.uuid("bookingId"), item.uuid("quoteId"), item.status(), item.instant("createdAt"), VehicleCategory.valueOf(item.text("vehicleCategory")), item.amount("grossTotal"), stops)
        }
        require(parsed.map { it.id }.distinct().size == parsed.size)
        BookingPage(parsed, cursor)
    }
}
