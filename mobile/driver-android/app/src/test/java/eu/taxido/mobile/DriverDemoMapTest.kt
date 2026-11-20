package eu.taxido.mobile

import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.core.location.LocationSample
import eu.taxido.mobile.feature.ride.RideStop
import java.time.Instant
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DriverDemoMapTest {
    @Test fun onlyExactDocumentAndAllowedResourcesCanLoad() {
        assertTrue(allowedDriverMapRequest(DRIVER_MAP_PAGE, true))
        assertTrue(allowedDriverMapRequest("$DRIVER_MAP_ORIGIN/map-config.json", false))
        assertTrue(allowedDriverMapRequest("https://maps.googleapis.com/maps/api/js", false))
        for (url in listOf("$DRIVER_MAP_PAGE?next=x", "$DRIVER_MAP_ORIGIN/api/v1/web/auth/me",
            "$DRIVER_MAP_ORIGIN/_next/static/../../api/v1/web/auth/me", "https://maps.googleapis.com.evil.test/maps",
            "$DRIVER_MAP_ORIGIN/_next/static/%2e%2e/%2e%2e/api/v1/web/auth/me",
            "https://maps.googleapis.com:8443/maps", "file:///tmp/map.html", "http://127.0.0.1:8443/driver-demo-map")) {
            assertFalse(allowedDriverMapRequest(url, true))
            assertFalse(allowedDriverMapRequest(url, false))
        }
    }

    @Test fun mapMessagesCarryOnlyPresentationAndClearPreviousRide() {
        val fix = LocationSample(48.1, 17.1, 5.0, Instant.EPOCH, 1, 42.0)
        val state = DriverMapState(fix, listOf(RideStop(0, "PICKUP", 48.2, 17.2)), "abcd", false, 1)
        val json = Json.parseToJsonElement(mapMessage(state)).jsonObject
        assertEquals(setOf("vehicle", "stops", "route", "routeUnavailable", "recenter"), json.keys)
        assertEquals(setOf("lat", "lng", "heading"), json.getValue("vehicle").jsonObject.keys)
        val cleared = Json.parseToJsonElement(mapMessage(DriverMapState(null, emptyList(), null, false, 1))).jsonObject
        assertEquals(JsonNull, cleared["vehicle"]); assertEquals(JsonNull, cleared["route"])
        assertTrue(cleared.getValue("stops").jsonArray.isEmpty())
    }
}
