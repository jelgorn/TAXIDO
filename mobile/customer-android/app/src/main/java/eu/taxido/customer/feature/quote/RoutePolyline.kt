package eu.taxido.customer.feature.quote

import eu.taxido.customer.feature.route.Coordinates

/** Optional E5 geometry. A malformed line must not replace an otherwise valid owner quote. */
internal fun decodeRoutePolyline(encoded: String): List<Coordinates>? {
    if (encoded.length !in 4..24_000) return null
    var index = 0
    fun delta(): Long? {
        var value = 0L
        for (shift in 0..30 step 5) {
            if (index == encoded.length) return null
            val next = encoded[index++].code - 63
            if (next !in 0..63) return null
            value = value or ((next and 31).toLong() shl shift)
            if (next < 32) return if (value and 1L == 0L) value shr 1 else (value shr 1).inv()
        }
        return null
    }
    var latitude = 0L
    var longitude = 0L
    val points = mutableListOf<Coordinates>()
    while (index < encoded.length) {
        if (points.size == 4_096) return null
        latitude += delta() ?: return null
        longitude += delta() ?: return null
        if (latitude !in -9_000_000L..9_000_000L || longitude !in -18_000_000L..18_000_000L) return null
        points += Coordinates.from(latitude / 100_000.0, longitude / 100_000.0) ?: return null
    }
    return points.takeIf { it.any { point -> point != it.first() } }
}
