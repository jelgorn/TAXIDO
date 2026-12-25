package eu.taxido.mobile.feature.offers

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.security.AtomicBlob
import eu.taxido.mobile.core.security.SecretKeyProvider
import eu.taxido.mobile.feature.driver.DriverJson
import eu.taxido.mobile.feature.ride.AbortReason
import eu.taxido.mobile.feature.ride.ArrivalMode
import java.time.Instant
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.*

enum class DriverOperation { PRESENCE, ACCEPT, DECLINE, ARRIVE, START, COMPLETE, ABORT;
    internal val isOfferDecision get() = this == ACCEPT || this == DECLINE
    val isLifecycle: Boolean get() = this == ARRIVE || this == START || this == COMPLETE || this == ABORT
}
data class PendingCommand(val accountId: UUID, val driverId: UUID, val operation: DriverOperation, val createdAt: Instant,
    val offerId: UUID? = null, val bookingId: UUID? = null, val vehicleId: UUID? = null, val online: Boolean? = null,
    val abortReason: AbortReason? = null, val arrivalMode: ArrivalMode? = null,
    /** The Driver confirmed ending an already started ride; a pre-start cancellation never carries it. */
    val incident: Boolean = false) {
    init {
        require((operation == DriverOperation.ABORT) == (abortReason != null))
        require(arrivalMode == null || operation == DriverOperation.ARRIVE)
        require(!incident || operation == DriverOperation.ABORT)
        require(when (operation) {
            DriverOperation.PRESENCE -> online != null && offerId == null && bookingId == null && vehicleId == null
            DriverOperation.ACCEPT, DriverOperation.DECLINE -> online == null && offerId != null && bookingId != null && vehicleId != null
            DriverOperation.ARRIVE, DriverOperation.START, DriverOperation.COMPLETE, DriverOperation.ABORT ->
                online == null && offerId == null && bookingId != null && vehicleId != null
        })
    }
}
interface PendingCommandStore {
    fun load(): PendingCommand?
    fun save(value: PendingCommand)
    fun clear()
}

/**
 * One account's view of the journal. The shared file keeps its place while it is free or its own, so no
 * stored intent is ever moved; another account's unfinished intent stays in it and this account uses its own file.
 */
class AccountCommandStore(private val accountId: UUID, private val shared: PendingCommandStore,
    private val own: PendingCommandStore) : PendingCommandStore {
    override fun load(): PendingCommand? {
        val stored = own.load() ?: return shared.load()?.takeIf { it.accountId == accountId }
        if (stored.accountId != accountId) throw AuthException(Failure.STORAGE)
        return stored
    }
    override fun save(value: PendingCommand) {
        require(value.accountId == accountId)
        if (own.load() == null && shared.load().let { it == null || it.accountId == accountId }) shared.save(value)
        else own.save(value)
    }
    override fun clear() {
        if (own.load() != null) own.clear() else if (shared.load()?.accountId == accountId) shared.clear()
    }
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
                val operation = DriverOperation.valueOf(text("operation"))
                val required = setOf("accountId", "driverId", "operation", "createdAt", "offerId", "bookingId", "vehicleId", "online")
                require(v.keys == when {
                    operation == DriverOperation.ABORT && "incident" in v -> required + "abortReason" + "incident"
                    operation == DriverOperation.ABORT -> required + "abortReason"
                    operation == DriverOperation.ARRIVE && "arrivalMode" in v -> required + "arrivalMode"
                    else -> required
                })
                val online = v.getValue("online").let { if (it == JsonNull) null else (it as JsonPrimitive).also { p -> require(!p.isString) }.boolean }
                val reason = if (operation == DriverOperation.ABORT) AbortReason.valueOf(text("abortReason")) else null
                PendingCommand(DriverJson.uuid(text("accountId")), DriverJson.uuid(text("driverId")), operation,
                    DriverJson.instant(text("createdAt")), id("offerId"), id("bookingId"), id("vehicleId"), online, reason,
                    v["arrivalMode"]?.let { ArrivalMode.valueOf(text("arrivalMode")) },
                    v["incident"]?.let { (it as JsonPrimitive).also { p -> require(!p.isString && p.boolean) }.boolean } ?: false)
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
                value.abortReason?.let { put("abortReason", it.name) }
                value.arrivalMode?.let { put("arrivalMode", it.name) }
                if (value.incident) put("incident", true)
            }.toString().toByteArray()
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, keys.get()); require(cipher.iv.size == 12); cipher.updateAAD(aad)
                blob.replace(byteArrayOf(1) + cipher.iv + cipher.doFinal(plain))
            } finally { plain.fill(0) }
        } catch (error: Exception) { CommandDiagnostics.record("store.save.fail ${error.javaClass.simpleName}"); throw AuthException(Failure.STORAGE) }
    }
    override fun clear() { try { blob.delete() } catch (_: Exception) { throw AuthException(Failure.STORAGE) } }
}
