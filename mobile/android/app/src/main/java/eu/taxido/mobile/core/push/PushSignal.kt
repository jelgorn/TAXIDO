package eu.taxido.mobile.core.push

import java.time.Duration
import java.time.Instant
import java.util.UUID

/** A routing hint only. No booking fields, status, contact, price or mutation intent. */
data class PushSignal(val eventId: UUID, val offerId: UUID, val contextId: UUID, val expiresAt: Instant) {
    companion object {
        fun parse(data: Map<String, String>, applicationId: String, environment: String, now: Instant): PushSignal? = try {
            require(data.keys == setOf("eventType", "version", "eventId", "offerId", "contextId", "expiresAt", "applicationId", "environment"))
            require(data["eventType"] == "OFFER_AVAILABLE" && data["version"] == "1")
            require(data["applicationId"] == applicationId && data["environment"] == environment)
            fun uuid(key: String): UUID = UUID.fromString(data.getValue(key)).also { require(it.toString() == data[key]) }
            val expiry = Instant.parse(data.getValue("expiresAt"))
            require(expiry > now && Duration.between(now, expiry) <= Duration.ofMinutes(10))
            PushSignal(uuid("eventId"), uuid("offerId"), uuid("contextId"), expiry)
        } catch (_: Exception) { null }
    }
}
