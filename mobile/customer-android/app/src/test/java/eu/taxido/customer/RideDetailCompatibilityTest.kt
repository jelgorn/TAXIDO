package eu.taxido.customer

import eu.taxido.customer.feature.booking.BookingJson
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Test

class RideDetailCompatibilityTest {
    @Test fun additiveRideDetailsKeepTheExistingBookingProjection() {
        val original = Json.parseToJsonElement(bookingBody()).jsonObject
        val labels = buildJsonObject {
            put("name", "Miesto nástupu"); put("formattedAddress", "Adresa vybraná zákazníkom")
            put("placeId", "fixture-place"); put("source", "PLACES"); put("verification", "UNVERIFIED")
        }
        val enriched = JsonObject(original + mapOf(
            "paymentMethod" to JsonPrimitive("CARD"),
            "stops" to JsonArray(original.getValue("stops").jsonArray.map { JsonObject(it.jsonObject + labels) }),
            "driver" to buildJsonObject { put("displayName", "Testovací vodič"); put("ratingCount", 0); put("ratingAverage", JsonNull) },
            "vehicle" to buildJsonObject { put("registrationNumber", "TEST001"); put("color", "Biela") },
            "payment" to buildJsonObject { put("status", "AUTHORIZED"); put("mode", "GOPAY"); put("environment", "SANDBOX") },
            "rating" to JsonNull
        ))
        val parsed = BookingJson.view(enriched.toString())
        assertEquals("Adresa vybraná zákazníkom", parsed.stops.first().formattedAddress)
        assertEquals(BookingJson.view(bookingBody().replace("\"CASH\"", "\"CARD\"")),
            parsed.copy(stops = parsed.stops.map { it.copy(name = null, formattedAddress = null) }))
    }

    @Test fun addressSummariesDoNotChangeHistoryPaginationOrExistingItems() {
        val original = Json.parseToJsonElement(bookingPage()).jsonObject
        val enriched = JsonObject(original + ("items" to JsonArray(original.getValue("items").jsonArray.map {
            JsonObject(it.jsonObject + ("stops" to buildJsonArray {
                add(buildJsonObject { put("position", 0); put("kind", "PICKUP"); put("name", "Miesto"); put("formattedAddress", JsonNull) })
                add(buildJsonObject { put("position", 1); put("kind", "DROPOFF"); put("name", JsonNull); put("formattedAddress", "Cieľová adresa") })
            }))
        })))
        val parsed = BookingJson.page(enriched.toString())
        assertEquals("Cieľová adresa", parsed.items.single().stops.last().formattedAddress)
        assertEquals(BookingJson.page(bookingPage()), parsed.copy(items = parsed.items.map { it.copy(stops = emptyList()) }))
    }
}
