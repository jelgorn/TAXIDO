package eu.taxido.customer.core.security

import android.content.Context
import eu.taxido.customer.feature.route.EncryptedRouteDraftStore
import eu.taxido.customer.feature.route.RouteDraftStore
import java.io.File
import java.security.MessageDigest

fun androidRouteDraftStore(context: Context): RouteDraftStore = EncryptedRouteDraftStore({ account ->
    val directory = File(context.noBackupFilesDir, "route-drafts.v1")
    check(directory.isDirectory || directory.mkdirs())
    val name = MessageDigest.getInstance("SHA-256").digest(account.toString().toByteArray()).joinToString("") { "%02x".format(it) }
    AndroidAtomicBlob(File(directory, name))
}, AndroidSecretKeyProvider("taxido.customer.route.v1"))
