package eu.taxido.mobile.core.push

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.security.AtomicBlob
import eu.taxido.mobile.core.security.SecretKeyProvider
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.*

/** Separate no-backup AtomicFile and Keystore key; no plaintext routing token. */
class EncryptedPushStore(private val blob: AtomicBlob, private val keys: SecretKeyProvider) : PushStore {
    private val aad = "TAXIDO/push/v1".toByteArray()
    @Synchronized override fun load(): PushBinding = try {
        val bytes = blob.read()
        if (bytes == null) PushBinding(UUID.randomUUID()).also(::save) else {
            require(bytes.size in 30..8192 && bytes[0] == 1.toByte())
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keys.get(), GCMParameterSpec(128, bytes.copyOfRange(1, 13))); cipher.updateAAD(aad)
            val plain = cipher.doFinal(bytes.copyOfRange(13, bytes.size))
            try {
                val json = Json.parseToJsonElement(plain.toString(Charsets.UTF_8)).jsonObject
                require(json.keys == setOf("installationId", "accountId", "contextId", "token", "installationSecret"))
                fun text(key: String) = json.getValue(key).let { if (it == JsonNull) null else it.jsonPrimitive.also { v -> require(v.isString) }.content }
                val secret = requireNotNull(text("installationSecret")); require(secret.matches(Regex("[A-Za-z0-9_-]{43}")))
                PushBinding(UUID.fromString(text("installationId")), text("accountId")?.let(UUID::fromString), text("contextId")?.let(UUID::fromString), text("token"), secret)
            } finally { plain.fill(0) }
        }
    } catch (_: Exception) { throw AuthException(Failure.STORAGE) }
    @Synchronized override fun save(binding: PushBinding) {
        try {
            val plain = buildJsonObject {
                put("installationId", binding.installationId.toString())
                put("accountId", binding.accountId?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
                put("contextId", binding.contextId?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
                put("token", binding.token?.let(::JsonPrimitive) ?: JsonNull)
                put("installationSecret", binding.installationSecret)
            }.toString().toByteArray()
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, keys.get()); cipher.updateAAD(aad); require(cipher.iv.size == 12)
                blob.replace(byteArrayOf(1) + cipher.iv + cipher.doFinal(plain))
            } finally { plain.fill(0) }
        } catch (_: Exception) { throw AuthException(Failure.STORAGE) }
    }
}
