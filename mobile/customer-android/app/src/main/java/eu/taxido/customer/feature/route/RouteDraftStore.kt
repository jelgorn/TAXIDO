package eu.taxido.customer.feature.route

import eu.taxido.customer.core.security.AtomicBlob
import eu.taxido.customer.core.security.SecretKeyProvider
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.*

/** An unfinished route of one account. Losing it only means choosing the places again, so no failure is reported. */
interface RouteDraftStore {
    fun load(account: UUID): RouteDraft?
    fun save(account: UUID, draft: RouteDraft)
    fun clear(account: UUID)
}

/**
 * Keeps coordinates, their provenance, Place IDs and the category for [KEPT_FOR], encrypted per account. Place names,
 * addresses and prices are never written: Google does not allow keeping Places text, and an old price is not valid.
 */
class EncryptedRouteDraftStore(private val blob: (UUID) -> AtomicBlob, private val keys: SecretKeyProvider,
    private val now: () -> Instant = Instant::now) : RouteDraftStore {
    companion object { val KEPT_FOR: Duration = Duration.ofHours(24) }
    private fun aad(account: UUID) = "TAXIDO/customer-route-draft/v1/$account".toByteArray()

    override fun load(account: UUID): RouteDraft? = try {
        blob(account).read()?.let { bytes ->
            require(bytes.size in 30..4096 && bytes[0] == 1.toByte())
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keys.get(), GCMParameterSpec(128, bytes.copyOfRange(1, 13))); cipher.updateAAD(aad(account))
            val json = Json.parseToJsonElement(cipher.doFinal(bytes.copyOfRange(13, bytes.size)).toString(Charsets.UTF_8)).jsonObject
            val savedAt = Instant.parse(json.getValue("savedAt").jsonPrimitive.content)
            require(!savedAt.isAfter(now()) && savedAt.plus(KEPT_FOR).isAfter(now()))
            fun point(name: String): RoutePoint? = (json[name] as? JsonObject)?.let { point ->
                fun text(key: String) = point[key]?.jsonPrimitive?.content
                RoutePoint(requireNotNull(Coordinates.parse(requireNotNull(text("latitude")), requireNotNull(text("longitude")))),
                    "", googlePlace = text("google") == "true", placeId = text("placeId"), source = requireNotNull(text("source")))
            }
            RouteDraft(point("pickup"), point("dropoff"), VehicleCategory.valueOf(json.getValue("category").jsonPrimitive.content))
        }
    } catch (_: Exception) { clear(account); null }

    override fun save(account: UUID, draft: RouteDraft) {
        if (draft.pickup == null && draft.dropoff == null) return clear(account)
        try {
            fun point(value: RoutePoint) = buildJsonObject {
                put("latitude", value.coordinates.latitude.toPlainString()); put("longitude", value.coordinates.longitude.toPlainString())
                put("source", value.source); put("google", value.googlePlace.toString()); value.placeId?.let { put("placeId", it) }
            }
            val plain = buildJsonObject {
                put("savedAt", now().toString()); put("category", draft.vehicleCategory.name)
                draft.pickup?.let { put("pickup", point(it)) }; draft.dropoff?.let { put("dropoff", point(it)) }
            }.toString().toByteArray()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, keys.get())
            require(cipher.iv.size == 12); cipher.updateAAD(aad(account))
            blob(account).replace(byteArrayOf(1) + cipher.iv + cipher.doFinal(plain))
        } catch (_: Exception) { clear(account) }
    }

    override fun clear(account: UUID) { try { blob(account).delete() } catch (_: Exception) { /* It still expires. */ } }
}
