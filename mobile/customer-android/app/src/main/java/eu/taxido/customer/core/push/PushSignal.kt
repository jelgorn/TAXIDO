package eu.taxido.customer.core.push

import eu.taxido.customer.core.security.AtomicBlob
import java.nio.ByteBuffer
import java.time.Instant
import java.util.UUID

internal enum class RidePushType(val order: Int, val ttlSeconds: Long) {
    ASSIGNED(1, 600), ARRIVED(2, 600), IN_PROGRESS(3, 600),
    COMPLETED(4, 3600), CANCELLED(4, 3600), ABORTED(4, 3600), EXPIRED(4, 3600),
    CAPTURED(5, 3600), VOIDED(5, 3600)
}

internal data class PushSignal(
    val event: UUID, val booking: UUID, val context: UUID, val type: RidePushType, val expires: Instant,
) {
    override fun toString() = "PushSignal[redacted]"

    companion object {
        fun parse(data: Map<String, String>, app: String, environment: String, now: Instant): PushSignal? =
            runCatching {
                require(data.keys == setOf("version", "eventType", "eventId", "bookingId", "contextId", "applicationId", "environment", "expiresAt"))
                require(data["version"] == "1" && data["applicationId"] == app && data["environment"] == environment)
                fun uuid(key: String) = UUID.fromString(data.getValue(key)).also { require(it.toString() == data[key]) }
                val type = RidePushType.valueOf(data.getValue("eventType"))
                val expires = Instant.parse(data.getValue("expiresAt"))
                require(expires > now && expires <= now.plusSeconds(type.ttlSeconds + 30))
                PushSignal(uuid("eventId"), uuid("bookingId"), uuid("contextId"), type, expires)
            }.getOrNull()
    }
}

/** Short-lived latest marker per ride, also proving a tap refers to an admitted event. No messages are stored. */
internal class PushWatermarks(private val blob: AtomicBlob) {
    private data class Marker(val booking: UUID, val event: UUID, val order: Int, val until: Long, val opened: Boolean)
    private fun ByteBuffer.readId() = UUID(long, long)
    private fun ByteBuffer.writeId(id: UUID) { putLong(id.mostSignificantBits); putLong(id.leastSignificantBits) }
    private fun load(context: UUID, now: Instant): List<Marker> {
        val bytes = blob.read() ?: return emptyList()
        require(bytes.size in 17..(17 + 64 * 42) && (bytes.size - 17) % 42 == 0)
        val input = ByteBuffer.wrap(bytes)
        require(input.get() == 1.toByte())
        if (input.readId() != context) return emptyList()
        return List(input.remaining() / 42) {
            Marker(input.readId(), input.readId(), input.get().toInt(), input.long, input.get() == 1.toByte())
        }.filter { it.until > now.epochSecond }
    }
    private fun save(context: UUID, records: List<Marker>) {
        val output = ByteBuffer.allocate(17 + records.size * 42)
        output.put(1.toByte())
        output.writeId(context)
        records.forEach {
            output.writeId(it.booking); output.writeId(it.event)
            output.put(it.order.toByte()).putLong(it.until).put(if (it.opened) 1.toByte() else 0.toByte())
        }
        blob.replace(output.array())
    }
    @Synchronized fun record(signal: PushSignal, now: Instant): Boolean {
        if (signal.expires <= now) return false
        val records = load(signal.context, now)
        val prior = records.firstOrNull { it.booking == signal.booking }
        if (records.any { it.event == signal.event } || (prior != null && prior.order >= signal.type.order)
            || (prior == null && records.size == 64)) return false
        save(signal.context, records.filterNot { it.booking == signal.booking } +
            Marker(signal.booking, signal.event, signal.type.order, signal.expires.epochSecond + 3600, false))
        return true
    }
    @Synchronized fun claim(signal: PushSignal, now: Instant): Boolean {
        if (signal.expires <= now) return false
        val records = load(signal.context, now)
        val marker = records.firstOrNull { it.booking == signal.booking && it.event == signal.event && !it.opened }
            ?: return false
        if (signal.type.order != marker.order || signal.expires.epochSecond + 3600 != marker.until) return false
        save(signal.context, records.map { if (it == marker) it.copy(opened = true) else it })
        return true
    }
    @Synchronized fun clear() = blob.delete()
}
