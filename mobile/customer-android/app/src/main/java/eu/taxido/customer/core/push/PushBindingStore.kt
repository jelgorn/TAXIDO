package eu.taxido.customer.core.push

import eu.taxido.customer.core.security.AtomicBlob
import eu.taxido.customer.core.security.SecretKeyProvider
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.*

internal class PushBinding(
    val installation: UUID, val proof: String, val account: UUID? = null, val context: UUID? = null,
    val fid: String? = null, val enabled: Boolean = false,
) {
    fun withoutContext() = PushBinding(installation, proof)
    override fun toString() = "PushBinding[redacted]"
}

internal class PushBindingStore(private val blob: AtomicBlob, private val key: SecretKeyProvider) {
    private val aad = "TAXIDO/customer-push/v1".toByteArray()

    @Synchronized fun read(): PushBinding = existing() ?: PushBinding(UUID.randomUUID(),
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))).also(::save)

    @Synchronized fun existing(): PushBinding? {
        val bytes = blob.read() ?: return null
        require(bytes.size in 30..4096 && bytes[0] == 1.toByte())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key.get(), GCMParameterSpec(128, bytes.copyOfRange(1, 13)))
        cipher.updateAAD(aad)
        val plain = cipher.doFinal(bytes.copyOfRange(13, bytes.size))
        return try {
            val value = Json.parseToJsonElement(plain.toString(Charsets.UTF_8)).jsonObject
            fun text(name: String) = value.getValue(name).jsonPrimitive.contentOrNull
            val proof = requireNotNull(text("proof")).also { require(it.matches(Regex("[A-Za-z0-9_-]{43}"))) }
            val fid = text("fid")?.also { require(it.matches(Regex("[A-Za-z0-9_-]{22}"))) }
            PushBinding(UUID.fromString(text("installation")), proof, text("account")?.let(UUID::fromString),
                text("context")?.let(UUID::fromString), fid, value.getValue("enabled").jsonPrimitive.boolean)
        } finally { plain.fill(0) }
    }

    @Synchronized fun save(binding: PushBinding) {
        val plain = buildJsonObject {
            put("installation", binding.installation.toString()); put("proof", binding.proof)
            put("account", binding.account?.toString()); put("context", binding.context?.toString())
            put("fid", binding.fid); put("enabled", binding.enabled)
        }.toString().toByteArray()
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key.get())
            require(cipher.iv.size == 12)
            cipher.updateAAD(aad)
            blob.replace(byteArrayOf(1) + cipher.iv + cipher.doFinal(plain))
        } finally { plain.fill(0) }
    }
}
