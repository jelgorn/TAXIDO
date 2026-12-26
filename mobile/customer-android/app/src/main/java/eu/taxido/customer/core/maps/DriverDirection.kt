package eu.taxido.customer.core.maps

import eu.taxido.customer.feature.booking.DriverLocationSnapshot
import java.time.Duration
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

/**
 * What the confirmed positions so far say about the assigned driver. The server sends no heading, so a direction
 * exists only once two confirmed points lie clearly apart; neither the phone's compass nor a guess stands in.
 * [glides] says the marker may move from the place it is drawn at to [point]; otherwise it is a new place, not a
 * movement. Presentation only: nothing here reaches tracking, expiry or any server decision.
 */
internal data class DriverTrack(val point: DriverLocationSnapshot, val from: DriverLocationSnapshot = point,
    val heading: Float? = null, val glides: Boolean = false)

internal fun driverTrack(previous: DriverTrack?, point: DriverLocationSnapshot): DriverTrack {
    if (previous == null) return DriverTrack(point)
    val silence = Duration.between(previous.point.observedAt, point.observedAt)
    if (silence.isNegative) return previous
    if (point == previous.point) return previous
    val north = (point.latitude - previous.from.latitude) * METERS_PER_DEGREE
    val east = (point.longitude - previous.from.longitude) * METERS_PER_DEGREE * cos(Math.toRadians(point.latitude))
    val moved = hypot(north, east)
    if (moved > 1_000) return DriverTrack(point)
    // It takes a clearer movement to get a direction than to turn it, and more than both fixes could be off by
    // half, so a standing car with a jittering position keeps its direction.
    val needed = maxOf(if (previous.heading == null) 15.0 else 8.0, (previous.from.accuracyMeters + point.accuracyMeters) / 2)
    // Past the server's own point lifetime the car may have turned unseen, unless it still stands in the same place.
    if (silence.seconds > 45) return if (moved < needed) previous.copy(point = point, glides = false) else DriverTrack(point)
    if (moved < needed) return previous.copy(point = point, glides = true)
    return DriverTrack(point, point, ((Math.toDegrees(atan2(east, north)) + 360) % 360).toFloat(), glides = true)
}

/** Turns the shorter way round, also across north. [fraction] 0..1, result 0 until 360. */
internal fun turned(from: Float, to: Float, fraction: Float): Float =
    ((from + (((to - from) % 360f + 540f) % 360f - 180f) * fraction) % 360f + 360f) % 360f

private const val METERS_PER_DEGREE = 111_320.0
