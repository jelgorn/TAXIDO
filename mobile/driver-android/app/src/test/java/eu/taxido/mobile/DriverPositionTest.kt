package eu.taxido.mobile

import eu.taxido.mobile.core.navigation.google.heading
import org.junit.Assert.assertEquals
import org.junit.Test

class DriverPositionTest {
    @Test fun markerTurnsOnlyWhenTheCarReallyMoves() {
        assertEquals(90f, heading(10f, true, 90f, 5f))
        assertEquals(10f, heading(10f, true, 90f, 0.3f))
        assertEquals(10f, heading(10f, false, 0f, 5f))
    }
}
