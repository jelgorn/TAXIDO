package eu.taxido.mobile.feature.offers

import eu.taxido.mobile.BuildConfig

/**
 * Debug-only, in-memory trace of why an explicit command retry did or did not reach the server
 * (DRIVER-STATE-RECOVERY-01). Records only fixed event names, enum names and booleans; never ride,
 * account, token or location data. Nothing is logged or persisted; release builds record nothing.
 */
object CommandDiagnostics {
    private const val LIMIT = 400
    private val events = ArrayDeque<String>()
    private val origin = System.nanoTime()

    fun record(event: String) {
        if (!BuildConfig.DEBUG) return
        synchronized(events) {
            if (events.size == LIMIT) events.removeFirst()
            events.addLast("${(System.nanoTime() - origin) / 1_000_000}:$event")
        }
    }

    fun snapshot(): List<String> = synchronized(events) { events.toList() }
    fun clear() = synchronized(events) { events.clear() }
}
