package eu.taxido.mobile.core.location

import eu.taxido.mobile.core.security.AtomicBlob
import java.util.UUID
import kotlinx.serialization.json.*

enum class PermissionRecovery { READY, REQUEST, SETTINGS }
/** Called only after a contextual user action, never on login or from a denial callback. */
fun permissionRecovery(precise: Boolean, requested: Boolean, rationale: Boolean) = when {
    precise -> PermissionRecovery.READY
    requested && !rationale -> PermissionRecovery.SETTINGS
    else -> PermissionRecovery.REQUEST
}

/** Account/purpose-scoped acknowledgement only. Never an OS grant or a running shift ticket. */
class LocationDisclosure(private val blob: AtomicBlob, private val account: UUID, private val rideAvailable: Boolean,
    private val automaticRideTracking: Boolean = false) {
    private val purpose = when {
        automaticRideTracking -> "dispatch+automatic-ride-v1"
        rideAvailable -> "dispatch+optional-ride-v1"
        else -> "dispatch-v1"
    }
    private fun record(): JsonObject? = runCatching {
        blob.read()?.toString(Charsets.UTF_8)?.let { Json.parseToJsonElement(it).jsonObject }
            ?.takeIf { it["account"]?.jsonPrimitive?.content == account.toString() }
    }.getOrNull()
    fun choice(): Boolean? = runCatching { record()?.takeIf { it["purpose"]?.jsonPrimitive?.content == purpose }
        ?.get("customer")?.jsonPrimitive?.booleanOrNull }.getOrNull()
    fun permissionRequested(): Boolean = runCatching { record()?.get("requested")?.jsonPrimitive?.booleanOrNull }.getOrNull() == true
    fun acknowledge(customer: Boolean) = save(customer && rideAvailable && !automaticRideTracking, permissionRequested())
    fun requested() = save(choice(), true)
    private fun save(customer: Boolean?, requested: Boolean) {
        blob.replace(buildJsonObject {
            put("account", account.toString()); put("purpose", purpose); put("requested", requested)
            if (customer != null) put("customer", customer)
        }.toString().toByteArray(Charsets.UTF_8))
    }
}
