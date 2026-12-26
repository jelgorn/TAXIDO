package eu.taxido.customer.feature.authentication

import eu.taxido.customer.core.network.AuthJson
import eu.taxido.customer.core.security.AtomicBlob
import eu.taxido.customer.core.security.SecretKeyProvider
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.*

/** A started registration. With [completionToken] the address is proven and only the password is missing. */
data class PendingRegistration(val email: String, val token: String, val expiresAt: Long, val resendAt: Long,
    val completionToken: String? = null) {
    override fun toString() = "PendingRegistration[redacted]"
}
interface PendingRegistrationStore {
    fun load(): PendingRegistration?
    fun save(value: PendingRegistration?)
}
/** Lets a registration continue after the process ends. Losing it only means starting again, so no failure is reported. */
class EncryptedPendingRegistrationStore(private val blob: AtomicBlob, private val keys: SecretKeyProvider,
    private val now: () -> Long = System::currentTimeMillis) : PendingRegistrationStore {
    private val aad = "TAXIDO/customer-registration/v1".toByteArray()
    override fun load(): PendingRegistration? = try {
        blob.read()?.let { bytes ->
            require(bytes.size in 30..4096 && bytes[0] == 1.toByte())
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keys.get(), GCMParameterSpec(128, bytes.copyOfRange(1, 13))); cipher.updateAAD(aad)
            val json = Json.parseToJsonElement(cipher.doFinal(bytes.copyOfRange(13, bytes.size)).toString(Charsets.UTF_8)).jsonObject
            fun text(name: String) = json[name]?.jsonPrimitive?.content
            PendingRegistration(requireNotNull(text("email")), requireNotNull(text("token")), requireNotNull(text("expiresAt")).toLong(),
                requireNotNull(text("resendAt")).toLong(), text("completionToken")).also { require(it.expiresAt > now()) }
        }
    } catch (_: Exception) { save(null); null }
    override fun save(value: PendingRegistration?) {
        try {
            if (value == null) { blob.delete(); return }
            val plain = AuthJson.body(*listOfNotNull("email" to value.email, "token" to value.token, "expiresAt" to value.expiresAt.toString(),
                "resendAt" to value.resendAt.toString(), value.completionToken?.let { "completionToken" to it }).toTypedArray()).toByteArray()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, keys.get())
            require(cipher.iv.size == 12); cipher.updateAAD(aad)
            blob.replace(byteArrayOf(1) + cipher.iv + cipher.doFinal(plain))
        } catch (_: Exception) { try { blob.delete() } catch (_: Exception) { /* It still expires. */ } }
    }
}
