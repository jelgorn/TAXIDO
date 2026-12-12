package eu.taxido.mobile.feature.driver

import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.offers.OfferView
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.*

enum class DriverTransport { STOPPED, BOOTSTRAP, CONNECTING, HEALTHY, BACKOFF, REST_FALLBACK }

class DriverCheckpoint internal constructor(
    internal val cursor: String, internal val readiness: DriverReadiness,
    internal val offers: List<OfferView>, internal val revisions: Map<Pair<String, UUID>, Long>,
    internal val appliedEvents: Set<UUID>, internal val lastEvent: UUID?, internal val paymentRecovery: List<DriverHistoryDetail>,
    internal val activePayment: DriverHistoryPayment?, internal val displayName: String?, internal val hasPhoto: Boolean,
)

class DriverReceipt internal constructor(
    internal val request: DriverRealtimeRequest.Receipt, internal val until: Instant, internal val deadlineNanos: Long,
)

class DriverRealtimeCounters {
    var activeStreams = 0; internal set
    var streamOpens = 0L; internal set
    var heartbeats = 0L; internal set
    var transportStalls = 0L; internal set
    var projectionTimeouts = 0L; internal set
    var readinessRequests = 0L; internal set
    var fallbackPages = 0L; internal set
    var offerDetails = 0L; internal set
    var reconnects = 0L; internal set
    var fallbacks = 0L; internal set
    var snapshots = 0L; internal set
    var proofs = 0L; internal set
    var resyncs = 0L; internal set
    var duplicates = 0L; internal set
    var staleDrops = 0L; internal set
    var receiptsConfirmed = 0L; internal set
    var receiptFailures = 0L; internal set
    var receiptsDropped = 0L; internal set
}

internal object DriverRealtime {
    private val types = mapOf("offer.changed" to "OFFER", "ride.changed" to "RIDE",
        "payment.changed" to "PAYMENT", "readiness.changed" to "DRIVER_READINESS")

    class Event(val id: UUID, val key: Pair<String, UUID>, val revision: Long, val cursor: String, val expires: Instant)
    private inline fun <T> decode(block: () -> T): T = try { block() }
        catch (_: RuntimeException) { throw AuthException(Failure.PROTOCOL) }
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.also { require(it.isString) }.content
    private fun JsonObject.revision() = getValue("aggregateRevision").jsonPrimitive.also { require(!it.isString) }
        .long.also { require(it in 1..9007199254740991L) }

    fun event(frame: DriverFrame, now: Instant): Event = decode {
        val value = parseContractObject(frame.data)
        val type = types.getValue(frame.event)
        require(value["schemaVersion"] == JsonPrimitive(1) && value.text("eventType") == frame.event &&
            value.text("aggregateType") == type && frame.cursor != null && value.text("cursor") == frame.cursor)
        val id = DriverJson.uuid(value.text("aggregateId"))
        require(DriverJson.uuid(value.getValue("payload").jsonObject.text("snapshotId")) == id)
        val expires = DriverJson.instant(value.text("expiresAt"))
        require(expires > now && expires > DriverJson.instant(value.text("occurredAt")))
        Event(DriverJson.uuid(value.text("eventId")), type to id, value.revision(), frame.cursor, expires)
    }

    fun checkpoint(body: String, account: UUID, started: Long, prior: DriverCheckpoint? = null,
        event: Event? = null): DriverCheckpoint = decode {
        val root = parseContractObject(body)
        val value = root.getValue("value").jsonObject
        require((if (event == null) root else value).text("historyAction") == "INVALIDATE_ALL")
        val revisions = if (event == null) emptyMap() else {
            val applied = requireNotNull(prior).revisions
            val known = applied[event.key]
            require(known == null || event.revision <= known + 1)
            require(value.text("aggregateType") == event.key.first && DriverJson.uuid(value.text("aggregateId")) == event.key.second)
            require(value["present"] in listOf(JsonPrimitive(true), JsonPrimitive(false)))
            val revision = root.revision()
            require(revision >= event.revision && (known == null || revision >= known))
            require(applied.size < 4096 || known != null)
            applied + (event.key to revision)
        }
        val active = if (event == null) value else value.getValue("active").jsonObject
        val ready = DriverJson.readiness(active.getValue("readiness").toString(), account)
        val profile = active.getValue("profile").jsonObject
        val name = profile.getValue("displayName").takeUnless { it == JsonNull }?.jsonPrimitive?.content
        val photo = profile.getValue("profileImageReference").takeUnless { it == JsonNull }?.jsonPrimitive?.content
        require(name == null || name.length <= 100)
        require(photo == null || photo == "/api/v1/drivers/me/profile-image")
        val offers = active.getValue("offers").jsonArray.also { require(it.size <= 500) }.map {
            DriverJson.offer(it.toString(), DriverJson.uuid(it.jsonObject.text("offerId")), started).also { offer ->
                require(offer.serverNow != null)
            }
        }
        require(offers.distinctBy { it.offerId }.size == offers.size)
        val recovery = active.getValue("paymentRecovery").jsonArray.also { require(it.size <= 500) }.map {
            DriverHistoryJson.detail(it.toString(), DriverJson.uuid(it.jsonObject.getValue("ride").jsonObject.text("bookingId")))
        }
        require(recovery.distinctBy { it.ride.bookingId }.size == recovery.size)
        val payment = active.getValue("activePayment").takeUnless { it == JsonNull }?.let {
            DriverHistoryJson.payment(it.jsonObject)
        }
        val cursor = event?.cursor ?: root.text("watermark")
        require(cursor.length in 1..2048 && cursor.all { it.code in 33..126 })
        DriverCheckpoint(cursor, ready, offers, revisions,
            if (event == null) emptySet() else requireNotNull(prior).appliedEvents + event.id, event?.id, recovery, payment, name, photo != null)
    }
}
