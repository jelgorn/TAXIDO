package eu.taxido.mobile.core.navigation.google

import eu.taxido.mobile.feature.ride.ActiveRide
import eu.taxido.mobile.feature.ride.RideScope
import eu.taxido.mobile.feature.ride.scope

internal data class StopPin(val kind: String, val latitude: Double, val longitude: Double)

/** Owns only the browse viewport's ride-stop markers. */
internal class RideStopMarkers<T : Any>(
    private val add: (StopPin) -> T?,
    private val update: (T, StopPin, StopPin) -> Unit,
    private val remove: (T) -> Unit
) {
    private var scope: RideScope? = null
    private val markers = mutableMapOf<Int, Pair<StopPin, T>>()

    fun render(ride: ActiveRide?) {
        if (scope != ride?.scope) {
            markers.values.forEach { remove(it.second) }
            markers.clear()
            scope = ride?.scope
        }
        val stops = ride?.stops.orEmpty().associateBy { it.position }
        (markers.keys - stops.keys).forEach { position -> markers.remove(position)?.let { remove(it.second) } }
        stops.forEach { (position, stop) ->
            val pin = StopPin(stop.kind, stop.latitude, stop.longitude)
            val existing = markers[position]
            if (existing == null) {
                add(pin)?.let { markers[position] = pin to it }
            } else if (existing.first != pin) {
                update(existing.second, existing.first, pin)
                markers[position] = pin to existing.second
            }
        }
    }

    fun forget() {
        markers.clear()
        scope = null
    }
}
