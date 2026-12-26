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

enum class AccountPage { LOGIN, REGISTER, VERIFY, FINISH, RESET_REQUEST, RESET_SENT, RESET_CONFIRM, RESET_SUCCESS }
data class AccountForm(
    val page: AccountPage = AccountPage.LOGIN, val email: String = "", val password: String = "",
    val code: String = "", val token: String = "", val busy: Boolean = false, val message: Int? = null,
    val errors: Map<String, Int> = emptyMap(), val failure: Failure? = null, val retryAfterMillis: Long = 0,
    val confirmation: String = "", val resendAt: Long = 0,
) { override fun toString() = "AccountForm[redacted]" }

class AccountViewModel(private val auth: AuthRepository, private val accounts: AccountRepository,
    private val pending: PendingRegistrationStore? = null) : ViewModel() {
    val session = auth.state
    private var registration = pending?.load()
    private val mutable = MutableStateFlow(registration?.let {
        AccountForm(if (it.completionToken == null) AccountPage.VERIFY else AccountPage.FINISH, email = it.email, resendAt = it.resendAt)
    } ?: AccountForm())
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
    private suspend fun remember(value: PendingRegistration?) {
        registration = value
        withContext(Dispatchers.IO) { pending?.save(value) }
    }
    private fun forgetRegistration() {
        registration = null
        viewModelScope.launch(Dispatchers.IO) { pending?.save(null) }
    }
    fun submit() {
        val current = mutable.value
        if (!current.enabled(session.value)) return
        if (current.page == AccountPage.RESET_SUCCESS) { open(AccountPage.LOGIN); return }
        if (current.page == AccountPage.RESET_SENT) return
        val errors = current.inputErrors()
        if (errors.isNotEmpty()) { mutable.value = current.copy(errors = errors, message = R.string.auth_check_fields); return }
        val started = registration
        if (current.page == AccountPage.VERIFY && started == null || current.page == AccountPage.FINISH && started?.completionToken == null) {
            registrationExpired()
            return
        }
        val epoch = session.value.epoch
        val request = generation
        mutable.value = current.copy(password = "", confirmation = "", code = "", busy = true, message = null, errors = emptyMap(), failure = null)
        viewModelScope.launch {
            try {
                val next: PendingRegistration? = withContext(Dispatchers.IO) {
                    when (current.page) {
                        AccountPage.LOGIN -> auth.login(current.email, current.password)
                        AccountPage.REGISTER -> return@withContext accounts.startRegistration(current.email, epoch).let {
                            PendingRegistration(current.email.trim(), it.token, it.expiresAt.toEpochMilli(), System.currentTimeMillis() + 60_000)
                        }
                        AccountPage.VERIFY -> return@withContext started!!.copy(completionToken = accounts.verify(started, current.code, epoch))
                        AccountPage.FINISH -> auth.completeRegistration(started!!.token, started.completionToken!!, started.email, current.password)
                        AccountPage.RESET_REQUEST -> accounts.requestReset(current.email, epoch)
                        AccountPage.RESET_CONFIRM -> { accounts.confirmReset(current.token, current.password, epoch); auth.forgetLocal() }
                        else -> Unit
                    }
                    null
                }
                if (request != generation || current.page !in setOf(AccountPage.LOGIN, AccountPage.FINISH, AccountPage.RESET_CONFIRM) && session.value.epoch != epoch) return@launch
                val signedIn = session.value.status == SessionStatus.AUTHENTICATED
                if (next != null) remember(next) else if (signedIn) remember(null)
                if (current.page == AccountPage.FINISH && !signedIn) { unfinished(started!!); return@launch }
                val resendAt = next?.resendAt ?: if (current.page == AccountPage.RESET_REQUEST) System.currentTimeMillis() + 60_000 else current.resendAt
                mutable.value = if (signedIn) AccountForm() else AccountForm(when (current.page) {
                    AccountPage.REGISTER -> AccountPage.VERIFY
                    AccountPage.VERIFY -> AccountPage.FINISH
                    AccountPage.RESET_REQUEST -> AccountPage.RESET_SENT
                    AccountPage.RESET_CONFIRM -> AccountPage.RESET_SUCCESS
                    else -> current.page
                }, email = current.email.trim(), resendAt = resendAt, message = when (current.page) {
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
                        else -> null
                    })
            } catch (_: java.io.IOException) {
                if (request == generation) mutable.value = mutable.value.copy(failure = Failure.STORAGE)
            } finally { if (request == generation) mutable.value = mutable.value.copy(busy = false) }
        }
    }
    private fun registrationExpired() {
        forgetRegistration()
        mutable.value = AccountForm(AccountPage.REGISTER, email = mutable.value.email,
            message = R.string.auth_registration_expired, failure = Failure.BAD_REQUEST)
    }
    /** The password was not accepted: the form stays, or returns to the step that can still succeed. */
    private suspend fun unfinished(started: PendingRegistration) {
        val refused = session.value
        when (refused.failureCode) {
            "INVALID_REGISTRATION" -> {
                remember(started.copy(completionToken = null))
                mutable.value = AccountForm(AccountPage.VERIFY, email = started.email, resendAt = started.resendAt,
                    message = R.string.auth_finish_expired, failure = refused.failure)
            }
            "EMAIL_ALREADY_REGISTERED" -> {
                remember(null)
                mutable.value = AccountForm(email = started.email, message = R.string.auth_already_registered)
            }
            else -> mutable.value = mutable.value.copy(failure = refused.failure, retryAfterMillis = refused.retryAfterMillis)
        }
    }
    fun resend() {
        val current = mutable.value
        if (!current.enabled(session.value) || current.page !in setOf(AccountPage.VERIFY, AccountPage.RESET_SENT)
            || System.currentTimeMillis() < current.resendAt || !AccountValidation.email(current.email)) return
        val started = registration
        if (current.page == AccountPage.VERIFY && started == null) { registrationExpired(); return }
        val epoch = session.value.epoch
        val request = generation
        val next = System.currentTimeMillis() + 60_000
        mutable.value = current.copy(busy = true, resendAt = next, message = null, failure = null, code = "")
        viewModelScope.launch {
            try {
                if (current.page == AccountPage.VERIFY) remember(started!!.copy(resendAt = next))
                withContext(Dispatchers.IO) {
                    if (current.page == AccountPage.VERIFY) accounts.resend(started!!, epoch) else accounts.requestReset(current.email, epoch)
                }
                if (request == generation && session.value.epoch == epoch) mutable.value = mutable.value.copy(message =
                    if (current.page == AccountPage.VERIFY) R.string.auth_registration_sent else R.string.auth_reset_sent_description)
            } catch (error: AuthException) {
                if (request == generation && session.value.epoch == epoch) {
                    if (error.code == "INVALID_REGISTRATION") registrationExpired()
                    else mutable.value = mutable.value.copy(failure = error.failure, retryAfterMillis = error.retryAfterMillis)
                }
            } catch (_: java.io.IOException) {
                if (request == generation) mutable.value = mutable.value.copy(failure = Failure.STORAGE)
            } finally { if (request == generation) mutable.value = mutable.value.copy(busy = false) }
        }
    }
    fun logout() { generation++; mutable.value = AccountForm(); forgetRegistration(); viewModelScope.launch(Dispatchers.IO) { auth.logout() } }
    fun forgetLocal() { generation++; mutable.value = AccountForm(); forgetRegistration(); viewModelScope.launch(Dispatchers.IO) { auth.forgetLocal() } }
    /** Undispatched: the session already reads REVALIDATING when this returns, so a caller may lift its own cover. */
    fun revalidate() { viewModelScope.launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { auth.revalidate() } }
    fun recover() { viewModelScope.launch(Dispatchers.IO) { auth.bootstrap() } }
}
