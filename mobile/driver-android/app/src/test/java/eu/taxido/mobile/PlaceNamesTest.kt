package eu.taxido.mobile

import eu.taxido.mobile.core.location.areaName
import eu.taxido.mobile.core.location.streetName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaceNamesTest {
    @Test fun `an offer area never carries a street and a ride stop keeps street and city`() {
        assertEquals("Petržalka, Bratislava", areaName("Petržalka", "Bratislava"))
        assertEquals("Ružomberok", areaName("Ružomberok", "Ružomberok"))
        assertNull(areaName(null, " "))
        assertEquals("Hlavná 5, Košice", streetName("Hlavná", "5", "Košice"))
        assertEquals("Košice", streetName(null, "5", "Košice"))
        assertNull(streetName(null, "5", null))
    }
}
