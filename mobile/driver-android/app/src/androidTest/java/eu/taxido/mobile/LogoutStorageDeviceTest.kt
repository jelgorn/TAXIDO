package eu.taxido.mobile

import android.os.Bundle
import android.system.Os
import android.util.AtomicFile
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.auth.*
import eu.taxido.mobile.core.model.*
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.core.security.*
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Real AtomicFile/AndroidKeyStore; faulted files and aliases belong only to this test. */
class LogoutStorageDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private class Api : AuthApi {
        val tokens = Tokens("a".repeat(43), Instant.now().plusSeconds(900), "r".repeat(43), Instant.now().plusSeconds(86400))
        val identity = Identity(UUID.randomUUID(), "logout-storage@example.test", setOf(Role.DRIVER))
        var network = false; var revoked = false; var refreshes = 0; var logouts = 0
        override suspend fun login(email: String, password: String, epoch: Long) = tokens
        override suspend fun me(access: String, epoch: Long) = identity
        override suspend fun refresh(token: String, epoch: Long): Tokens {
            refreshes++; if (revoked) throw AuthException(Failure.UNAUTHORIZED); return tokens
        }
        override suspend fun logout(refresh: String, epoch: Long) {
            assertEquals(tokens.refresh, refresh); logouts++
            if (network) throw AuthException(Failure.NETWORK)
            revoked = true
        }
        override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?): String =
            throw AssertionError("No feature/push request is authorized in this storage test")
        override fun cancelBefore(epoch: Long) = Unit
    }
    private inner class Fixture : AutoCloseable {
        val id = UUID.randomUUID().toString()
        val directory = File(context.noBackupFilesDir, "logout-storage-$id").apply { check(mkdir()) }
        val file = File(directory, "refresh")
        val alias = "taxido.test.logout.$id"
        val rawKeys = AndroidSecretKeyProvider(alias)
        val rawBlob = AndroidAtomicBlob(file)
        var fileDeletes = 0; var keyDeletes = 0; var markerWrites = 0
        var failDelete = false; var failKeyDelete = false
        val blob = object : AtomicBlob by rawBlob {
            override fun replace(bytes: ByteArray) { markerWrites++; rawBlob.replace(bytes) }
            override fun delete() { fileDeletes++; check(!failDelete); rawBlob.delete() }
        }
        val keys = object : SecretKeyProvider by rawKeys {
            override fun delete() { keyDeletes++; check(!failKeyDelete); rawKeys.delete() }
        }
        val api = Api()
        fun store() = EncryptedSessionStore(blob, keys)
        val auth = AuthRepository(api, store())
        suspend fun login() { auth.login(api.identity.email, "synthetic"); fileDeletes = 0; keyDeletes = 0; markerWrites = 0 }
        fun unreadable() {
            assertTrue(file.isFile); assertNull(rawKeys.get().encoded)
            Os.chmod(file.path, 0)
            try { FileInputStream(file).close(); fail("Expected actual EACCES from the app UID") }
            catch (_: FileNotFoundException) { assertTrue(Os.stat(file.path).st_size > 0) }
        }
        fun readable() { if (file.exists()) Os.chmod(file.path, 384) }
        override fun close() {
            Os.chmod(directory.path, 448); readable()
            try { rawBlob.delete() } finally { rawKeys.delete() }
            check(directory.delete())
        }
    }
    @Test fun trueAbsenceAndReadableCredentialKeepTheirOriginalBootstrapContracts() = runBlocking {
        Fixture().use { f ->
            assertNull(f.rawBlob.read()); f.auth.bootstrap()
            assertEquals(SessionStatus.ANONYMOUS, f.auth.state.value.status); assertEquals(0, f.api.refreshes)
            f.login()
            val restarted = AuthRepository(f.api, f.store()); restarted.bootstrap()
            assertEquals(SessionStatus.AUTHENTICATED, restarted.state.value.status); assertEquals(1, f.api.refreshes)
        }
    }
    @Test fun existingUnreadableCredentialCannotRefreshAfterUnconfirmedLogout() = runBlocking {
        Fixture().use { f ->
            f.login(); val original = f.file.readBytes(); f.unreadable(); f.api.network = true
            f.auth.logout(); f.readable()
            val unchanged = f.file.exists() && original.contentEquals(f.file.readBytes())
            val restarted = AuthRepository(f.api, f.store()); restarted.bootstrap()
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString("logoutStorage", "fileDeletes=${f.fileDeletes};keyDeletes=${f.keyDeletes};ciphertextUnchanged=$unchanged;bootstrap=${restarted.state.value.status};refreshes=${f.api.refreshes}")
            })
            assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, f.auth.state.value.status)
            assertNull(f.auth.state.value.logoutResult); assertEquals(1, f.api.logouts)
            assertEquals(SessionStatus.ANONYMOUS, restarted.state.value.status)
            assertEquals(0, f.api.refreshes); assertTrue(f.fileDeletes > 0); assertTrue(f.keyDeletes > 0)
            assertFalse(f.file.exists())
        }
    }
    @Test fun unreadableCredentialExercisesIndependentFallbacksAndTheExplicitTotalFailureLimit() = runBlocking {
        for (network in listOf(false, true)) for (fileFailure in listOf(false, true)) for (keyFailure in listOf(false, true)) {
            Fixture().use { f ->
                f.login(); f.unreadable(); f.api.network = network
                f.failDelete = fileFailure; f.failKeyDelete = keyFailure
                f.auth.logout()
                assertTrue(f.fileDeletes > 0); assertTrue(f.keyDeletes > 0); assertEquals(1, f.api.logouts)
                assertNull(f.auth.state.value.identity)
                f.failDelete = false; f.failKeyDelete = false; f.readable()
                val restarted = AuthRepository(f.api, f.store()); restarted.bootstrap()
                if (fileFailure && keyFailure) {
                    assertEquals(SessionStatus.LOGOUT_UNCONFIRMED, f.auth.state.value.status)
                    assertEquals(Failure.STORAGE, f.auth.state.value.failure)
                    assertEquals(1, f.api.refreshes)
                    assertEquals(network, restarted.state.value.status == SessionStatus.AUTHENTICATED)
                } else {
                    assertEquals(0, f.api.refreshes); assertNull(restarted.state.value.identity)
                }
            }
        }
    }
    @Test fun unrecoverableLegacyBackupIsNotConfirmedAbsence() {
        Fixture().use { f ->
            f.store().save(StoredRefresh(f.api.tokens.refresh, f.api.tokens.refreshExpiresAt, Recovery.READY))
            val backup = File(f.file.path + ".bak"); check(f.file.renameTo(backup))
            Os.chmod(f.directory.path, 320)
            try { f.rawBlob.read(); fail("A retained AtomicFile backup must not be reported absent") }
            catch (_: FileNotFoundException) { assertTrue(backup.isFile) }
        }
    }
    @Test fun postOpenReadFailurePreservesCauseAndInvalidatesOnlyItsRefreshAlias() = runBlocking {
        Fixture().use { f -> Fixture().use { unrelated ->
            f.login(); unrelated.login(); val untouched = unrelated.file.readBytes()
            val closed = object : AtomicFile(f.file) {
                override fun openRead(): FileInputStream = super.openRead().apply { close() }
            }
            AndroidAtomicBlob::class.java.getDeclaredField("atomic").apply { isAccessible = true }.set(f.rawBlob, closed)
            try { f.store().load(); fail("Expected read failure after a successful open") }
            catch (error: AuthException) { assertEquals(Failure.STORAGE, error.failure); assertTrue(error.cause is IOException) }
            assertTrue(f.fileDeletes > 0); assertTrue(f.keyDeletes > 0)
            assertArrayEquals(untouched, unrelated.file.readBytes()); assertEquals(0, unrelated.keyDeletes)
            assertEquals(unrelated.api.tokens.refresh, unrelated.store().load()!!.token)
            val restarted = AuthRepository(f.api, f.store()); restarted.bootstrap()
            assertEquals(SessionStatus.ANONYMOUS, restarted.state.value.status); assertEquals(0, f.api.refreshes)
        } }
    }
}
