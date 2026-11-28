package eu.taxido.customer.feature.authentication

import android.util.AtomicFile
import java.io.File

data class PendingVerification(val email: String, val resendAt: Long, val expiresAt: Long) {
    override fun toString() = "PendingVerification[redacted]"
}
interface PendingVerificationStore {
    fun load(): PendingVerification?
    fun save(value: PendingVerification?)
}
/** Private no-backup recovery hint, never a credential or proof of account ownership. */
class FilePendingVerificationStore(directory: File) : PendingVerificationStore {
    private val file = AtomicFile(File(directory, "pending-verification.v1"))
    override fun load(): PendingVerification? = try {
        val parts = file.openRead().bufferedReader().use { it.readText().split('\n') }
        PendingVerification(parts[0], parts[1].toLong(), parts[2].toLong()).takeIf {
            AccountValidation.email(it.email) && it.expiresAt > System.currentTimeMillis()
        }
    } catch (_: Exception) { null }
    override fun save(value: PendingVerification?) {
        if (value == null) { file.delete(); return }
        val stream = file.startWrite()
        try {
            stream.write("${value.email}\n${value.resendAt}\n${value.expiresAt}".toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (error: Exception) { file.failWrite(stream); throw error }
    }
}
