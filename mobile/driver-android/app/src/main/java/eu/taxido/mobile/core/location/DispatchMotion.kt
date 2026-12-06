package eu.taxido.mobile.core.location

private const val STATIONARY_TIMEOUT_NANOS = 16_000_000_000L

/** Starts with the moving cadence until reliable low-speed fixes establish a stop. */
internal class DispatchMotion {
    private var slowSince: Long? = null
    private var lastKnownSpeedAt: Long? = null
    private var stationary = false

    val samplingMillis get() = if (stationary) 8_000L else 5_000L
    val uploadNanos get() = if (stationary) 10_000_000_000L else 8_000_000_000L

    fun interruptConfirmation() { slowSince = null }

    fun expireStationary(elapsedNanos: Long) {
        val lastKnown = lastKnownSpeedAt ?: return
        if (stationary && elapsedNanos - lastKnown > STATIONARY_TIMEOUT_NANOS) {
            stationary = false
            interruptConfirmation()
        }
    }

    fun observe(sample: LocationSample, elapsedNanos: Long) {
        // Expire the current state before a delayed fix can update the last reliable acquisition time.
        expireStationary(elapsedNanos)
        val acquiredAt = sample.elapsedRealtimeNanos
        val speed = sample.speedMetersPerSecond?.takeIf { it.isFinite() && it >= 0.0 && sample.accuracyMeters <= 35.0 }
        if (speed == null || elapsedNanos - acquiredAt > STATIONARY_TIMEOUT_NANOS) {
            interruptConfirmation()
            return
        }
        if (!stationary && lastKnownSpeedAt?.let { acquiredAt - it > 8_000_000_000L } == true)
            interruptConfirmation()
        lastKnownSpeedAt = acquiredAt
        if (speed >= 2.0) stationary = false
        if (speed <= 1.0) {
            val first = slowSince ?: acquiredAt.also { slowSince = it }
            if (acquiredAt - first >= 15_000_000_000L) stationary = true
        } else {
            slowSince = null
        }
    }
}
