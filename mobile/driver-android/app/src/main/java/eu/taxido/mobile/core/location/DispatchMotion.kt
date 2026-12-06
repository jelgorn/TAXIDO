package eu.taxido.mobile.core.location

/** Starts with the moving cadence until reliable low-speed fixes establish a stop. */
internal class DispatchMotion {
    private var slowSince: Long? = null
    private var lastKnownSpeedAt: Long? = null
    private var stationary = false

    val samplingMillis get() = if (stationary) 8_000L else 5_000L
    val uploadNanos get() = if (stationary) 10_000_000_000L else 8_000_000_000L

    fun interruptConfirmation() { slowSince = null }

    fun observe(sample: LocationSample) {
        val now = sample.elapsedRealtimeNanos
        val speed = sample.speedMetersPerSecond?.takeIf { it.isFinite() && it >= 0.0 && sample.accuracyMeters <= 35.0 }
        val maxGap = if (stationary) 16_000_000_000L else 8_000_000_000L
        val recent = lastKnownSpeedAt?.let { now - it <= maxGap } == true
        if (!recent) {
            stationary = false
            slowSince = null
        }
        if (speed == null) {
            slowSince = null
            return
        }
        lastKnownSpeedAt = now
        if (speed >= 2.0) stationary = false
        if (speed <= 1.0) {
            val first = slowSince ?: now.also { slowSince = it }
            if (now - first >= 15_000_000_000L) stationary = true
        } else {
            slowSince = null
        }
    }
}
