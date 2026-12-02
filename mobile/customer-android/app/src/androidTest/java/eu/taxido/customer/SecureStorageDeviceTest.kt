package eu.taxido.customer

import android.content.pm.ApplicationInfo
import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.security.*
import java.io.File
import java.io.FileNotFoundException
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SecureStorageDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @Test fun realKeystoreEncryptionAtomicReplacementCorruptionAndMissingKey() {
        val key = AndroidSecretKeyProvider("taxido.customer.instrumentation.only")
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
        assertTrue(File(context.noBackupFilesDir, "customer-refresh.v1").canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath + File.separator))
    }

    @Test fun unreadableRefreshFileIsNotAbsenceAndCleanupKeepsOtherKeys() {
        val id = UUID.randomUUID().toString()
        val file = File(context.noBackupFilesDir, "unreadable-refresh-$id")
        val key = AndroidSecretKeyProvider("taxido.test.refresh.$id")
        val unrelated = AndroidSecretKeyProvider("taxido.test.unrelated.$id")
        val blob = AndroidAtomicBlob(file)
        val store = EncryptedSessionStore(blob, key)
        val keyStore = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try {
            assertNull(blob.read())
            unrelated.get()
            store.save(StoredRefresh("r".repeat(43), Instant.now().plusSeconds(900), Recovery.READY))
            Os.chmod(file.path, 0)
            try { blob.read(); fail("Expected unreadable file") } catch (_: FileNotFoundException) {
                assertTrue(file.isFile)
            }
            try { store.load(); fail("Expected storage failure") } catch (error: AuthException) {
                assertEquals(eu.taxido.customer.core.network.Failure.STORAGE, error.failure)
            }
            assertFalse(file.exists())
            assertFalse(keyStore.containsAlias("taxido.test.refresh.$id"))
            assertTrue(keyStore.containsAlias("taxido.test.unrelated.$id"))
        } finally {
            if (file.exists()) Os.chmod(file.path, 384)
            try { store.clear() } finally { unrelated.delete() }
        }
    }
}
