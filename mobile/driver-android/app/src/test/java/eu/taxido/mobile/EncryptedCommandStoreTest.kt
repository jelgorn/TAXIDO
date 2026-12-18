package eu.taxido.mobile

import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.core.security.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.ride.ArrivalMode
import javax.crypto.KeyGenerator
import javax.crypto.Cipher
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

    @Test fun anArrivalRetryPreservesTheConfirmedModeAcrossProcessRestart() {
        val blob = Blob(); val keys = Keys()
        for (mode in ArrivalMode.entries) {
            val intent = DriverFixtures.intent(DriverOperation.ARRIVE).copy(arrivalMode = mode)
            EncryptedCommandStore(blob, keys).save(intent)
            assertEquals(intent, EncryptedCommandStore(blob, keys).load())
        }
    }
    @Test fun businessStorageFailureCannotDamageRefreshCredential() {
        val refreshBlob = Blob(); val refresh = EncryptedSessionStore(refreshBlob, Keys())
        val saved = StoredRefresh("r".repeat(43), java.time.Instant.parse("2030-01-01T00:00:00Z"), Recovery.READY)
        refresh.save(saved); val before = refreshBlob.bytes!!.copyOf()
        val commandBlob = Blob().apply { fail = true }; val commands = EncryptedCommandStore(commandBlob, Keys())
        try { commands.save(DriverFixtures.intent()); fail() } catch (e: AuthException) { assertEquals(Failure.STORAGE, e.failure) }
        assertArrayEquals(before, refreshBlob.bytes); assertEquals(saved.token, refresh.load()!!.token)
    }
    @Test fun legacyI21V1PayloadsDecryptWithoutMigrationOrDataLoss() {
        val f = DriverFixtures
        for (operation in listOf(DriverOperation.PRESENCE, DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
            val intent = f.intent(operation); val blob = Blob(); val keys = Keys()
            // The exact I21 wire shape and envelope, independent of the new store's serializer.
            val legacy = """{"accountId":"${f.account}","driverId":"${f.driver}","operation":"$operation","createdAt":"${f.time}","offerId":${if (operation == DriverOperation.PRESENCE) "null" else "\"${f.offer}\""},"bookingId":${if (operation == DriverOperation.PRESENCE) "null" else "\"${f.booking}\""},"vehicleId":${if (operation == DriverOperation.PRESENCE) "null" else "\"${f.vehicle}\""},"online":${if (operation == DriverOperation.PRESENCE) "false" else "null"}}"""
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, keys.get())
            cipher.updateAAD("TAXIDO/driver-command/v1".toByteArray())
            blob.bytes = byteArrayOf(1) + cipher.iv + cipher.doFinal(legacy.toByteArray()); val before = blob.bytes!!.copyOf()
            assertEquals(intent, EncryptedCommandStore(blob, keys).load()); assertArrayEquals(before, blob.bytes)
        }
    }
}
