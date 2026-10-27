package eu.taxido.mobile

import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import org.junit.Assert.*
import org.junit.Test

class DriverJsonTest {
    private val f = DriverFixtures
    private fun protocol(block: () -> Unit) { try { block(); fail() } catch (e: AuthException) { assertEquals(Failure.PROTOCOL, e.failure) } }
    @Test fun strictProfileVehicleAssignmentsAndNullableTimestamps() {
        assertEquals(f.driver, DriverJson.driver(f.profile, f.account).driverId)
        assertEquals(Approval.APPROVED, DriverJson.vehicle(f.car).approvalStatus)
        assertNull(DriverJson.vehicles(f.assignments).single().endedAt)
        assertNull(DriverJson.driver(f.profile.replace("\"approvedAt\":\"${f.time}\"", "\"approvedAt\":null"), f.account).approvedAt)
        for (body in listOf(f.profile.replace(f.driver.toString(), "1-1-1-1-1"), f.profile.replace("APPROVED", "UNKNOWN"),
            f.profile.replace("true", "\"true\""), f.profile.replace(f.time.toString(), "2026-02-30T12:00:00Z"), f.profile.replace("\"approvedAt\":\"${f.time}\",", "")))
            protocol { DriverJson.driver(body, f.account) }
        protocol { DriverJson.driver(f.profile, f.driver) }
        for (body in listOf(f.car.replace("ECONOMY", "VAN"), f.car.replace(":4", ":\"4\""), f.car.replace("APPROVED", "READY"))) protocol { DriverJson.vehicle(body) }
        protocol { DriverJson.vehicles(f.assignments.replace("\"endedAt\":null", "\"endedAt\":false")) }
    }
    @Test fun offerPageAndReceiptRequireOriginalIdentifiersAndKnownStates() {
        assertTrue(DriverJson.page(f.page(), 0, 20).items.single().actionable)
        assertEquals(f.booking, DriverJson.acceptance(f.acceptance, f.intent()).bookingId)
        assertEquals("ASSIGNED", DriverJson.active(f.active, f.driver).status)
        protocol { DriverJson.page(f.page(), 1, 20) }
        protocol { DriverJson.offer(f.offer().replace("OFFERED", "UNKNOWN"), f.offer) }
        protocol { DriverJson.offer(f.offer().replace("48.12", "48.1234"), f.offer) }
        protocol { DriverJson.offer(f.offer().replace("APPROXIMATE_0_01_DEGREE", "EXACT"), f.offer) }
        protocol { DriverJson.offer(f.offer().replace("\"position\":0", "\"position\":2"), f.offer) }
        protocol { DriverJson.offer(f.offer(), f.driver) }
        protocol { DriverJson.acceptance(f.acceptance.replace(f.vehicle.toString(), f.driver.toString()), f.intent()) }
        protocol { DriverJson.acceptance(f.acceptance.replace("ASSIGNED", "ACCEPTED"), f.intent()) }
        protocol { DriverJson.active(f.active.replace("ASSIGNED", "COMPLETED"), f.driver) }
        protocol { DriverJson.active(f.active, f.account) }
    }
    @Test fun activeProjectionDiscardsExactStopsAndContact() {
        val value = DriverJson.active(f.active.replace("\"stops\":[]", "\"stops\":[{\"secret\":\"exact customer address\"}],\"customer\":{\"phoneNumber\":\"private\"}"), f.driver)
        assertFalse(value.toString().contains("private")); assertFalse(value.toString().contains("address"))
    }
    @Test fun queryIsEndpointScopedAndBounded() {
        OfferQuery(0, 20).validate("GET", "/api/v1/drivers/me/offers")
        for (block in listOf<() -> Unit>({ OfferQuery(-1) }, { OfferQuery(0, 101) }, { OfferQuery(10001) },
            { OfferQuery(0).validate("POST", "/api/v1/drivers/me/offers") }, { OfferQuery(0).validate("GET", "/api/v1/drivers/me") })) {
            try { block(); fail() } catch (_: IllegalArgumentException) { }
        }
    }
}
