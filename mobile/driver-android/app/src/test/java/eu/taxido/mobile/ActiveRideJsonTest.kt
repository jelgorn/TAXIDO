package eu.taxido.mobile

import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.offers.DriverOperation
import eu.taxido.mobile.feature.ride.*
import org.junit.Assert.*
import org.junit.Test

class ActiveRideJsonTest {
    private val f = DriverFixtures; private val r = RideFixtures
    private fun protocol(block: () -> Unit) { try { block(); fail("Expected protocol rejection") } catch (e: AuthException) { assertEquals(Failure.PROTOCOL, e.failure) } }
    @Test fun exactStopsAndLifecycleTimestampsFollowJavaRecords() {
        for (status in RideStatus.entries) {
            val ride = ActiveRideJson.ride(r.ride(status.name), f.driver)
            assertEquals(status, ride.status); assertEquals(listOf("PICKUP", "VIA", "DROPOFF"), ride.stops.map { it.kind })
            assertEquals(48.123456, ride.stops.first().latitude, 0.0)
            assertFalse(ride.toString().contains("48.123456")); assertFalse(ride.stops.toString().contains("48.123456"))
        }
        ActiveRideJson.ride(r.ride("ARRIVED"), f.driver, r.intent(DriverOperation.ARRIVE))
        ActiveRideJson.ride(r.ride("IN_PROGRESS"), f.driver, r.intent(DriverOperation.START))
    }
    @Test fun expiredRouteKeepsIdentityAndActiveStatus() {
        val body = r.ride("IN_PROGRESS")
            .replace(",\"routeExpiresAt\":\"${r.routeExpiresAt}\"", "")
            .replace(Regex("""("(latitude|longitude)":)-?[0-9.]+""")) { "${it.groupValues[1]}null" }
        val ride = ActiveRideJson.ride(body, f.driver)
        assertEquals(RideStatus.IN_PROGRESS, ride.status)
        assertEquals(f.booking, ride.bookingId)
        assertTrue(ride.stops.isEmpty())
        val missingDeadline = r.ride().replace(",\"routeExpiresAt\":\"${r.routeExpiresAt}\"", "")
        protocol { ActiveRideJson.ride(missingDeadline, f.driver) }
    }

    @Test fun invalidStopOrderPositionsTypesAndCoordinateRangesAreRejected() {
        for ((old, replacement) in listOf("\"position\":1" to "\"position\":0", "\"position\":2" to "\"position\":3",
            "\"PICKUP\"" to "\"VIA\"", "\"DROPOFF\"" to "\"PICKUP\"", "\"VIA\"" to "\"PICKUP\"",
            "48.123456" to "91", "17.123456" to "-181", "48.123456" to "\"48.123456\"", "48.123456" to "true",
            "48.123456" to "null", "48.123456" to "1e999", "\"position\":1" to "\"position\":\"1\""))
            protocol { ActiveRideJson.ride(r.ride().replace(old, replacement), f.driver) }
        protocol { ActiveRideJson.ride(r.ride().replace(Regex("\"stops\":.*"), "\"stops\":[]}"), f.driver) }
    }
    @Test fun invalidIdentityStatusMissingFieldsAndCalendarTimesFailClosed() {
        val value = r.ride("IN_PROGRESS")
        for (body in listOf(value.replace("IN_PROGRESS", "COMPLETED"), value.replace(r.started.toString(), r.arrived.minusNanos(1).toString()),
            value.replace(r.arrived.toString(), "2026-02-30T12:00:00Z"), value.replace("\"arrivedAt\":\"${r.arrived}\",", ""),
            value.replace(f.booking.toString(), "1-1-1-1-1"))) protocol { ActiveRideJson.ride(body, f.driver) }
        protocol { ActiveRideJson.ride(r.ride("ASSIGNED").replace("\"arrivedAt\":null", "\"arrivedAt\":\"${r.arrived}\""), f.driver) }
        protocol { ActiveRideJson.ride(r.ride("ARRIVED").replace("\"startedAt\":null", "\"startedAt\":\"${r.started}\""), f.driver) }
        protocol { ActiveRideJson.ride(r.ride(), f.account) }
        protocol { ActiveRideJson.ride(r.ride("ARRIVED", r.nextBooking), f.driver, r.intent(DriverOperation.ARRIVE)) }
        protocol { ActiveRideJson.ride(r.ride("ARRIVED").replace(f.vehicle.toString(), f.account.toString()), f.driver, r.intent(DriverOperation.ARRIVE)) }
    }
    @Test fun contactIsCorrelatedAndPhoneUsesTheActualBackendContract() {
        val snapshot = ActiveRideJson.ride(r.ride(), f.driver)
        val contact = ActiveRideJson.contact(r.contact(), snapshot)
        assertEquals(f.booking, contact.bookingId); assertFalse(contact.toString().contains(contact.name)); assertFalse(contact.toString().contains(contact.phoneNumber))
        // CustomerController permits seven digits after '+', not the web's historically stricter eight.
        ActiveRideJson.contact(r.contact().replace("+421900000001", "+1234567"), snapshot)
        for (body in listOf(r.contact(r.nextBooking), r.contact().replace("+421900000001", "tel:unsafe"), r.contact().replace("+421900000001", "+123456"),
            r.contact().replace("Synthetic I22", "bad\\nname"), r.contact().replace("Synthetic I22", ""))) protocol { ActiveRideJson.contact(body, snapshot) }
    }
    @Test fun completionRequiresOriginalIdentityFlagAndOrderedServerTimes() {
        assertEquals(r.completed, ActiveRideJson.completion(r.completion(), r.intent()).completedAt)
        for (body in listOf(r.completion(r.nextBooking), r.completion().replace(f.driver.toString(), f.account.toString()),
            r.completion().replace(f.vehicle.toString(), f.account.toString()), r.completion().replace("COMPLETED", "IN_PROGRESS"),
            r.completion().replace("\"completed\":true", "\"completed\":false"), r.completion().replace("\"completed\":true", "\"completed\":\"true\""),
            r.completion().replace(",\"completed\":true", ""), r.completion().replace(r.completed.toString(), r.started.minusNanos(1).toString()),
            r.completion().replace(r.arrived.toString(), r.started.plusNanos(1).toString()))) protocol { ActiveRideJson.completion(body, r.intent()) }
    }
}
