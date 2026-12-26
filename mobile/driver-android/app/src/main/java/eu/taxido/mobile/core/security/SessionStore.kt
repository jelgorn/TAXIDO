package eu.taxido.mobile.core.security

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import java.time.Instant
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class Recovery { READY, ROTATING, LOGOUT_PENDING }

/** [attempt] is the secret of a started rotation. Only its holder may repeat that rotation after a lost response. */
class StoredRefresh(val token: String, val expiresAt: Instant, val recovery: Recovery, val attempt: String? = null) {
    /** A rotation whose result is unknown can be repeated safely only with the secret it was sent with. */
    val usable get() = recovery == Recovery.READY || recovery == Recovery.ROTATING && attempt != null
    fun withRecovery(value: Recovery) = StoredRefresh(token, expiresAt, value, attempt)
    /** The server answered that this token is over, so it must not be sent again. */
    fun refused() = StoredRefresh(token, expiresAt, Recovery.ROTATING)
    fun withAttempt() = if (attempt != null) this else StoredRefresh(token, expiresAt, recovery, newSecret())
    override fun toString() = "StoredRefresh[redacted]"
}

private fun newSecret(): String = ByteArray(32).also(SecureRandom()::nextBytes)
    .let(Base64.getUrlEncoder().withoutPadding()::encodeToString)

/** Marks this phone as one the user already signed in from, so guesses from elsewhere cannot slow it down.
 * It signs nobody in and survives logout. Losing it only means the ordinary limits apply. */
interface DeviceTokenStore {
    fun load(): String?
    fun save(value: String)
}

class BlobDeviceTokenStore(private val blob: AtomicBlob) : DeviceTokenStore {
    override fun load() = try { blob.read()?.toString(Charsets.US_ASCII)?.takeIf(opaque::matches) } catch (_: Exception) { null }
    override fun save(value: String) {
        if (opaque.matches(value)) try { blob.replace(value.toByteArray(Charsets.US_ASCII)) } catch (_: Exception) { }
    }
    private companion object { val opaque = Regex("[A-Za-z0-9_-]{43}") }
}

interface SessionStore {
    fun load(): StoredRefresh?
    fun save(value: StoredRefresh)

    /** Prepare without touching the committed record. Publish only if the commit callback returns. */
    fun save(value: StoredRefresh, authorizeCommit: () -> Unit) {
        authorizeCommit() // In-memory stores have no preparation step.
        save(value)
    }
    fun clear()
}

interface AtomicBlob {
    fun read(): ByteArray?
    fun replace(bytes: ByteArray)
    fun delete()
}

interface SecretKeyProvider {
    fun get(): SecretKey
    fun delete()
}

/** JCA AES-GCM; the Android implementation supplies an unexportable Keystore key. */
class EncryptedSessionStore(private val blob: AtomicBlob, private val keys: SecretKeyProvider) : SessionStore {
    private val aad = "TAXIDO/mobile-refresh/v1".toByteArray()

    override fun load(): StoredRefresh? {
        try {
            val bytes = blob.read() ?: return null
            require(bytes.size in 30..4096 && bytes[0] == 1.toByte())
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keys.get(), GCMParameterSpec(128, bytes.copyOfRange(1, 13)))
            cipher.updateAAD(aad)
            val plain = cipher.doFinal(bytes.copyOfRange(13, bytes.size))
            try {
                val json = Json.parseToJsonElement(plain.toString(Charsets.UTF_8)).jsonObject
                val token = json.getValue("refresh").jsonPrimitive.content
                require(Regex("[A-Za-z0-9_-]{43}").matches(token))
                return StoredRefresh(token, Instant.parse(json.getValue("expires").jsonPrimitive.content),
                    Recovery.valueOf(json.getValue("recovery").jsonPrimitive.content),
                    json["attempt"]?.jsonPrimitive?.content?.also { require(Regex("[A-Za-z0-9_-]{43}").matches(it)) })
            } finally { plain.fill(0) }
        } catch (error: Exception) {
            // Corruption, restore without the key, or key invalidation never authorizes a session.
            try { clear() } catch (cleanup: Exception) { error.addSuppressed(cleanup) }
            throw AuthException(Failure.STORAGE).apply { initCause(error) }
        }
    }

    override fun save(value: StoredRefresh) = save(value) {}

    override fun save(value: StoredRefresh, authorizeCommit: () -> Unit) {
        try {
            val plain = eu.taxido.mobile.core.network.AuthJson.body(*listOfNotNull("refresh" to value.token,
                "expires" to value.expiresAt.toString(), "recovery" to value.recovery.name,
                value.attempt?.let { "attempt" to it }).toTypedArray()).toByteArray()
            val encrypted = try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, keys.get()) // Provider generates a fresh random 96-bit IV.
                require(cipher.iv.size == 12)
                cipher.updateAAD(aad)
                byteArrayOf(1) + cipher.iv + cipher.doFinal(plain)
            } finally { plain.fill(0) }
            authorizeCommit()
            blob.replace(encrypted)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: AuthException) {
            throw error
        } catch (error: GeneralSecurityException) {
            // An invalidated key must not permanently prevent a fresh password login.
            // Discard the unusable record; never retry a refresh with its old credential.
            try { clear() } catch (cleanup: Exception) { error.addSuppressed(cleanup) }
            throw AuthException(Failure.STORAGE).apply { initCause(error) }
        } catch (error: Exception) { throw AuthException(Failure.STORAGE).apply { initCause(error) } }
    }

    override fun clear() {
        val failure = AuthException(Failure.STORAGE)
        try { blob.delete() } catch (error: Exception) { failure.addSuppressed(error) }
        // This provider owns only the refresh credential key. Attempt it even if the file is inaccessible.
        try { keys.delete() } catch (error: Exception) { failure.addSuppressed(error) }
        if (failure.suppressed.isNotEmpty()) throw failure
    }
}
