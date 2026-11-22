package eu.taxido.customer.core.security

import android.content.Context
import eu.taxido.customer.feature.booking.EncryptedBookingStore
import eu.taxido.customer.feature.booking.PendingBookingStore
import java.io.File
import java.security.MessageDigest

fun androidBookingStore(context: Context): PendingBookingStore = EncryptedBookingStore({ account ->
    val directory = File(context.noBackupFilesDir, "booking-intents.v1")
    check(directory.isDirectory || directory.mkdirs())
    val name = MessageDigest.getInstance("SHA-256").digest(account.toString().toByteArray()).joinToString("") { "%02x".format(it) }
    val file = File(directory, name)
    val atomic = AndroidAtomicBlob(file)
    object : AtomicBlob by atomic {
        override fun read(): ByteArray? = atomic.read().also { bytes ->
            // FileNotFoundException also represents EACCES. An existing unreadable/unfinished intent is not absence.
            if (bytes == null) check(listOf(file, File(file.path + ".bak"), File(file.path + ".new")).none { it.exists() })
        }
    }
}, AndroidSecretKeyProvider("taxido.customer.booking.v1"))
