package eu.taxido.customer.core.maps

import eu.taxido.customer.feature.booking.DriverLocationSnapshot
import java.time.Duration
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow

/**
 * What the confirmed positions so far say about the assigned driver. The server sends no heading, so a direction
 * exists only once two confirmed points lie clearly apart; neither the phone's compass nor a guess stands in.
 * [glideMillis] is how long the marker may take from the place it is drawn at to [point]; zero is a new place, not
 * a movement. Presentation only: nothing here reaches tracking, expiry or any server decision.
 */
internal data class DriverTrack(val point: DriverLocationSnapshot, val from: DriverLocationSnapshot = point,
    val heading: Float? = null, val glideMillis: Int = 0)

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
    if (silence.seconds > 45) return if (moved < needed) previous.copy(point = point, glideMillis = 0) else DriverTrack(point)
    // The car arrives about when the next point does, so it neither stops between points nor runs ahead of them.
    val glide = silence.toMillis().coerceIn(1_000, 10_000).toInt()
    if (moved < needed) return previous.copy(point = point, glideMillis = glide)
    return DriverTrack(point, point, ((Math.toDegrees(atan2(east, north)) + 360) % 360).toFloat(), glide)
}

/** Turns the shorter way round, also across north. [fraction] 0..1, result 0 until 360. */
internal fun turned(from: Float, to: Float, fraction: Float): Float =
    ((from + (((to - from) % 360f + 540f) % 360f - 180f) * fraction) % 360f + 360f) % 360f

/** A car turns at the start of the way to its next point, not during all of it. */
internal fun turnFraction(fraction: Float, glideMillis: Int): Float =
    if (glideMillis <= TURN_MILLIS) fraction else (fraction * glideMillis / TURN_MILLIS).coerceAtMost(1f)

/**
 * How long between two redraws of the gliding car: the time it takes to move one dp at this [zoom], at most a tenth
 * of a second, and every other frame while it [turning]s.
 */
internal fun glideStepMillis(meters: Float, latitude: Double, zoom: Float, glideMillis: Int, turning: Boolean): Float {
    if (turning) return FRAME_STEP_MILLIS
    val dp = meters / (EQUATOR_METERS * cos(Math.toRadians(latitude)) / (256 * 2.0.pow(zoom.toDouble())))
    return (glideMillis / dp).toFloat().coerceIn(FRAME_STEP_MILLIS, SLOWEST_STEP_MILLIS)
}

internal const val TURN_MILLIS = 800
private const val FRAME_STEP_MILLIS = 32f
private const val SLOWEST_STEP_MILLIS = 100f
private const val EQUATOR_METERS = 40_075_016.0
private const val METERS_PER_DEGREE = 111_320.0
