package eu.taxido.customer

import eu.taxido.customer.feature.booking.BookingJson
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RideDetailCompatibilityTest {
    @Test fun completedBookingRetainsStopsAndPriceWithoutPlannedGeometry() {
        val original = Json.parseToJsonElement(customerDetailBody()).jsonObject
        val withGeometry = BookingJson.view(JsonObject(original + ("routeGeometry" to buildJsonObject {
            put("provider", "fixture_google_routes")
            put("encodedPolyline", "_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        })).toString())
        assertNotNull(withGeometry.routeGeometry)
        assertEquals(withGeometry.copy(routeGeometry = null), BookingJson.view(original.toString()))
    }

    @Test fun missingStopsPreserveHistoryAndPrice() {
        val original = Json.parseToJsonElement(customerDetailBody()).jsonObject
        val stops = JsonArray(original.getValue("stops").jsonArray.map {
            JsonObject(it.jsonObject + mapOf("latitude" to JsonNull, "longitude" to JsonNull))
        })
        val ride = BookingJson.view(JsonObject(original + ("stops" to stops)).toString())
        assertEquals(BookingJson.view(original.toString()).price, ride.price)
        assertTrue(ride.stops.all { it.coordinates == null })
        val partial = JsonArray(listOf(stops.first()) + original.getValue("stops").jsonArray.drop(1))
        assertThrows(eu.taxido.customer.core.network.AuthException::class.java) {
            BookingJson.view(JsonObject(original + ("stops" to partial)).toString())
        }
    }

    @Test fun terminalSnapshotAndRatingAreTypedAndThePhotoIsBoundToTheBooking() {
        val body = customerDetailBody(rating = 4, photo = true)
        val ride = BookingJson.view(body)
        assertEquals("Testovací vodič", ride.driver?.name)
        assertTrue(ride.driver!!.hasPhoto)
        assertEquals("Biela", ride.vehicle?.color)
        assertEquals(4, ride.rating)
        assertFalse(ride.driver.toString().contains("Testovací"))
        assertFalse(ride.canRate())
        assertTrue(BookingJson.view(customerDetailBody()).canRate())
        for (bad in listOf(body.replace("/$bookingId/driver-image", "/${java.util.UUID.randomUUID()}/driver-image"),
            body.replace("\"rating\":4", "\"rating\":\"4\""), body.replace("\"ratingCount\":2", "\"ratingCount\":0"))) {
            assertThrows(eu.taxido.customer.core.network.AuthException::class.java) { BookingJson.view(bad) }
        }
        val aborted = BookingJson.view(customerDetailBody("ABORTED"))
        assertNotNull(aborted.driver); assertFalse(aborted.canRate())
    }
    @Test fun additiveRideDetailsKeepTheExistingBookingProjection() {
        val original = Json.parseToJsonElement(bookingBody()).jsonObject
        val labels = buildJsonObject {
            put("name", "Miesto nástupu"); put("formattedAddress", "Adresa vybraná zákazníkom")
            put("placeId", JsonNull); put("source", "MAP"); put("verification", "UNVERIFIED")
        }
        val enriched = JsonObject(original + mapOf(
            "paymentMethod" to JsonPrimitive("CARD"),
            "stops" to JsonArray(original.getValue("stops").jsonArray.map { JsonObject(it.jsonObject + labels) }),
            "driver" to buildJsonObject { put("displayName", "Testovací vodič"); put("ratingCount", 0); put("ratingAverage", JsonNull) },
            "vehicle" to buildJsonObject { put("registrationNumber", "TEST001"); put("color", "Biela") },
            "payment" to buildJsonObject {
                put("bookingId", original.getValue("bookingId")); put("method", "CARD"); put("amount", JsonPrimitive("2.46".toBigDecimal())); put("currency", "EUR")
                put("status", "AUTHORIZED"); put("mode", "GOPAY"); put("environment", "SANDBOX")
            },
            "rating" to JsonNull
        ))
        val parsed = BookingJson.view(enriched.toString())
        assertEquals("Adresa vybraná zákazníkom", parsed.stops.first().formattedAddress)
        assertEquals("AUTHORIZED", parsed.payment!!.status); assertEquals("SANDBOX", parsed.payment.environment)
        assertEquals(BookingJson.view(bookingBody().replace("\"CASH\"", "\"CARD\"")),
            parsed.copy(stops = parsed.stops.map { it.copy(name = null, formattedAddress = null) }, payment = null))
        for (receipt in listOf(enriched.toString().replace("\"amount\":2.46", "\"amount\":2.47"),
            enriched.toString().replace("\"currency\":\"EUR\"", "\"currency\":\"CZK\""),
            enriched.toString().replace("AUTHORIZED", "CAPTURED"))) {
            assertThrows(eu.taxido.customer.core.network.AuthException::class.java) { BookingJson.view(receipt) }
        }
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

internal fun customerDetailBody(status: String = "COMPLETED", rating: Int? = null, photo: Boolean = false): String {
    val original = Json.parseToJsonElement(lifecycleBody(status)).jsonObject
    return JsonObject(original + mapOf(
        "driver" to buildJsonObject {
            put("driverId", "00000000-0000-4000-8000-000000000021")
            put("displayName", "Testovací vodič")
            put("profileImageReference", if (photo) JsonPrimitive("/api/v1/bookings/$bookingId/driver-image") else JsonNull)
            put("ratingAverage", JsonPrimitive("4.50".toBigDecimal())); put("ratingCount", 2)
        },
        "vehicle" to buildJsonObject {
            put("vehicleId", "00000000-0000-4000-8000-000000000022")
            put("brand", "Skutočná značka"); put("model", "Test"); put("color", "Biela")
            put("registrationNumber", "TEST001"); put("category", "ECONOMY")
        },
        "rating" to (rating?.let(::JsonPrimitive) ?: JsonNull)
    )).toString()
}
