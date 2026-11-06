package eu.taxido.mobile

import android.content.pm.ApplicationInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.security.*
import java.io.File
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SecureStorageDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @Test fun realKeystoreEncryptionAtomicReplacementCorruptionAndMissingKey() {
        val key = AndroidSecretKeyProvider("taxido.instrumentation.only")
        val file = File(context.noBackupFilesDir, "instrumentation-refresh")
        val store = EncryptedSessionStore(AndroidAtomicBlob(file), key)
        val refresh = StoredRefresh("r".repeat(43), Instant.now().plusSeconds(900), Recovery.READY)
        try {
            assertNull(key.get().encoded) // AndroidKeyStore key is not exportable.
            store.save(refresh)
            assertFalse(file.readText().contains(refresh.token))
            assertEquals(refresh.token, store.load()!!.token)
            store.save(refresh.withRecovery(Recovery.ROTATING))
            assertEquals(Recovery.ROTATING, store.load()!!.recovery)
            store.save(refresh)
            val bytes = file.readBytes(); bytes[20] = (bytes[20].toInt() xor 1).toByte(); file.writeBytes(bytes)
            try { store.load(); fail() } catch (_: AuthException) { }
            assertFalse(file.exists())
            store.save(refresh); key.delete()
            try { store.load(); fail() } catch (_: AuthException) { }
            assertFalse(file.exists())
        } finally { store.clear(); key.delete() }
    }
    @Test fun manifestAndBothBackupTransportsExcludeCredentials() {
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        for (resource in listOf(R.xml.backup_rules, R.xml.data_extraction_rules)) {
            context.resources.getXml(resource).use { parser ->
                var excludes = 0
                while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "exclude") excludes++
                }
                assertEquals(if (resource == R.xml.backup_rules) 5 else 10, excludes)
            }
        }
        assertTrue(File(context.noBackupFilesDir, "refresh.v1").canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath + File.separator))
    }
    @Test fun failedFileCleanupInvalidatesOnlyTheRefreshAliasAndOldCiphertext() {
        val refreshAlias = "taxido.instrumentation.refresh-only"
        val unrelatedAlias = "taxido.instrumentation.unrelated"
        val keys = AndroidSecretKeyProvider(refreshAlias)
        val unrelatedKeys = AndroidSecretKeyProvider(unrelatedAlias)
        val blob = AndroidAtomicBlob(File(context.noBackupFilesDir, "instrumentation-failed-refresh"))
        val unrelatedBlob = AndroidAtomicBlob(File(context.noBackupFilesDir, "instrumentation-unrelated"))
        val unrelated = EncryptedSessionStore(unrelatedBlob, unrelatedKeys)
        var failKeyRead = false
        var failDelete = false
        val wrappedKeys = object : SecretKeyProvider by keys {
            override fun get(): javax.crypto.SecretKey {
                if (failKeyRead) { failKeyRead = false; throw java.security.InvalidKeyException() }
                return keys.get()
            }
        }
        val wrappedBlob = object : AtomicBlob by blob {
            override fun delete() { check(!failDelete); blob.delete() }
        }
        val refresh = StoredRefresh("r".repeat(43), Instant.now().plusSeconds(900), Recovery.READY)
        try {
            unrelated.save(refresh)
            val store = EncryptedSessionStore(wrappedBlob, wrappedKeys)
            store.save(refresh)
            failKeyRead = true; failDelete = true
            try { store.load(); fail("Expected storage failure") } catch (_: AuthException) { }
            val keyStore = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            assertFalse(keyStore.containsAlias(refreshAlias))
            assertTrue(keyStore.containsAlias(unrelatedAlias))
            assertTrue(unrelated.load()!!.token == refresh.token)
            assertNotNull(blob.read())
            failDelete = false
            try { EncryptedSessionStore(blob, keys).load(); fail("Old ciphertext must be unusable") }
            catch (_: AuthException) { }
            assertNull(blob.read())
        } finally {
            try { blob.delete() } finally { keys.delete() }
            try { unrelatedBlob.delete() } finally { unrelatedKeys.delete() }
        }
    }
}
