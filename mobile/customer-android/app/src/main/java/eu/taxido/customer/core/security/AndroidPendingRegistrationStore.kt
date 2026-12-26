package eu.taxido.customer.core.security

import android.content.Context
import eu.taxido.customer.feature.authentication.EncryptedPendingRegistrationStore
import eu.taxido.customer.feature.authentication.PendingRegistrationStore
import java.io.File

fun androidPendingRegistrationStore(context: Context): PendingRegistrationStore = EncryptedPendingRegistrationStore(
    AndroidAtomicBlob { File(context.noBackupFilesDir, "pending-registration.v1") }, AndroidSecretKeyProvider("taxido.customer.registration.v1"))
