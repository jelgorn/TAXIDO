package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.offers.*
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.*

/** Runtime DTO checks follow the current Java records, never coercing strings to booleans/numbers. */
object DriverJson {
    private val uuidPattern = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val instantPattern = Regex("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?Z")
    fun uuid(value: String): UUID { require(uuidPattern.matches(value)); return UUID.fromString(value) }
    fun instant(value: String): Instant { require(instantPattern.matches(value)); return Instant.parse(value).also {
        require(it.toString().take(19) == value.take(19))
    } }
    private fun JsonObject.text(key: String): String = (getValue(key) as JsonPrimitive).let {
        require(it.isString && it.content.isNotBlank() && it.content.length <= 128 && it.content.none(Char::isISOControl)); it.content
    }
    private fun JsonObject.id(key: String) = uuid(text(key))
    private fun JsonObject.time(key: String) = instant(text(key))
    private fun JsonObject.nullTime(key: String) = if (getValue(key) == JsonNull) null else time(key)
    private fun JsonObject.code(key: String) = if (getValue(key) == JsonNull) null else text(key).also {
        require(Regex("[A-Z][A-Z0-9_]{0,63}").matches(it))
    }
    private fun JsonObject.bool(key: String) = (getValue(key) as JsonPrimitive).let { require(!it.isString); it.boolean }
    private fun JsonObject.int(key: String) = (getValue(key) as JsonPrimitive).let { require(!it.isString); it.int }
    private fun JsonObject.number(key: String) = (getValue(key) as JsonPrimitive).let { require(!it.isString); it.double.also { n -> require(n.isFinite()) } }
    private inline fun <T> parse(body: String, block: (JsonElement) -> T): T = try { block(Json.parseToJsonElement(body)) }
        catch (_: Exception) { throw AuthException(Failure.PROTOCOL) }

    fun readiness(body: String, accountId: UUID) = parse(body) { value ->
        val snapshot = value.jsonObject
        val profile = driver(snapshot.getValue("profile").toString(), accountId)
        DriverReadiness(profile,
            snapshot.getValue("activeVehicle").takeUnless { it == JsonNull }?.let { vehicle(it.jsonObject) },
            snapshot.getValue("activeBooking").takeUnless { it == JsonNull }?.let {
                eu.taxido.mobile.feature.ride.ActiveRideJson.ride(it.toString(), profile.driverId)
            })
    }

