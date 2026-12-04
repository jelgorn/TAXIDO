package eu.taxido.customer.feature.booking

import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.CustomerFrame
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.network.customerCursor
import eu.taxido.customer.core.network.parseContractObject
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.*

/** RT-02A operational data is independent of historical pages and the durable checkout journal. */
internal class CustomerActiveProjection(
    val bookings: Map<UUID, BookingView>,
    val assignments: Map<UUID, BookingAssignment>,
    val paymentRecovery: Map<UUID, BookingView>,
    val paymentIntents: Map<UUID, PaymentIntent>
) {
    companion object {
        fun parse(root: JsonObject, customer: UUID): CustomerActiveProjection {
            val assignments = mutableMapOf<UUID, BookingAssignment>()
            fun rows(key: String, active: Boolean): Map<UUID, BookingView> {
                val records = root.getValue(key).jsonArray
                require(records.size <= 500)
                return records.map { item ->
                    val row = item.jsonObject
                    val payment = row.getValue("payment").jsonObject
                    val rawBooking = row.getValue("booking").jsonObject
                    val booking = BookingJson.view(JsonObject(rawBooking + ("payment" to payment)).toString())
                    require(booking.customerId == customer && booking.status != BookingStatus.UNKNOWN && booking.status.active() == active)
                    val validStatuses = when (payment.text("mode")) {
                        "GOPAY" -> setOf("UNSETTLED", "AUTHORIZED", "CAPTURED", "VOIDED", "REFUNDED", "RECONCILIATION_REQUIRED")
                        "DEMO" -> setOf("UNSETTLED", "DEMO_AUTHORIZED", "DEMO_SUCCEEDED", "DEMO_REJECTED", "UNKNOWN")
                        else -> setOf("UNRECORDED")
                    }
                    require(payment.text("status") in validStatuses)
                    val assignment = row.getValue("assignment")
                    if (booking.status.assigned()) {
                        val value = BookingJson.assignment(assignment.toString())
                        require(value.bookingId == booking.id && value.status == booking.status && value.category == booking.price.category)
                        assignments[booking.id] = value
                    } else require(assignment == JsonNull)
                    booking.id to booking
                }.toMap().also { require(it.size == records.size) }
            }
            val bookings = rows("bookings", true)
            val recovery = rows("paymentRecovery", false)
            require(recovery.keys.none(bookings::containsKey))
            val rawIntents = root.getValue("paymentIntents").jsonArray
            require(rawIntents.size <= 500)
            val intents = rawIntents.map { element ->
                val raw = element.jsonObject
                val intent = PaymentIntentJson.view(raw.toString(), raw.uuid("intentId"), raw.uuid("quoteId"))
                intent.bookingId?.let { id ->
                    val booking = requireNotNull(bookings[id] ?: recovery[id])
                    require(booking.paymentMethod == "CARD" && booking.quoteId == intent.quoteId && booking.price.gross.compareTo(intent.amount) == 0)
                }
                intent.id to intent
            }.toMap()
            require(intents.size == rawIntents.size)
            return CustomerActiveProjection(bookings, assignments, recovery, intents)
        }
    }
}

internal class CustomerCheckpoint(val active: CustomerActiveProjection, val appliedCursor: String, val historyGeneration: Long)

/** Network I/O is outside this monitor. Only fully validated, current results may publish. */
internal class CustomerProjection(private val customer: UUID, private val now: () -> Instant = Instant::now) {
    private var generation = 0L
    private var applied: CustomerCheckpoint? = null
    private val revisions = mutableMapOf<Pair<String, UUID>, Long>()
    private val events = mutableMapOf<UUID, Pair<Pair<String, UUID>, Long>>()

    @Synchronized fun snapshot() = applied
    @Synchronized fun observeRest() { generation++ }

    suspend fun bootstrap(read: suspend () -> String) {
        val ticket = synchronized(this) { ++generation to applied }
        val raw = read()
        val (active, watermark) = checked {
            val root = parseContractObject(raw)
            require(root.text("historyAction") == "INVALIDATE_ALL")
            CustomerActiveProjection.parse(root.getValue("value").jsonObject, customer) to
                root.text("watermark").also { require(customerCursor.matches(it)) }
        }
        synchronized(this) {
            if (generation != ticket.first || applied !== ticket.second) throw AuthException(Failure.STALE)
            revisions.clear()
            events.clear()
            applied = CustomerCheckpoint(active, watermark, (applied?.historyGeneration ?: 0) + 1)
        }
    }

    suspend fun apply(frame: CustomerFrame, proof: suspend (UUID, String) -> String) {
        val event = checked {
            val value = parseContractObject(frame.data)
            val type = when (frame.event) {
                "booking.changed" -> "BOOKING"
                "payment.changed" -> "PAYMENT"
                "payment-intent.changed" -> "PAYMENT_INTENT"
                else -> error("RESYNC_REQUIRED")
            }
            require("recipient" !in value && "recipientScope" !in value && value["schemaVersion"] == JsonPrimitive(1))
            require(value.text("eventType") == frame.event && value.text("aggregateType") == type)
            val id = value.uuid("aggregateId")
            val payload = value.getValue("payload").jsonObject
            require(payload.size == 1 && payload.uuid("snapshotId") == id)
            val token = value.text("cursor")
            require(token == frame.cursor && customerCursor.matches(token))
            val expiry = Instant.parse(value.text("expiresAt"))
            require(expiry > now() && expiry > Instant.parse(value.text("occurredAt")))
            Event(value.uuid("eventId"), type to id, value.revision(), token, expiry)
        }
        val (ticket, before, previous) = synchronized(this) {
            val current = applied ?: throw AuthException(Failure.PROTOCOL)
            events[event.id]?.let {
                if (it != event.key to event.revision) throw AuthException(Failure.PROTOCOL)
                return
            }
            val prior = revisions[event.key]
            if (events.size >= 512 || prior != null && event.revision > prior + 1) throw AuthException(Failure.PROTOCOL)
            Triple(generation, current, prior)
        }
        var active = before.active
        var covered = previous
        var history = before.historyGeneration
        if (previous == null || event.revision > previous) {
            val body = proof(event.id, event.cursor)
            checked {
                val root = parseContractObject(body)
                val change = root.getValue("value").jsonObject
                require(change.text("historyAction") == "INVALIDATE_ALL" && change.text("aggregateType") == event.key.first &&
                    change.uuid("aggregateId") == event.key.second)
                val present = change.getValue("present").jsonPrimitive.also { require(!it.isString) }.boolean
                covered = root.revision().also { require(it >= event.revision) }
                active = CustomerActiveProjection.parse(change.getValue("active").jsonObject, customer)
                if (!present) {
                    val id = event.key.second
                    require(if (event.key.first == "PAYMENT_INTENT") id !in active.paymentIntents else id !in active.bookings && id !in active.paymentRecovery)
                }
            }
            history++
        }
        synchronized(this) {
            if (generation != ticket || applied !== before || event.expires <= now()) throw AuthException(Failure.STALE)
            revisions[event.key] = requireNotNull(covered)
            events[event.id] = event.key to event.revision
            applied = CustomerCheckpoint(active, event.cursor, history)
        }
    }

    private class Event(val id: UUID, val key: Pair<String, UUID>, val revision: Long, val cursor: String, val expires: Instant)
    private fun JsonObject.revision() = getValue("aggregateRevision").jsonPrimitive.also { require(!it.isString) }.long
        .also { require(it in 1..9007199254740991L) }
    private inline fun <T> checked(block: () -> T): T = try { block() }
        catch (_: RuntimeException) { throw AuthException(Failure.PROTOCOL) }
}
