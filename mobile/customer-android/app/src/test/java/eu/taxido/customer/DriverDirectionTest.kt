package eu.taxido.customer

import eu.taxido.customer.core.maps.DriverTrack
import eu.taxido.customer.core.maps.driverTrack
import eu.taxido.customer.core.maps.glideStepMillis
import eu.taxido.customer.core.maps.turnFraction
import eu.taxido.customer.core.maps.turned
import eu.taxido.customer.feature.booking.DriverLocationSnapshot
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DriverDirectionTest {
    private val start = Instant.parse("2026-12-01T10:00:00Z")

    /** A point [north] and [east] metres from a fixed place, observed [second] seconds after the first. */
    private fun at(north: Double, east: Double, second: Long, accuracy: Double = 5.0) =
        DriverLocationSnapshot(48.0 + north / 111_320.0, 17.0 + east / (111_320.0 * Math.cos(Math.toRadians(48.0))),
            accuracy, start.plusSeconds(second), start.plusSeconds(second + 45))

    private fun drive(vararg points: DriverLocationSnapshot): DriverTrack =
        points.fold(null as DriverTrack?) { track, point -> driverTrack(track, point) }!!

    private fun assertDirection(expected: Float, track: DriverTrack) = assertEquals(expected, requireNotNull(track.heading), 1f)

    @Test fun oneOrTooClosePointsGiveNoDirection() {
        assertNull(drive(at(0.0, 0.0, 0)).heading)
        assertNull(drive(at(0.0, 0.0, 0), at(12.0, 0.0, 15)).heading)
        assertDirection(90f, drive(at(0.0, 0.0, 0), at(0.0, 20.0, 15)))
    }

    @Test fun aStandingCarKeepsItsDirectionThroughJitterAndStaysWhereTheServerSays() {
        var track = drive(at(0.0, 0.0, 0), at(100.0, 0.0, 15))
        listOf(104.0 to 3.0, 95.0 to -4.0, 101.0 to 5.0, 98.0 to -2.0).forEachIndexed { index, (north, east) ->
            val point = at(north, east, 45L + index * 30)
            track = driverTrack(track, point)
            assertDirection(0f, track)
            assertSame(point, track.point)
        }
    }

    @Test fun inaccurateFixesNeedALargerMovement() {
        assertNull(drive(at(0.0, 0.0, 0, 60.0), at(40.0, 0.0, 15, 60.0)).heading)
        assertDirection(0f, drive(at(0.0, 0.0, 0, 60.0), at(70.0, 0.0, 15, 60.0)))
    }

    @Test fun slowTrafficAddsUpToADirection() {
        assertDirection(90f, drive(at(0.0, 0.0, 0), at(0.0, 6.0, 15), at(0.0, 12.0, 30), at(0.0, 18.0, 45)))
    }

    @Test fun turnsAndAUTurnFollowTheMovement() {
        val north = drive(at(0.0, 0.0, 0), at(50.0, 0.0, 15))
        assertDirection(90f, driverTrack(north, at(50.0, 40.0, 30)))
        assertDirection(180f, driverTrack(north, at(10.0, 0.0, 30)))
        assertDirection(315f, driverTrack(north, at(80.0, -30.0, 30)))
    }

    @Test fun aGapOrAJumpForgetsTheDirection() {
        val moving = drive(at(0.0, 0.0, 0), at(50.0, 0.0, 15))
        assertNull(driverTrack(moving, at(120.0, 0.0, 61)).heading)
        assertNull(driverTrack(moving, at(5_000.0, 0.0, 30)).heading)
        assertDirection(0f, driverTrack(moving, at(120.0, 0.0, 60)))
    }

    @Test fun aCarStandingInTheSamePlaceKeepsItsDirectionThroughAGap() {
        val parked = driverTrack(drive(at(0.0, 0.0, 0), at(50.0, 0.0, 15)), at(53.0, 2.0, 300))
        assertDirection(0f, parked)
        assertEquals(0, parked.glideMillis)
    }

    @Test fun theMarkerGlidesForTheTimeBetweenPointsAndJumpsToANewPlace() {
        val first = drive(at(0.0, 0.0, 0))
        assertEquals(0, first.glideMillis)
        val moving = driverTrack(first, at(50.0, 0.0, 8))
        assertEquals(8_000, moving.glideMillis)
        assertEquals(10_000, driverTrack(moving, at(200.0, 0.0, 30)).glideMillis)
        assertEquals(1_000, driverTrack(moving, at(52.0, 0.0, 8)).glideMillis)
        assertEquals(0, driverTrack(moving, at(5_000.0, 0.0, 16)).glideMillis)
        assertEquals(0, driverTrack(moving, at(200.0, 0.0, 60)).glideMillis)
    }

    @Test fun theCarFinishesItsTurnEarlyOnTheWay() {
        assertEquals(.5f, turnFraction(.05f, 8_000), .001f)
        assertEquals(1f, turnFraction(.1f, 8_000), .001f)
        assertEquals(1f, turnFraction(1f, 8_000), .001f)
        assertEquals(0f, turnFraction(0f, 8_000), .001f)
        assertEquals(.5f, turnFraction(.5f, 500), .001f)
    }

    @Test fun theCarIsRedrawnOnlyAsOftenAsItVisiblyMoves() {
        // 80 m in 8 s at zoom 16 and this latitude is about 50 dp: a dp every 160 ms, capped at 100.
        assertEquals(100f, glideStepMillis(80f, 48.1, 16f, 8_000, turning = false), .001f)
        // Zoomed in two levels the same way is four times as many dp.
        assertEquals(40f, glideStepMillis(80f, 48.1, 18f, 8_000, turning = false), 3f)
        assertEquals(32f, glideStepMillis(80f, 48.1, 20f, 8_000, turning = false), .001f)
        assertEquals(100f, glideStepMillis(0f, 48.1, 16f, 8_000, turning = false), .001f)
        assertEquals(32f, glideStepMillis(0f, 48.1, 10f, 8_000, turning = true), .001f)
    }

    @Test fun theSameOrAnOlderReadingChangesNothing() {
        val moving = drive(at(0.0, 0.0, 0), at(50.0, 0.0, 15))
        assertEquals(moving, driverTrack(moving, moving.point))
        assertSame(moving, driverTrack(moving, at(0.0, 50.0, 10)))
    }

    @Test fun rotationTakesTheShorterWayAcrossNorth() {
        assertEquals(0f, turned(350f, 10f, .5f), .001f)
        assertEquals(355f, turned(10f, 340f, .5f), .001f)
        assertEquals(270f, turned(180f, 270f, 1f), .001f)
    }
}
