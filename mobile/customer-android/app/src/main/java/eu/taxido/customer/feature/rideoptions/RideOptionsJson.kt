package eu.taxido.customer.feature.rideoptions

import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.network.parseContractObject
import eu.taxido.customer.feature.quote.decodeRoutePolyline
import eu.taxido.customer.feature.route.Coordinates
import eu.taxido.customer.feature.route.VehicleCategory
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Strict parser of PublicRideOptionsService.Result. Any deviation is Failure.PROTOCOL; no estimate is ever guessed. */
object RideOptionsJson {
    private val MAX_LIFETIME: Duration = Duration.ofSeconds(120)
    private val MONEY_MAX = BigDecimal("9999999999999999.99")
    private val token = Regex("[A-Za-z0-9_-]{43}")
    private val provider = Regex("[A-Za-z0-9_-]{1,64}")

    fun parse(body: String): RideOptionsEstimate = try {
        val root = parseContractObject(body)
        require(!root.flag("acceptanceGuaranteed"))
        val calculated = Instant.parse(root.text("calculatedAt"))
        val expires = Instant.parse(root.text("expiresAt"))
        require(expires.isAfter(calculated) && Duration.between(calculated, expires) <= MAX_LIFETIME)

        val route = root.getValue("route").jsonObject
        val providerId = route.text("provider")
        require(providerId.matches(provider))
        val road = route.optionalText("encodedPolyline")?.let { requireNotNull(decodeRoutePolyline(it)) }
        val operational = route.optionalObject("operationalRequest")?.let { points(it) }
        if (operational != null) require(operational.zipWithNext().none { (a, b) -> a == b })
        val summary = RideRouteSummary(route.decimal("distanceMeters", BigDecimal("10000000"), 3),
            route.decimal("durationSeconds", BigDecimal("604800"), 3), providerId, road, operational)

        val raw = root.getValue("categories").jsonArray
        require(raw.size == VehicleCategory.entries.size)
        val parsed = raw.map { option(it.jsonObject) }
        require(parsed.map { it.category }.toSet().size == VehicleCategory.entries.size)
        RideOptionsEstimate(calculated, expires, summary, VehicleCategory.entries.map { c -> parsed.first { it.category == c } },
            root.optionalText("offerToken")?.also { require(it.matches(token)) })
    } catch (_: Exception) { throw AuthException(Failure.PROTOCOL) }

    private fun option(value: JsonObject): RideOptionEstimate {
        val category = VehicleCategory.entries.first { it.name == value.text("category") }
        val availability = RideAvailability.entries.first { it.name == value.text("availability") }
        val gross = value["grossTotal"]
        val currency = value["currency"]
        return if (availability == RideAvailability.UNPRICED) {
            require((gross == null || gross is JsonNull) && (currency == null || currency is JsonNull))
            RideOptionEstimate(category, null, null, availability)
        } else {
            require(value.text("currency") == "EUR")
            RideOptionEstimate(category, value.decimal("grossTotal", MONEY_MAX, 2), "EUR", availability)
        }
    }

    private fun points(value: JsonObject): List<Coordinates> =
        listOf(point(value.getValue("pickup")), point(value.getValue("dropoff"))).also {
            require((value["stops"]?.jsonArray?.size ?: 0) == 0)
        }

    private fun point(element: JsonElement): Coordinates {
        val point = element.jsonObject
        fun plain(name: String): String {
            val raw = point.getValue(name).jsonPrimitive
            require(raw !is JsonNull && !raw.isString && raw.content.length <= 32)
            return raw.content.toBigDecimal().stripTrailingZeros().also {
                require(it.precision() <= 18 && it.scale() <= 7 && it.scale() >= -3)
            }.toPlainString()
        }
        return requireNotNull(Coordinates.parse(plain("latitude"), plain("longitude")))
    }

    private fun JsonObject.text(name: String): String {
        val primitive = getValue(name).jsonPrimitive
        require(primitive !is JsonNull && primitive.isString)
        return primitive.content
    }

    private fun JsonObject.optionalText(name: String): String? {
        val element = this[name]
        if (element == null || element is JsonNull) return null
        return text(name)
    }

    private fun JsonObject.optionalObject(name: String): JsonObject? {
        val element = this[name]
        if (element == null || element is JsonNull) return null
        return element.jsonObject
    }

    private fun JsonObject.flag(name: String): Boolean {
        val primitive = getValue(name).jsonPrimitive
        require(primitive !is JsonNull && !primitive.isString && (primitive.content == "true" || primitive.content == "false"))
        return primitive.content == "true"
    }

    private fun JsonObject.decimal(name: String, max: BigDecimal, scale: Int): BigDecimal {
        val primitive = getValue(name).jsonPrimitive
        require(primitive !is JsonNull && !primitive.isString && primitive.content.length <= 40)
        val value = primitive.content.toBigDecimal()
        require(value.signum() > 0 && value <= max && value.stripTrailingZeros().scale() <= scale)
        return value
    }
}
