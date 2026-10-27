package eu.taxido.mobile.feature.offers

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.security.AtomicBlob
import eu.taxido.mobile.core.security.SecretKeyProvider
import eu.taxido.mobile.feature.driver.DriverJson
import java.time.Instant
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.*

enum class DriverOperation { PRESENCE, ACCEPT, DECLINE, ARRIVE, START, COMPLETE;
    val isLifecycle: Boolean get() = this == ARRIVE || this == START || this == COMPLETE
}
data class PendingCommand(val accountId: UUID, val driverId: UUID, val operation: DriverOperation, val createdAt: Instant,
    val offerId: UUID? = null, val bookingId: UUID? = null, val vehicleId: UUID? = null, val online: Boolean? = null) {
    init {
        require(when (operation) {
            DriverOperation.PRESENCE -> online != null && offerId == null && bookingId == null && vehicleId == null
            DriverOperation.ACCEPT, DriverOperation.DECLINE -> online == null && offerId != null && bookingId != null && vehicleId != null
            DriverOperation.ARRIVE, DriverOperation.START, DriverOperation.COMPLETE -> online == null && offerId == null && bookingId != null && vehicleId != null
        })
    }
}
interface PendingCommandStore {
    fun load(): PendingCommand?
    fun save(value: PendingCommand)
    fun clear()
}

/** Separate file, key and AAD: a business write failure cannot damage the refresh credential. */
class EncryptedCommandStore(private val blob: AtomicBlob, private val keys: SecretKeyProvider) : PendingCommandStore {
    private val aad = "TAXIDO/driver-command/v1".toByteArray()
    override fun load(): PendingCommand? = try {
        blob.read()?.let { bytes ->
            require(bytes.size in 30..2048 && bytes[0] == 1.toByte())
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keys.get(), GCMParameterSpec(128, bytes.copyOfRange(1, 13)))
            cipher.updateAAD(aad)
            val plain = cipher.doFinal(bytes.copyOfRange(13, bytes.size))
            try {
                val v = Json.parseToJsonElement(plain.toString(Charsets.UTF_8)).jsonObject
                fun text(k: String) = (v.getValue(k) as JsonPrimitive).also { require(it.isString) }.content
                fun id(k: String) = if (v.getValue(k) == JsonNull) null else DriverJson.uuid(text(k))
                require(v.keys == setOf("accountId", "driverId", "operation", "createdAt", "offerId", "bookingId", "vehicleId", "online"))
                val online = v.getValue("online").let { if (it == JsonNull) null else (it as JsonPrimitive).also { p -> require(!p.isString) }.boolean }
                PendingCommand(DriverJson.uuid(text("accountId")), DriverJson.uuid(text("driverId")), DriverOperation.valueOf(text("operation")),
                    DriverJson.instant(text("createdAt")), id("offerId"), id("bookingId"), id("vehicleId"), online)
            } finally { plain.fill(0) }
        }
    } catch (_: Exception) { throw AuthException(Failure.STORAGE) } // Do not silently lose an uncertain command.
    override fun save(value: PendingCommand) {
        try {
            val plain = buildJsonObject {
                put("accountId", value.accountId.toString()); put("driverId", value.driverId.toString())
                put("operation", value.operation.name); put("createdAt", value.createdAt.toString())
                put("offerId", value.offerId?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
                put("bookingId", value.bookingId?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
                put("vehicleId", value.vehicleId?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
                put("online", value.online?.let { JsonPrimitive(it) } ?: JsonNull)
            }.toString().toByteArray()
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, keys.get()); require(cipher.iv.size == 12); cipher.updateAAD(aad)
                blob.replace(byteArrayOf(1) + cipher.iv + cipher.doFinal(plain))
            } finally { plain.fill(0) }
        } catch (_: Exception) { throw AuthException(Failure.STORAGE) }
    }
    override fun clear() { try { blob.delete() } catch (_: Exception) { throw AuthException(Failure.STORAGE) } }
}
