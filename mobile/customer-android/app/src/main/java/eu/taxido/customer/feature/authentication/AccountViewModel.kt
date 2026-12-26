package eu.taxido.customer.feature.authentication

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.customer.R
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AccountPage { LOGIN, REGISTER, VERIFY, CHANGE_EMAIL, VERIFIED, RESET_REQUEST, RESET_SENT, RESET_CONFIRM, RESET_SUCCESS }
data class AccountForm(
    val page: AccountPage = AccountPage.LOGIN, val email: String = "", val password: String = "",
    val code: String = "", val token: String = "", val busy: Boolean = false, val message: Int? = null,
    val errors: Map<String, Int> = emptyMap(), val failure: Failure? = null, val retryAfterMillis: Long = 0,
    val confirmation: String = "", val newEmail: String = "", val resendAt: Long = 0,
) { override fun toString() = "AccountForm[redacted]" }

class AccountViewModel(private val auth: AuthRepository, private val accounts: AccountRepository,
    private val pending: PendingVerificationStore? = null) : ViewModel() {
    val session = auth.state
    private val restored = pending?.load()
    private val mutable = MutableStateFlow(restored?.let { AccountForm(AccountPage.VERIFY, email = it.email, resendAt = it.resendAt) } ?: AccountForm())
    val form = mutable.asStateFlow()
    private var generation = 0L

    fun open(page: AccountPage) {
        if (!mutable.value.busy && !session.value.busy) {
            generation++
            val current = mutable.value
            mutable.value = AccountForm(page, email = current.email, resendAt = current.resendAt)
        }
    }
    fun email(value: String) = edit("email") { copy(email = value) }
    fun newEmail(value: String) = edit("newEmail") { copy(newEmail = value) }
    fun password(value: String) = edit("password") { copy(password = value) }
    fun confirmation(value: String) = edit("confirmation") { copy(confirmation = value) }
    fun code(value: String) = edit("code") { copy(code = value) }
    private fun edit(field: String, update: AccountForm.() -> AccountForm) {
        if (mutable.value.enabled(session.value)) mutable.value = mutable.value.update().copy(message = null, failure = null, errors = mutable.value.errors - field)
    }
    /** Incoming credentials remain only in this ViewModel, never SavedState or a durable store. */
    fun resetLink(token: String?) {
        generation++
        mutable.value = AccountForm(AccountPage.RESET_CONFIRM, token = token.orEmpty(),
            message = if (AccountValidation.resetToken(token.orEmpty())) null else R.string.auth_invalid_link)
    }
    private fun rememberVerification(email: String, resendAt: Long) {
        pending?.save(PendingVerification(email, resendAt, System.currentTimeMillis() + 86_400_000))
    }
    fun submit() {
        val current = mutable.value
        if (!current.enabled(session.value)) return
        if (current.page in setOf(AccountPage.VERIFIED, AccountPage.RESET_SUCCESS)) { open(AccountPage.LOGIN); return }
        if (current.page == AccountPage.RESET_SENT) return
        val errors = current.inputErrors()
        if (errors.isNotEmpty()) { mutable.value = current.copy(errors = errors, message = R.string.auth_check_fields); return }
        val epoch = session.value.epoch
        val request = generation
        mutable.value = current.copy(password = "", confirmation = "", code = "", busy = true, message = null, errors = emptyMap(), failure = null)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    when (current.page) {
                        AccountPage.LOGIN -> auth.login(current.email, current.password)
                        AccountPage.REGISTER -> accounts.register(current.email, current.password, epoch)
                        AccountPage.VERIFY -> accounts.verify(current.email, current.code, epoch)
                        AccountPage.CHANGE_EMAIL -> accounts.correctEmail(current.email, current.password, current.newEmail, epoch)
                        AccountPage.RESET_REQUEST -> accounts.requestReset(current.email, epoch)
                        AccountPage.RESET_CONFIRM -> { accounts.confirmReset(current.token, current.password, epoch); auth.forgetLocal() }
                        else -> Unit
                    }
                }
                if (request != generation || current.page !in setOf(AccountPage.LOGIN, AccountPage.RESET_CONFIRM) && session.value.epoch != epoch) return@launch
                val next = when (current.page) {
                    AccountPage.REGISTER, AccountPage.CHANGE_EMAIL -> AccountPage.VERIFY
                    AccountPage.VERIFY -> AccountPage.VERIFIED
                    AccountPage.RESET_REQUEST -> AccountPage.RESET_SENT
                    AccountPage.RESET_CONFIRM -> AccountPage.RESET_SUCCESS
                    AccountPage.LOGIN -> if (session.value.failureCode == "EMAIL_VERIFICATION_REQUIRED") AccountPage.VERIFY else AccountPage.LOGIN
                    else -> current.page
                }
                val email = if (current.page == AccountPage.CHANGE_EMAIL) current.newEmail.trim() else current.email.trim()
                val cooldown = if (current.page in setOf(AccountPage.REGISTER, AccountPage.CHANGE_EMAIL, AccountPage.RESET_REQUEST)) System.currentTimeMillis() + 60_000 else current.resendAt
                if (next == AccountPage.VERIFY) rememberVerification(email, cooldown)
                if (next == AccountPage.VERIFIED || session.value.status == SessionStatus.AUTHENTICATED) pending?.save(null)
                mutable.value = if (session.value.status == SessionStatus.AUTHENTICATED) AccountForm() else AccountForm(next, email = email, resendAt = cooldown,
                    message = when (current.page) {
                        AccountPage.REGISTER, AccountPage.CHANGE_EMAIL -> R.string.auth_registration_sent
                        AccountPage.VERIFY -> R.string.auth_verified_description
                        AccountPage.RESET_REQUEST -> R.string.auth_reset_sent_description
                        AccountPage.RESET_CONFIRM -> R.string.auth_reset_success_description
                        else -> null
                    })
            } catch (error: AuthException) {
                if (request == generation && session.value.epoch == epoch) mutable.value = mutable.value.copy(busy = false, failure = error.failure, retryAfterMillis = error.retryAfterMillis,
                    token = if (error.code == "INVALID_RESET") "" else mutable.value.token,
                    message = when (error.code) {
                        "INVALID_RESET" -> R.string.auth_invalid_link
                        "INVALID_VERIFICATION" -> R.string.auth_invalid_code
                        "INVALID_EMAIL_CORRECTION" -> R.string.auth_correction_failed
                        else -> null
                    })
            } catch (_: java.io.IOException) {
                if (request == generation) mutable.value = mutable.value.copy(failure = Failure.STORAGE)
            } finally { if (request == generation) mutable.value = mutable.value.copy(busy = false) }
        }
    }
    fun resend() {
        val current = mutable.value
        if (!current.enabled(session.value) || current.page !in setOf(AccountPage.VERIFY, AccountPage.RESET_SENT)
            || System.currentTimeMillis() < current.resendAt || !AccountValidation.email(current.email)) return
        val epoch = session.value.epoch
        val request = generation
        val next = System.currentTimeMillis() + 60_000
        mutable.value = current.copy(busy = true, resendAt = next, message = null, failure = null, code = "")
        viewModelScope.launch {
            try {
                if (current.page == AccountPage.VERIFY) rememberVerification(current.email, next)
                withContext(Dispatchers.IO) {
                    if (current.page == AccountPage.VERIFY) accounts.resend(current.email, epoch) else accounts.requestReset(current.email, epoch)
                }
                if (request == generation && session.value.epoch == epoch) mutable.value = mutable.value.copy(message =
                    if (current.page == AccountPage.VERIFY) R.string.auth_registration_sent else R.string.auth_reset_sent_description)
            } catch (error: AuthException) {
                if (request == generation && session.value.epoch == epoch) mutable.value = mutable.value.copy(failure = error.failure,
                    retryAfterMillis = error.retryAfterMillis)
            } catch (_: java.io.IOException) {
                if (request == generation) mutable.value = mutable.value.copy(failure = Failure.STORAGE)
            } finally { if (request == generation) mutable.value = mutable.value.copy(busy = false) }
        }
    }
    fun logout() { generation++; mutable.value = AccountForm(); pending?.save(null); viewModelScope.launch(Dispatchers.IO) { auth.logout() } }
    fun forgetLocal() { generation++; mutable.value = AccountForm(); pending?.save(null); viewModelScope.launch(Dispatchers.IO) { auth.forgetLocal() } }
    /** Undispatched: the session already reads REVALIDATING when this returns, so a caller may lift its own cover. */
    fun revalidate() { viewModelScope.launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { auth.revalidate() } }
    fun recover() { viewModelScope.launch(Dispatchers.IO) { auth.bootstrap() } }
}
