package eu.taxido.mobile.core.push

import eu.taxido.mobile.core.security.AtomicBlob
import java.nio.ByteBuffer
import java.time.Instant
import java.util.UUID

/** Bounded no-backup dedup ledger: event UUID + expiry only, no account, offer or routing data. */
class PushInbox(private val blob: AtomicBlob) {
    private fun load(now: Instant): LinkedHashMap<UUID, Long> {
        val entries = LinkedHashMap<UUID, Long>()
        blob.read()?.let { bytes ->
            require(bytes.size in 1..1537 && bytes[0] == 1.toByte() && (bytes.size - 1) % 24 == 0)
            val input = ByteBuffer.wrap(bytes); input.get()
            while (input.hasRemaining()) {
                val id = UUID(input.long, input.long); val expiry = input.long
                if (expiry > now.toEpochMilli()) entries[id] = expiry
            }
        }
        return entries
    }
    @Synchronized fun record(signal: PushSignal, now: Instant) = record(signal.eventId, signal.expiresAt, now)
    @Synchronized fun contains(id: UUID, now: Instant): Boolean = try { load(now).containsKey(id) }
        catch (_: Exception) { true }
    @Synchronized fun record(id: UUID, until: Instant, now: Instant): Boolean = try {
        val entries = load(now)
        if (entries.containsKey(id)) false else {
            while (entries.size >= 64) entries.remove(entries.keys.first())
            entries[id] = until.toEpochMilli()
            val output = ByteBuffer.allocate(1 + entries.size * 24).put(1.toByte())
            for ((id, expiry) in entries) output.putLong(id.mostSignificantBits).putLong(id.leastSignificantBits).putLong(expiry)
            blob.replace(output.array()); true
        }
    } catch (_: Exception) { false } // Storage failure cannot authorize a notification or business operation.
}
