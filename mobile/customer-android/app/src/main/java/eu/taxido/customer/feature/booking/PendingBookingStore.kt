package eu.taxido.customer.feature.booking

import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.security.AtomicBlob
import eu.taxido.customer.core.security.SecretKeyProvider
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.*

enum class BookingCommandStatus { PENDING, RECEIVED }
data class PendingBooking(val accountId: UUID, val quoteId: UUID, val key: String, val createdAt: Instant,
    val bookingId: UUID? = null, val status: BookingCommandStatus = BookingCommandStatus.PENDING,
    val intentId: UUID, val customerId: UUID, val amount: BigDecimal) {
    init { require(key.matches(Regex("[A-Za-z0-9_-]{16,128}")) && (bookingId != null) == (status == BookingCommandStatus.RECEIVED)) }
    init { require(amount.signum() > 0 && amount.scale() <= 2) }
    override fun toString() = "PendingBooking[redacted]"
}
interface PendingBookingStore {
    fun load(account: UUID): PendingBooking?
    fun save(value: PendingBooking)
    fun clear(account: UUID)
}

/** Independent per-account ciphertext and AAD. Corruption is retained as a blocker, never 'no booking'. */
class EncryptedBookingStore(private val blob: (UUID) -> AtomicBlob, private val keys: SecretKeyProvider) : PendingBookingStore {
    private fun aad(account: UUID) = "TAXIDO/customer-booking/v1/$account".toByteArray()
    override fun load(account: UUID): PendingBooking? = try {
        blob(account).read()?.let { bytes ->
            require(bytes.size in 30..4096 && bytes[0] == 1.toByte())
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keys.get(), GCMParameterSpec(128, bytes.copyOfRange(1, 13))); cipher.updateAAD(aad(account))
            val plain = cipher.doFinal(bytes.copyOfRange(13, bytes.size))
            try {
                val json = Json.parseToJsonElement(plain.toString(Charsets.UTF_8)).jsonObject
                val version = json.getValue("schemaVersion") as JsonPrimitive; require(!version.isString && version.int == 2)
                val keys = setOf("schemaVersion", "accountId", "quoteId", "paymentMethod", "key", "createdAt", "bookingId", "status",
                    "intentId", "customerId", "amount")
                require(json.keys == keys)
                require(json.uuid("accountId") == account && json.text("paymentMethod") == "CARD")
                PendingBooking(account, json.uuid("quoteId"), json.text("key"), Instant.parse(json.text("createdAt")),
                    if (json.getValue("bookingId") == JsonNull) null else json.uuid("bookingId"), BookingCommandStatus.valueOf(json.text("status")),
                    json.uuid("intentId"), json.uuid("customerId"), json.text("amount").toBigDecimal())
            } finally { plain.fill(0) }
        }
    } catch (_: Exception) { throw AuthException(Failure.STORAGE) }
    override fun save(value: PendingBooking) {
        try {
            val plain = buildJsonObject {
                put("schemaVersion", 2); put("accountId", value.accountId.toString()); put("quoteId", value.quoteId.toString())
                // Constant kept so records of installed versions stay readable.
                put("paymentMethod", "CARD"); put("key", value.key); put("createdAt", value.createdAt.toString())
                put("intentId", value.intentId.toString()); put("customerId", value.customerId.toString()); put("amount", value.amount.toPlainString())
                put("bookingId", value.bookingId?.let { JsonPrimitive(it.toString()) } ?: JsonNull); put("status", value.status.name)
            }.toString().toByteArray()
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, keys.get())
                require(cipher.iv.size == 12); cipher.updateAAD(aad(value.accountId))
                blob(value.accountId).replace(byteArrayOf(1) + cipher.iv + cipher.doFinal(plain))
            } finally { plain.fill(0) }
        } catch (_: Exception) { throw AuthException(Failure.STORAGE) }
    }
    override fun clear(account: UUID) { try { blob(account).delete() } catch (_: Exception) { throw AuthException(Failure.STORAGE) } }
}
