package eu.taxido.mobile

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.security.*
import java.security.InvalidKeyException
import java.time.Instant
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class EncryptedSessionStoreTest {
    private class Blob : AtomicBlob {
        var bytes: ByteArray? = null
        var failWrite = false
        var failDelete = false
        var deletes = 0
        override fun read() = bytes
        override fun replace(bytes: ByteArray) { if (failWrite) error("IO failure"); this.bytes = bytes }
        override fun delete() { deletes++; check(!failDelete); bytes = null }
    }
    private class Keys : SecretKeyProvider {
        var key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        var invalid = false
        var failDelete = false
        var deletes = 0
        override fun get() = if (invalid) throw InvalidKeyException() else key
        override fun delete() {
            deletes++; check(!failDelete)
            invalid = false; key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }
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
    @Test fun clearAttemptsBothIndependentActionsAndReportsEveryFailedAction() {
        for (fileFailure in listOf(false, true)) for (keyFailure in listOf(false, true)) {
            val blob = Blob().apply { failDelete = fileFailure }
            val keys = Keys().apply { failDelete = keyFailure }
            val store = EncryptedSessionStore(blob, keys)
            store.save(saved)
            var reported: AuthException? = null
            try { store.clear() } catch (error: AuthException) { reported = error }
            assertEquals(1, blob.deletes)
            assertEquals(1, keys.deletes)
            assertEquals(listOf(fileFailure, keyFailure).count { it }, reported?.suppressed?.size ?: 0)
            if (fileFailure || keyFailure) assertNotNull(reported) else assertNull(reported)
            if (!fileFailure) assertNull(blob.bytes)
        }
    }
    @Test fun loadAndSaveKeyErrorsStillInvalidateKeyWhenFileDeletionFails() {
        for (reading in listOf(false, true)) {
            val blob = Blob()
            val keys = Keys()
            val store = EncryptedSessionStore(blob, keys)
            store.save(saved)
            val original = requireNotNull(blob.bytes).copyOf()
            val originalKey = keys.key
            keys.invalid = true; blob.failDelete = true
            try {
                if (reading) store.load() else store.save(saved)
                fail("Expected storage failure")
            } catch (error: AuthException) {
                assertNotNull(error.cause)
                assertEquals(1, error.cause!!.suppressed.size)
            }
            assertEquals(1, blob.deletes); assertEquals(1, keys.deletes)
            assertNotSame(originalKey, keys.key)
            assertArrayEquals(original, blob.bytes)
            blob.failDelete = false
            try { EncryptedSessionStore(blob, keys).load(); fail("Old ciphertext must be unusable") }
            catch (_: AuthException) { }
            assertNull(blob.bytes)
        }
    }
    @Test fun clearingRefreshCredentialPreservesOtherKeysAndCiphertext() {
        val unrelatedBlob = Blob()
        val unrelatedKeys = Keys()
        val unrelated = EncryptedSessionStore(unrelatedBlob, unrelatedKeys)
        unrelated.save(saved)
        val original = requireNotNull(unrelatedBlob.bytes).copyOf()
        val originalKey = unrelatedKeys.key
        EncryptedSessionStore(Blob(), Keys()).clear()
        assertSame(originalKey, unrelatedKeys.key)
        assertEquals(0, unrelatedKeys.deletes)
        assertArrayEquals(original, unrelatedBlob.bytes)
        assertTrue(unrelated.load()!!.token == saved.token)
    }
}
