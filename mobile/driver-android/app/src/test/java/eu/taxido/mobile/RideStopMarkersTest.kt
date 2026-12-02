package eu.taxido.mobile

import eu.taxido.mobile.core.navigation.google.RideStopMarkers
import eu.taxido.mobile.core.navigation.google.StopPin
import eu.taxido.mobile.feature.ride.ActiveRideJson
import eu.taxido.mobile.feature.ride.RideStatus
import org.junit.Assert.*
import org.junit.Test

class RideStopMarkersTest {
    private class Marker(var pin: StopPin)
    private val ride = ActiveRideJson.ride(RideFixtures.ride(), DriverFixtures.driver)
    private val active = mutableListOf<Marker>()
    private val updates = mutableListOf<Marker>()
    private val markers = RideStopMarkers(
        add = { pin -> Marker(pin).also(active::add) },
        update = { marker, _, pin -> marker.pin = pin; updates += marker },
        remove = { marker -> check(active.remove(marker)) })

    @Test fun refreshPhaseAndAddressChangesKeepTheSameMarkerObjects() {
        markers.render(ride)
        val initial = active.toList()
        markers.render(ride.copy(status = RideStatus.ARRIVED,
            stops = ride.stops.map { it.copy(formattedAddress = "Updated address") }))
        assertEquals(ride.stops.size, active.size)
        assertEquals(initial, active)
        assertTrue(updates.isEmpty())
    }

    @Test fun moveAddRemoveAndOwnershipChangesReconcileOnlyTheAffectedMarkers() {
        markers.render(ride)
        val initial = active.toList()
        val moved = ride.stops.first().copy(latitude = 49.0)
        val added = ride.stops.last().copy(position = ride.stops.last().position + 1)
        val changed = ride.copy(stops = listOf(moved, added))
        markers.render(changed)
        assertEquals(listOf(initial.first()), updates)
        assertSame(initial.first(), active.first())
        assertEquals(49.0, active.first().pin.latitude, 0.0)
        assertEquals(2, active.size)
        assertFalse(initial.last() in active)
        val afterMove = active.toList()
        markers.render(changed.copy(bookingId = RideFixtures.nextBooking))
        assertEquals(2, active.size)
        assertTrue(active.none { it in afterMove })
        markers.render(null)
        assertTrue(active.isEmpty())
    }

    @Test fun changingDriverOrVehicleWithSameBookingReplacesMarkers() {
        markers.render(ride)
        var previous = active.toList()
        val differentDriver = ride.copy(driverId = RideFixtures.nextBooking)
        for (next in listOf(differentDriver, differentDriver.copy(vehicleId = RideFixtures.nextBooking))) {
            markers.render(next)
            assertEquals(ride.stops.size, active.size)
            assertTrue(active.none { it in previous })
            assertTrue(updates.isEmpty())
            previous = active.toList()
        }
    }
}
