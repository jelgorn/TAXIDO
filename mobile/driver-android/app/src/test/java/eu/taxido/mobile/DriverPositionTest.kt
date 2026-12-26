package eu.taxido.mobile

import eu.taxido.mobile.core.navigation.google.repeatsLostPosition
import eu.taxido.mobile.core.navigation.google.PositionAge
import eu.taxido.mobile.core.navigation.google.glideMillis
import eu.taxido.mobile.core.navigation.google.heading
import eu.taxido.mobile.core.navigation.google.positionAge
import eu.taxido.mobile.core.navigation.google.sameDirectionAfterGap
import eu.taxido.mobile.core.navigation.google.showsDirection
import eu.taxido.mobile.core.navigation.google.snappedHeading
import eu.taxido.mobile.core.navigation.google.turned
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverPositionTest {
    private fun seconds(value: Long) = value * 1_000_000_000L
    private fun next(previous: Float?, speed: Float, bearing: Float, hasBearing: Boolean = true) =
        heading(previous, hasBearing, bearing, speed)

    @Test fun markerTurnsOnlyWhenTheCarReallyMoves() {
        val driving = next(null, 5f, 10f)
        assertEquals(90f, next(driving, 5f, 90f))
        assertEquals(10f, next(driving, 0.3f, 90f))
        assertEquals(10f, next(driving, 5f, 0f, hasBearing = false))
        assertEquals(10f, next(driving, 5f, Float.NaN))
    }

    @Test fun headingIsUnknownUntilTheCarClearlyMoves() {
        assertNull(next(null, 5f, 0f, hasBearing = false))
        assertNull(next(null, 0.3f, 0f))
        assertNull(next(null, 1.5f, 0f))
        assertEquals(0f, next(null, 2f, 0f))
    }

    @Test fun crawlingKeepsTheVehicleAndTurnsIt() {
        var known = next(null, 3f, 10f)
        for (second in 1..600) known = next(known, if (second % 2 == 0) 1.2f else 1.8f, 20f)
        assertEquals(20f, known)
    }

    @Test fun aStandingCarKeepsItsDirectionHoweverLongItStands() {
        var known = next(null, 5f, 45f)
        for (second in 1..1_800) known = next(known, (second % 9) / 10f, second * 37f % 360f)
        assertEquals(45f, known)
        assertEquals(200f, next(known, 1.5f, 200f))
    }

    @Test fun jitterOfAStandingCarIsNotADirection() {
        assertFalse(showsDirection(hasSpeed = true, sameSource = true, movedMeters = 12f, accuracyMeters = 4f))
        assertFalse(showsDirection(hasSpeed = false, sameSource = true, movedMeters = 12f, accuracyMeters = 20f))
        assertFalse(showsDirection(hasSpeed = false, sameSource = true, movedMeters = 4f, accuracyMeters = 3f))
        assertTrue(showsDirection(hasSpeed = false, sameSource = true, movedMeters = 12f, accuracyMeters = 4f))
    }

    @Test fun aJumpOrAChangeOfSourceIsNotADirection() {
        assertFalse(showsDirection(hasSpeed = false, sameSource = true, movedMeters = 960f, accuracyMeters = 4f))
        assertFalse(showsDirection(hasSpeed = false, sameSource = false, movedMeters = 80f, accuracyMeters = 20f))
        assertFalse(sameDirectionAfterGap(movedMeters = 960f, accuracyMeters = 20f))
    }

    @Test fun aGapForgetsTheDirectionOnlyOfACarThatMoved() {
        assertTrue(sameDirectionAfterGap(movedMeters = 6f, accuracyMeters = 5f))
        assertTrue(sameDirectionAfterGap(movedMeters = 25f, accuracyMeters = 30f))
        assertFalse(sameDirectionAfterGap(movedMeters = 40f, accuracyMeters = 5f))
    }

    @Test fun theGlideFollowsTheFixInterval() {
        assertEquals(1_000L, glideMillis(seconds(1)))
        assertEquals(300L, glideMillis(0))
        assertEquals(1_500L, glideMillis(seconds(20)))
    }

    @Test fun aRoadSnappedDirectionNeedsNoSpeedButAStandingCarKeepsItsOwn() {
        assertEquals(90f, snappedHeading(null, hasBearing = true, bearing = 90f, hasSpeed = false, speedMetersPerSecond = 0f))
        assertEquals(10f, snappedHeading(10f, hasBearing = true, bearing = 90f, hasSpeed = true, speedMetersPerSecond = 0.2f))
        assertEquals(90f, snappedHeading(10f, hasBearing = true, bearing = 90f, hasSpeed = true, speedMetersPerSecond = 3f))
        assertEquals(10f, snappedHeading(10f, hasBearing = false, bearing = 0f, hasSpeed = true, speedMetersPerSecond = 3f))
        assertNull(snappedHeading(null, hasBearing = true, bearing = Float.NaN, hasSpeed = false, speedMetersPerSecond = 0f))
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

    @Test fun aRepeatedPositionWithoutGpsDoesNotStayYoung() {
        assertTrue(repeatsLostPosition(true, 0f, true, 0f))
        assertFalse(repeatsLostPosition(false, 0f, true, 0f))
        assertFalse(repeatsLostPosition(true, 20f, true, 0f))
        assertFalse(repeatsLostPosition(true, 0f, true, 8f))
    }
}
