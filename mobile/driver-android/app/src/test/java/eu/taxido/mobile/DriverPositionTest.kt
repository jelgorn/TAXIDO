package eu.taxido.mobile

import eu.taxido.mobile.core.navigation.google.Heading
import eu.taxido.mobile.core.navigation.google.PositionAge
import eu.taxido.mobile.core.navigation.google.heading
import eu.taxido.mobile.core.navigation.google.positionAge
import eu.taxido.mobile.core.navigation.google.turned
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DriverPositionTest {
    private fun seconds(value: Long) = value * 1_000_000_000L
    private fun next(previous: Heading?, speed: Float, bearing: Float, at: Long, hasBearing: Boolean = true) =
        heading(previous, hasBearing, bearing, speed, seconds(at))

    @Test fun markerTurnsOnlyWhenTheCarReallyMoves() {
        val driving = next(null, 5f, 10f, 0)
        assertEquals(90f, next(driving, 5f, 90f, 1)?.degrees)
        assertEquals(10f, next(driving, 0.3f, 90f, 1)?.degrees)
        assertEquals(10f, next(driving, 5f, 0f, 1, hasBearing = false)?.degrees)
    }

    @Test fun headingIsUnknownUntilTheCarClearlyMoves() {
        assertNull(next(null, 5f, 0f, 0, hasBearing = false))
        assertNull(next(null, 0.3f, 0f, 0))
        assertNull(next(null, 1.5f, 0f, 0))
        assertEquals(0f, next(null, 2f, 0f, 0)?.degrees)
    }

    @Test fun crawlingKeepsTheArrowAndTurnsIt() {
        var known = next(null, 3f, 10f, 0)
        for (second in 1L..600L) known = next(known, if (second % 2 == 0L) 1.2f else 1.8f, 20f, second)
        assertEquals(20f, known?.degrees)
    }

    @Test fun aLongStandReturnsToTheDotOnce() {
        val driving = next(null, 5f, 45f, 0)
        assertEquals(45f, next(driving, 0f, 200f, 179)?.degrees)
        val parked = next(driving, 0f, 200f, 180)
        assertNull(parked)
        assertNull(next(parked, 1.5f, 200f, 181))
        assertEquals(200f, next(parked, 2.5f, 200f, 182)?.degrees)
    }

    @Test fun rotationTakesTheShorterWayAcrossNorth() {
        assertEquals(0f, turned(350f, 10f, .5f), .001f)
        assertEquals(355f, turned(10f, 340f, .5f), .001f)
        assertEquals(10f, turned(350f, 10f, 1f), .001f)
        assertEquals(135f, turned(90f, 180f, .5f), .001f)
        assertEquals(350f, turned(350f, 10f, 0f), .001f)
    }

    @Test fun oldPositionIsMarkedAndThenRemoved() {
        fun age(value: Long) = positionAge(seconds(value))
        assertEquals(PositionAge.CURRENT, age(3))
        assertEquals(PositionAge.STALE, age(15))
        assertEquals(PositionAge.STALE, age(119))
        assertEquals(PositionAge.LOST, age(120))
    }
}
