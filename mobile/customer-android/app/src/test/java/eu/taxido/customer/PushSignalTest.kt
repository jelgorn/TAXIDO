package eu.taxido.customer

import eu.taxido.customer.core.push.PushSignal
import eu.taxido.customer.core.push.PushWatermarks
import eu.taxido.customer.core.security.AtomicBlob
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class PushSignalTest {
    private val app = "eu.taxido.customer.debug"
    private val now = Instant.parse("2026-11-27T10:00:00Z")
    private val booking = UUID.randomUUID()
    private val context = UUID.randomUUID()
    private fun input(type: String = "ASSIGNED") = mapOf(
        "eventType" to type, "eventId" to UUID.randomUUID().toString(), "bookingId" to booking.toString(),
        "contextId" to context.toString(), "applicationId" to app, "version" to "1", "environment" to "test",
        "expiresAt" to now.plusSeconds(120).toString(),
    )
    private fun parse(payload: Map<String, String>) = PushSignal.parse(payload, app, "test", now)

    @Test fun payloadMustBeFreshCanonicalAndScoped() {
        assertNotNull(parse(input()))
        for ((key, value) in listOf("eventType" to "OFFER_AVAILABLE", "applicationId" to "eu.taxido.mobile.debug",
            "environment" to "production", "version" to "2", "bookingId" to "1-1-1-1-1", "expiresAt" to now.toString(),
            "expiresAt" to now.plusSeconds(641).toString(), "phone" to "unexpected")) {
            assertNull(parse(input() + (key to value)))
        }
    }

    @Test fun latestEventWinsAndAColdTapCanBeClaimedOnlyOnce() {
        val blob = object : AtomicBlob {
            var bytes: ByteArray? = null
            override fun read() = bytes
            override fun replace(bytes: ByteArray) { this.bytes = bytes }
            override fun delete() { bytes = null }
        }
        val store = PushWatermarks(blob)
        val assigned = requireNotNull(parse(input()))
        val captured = requireNotNull(parse(input("CAPTURED")))
        assertTrue(store.record(assigned, now))
        assertTrue(store.record(captured, now))
        assertFalse(store.record(assigned.copy(event = UUID.randomUUID()), now))
        assertFalse(store.record(captured, now))
        val cold = PushWatermarks(blob)
        assertFalse(cold.claim(assigned, now))
        assertFalse(cold.claim(captured.copy(context = UUID.randomUUID()), now))
        assertFalse(cold.claim(captured.copy(booking = UUID.randomUUID()), now))
        assertTrue(cold.claim(captured, now))
        assertFalse(PushWatermarks(blob).claim(captured, now))
        cold.clear()
        assertFalse(store.claim(captured, now))
    }
}
