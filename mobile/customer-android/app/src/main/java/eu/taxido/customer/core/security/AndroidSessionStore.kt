package eu.taxido.customer.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class AndroidSecretKeyProvider(private val alias: String = "taxido.customer.refresh.v1") : SecretKeyProvider {
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    override fun get(): SecretKey {
        (store().getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }
    override fun delete() {
        val keyStore = store()
        keyStore.deleteEntry(alias)
        check(!keyStore.containsAlias(alias))
    }
}

class AndroidAtomicBlob(fileProvider: () -> File) : AtomicBlob {
    constructor(file: File) : this({ file })

    private val file by lazy(fileProvider)
    private val atomic by lazy { AtomicFile(file) }
    private fun absent() = listOf(file, File(file.path + ".bak"), File(file.path + ".new"))
        .all { Files.notExists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }

    override fun read(): ByteArray? {
        val stream = try { atomic.openRead() } catch (error: FileNotFoundException) {
            if (absent()) return null
            throw error
        }
        return stream.use {
            require(it.channel.size() <= 4096)
            it.readBytes()
        }
    }
    override fun replace(bytes: ByteArray) {
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            atomic.finishWrite(stream)
            // Fail closed if a platform/filesystem error prevented the marker/replacement.
            check(atomic.readFully().contentEquals(bytes))
        } catch (error: Exception) { atomic.failWrite(stream); throw error }
    }
    override fun delete() {
        atomic.delete()
        check(absent())
    }
}

fun androidSessionStore(context: Context): SessionStore = EncryptedSessionStore(
    AndroidAtomicBlob { File(context.noBackupFilesDir, "customer-refresh.v1") }, AndroidSecretKeyProvider())

fun androidDeviceTokenStore(context: Context): DeviceTokenStore = BlobDeviceTokenStore(
    AndroidAtomicBlob { File(context.noBackupFilesDir, "customer-device.v1") })
