package eu.taxido.mobile

import eu.taxido.mobile.core.navigation.google.PositionAge
import eu.taxido.mobile.core.navigation.google.heading
import eu.taxido.mobile.core.navigation.google.positionAge
import eu.taxido.mobile.core.navigation.google.turned
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DriverPositionTest {
    @Test fun markerTurnsOnlyWhenTheCarReallyMoves() {
        assertEquals(90f, heading(10f, true, 90f, 5f))
        assertEquals(10f, heading(10f, true, 90f, 0.3f))
        assertEquals(10f, heading(10f, false, 0f, 5f))
    }

    @Test fun headingIsUnknownUntilTheCarMoves() {
        assertNull(heading(null, false, 0f, 5f))
        assertNull(heading(null, true, 0f, 0.3f))
        assertEquals(0f, heading(null, true, 0f, 5f))
    }

    @Test fun rotationTakesTheShorterWayAcrossNorth() {
        assertEquals(0f, turned(350f, 10f, .5f), .001f)
        assertEquals(355f, turned(10f, 340f, .5f), .001f)
        assertEquals(10f, turned(350f, 10f, 1f), .001f)
        assertEquals(135f, turned(90f, 180f, .5f), .001f)
        assertEquals(350f, turned(350f, 10f, 0f), .001f)
    }

    @Test fun oldPositionIsMarkedAndThenRemoved() {
        fun seconds(value: Long) = positionAge(value * 1_000_000_000L)
        assertEquals(PositionAge.CURRENT, seconds(3))
        assertEquals(PositionAge.STALE, seconds(15))
        assertEquals(PositionAge.STALE, seconds(119))
        assertEquals(PositionAge.LOST, seconds(120))
    }
}
