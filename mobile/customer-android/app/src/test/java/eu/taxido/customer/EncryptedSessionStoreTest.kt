package eu.taxido.customer

import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.security.*
import java.security.InvalidKeyException
import java.time.Instant
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class EncryptedSessionStoreTest {
    private class Blob : AtomicBlob {
        var bytes: ByteArray? = null
        var failWrite = false
        override fun read() = bytes
        override fun replace(bytes: ByteArray) { if (failWrite) error("IO failure"); this.bytes = bytes }
        override fun delete() { bytes = null }
    }
    private class Keys : SecretKeyProvider {
        var key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        var invalid = false
        override fun get() = if (invalid) throw InvalidKeyException() else key
        override fun delete() { invalid = false; key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
    }
    private val saved = StoredRefresh("r".repeat(43), Instant.parse("2030-01-01T00:00:00Z"), Recovery.READY)
    @Test fun encryptedRoundTripUsesFreshIvAndNeverWritesAccessOrPlaintext() {
        val blob = Blob(); val store = EncryptedSessionStore(blob, Keys())
        store.save(saved); val first = blob.bytes!!
        assertFalse(first.toString(Charsets.UTF_8).contains(saved.token))
        assertFalse(first.toString(Charsets.UTF_8).contains("access"))
        assertEquals(saved.token, store.load()!!.token)
        store.save(saved); assertFalse(first.contentEquals(blob.bytes!!))
        assertFalse(first.copyOfRange(1, 13).contentEquals(blob.bytes!!.copyOfRange(1, 13)))
        store.clear(); assertNull(blob.bytes)
    }
    @Test fun rotationSecretIsStoredEncryptedAndStaysTheSame() {
        val blob = Blob(); val store = EncryptedSessionStore(blob, Keys())
        assertNull(saved.attempt); assertFalse(saved.withRecovery(Recovery.ROTATING).usable)
        val started = saved.withAttempt().withRecovery(Recovery.ROTATING)
        store.save(started)
        val loaded = store.load()!!
        assertEquals(started.attempt, loaded.attempt); assertEquals(started.attempt, loaded.withAttempt().attempt)
        assertTrue(loaded.usable); assertFalse(loaded.refused().usable)
        assertNotEquals(started.attempt, saved.withAttempt().attempt)
        assertFalse(blob.bytes!!.toString(Charsets.UTF_8).contains(started.attempt!!))
    }
    @Test fun deviceTokenSurvivesRestartAndADamagedOneIsIgnored() {
        val blob = Blob()
        BlobDeviceTokenStore(blob).save("d".repeat(43))
        assertEquals("d".repeat(43), BlobDeviceTokenStore(blob).load())
        BlobDeviceTokenStore(blob).save("not a token"); assertEquals("d".repeat(43), BlobDeviceTokenStore(blob).load())
        blob.failWrite = true; BlobDeviceTokenStore(blob).save("e".repeat(43))
        blob.bytes = byteArrayOf(1, 2); assertNull(BlobDeviceTokenStore(blob).load())
    }
    @Test fun markerAndNewCredentialAreAtomicReplacements() {
        val blob = Blob(); val store = EncryptedSessionStore(blob, Keys())
        store.save(saved.withRecovery(Recovery.ROTATING))
        blob.failWrite = true
        try { store.save(saved); fail() } catch (_: AuthException) { }
        assertEquals(Recovery.ROTATING, store.load()!!.recovery)
        blob.failWrite = false
        store.save(StoredRefresh("n".repeat(43), saved.expiresAt, Recovery.READY))
        assertEquals("n".repeat(43), store.load()!!.token)
        assertEquals(Recovery.READY, store.load()!!.recovery)
    }
    @Test fun tamperedCiphertextOrWrongKeyNeverReturnsCredential() {
        for (wrongKey in listOf(false, true)) {
            val blob = Blob(); val keys = Keys(); val store = EncryptedSessionStore(blob, keys)
            store.save(saved)
            if (wrongKey) keys.delete() else blob.bytes!![20] = (blob.bytes!![20].toInt() xor 1).toByte()
            try { store.load(); fail() } catch (_: AuthException) { }
            assertNull(blob.bytes)
        }
    }
    @Test fun keyInvalidationDiscardsCiphertextAndAllowsFreshLogin() {
        val blob = Blob(); val keys = Keys(); val store = EncryptedSessionStore(blob, keys)
        store.save(saved); keys.invalid = true
        try { store.load(); fail() } catch (_: AuthException) { }
        assertNull(blob.bytes); store.save(saved); assertEquals(saved.token, store.load()!!.token)
    }
    @Test fun keyInvalidationDuringInitialSaveAllowsExplicitFreshLogin() {
        val blob = Blob(); val keys = Keys(); val store = EncryptedSessionStore(blob, keys)
        keys.invalid = true
        try { store.save(saved); fail() } catch (_: AuthException) { }
        assertNull(blob.bytes)
        store.save(saved); assertEquals(saved.token, store.load()!!.token)
    }
}
