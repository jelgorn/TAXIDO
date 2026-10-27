package eu.taxido.mobile

import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.core.security.*
import eu.taxido.mobile.feature.offers.*
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class EncryptedCommandStoreTest {
    private class Blob : AtomicBlob {
        var bytes: ByteArray? = null; var fail = false
        override fun read() = bytes
        override fun replace(bytes: ByteArray) { if (fail) error("disk"); this.bytes = bytes }
        override fun delete() { bytes = null }
    }
    private class Keys : SecretKeyProvider {
        var key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        override fun get() = key
        override fun delete() { key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
    }
    @Test fun restartRestoresExactIntentWithSeparateCiphertextAndFreshIv() {
        val blob = Blob(); val keys = Keys(); val store = EncryptedCommandStore(blob, keys)
        for (operation in DriverOperation.entries) {
            val intent = DriverFixtures.intent(operation); store.save(intent); val first = blob.bytes!!.copyOf()
            assertFalse(first.toString(Charsets.UTF_8).contains(intent.accountId.toString()))
            assertFalse(first.toString(Charsets.UTF_8).contains("ACCEPT"))
            assertEquals(intent, EncryptedCommandStore(blob, keys).load())
            store.save(intent); assertFalse(first.contentEquals(blob.bytes!!))
        }
    }
    @Test fun interruptedReplacementPreservesOriginalAndCorruptionNeverBecomesEmptySuccess() {
        val blob = Blob(); val keys = Keys(); val store = EncryptedCommandStore(blob, keys); val intent = DriverFixtures.intent()
        store.save(intent); blob.fail = true
        try { store.save(DriverFixtures.intent(DriverOperation.DECLINE)); fail() } catch (e: AuthException) { assertEquals(Failure.STORAGE, e.failure) }
        assertEquals(intent, store.load()); blob.bytes!![20] = (blob.bytes!![20].toInt() xor 1).toByte()
        try { store.load(); fail() } catch (e: AuthException) { assertEquals(Failure.STORAGE, e.failure) }
        assertNotNull(blob.bytes) // Evidence of the uncertain operation is not silently discarded.
    }
    @Test fun businessStorageFailureCannotDamageRefreshCredential() {
        val refreshBlob = Blob(); val refresh = EncryptedSessionStore(refreshBlob, Keys())
        val saved = StoredRefresh("r".repeat(43), java.time.Instant.parse("2030-01-01T00:00:00Z"), Recovery.READY)
        refresh.save(saved); val before = refreshBlob.bytes!!.copyOf()
        val commandBlob = Blob().apply { fail = true }; val commands = EncryptedCommandStore(commandBlob, Keys())
        try { commands.save(DriverFixtures.intent()); fail() } catch (e: AuthException) { assertEquals(Failure.STORAGE, e.failure) }
        assertArrayEquals(before, refreshBlob.bytes); assertEquals(saved.token, refresh.load()!!.token)
    }
}