    fun driver(body: String, accountId: UUID): DriverView = parse(body) { value -> value.jsonObject.let { v ->
        val count = v["ratingCount"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.let { require(!it.isString); it.long }
        val average = v["ratingAverage"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.let {
            require(!it.isString && it.content.length <= 16)
            it.content.toBigDecimal().also { number ->
                require(number >= java.math.BigDecimal.ONE && number <= 5.toBigDecimal() && number.stripTrailingZeros().scale() <= 2)
            }
        }
        require(if (average == null) count == null || count == 0L else count != null && count > 0)
        val name = v["displayName"]?.takeUnless { it == JsonNull }?.let { v.text("displayName").also { name -> require(name.length <= 100) } }
        val photo = v["profileImageReference"]?.takeUnless { it == JsonNull }?.let { v.text("profileImageReference") }
        require(photo == null || photo == "/api/v1/drivers/me/profile-image")
        DriverView(v.id("driverId"), v.id("accountId"), Approval.valueOf(v.text("approvalStatus")), v.bool("online"),
            v.nullTime("approvedAt"), v.time("createdAt"), v.time("updatedAt"), name, photo != null, average, count)
            .also { require(it.accountId == accountId) }
    } }
    private fun vehicle(v: JsonObject) = VehicleView(v.id("vehicleId"), v.text("registrationNumber"), v.text("brand"),
        v.text("model"), v.int("passengerCapacity").also { require(it in 1..8) }, VehicleCategory.valueOf(v.text("category")),
        Approval.valueOf(v.text("approvalStatus")), v.bool("active"), v.time("createdAt"), v.time("updatedAt"))
    fun vehicle(body: String) = parse(body) { vehicle(it.jsonObject) }
    fun vehicles(body: String): List<AssignedVehicleView> = parse(body) { value -> value.jsonArray.map { item -> item.jsonObject.let { v ->
        AssignedVehicleView(v.id("assignmentId"), vehicle(v.getValue("vehicle").jsonObject), v.time("assignedAt"), v.nullTime("endedAt"))
    } } }
    private fun offer(v: JsonObject, requestStartedNanos: Long): OfferView {
        val points = v.getValue("routePreview").jsonArray.also { require(it.isEmpty() || it.size == 2) }.mapIndexed { index, item ->
            val p = item.jsonObject
            AreaPoint(p.int("position"), p.text("kind"), p.number("latitude"), p.number("longitude")).also {
                require(it.position == index && it.kind == when (index) { 0 -> "PICKUP"; else -> "DROPOFF" })
                require(kotlin.math.abs(it.latitude) <= 90 && kotlin.math.abs(it.longitude) <= 180)
                require(kotlin.math.abs(it.latitude * 100 - kotlin.math.round(it.latitude * 100)) < 0.000001 &&
                    kotlin.math.abs(it.longitude * 100 - kotlin.math.round(it.longitude * 100)) < 0.000001)
            }
        }
        return OfferView(v.id("offerId"), v.id("bookingId"), v.id("vehicleId"), OfferStatus.valueOf(v.text("status")),
            OfferStatus.valueOf(v.text("effectiveStatus")), v.bool("actionable"), v.time("createdAt"), v.time("expiresAt"),
            v.nullTime("respondedAt"), v.code("reasonCode"), v.code("unavailabilityReason"), VehicleCategory.valueOf(v.text("vehicleCategory")),
            v.text("routePrecision").also { require(it == "APPROXIMATE_0_01_DEGREE") }, points,
            v["serverNow"]?.let { v.time("serverNow") }, requestStartedNanos,
            tripEstimate = (v["tripEstimate"] as? JsonObject)?.let { estimate ->
                val minutes = (estimate["durationMinutes"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                val kilometers = (estimate["distanceKilometers"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                if (minutes != null && minutes in 1..10_080 && kilometers != null && kilometers in 1..10_000)
                    OfferTripEstimate(minutes, kilometers) else null
            },
            // Optional like the estimate: a malformed value hides the line, it never hides the offer.
            payment = (v["payment"] as? JsonObject)?.let { payment ->
                val amount = (payment["amount"] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toBigDecimalOrNull()
                val currency = (payment["currency"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                val method = (payment["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (amount != null && amount.signum() > 0 && amount < java.math.BigDecimal(100_000) &&
                    currency == "EUR" && method in setOf("CARD", "CASH")) OfferPayment(amount, currency, method!!) else null
            }).also {
            require(it.expiresAt > it.createdAt)
            require(!it.actionable || (it.status == OfferStatus.OFFERED && it.effectiveStatus == OfferStatus.OFFERED))
        }
    }
    fun offer(body: String, id: UUID, requestStartedNanos: Long = 0) =
        parse(body) { offer(it.jsonObject, requestStartedNanos).also { v -> require(v.offerId == id) } }
    fun page(body: String, page: Int, size: Int, requestStartedNanos: Long = 0): OfferPage = parse(body) { value -> value.jsonObject.let { v ->
        OfferPage(v.getValue("items").jsonArray.map { offer(it.jsonObject, requestStartedNanos) }, v.int("page"), v.int("size"), v.bool("hasNext")).also {
            require(it.page == page && it.size == size && it.items.size <= size && it.items.map { o -> o.offerId }.distinct().size == it.items.size)
        }
    } }
    fun acceptance(body: String, intent: PendingCommand): AcceptanceView = parse(body) { value -> value.jsonObject.let { v ->
        AcceptanceView(v.id("bookingId"), v.id("acceptedOfferId"), v.text("status"), v.id("driverId"), v.id("vehicleId"), v.time("confirmedAt")).also {
            require(it.status == "ASSIGNED" && it.acceptedOfferId == intent.offerId && it.bookingId == intent.bookingId &&
                it.driverId == intent.driverId && it.vehicleId == intent.vehicleId)
        }
    } }
    fun active(body: String, driverId: UUID): ActiveBooking = parse(body) { value -> value.jsonObject.let { v ->
        ActiveBooking(v.id("bookingId"), v.text("status"), v.nullTime("arrivedAt"), v.nullTime("startedAt"), v.id("driverId"), v.id("vehicleId")).also {
            require(it.driverId == driverId && it.status in setOf("ASSIGNED", "ARRIVED", "IN_PROGRESS"))
            require(v.getValue("stops") is JsonArray) // Discard exact fulfillment data at this boundary.
        }
    } }
}
