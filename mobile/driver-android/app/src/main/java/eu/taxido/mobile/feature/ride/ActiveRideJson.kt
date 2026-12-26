package eu.taxido.mobile.feature.ride

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.network.parseContractObject
import eu.taxido.mobile.feature.driver.DriverJson
import eu.taxido.mobile.feature.offers.DriverOperation
import eu.taxido.mobile.feature.offers.PendingCommand
import java.util.UUID
import kotlinx.serialization.json.*

/** Exact fulfillment data, separate from both approximate offers and the historical I21 summary parser. */
object ActiveRideJson {
    private fun JsonObject.text(key: String, max: Int = 128) = (getValue(key) as JsonPrimitive).also {
        require(it.isString && it.content.isNotBlank() && it.content.length <= max && it.content.none(Char::isISOControl))
    }.content
    private fun JsonObject.id(key: String) = DriverJson.uuid(text(key))
    private fun JsonObject.time(key: String) = DriverJson.instant(text(key))
    private fun JsonObject.nullTime(key: String) = if (getValue(key) == JsonNull) null else time(key)
    private fun JsonObject.number(key: String) = (getValue(key) as JsonPrimitive).also { require(!it.isString) }.double.also { require(it.isFinite()) }
    private inline fun <T> parse(body: String, block: (JsonObject) -> T): T = try { block(Json.parseToJsonElement(body).jsonObject) }
        catch (_: Exception) { throw AuthException(Failure.PROTOCOL) }
    fun ride(body: String, driverId: UUID, expected: PendingCommand? = null): ActiveRide = parse(body) { v ->
        val points = v.getValue("stops").jsonArray.also { require(it.size == 2) }
        val located = points.count { it.jsonObject["latitude"]?.let { value -> value != JsonNull } == true }
        val stops = points.mapIndexedNotNull { index, value ->
            val point = value.jsonObject
            val position = (point.getValue("position") as JsonPrimitive).also { require(!it.isString) }.int
            val kind = point.text("kind")
            require(position == index && kind == when (index) { 0 -> "PICKUP"; else -> "DROPOFF" })
            if (point["latitude"] == null || point["latitude"] == JsonNull) {
                require(listOf("longitude","name","formattedAddress").all { point[it] == null || point[it] == JsonNull })
                require(located == 0 || point.text("source") == "PLACES")
                return@mapIndexedNotNull null
            }
            RideStop(position, kind, point.number("latitude"), point.number("longitude"),
                point["name"]?.takeUnless { it == JsonNull }?.let { point.text("name", 200) },
                point["formattedAddress"]?.takeUnless { it == JsonNull }?.let { point.text("formattedAddress", 500) }).also {
                require(it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0)
            }
        }
        val trip = trip(v)
        val arrival = v["arrival"]?.takeUnless { it == JsonNull }?.jsonObject?.let {
            val radius = it.getValue("radiusMeters").jsonPrimitive
            require(!radius.isString && radius.int > 0)
            ArrivalCheck(ArrivalOutcome.valueOf(it.text("outcome")), radius.int)
        }
        ActiveRide(v.id("bookingId"), RideStatus.valueOf(v.text("status")), v.nullTime("arrivedAt"), v.nullTime("startedAt"),
            v.id("driverId"), v.id("vehicleId"), stops.takeIf { it.size == points.size }.orEmpty(), trip, arrival,
            v["endRequested"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.also { flag -> require(!flag.isString) }?.boolean == true).also {
            require(it.driverId == driverId)
            require(arrival == null || it.status == RideStatus.ASSIGNED)
            when (it.status) {
                RideStatus.ASSIGNED -> require(it.arrivedAt == null && it.startedAt == null)
                RideStatus.ARRIVED -> require(it.arrivedAt != null && it.startedAt == null)
                RideStatus.IN_PROGRESS -> require(it.arrivedAt != null && it.startedAt != null && it.startedAt >= it.arrivedAt)
            }
            expected?.let { intent ->
                require(it.bookingId == intent.bookingId && it.driverId == intent.driverId && it.vehicleId == intent.vehicleId)
                require(it.status == when (intent.operation) { DriverOperation.ARRIVE -> RideStatus.ARRIVED; DriverOperation.START -> RideStatus.IN_PROGRESS; else -> error("Not a ride receipt") })
            }
        }
    }
    internal fun trip(value: JsonObject): RideTrip? =
        value["trip"]?.takeUnless { it == JsonNull }?.jsonObject?.let { route ->
            fun metric(key: String, maximum: String) = route[key]?.takeUnless { it == JsonNull }?.jsonPrimitive?.let {
                require(!it.isString && it.content.length <= 40)
                it.content.toBigDecimal().also { number ->
                    require(number.signum() > 0 && number <= maximum.toBigDecimal() && number.stripTrailingZeros().scale() <= 3)
                }
            }
            RideTrip(metric("distanceMeters", "10000000"), metric("durationSeconds", "604800"))
        }

    fun contact(body: String, snapshot: ActiveRide): CustomerContact = parse(body) { v ->
        val customer = v.getValue("customer").jsonObject
        val id = v.id("bookingId"); require(id == snapshot.bookingId)
        // CustomerController accepts + followed by 7–15 digits; the snapshot name joins two 100-char names.
        val name = customer.text("name", 201)
        val phone = customer.text("phoneNumber", 16); require(Regex("\\+[1-9][0-9]{6,14}").matches(phone))
        CustomerContact(id, name, phone)
    }
    fun completion(body: String, expected: PendingCommand): CompletionView = parse(body) { v ->
        val completed = (v.getValue("completed") as JsonPrimitive).also { require(!it.isString) }.boolean
        CompletionView(v.id("bookingId"), v.text("status"), v.time("arrivedAt"), v.time("startedAt"), v.time("completedAt"),
            v.id("driverId"), v.id("vehicleId"), completed).also {
            require(it.bookingId == expected.bookingId && it.driverId == expected.driverId && it.vehicleId == expected.vehicleId)
            require(it.status == "COMPLETED" && it.completed && it.arrivedAt <= it.startedAt && it.startedAt <= it.completedAt)
        }
    }
    internal fun terminalArrivalStartConfirmed(body: String, intent: PendingCommand): Boolean = try {
        val v = parseContractObject(body)
        require(v.id("bookingId") == intent.bookingId && v.id("driverId") == intent.driverId &&
            v.id("vehicleId") == intent.vehicleId)
        val status = v.text("status")
        require(status in setOf("ABORTED", "COMPLETED"))
        fun confirmed(key: String) = v.getValue(key).jsonPrimitive.also { require(!it.isString) }.boolean
        val arrival = confirmed("arrivalConfirmed")
        val start = confirmed("startConfirmed")
        require((!start || arrival) && (status != "COMPLETED" || start))
        when (intent.operation) {
            DriverOperation.ARRIVE -> arrival
            DriverOperation.START -> start
            else -> error("Expected ARRIVE or START")
        }
    } catch (_: Exception) { throw AuthException(Failure.PROTOCOL) }
    /** Who ended this driver's assignment before the ride started, or null when nobody but the ride itself did. */
    internal fun releasedBy(body: String, bookingId: java.util.UUID): String? = parse(body) { v ->
        require(v.id("bookingId") == bookingId)
        v["releasedBy"]?.takeUnless { it == JsonNull }?.let { v.text("releasedBy") }
    }
    fun abort(body: String, expected: PendingCommand, originalCommand: Boolean = true): AbortView = parse(body) { v ->
        require(expected.operation == DriverOperation.ABORT && v.text("status") == "ABORTED")
        AbortView(v.id("bookingId"), v.id("driverId"), v.id("vehicleId"),
            AbortReason.valueOf(v.text("reason")), v.time("abortedAt")).also {
            require(it.bookingId == expected.bookingId && it.driverId == expected.driverId &&
                it.vehicleId == expected.vehicleId && (!originalCommand || it.reason == expected.abortReason))
        }
    }
}
