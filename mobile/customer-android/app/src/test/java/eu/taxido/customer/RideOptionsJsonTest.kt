package eu.taxido.customer

import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.feature.rideoptions.*
import eu.taxido.customer.feature.route.VehicleCategory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class RideOptionsJsonTest {
    private fun rejected(body: String) {
        try { RideOptionsJson.parse(body); fail("Invalid ride options accepted: $body") }
        catch (error: AuthException) { assertEquals(Failure.PROTOCOL, error.failure) }
    }

    // ---- request ----
    @Test fun requestContainsOnlyPublicContractKeys() {
        val json = Json.parseToJsonElement(RideOptionsRequest(ridePickup, rideDropoff).json()).jsonObject
        assertEquals(setOf("pickup", "dropoff"), json.keys)
        assertFalse(json.containsKey("serviceType")); assertFalse(json.containsKey("vehicleCategory"))
        assertEquals("48.1486", json.getValue("pickup").jsonObject.getValue("latitude").toString())
    }

    @Test fun requestCarriesProvenanceLabelsInPointOrder() {
        val request = RideOptionsRequest(ridePickup, rideDropoff,
            listOf(RideOptionsLabel("GPS"), RideOptionsLabel("PLACES", "ChIJ_abc-123")))
        val json = Json.parseToJsonElement(request.json()).jsonObject
        assertFalse(json.containsKey("stops"))
        val labels = json.getValue("labels").jsonArray.map { it.jsonObject }
        assertEquals(2, labels.size)
        assertEquals("\"GPS\"", labels[0].getValue("source").toString()); assertNull(labels[0]["placeId"])
        assertEquals("\"ChIJ_abc-123\"", labels[1].getValue("placeId").toString())
    }

    @Test fun invalidRequestsAreRejectedBeforeAnyNetworkCall() {
        fun bad(block: () -> Unit) { try { block(); fail("Accepted") } catch (_: IllegalArgumentException) { } }
        bad { RideOptionsRequest(ridePickup, ridePickup) }
        bad { RideOptionsRequest(ridePickup, rideDropoff, labels = listOf(RideOptionsLabel("GPS"))) }
        bad { RideOptionsLabel("PLACES", "bad id!") }
        bad { RideOptionsLabel("GPS", "ChIJabc") }
        bad { RideOptionsLabel("FAKE") }
    }

    @Test fun largestValidRequestStaysWithinTheBackendBodyLimit() {
        val labels = List(2) { RideOptionsLabel("PLACES", "a".repeat(300)) }
        val body = RideOptionsRequest(ridePickup, rideDropoff, labels).json()
        assertTrue(body.toByteArray().size <= RideOptionsRequest.MAX_BODY_BYTES)
    }

    // ---- response ----
    @Test fun parsesFourCategoriesWithExactDecimalPricesAndAvailability() {
        val estimate = RideOptionsJson.parse(rideOptionsBody())
        assertEquals(VehicleCategory.entries, estimate.options.map { it.category })
        assertEquals("8.90", estimate.option(VehicleCategory.ECONOMY).grossTotal!!.toPlainString())
        assertEquals("14.2", estimate.option(VehicleCategory.XXL).grossTotal!!.toPlainString())
        assertEquals(RideAvailability.SERVICE_NOT_READY, estimate.option(VehicleCategory.ECONOMY).availability)
        assertEquals(RideAvailability.NO_NEARBY_DRIVER, estimate.option(VehicleCategory.BUSINESS).availability)
        val unpriced = estimate.option(VehicleCategory.FIRST_CLASS)
        assertNull(unpriced.grossTotal); assertNull(unpriced.currency); assertFalse(unpriced.priced)
        assertEquals("12000.5", estimate.route.distanceMeters.toPlainString())
        assertEquals("google_routes", estimate.route.provider); assertTrue(estimate.route.googleRoute)
        assertNull(estimate.route.road); assertNull(estimate.route.operationalPoints)
        assertEquals(90, estimate.lifetime.seconds)
    }

    @Test fun missingUnpricedFieldsAndRoadGeometryAreAccepted() {
        val body = rideOptionsBody(categories = """
          {"category":"ECONOMY","grossTotal":1.5,"currency":"EUR","availability":"CANDIDATE_DETECTED"},
          {"category":"BUSINESS","availability":"UNPRICED"},
          {"category":"FIRST_CLASS","availability":"UNPRICED"},
          {"category":"XXL","availability":"UNPRICED"}""",
            route = """{"distanceMeters":10,"durationSeconds":1,"provider":"fixture_google_nationwide","encodedPolyline":"_p~iF~ps|U_ulLnnqC_mqNvxq`@"}""")
        val estimate = RideOptionsJson.parse(body)
        assertEquals(RideAvailability.CANDIDATE_DETECTED, estimate.option(VehicleCategory.ECONOMY).availability)
        assertNotNull(estimate.route.road)
    }

    @Test fun parsesOperationalRequestWhenPresent() {
        val route = """{"distanceMeters":10,"durationSeconds":1,"provider":"google_x","operationalRequest":
          {"pickup":{"latitude":48.1,"longitude":17.1},"dropoff":{"latitude":48.2,"longitude":17.2},"stops":[]}}"""
        assertEquals(2, RideOptionsJson.parse(rideOptionsBody(route = route)).route.operationalPoints!!.size)
    }

    @Test fun rejectsAGuaranteedAcceptanceAndMalformedEnvelope() {
        rejected(rideOptionsBody(guaranteed = "true"))
        rejected(rideOptionsBody(guaranteed = "\"false\""))
        rejected("{}"); rejected("not json"); rejected(""); rejected("[]")
        rejected(rideOptionsBody().replace("\"calculatedAt\"", "\"calculatedAtX\""))
        rejected(rideOptionsBody().replace("\"acceptanceGuaranteed\":false", "\"acceptanceGuaranteed\":false,\"acceptanceGuaranteed\":false"))
    }

    @Test fun enforcesServerEstimateLifetimeBounds() {
        rejected(rideOptionsBody(expiresAt = rideNow))
        rejected(rideOptionsBody(expiresAt = rideNow.minusSeconds(1)))
        rejected(rideOptionsBody(expiresAt = rideNow.plusSeconds(121)))
        RideOptionsJson.parse(rideOptionsBody(expiresAt = rideNow.plusSeconds(120)))
        RideOptionsJson.parse(rideOptionsBody(expiresAt = rideNow.plusSeconds(5)))
        rejected(rideOptionsBody().replace("2026-12-21T10:00:00Z", "yesterday"))
    }

    @Test fun rejectsIncompleteDuplicateOrUnknownCategories() {
        val one = """{"category":"ECONOMY","grossTotal":8.90,"currency":"EUR","availability":"AVAILABILITY_UNKNOWN"}"""
        rejected(rideOptionsBody(categories = one))
        rejected(rideOptionsBody(categories = listOf(one, one, one, one).joinToString(",")))
        rejected(rideOptionsBody().replace("XXL", "LIMO"))
        rejected(rideOptionsBody().replace("SERVICE_NOT_READY", "AVAILABLE"))
        rejected(rideOptionsBody().replace("\"availability\":\"UNPRICED\"", "\"availability\":\"AVAILABILITY_UNKNOWN\""))
    }

    @Test fun rejectsInconsistentOrUnsafePrices() {
        fun price(change: (String) -> String) = rejected(rideOptionsBody().let(change))
        price { it.replace("\"grossTotal\":8.90", "\"grossTotal\":\"8.90\"") }
        price { it.replace("\"grossTotal\":8.90", "\"grossTotal\":8.901") }
        price { it.replace("\"grossTotal\":8.90", "\"grossTotal\":0") }
        price { it.replace("\"grossTotal\":8.90", "\"grossTotal\":-1") }
        price { it.replace("\"grossTotal\":8.90", "\"grossTotal\":null") }
        price { it.replace("\"currency\":\"EUR\",\"availability\":\"SERVICE_NOT_READY\"", "\"currency\":\"USD\",\"availability\":\"SERVICE_NOT_READY\"") }
        price { it.replace("\"currency\":\"EUR\",\"availability\":\"SERVICE_NOT_READY\"", "\"currency\":null,\"availability\":\"SERVICE_NOT_READY\"") }
        price { it.replace("\"grossTotal\":null,\"currency\":null", "\"grossTotal\":1.00,\"currency\":null") }
        price { it.replace("\"grossTotal\":null,\"currency\":null", "\"grossTotal\":null,\"currency\":\"EUR\"") }
    }

    @Test fun rejectsInvalidRouteSummary() {
        rejected(rideOptionsBody(route = """{"distanceMeters":0,"durationSeconds":900,"provider":"google_routes"}"""))
        rejected(rideOptionsBody(route = """{"distanceMeters":10000001,"durationSeconds":900,"provider":"google_routes"}"""))
        rejected(rideOptionsBody(route = """{"distanceMeters":10,"durationSeconds":604801,"provider":"google_routes"}"""))
        rejected(rideOptionsBody(route = """{"distanceMeters":10,"durationSeconds":9,"provider":"bad provider!"}"""))
        rejected(rideOptionsBody(route = """{"distanceMeters":10,"durationSeconds":9}"""))
        rejected(rideOptionsBody(route = """{"distanceMeters":10,"durationSeconds":9,"provider":"p","encodedPolyline":"!!"}"""))
        rejected(rideOptionsBody(route = """{"distanceMeters":10,"durationSeconds":9,"provider":"p","operationalRequest":{"pickup":{"latitude":1,"longitude":1}}}"""))
    }

    @Test fun parsedValueNeverLeaksInToString() {
        assertEquals("RideOptionsEstimate[redacted]", RideOptionsJson.parse(rideOptionsBody()).toString())
        assertEquals("RideOptionsRequest[redacted]", RideOptionsRequest(ridePickup, rideDropoff).toString())
    }

    @Test fun snapshotValidityFollowsServerExpiryAndNeverExtendsIt() {
        val estimate = RideOptionsJson.parse(rideOptionsBody())
        val onTime = RideEstimateSnapshot(estimate, rideNow.plusSeconds(1))
        assertEquals(rideNow.plusSeconds(90), onTime.validUntil)
        assertFalse(onTime.expired(rideNow.plusSeconds(89))); assertTrue(onTime.expired(rideNow.plusSeconds(90)))
        // Device clock behind the server: arrival time + lifetime must not outlive the server expiry.
        val early = RideEstimateSnapshot(estimate, rideNow.minusSeconds(600))
        assertEquals(rideNow.minusSeconds(510), early.validUntil)
        // Device clock ahead of the server: already expired on arrival (safe).
        assertTrue(RideEstimateSnapshot(estimate, rideNow.plusSeconds(200)).expired(rideNow.plusSeconds(200)))
    }
}
