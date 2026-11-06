package eu.taxido.mobile.core.push

import eu.taxido.mobile.core.security.AtomicBlob
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.Instant
import java.util.zip.CRC32

/** A separate ledger for opening notifications. No payload is stored. */
class PushOpenInbox(private val blob: AtomicBlob) {
    enum class Admission { ADMITTED, DUPLICATE, CAPACITY_FULL, STORAGE_ERROR, OUTSIDE_WINDOW }

    private companion object {
        const val CAPACITY = 64
        const val HASH_BYTES = 32
        const val ENTRY_BYTES = HASH_BYTES + Long.SIZE_BYTES
        const val WINDOW_SECONDS = 600L
        const val V2_OVERHEAD = 1 + Long.SIZE_BYTES + Int.SIZE_BYTES
    }

    private fun checksum(bytes: ByteArray, length: Int): Int =
        CRC32().apply { update(bytes, 0, length) }.value.toInt()

    @Synchronized
    fun admit(signal: PushSignal, now: Instant): Admission {
        val deadline = try { signal.expiresAt.plusSeconds(WINDOW_SECONDS).toEpochMilli() }
        catch (_: Exception) { return Admission.OUTSIDE_WINDOW }
        return try {
            var highWater = 0L
            val entries = mutableListOf<Pair<ByteArray, Long>>()
            blob.read()?.let { bytes ->
                require(bytes.size in 1..(V2_OVERHEAD + CAPACITY * ENTRY_BYTES))
                val input = ByteBuffer.wrap(bytes)
                val overhead = when (input.get().toInt()) {
                    1 -> 1
                    2 -> V2_OVERHEAD
                    else -> error("Unsupported push open ledger version")
                }
                require(bytes.size in overhead..(overhead + CAPACITY * ENTRY_BYTES) &&
                    (bytes.size - overhead) % ENTRY_BYTES == 0)
                if (overhead == V2_OVERHEAD) {
                    val end = bytes.size - Int.SIZE_BYTES
                    require(input.getInt(end) == checksum(bytes, end))
                    highWater = input.long
                    require(highWater >= 0)
                    input.limit(end)
                }
                while (input.hasRemaining()) {
                    val id = ByteArray(HASH_BYTES).also { input.get(it) }
                    val expires = input.long
                    require(expires > highWater)
                    entries.add(id to expires)
                }
            }
            val effectiveNow = maxOf(now, Instant.ofEpochMilli(highWater))
            val time = effectiveNow.toEpochMilli()
            if (deadline <= time || signal.expiresAt.isAfter(effectiveNow.plusSeconds(WINDOW_SECONDS)))
                return Admission.OUTSIDE_WINDOW

            val key = MessageDigest.getInstance("SHA-256")
                .digest("${signal.contextId}:${signal.eventId}".toByteArray(Charsets.UTF_8))
            val live = entries.filterTo(mutableListOf()) { it.second > time }
            if (live.any { it.first.contentEquals(key) }) return Admission.DUPLICATE
            // Never evict a still-valid entry to admit another tap.
            if (live.size >= CAPACITY) return Admission.CAPACITY_FULL
            live.add(key to deadline)
            // Commit the pruning boundary and the remaining records in the same atomic replacement.
            val output = ByteBuffer.allocate(V2_OVERHEAD + live.size * ENTRY_BYTES).put(2.toByte()).putLong(time)
            for ((id, expires) in live) output.put(id).putLong(expires)
            output.putInt(checksum(output.array(), output.position()))
            blob.replace(output.array())
            Admission.ADMITTED
        } catch (_: Exception) {
            Admission.STORAGE_ERROR
        }
    }
}
