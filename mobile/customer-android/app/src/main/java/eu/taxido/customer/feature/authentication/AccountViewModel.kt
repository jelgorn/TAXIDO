package eu.taxido.customer.feature.authentication

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.ui.message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AccountPage { LOGIN, REGISTER, VERIFY, RESET_REQUEST, RESET_CONFIRM }
data class AccountForm(
    val page: AccountPage = AccountPage.LOGIN, val email: String = "", val password: String = "",
    val code: String = "", val token: String = "", val busy: Boolean = false, val message: String? = null,
    val errors: Map<String, String> = emptyMap(), val failure: Failure? = null,
) {
    override fun toString() = "AccountForm[redacted]"
}

class AccountViewModel(private val auth: AuthRepository, private val accounts: AccountRepository) : ViewModel() {
    val session = auth.state
    private val mutable = MutableStateFlow(AccountForm())
    val form = mutable.asStateFlow()
    fun open(page: AccountPage) {
        if (!mutable.value.busy && !session.value.busy) mutable.value = AccountForm(page, email = mutable.value.email)
    }
    fun email(value: String) { if (mutable.value.enabled(session.value)) mutable.value = mutable.value.copy(email = value, message = null, failure = null, errors = mutable.value.errors - "email") }
    fun password(value: String) { if (mutable.value.enabled(session.value)) mutable.value = mutable.value.copy(password = value, message = null, failure = null, errors = mutable.value.errors - "password") }
    fun code(value: String) { if (mutable.value.enabled(session.value)) mutable.value = mutable.value.copy(code = value, message = null, failure = null, errors = mutable.value.errors - "code") }
    fun token(value: String) { if (mutable.value.enabled(session.value)) mutable.value = mutable.value.copy(token = value, message = null, failure = null, errors = mutable.value.errors - "token") }

    fun submit() {
        val current = mutable.value
        if (current.busy || session.value.busy) return
        val errors = current.inputErrors()
        if (errors.isNotEmpty()) {
            mutable.value = current.copy(errors = errors, failure = null, message = when (current.page) {
                AccountPage.REGISTER -> "Zadajte platný e-mail a heslo s dĺžkou 12–128 znakov."
                AccountPage.VERIFY -> "Zadajte e-mail a šesťmiestny kód z doručenej správy."
                AccountPage.RESET_CONFIRM -> "Zadajte token z e-mailu a nové heslo s dĺžkou 12–128 znakov."
                else -> "Zadajte platný e-mail a požadované údaje. Heslo má najviac 128 znakov."
            })
            return
        }
        val epoch = session.value.epoch
        mutable.value = current.copy(password = "", token = "", busy = true, message = null, errors = emptyMap(), failure = null)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    when (current.page) {
                        AccountPage.LOGIN -> auth.login(current.email, current.password)
                        AccountPage.REGISTER -> accounts.register(current.email, current.password, epoch)
                        AccountPage.VERIFY -> accounts.verify(current.email, current.code, epoch)
                        AccountPage.RESET_REQUEST -> accounts.requestReset(current.email, epoch)
                        AccountPage.RESET_CONFIRM -> accounts.confirmReset(current.token, current.password, epoch)
                    }
                }
                if (current.page != AccountPage.LOGIN && session.value.epoch != epoch) return@launch
                mutable.value = AccountForm(when (current.page) {
                    AccountPage.REGISTER -> AccountPage.VERIFY
                    AccountPage.VERIFY, AccountPage.RESET_CONFIRM -> AccountPage.LOGIN
                    AccountPage.RESET_REQUEST -> AccountPage.RESET_CONFIRM
                    else -> current.page
                }, email = if (current.page == AccountPage.LOGIN && session.value.status != eu.taxido.customer.core.auth.SessionStatus.ANONYMOUS) "" else current.email.trim(), message = when (current.page) {
                    AccountPage.REGISTER -> "Ak je registrácia dostupná, odošleme overovací e-mail."
                    AccountPage.VERIFY -> "E-mail bol overený. Teraz sa prihláste."
                    AccountPage.RESET_REQUEST -> "Ak je obnova účtu dostupná, odošleme e-mail s tokenom."
                    AccountPage.RESET_CONFIRM -> "Heslo bolo zmenené. Prihláste sa novým heslom."
                    else -> null
                })
            } catch (error: AuthException) {
                if (session.value.epoch == epoch) mutable.value = mutable.value.copy(busy = false, message = error.failure.message(), failure = error.failure)
            } finally {
                if (mutable.value.busy) mutable.value = mutable.value.copy(busy = false)
            }
        }
    }
    fun resend() {
        val current = mutable.value
        if (current.busy || session.value.busy) return
        if (!AccountValidation.email(current.email.trim())) {
            mutable.value = current.copy(errors = mapOf("email" to "Zadajte platný e-mail."), message = "Zadajte platný e-mail.")
            return
        }
        val epoch = session.value.epoch
        mutable.value = current.copy(busy = true, message = null, errors = emptyMap(), failure = null)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { accounts.resend(current.email, epoch) }
                if (session.value.epoch == epoch) mutable.value = mutable.value.copy(message = "Ak je registrácia dostupná, odošleme overovací e-mail.")
            } catch (error: AuthException) {
                if (session.value.epoch == epoch) mutable.value = mutable.value.copy(message = error.failure.message(), failure = error.failure)
            } finally { mutable.value = mutable.value.copy(busy = false) }
        }
    }
    fun logout() { mutable.value = AccountForm(); viewModelScope.launch(Dispatchers.IO) { auth.logout() } }
    fun forgetLocal() { mutable.value = AccountForm(); viewModelScope.launch(Dispatchers.IO) { auth.forgetLocal() } }
    fun revalidate() { viewModelScope.launch(Dispatchers.IO) { auth.revalidate() } }
    fun recover() { viewModelScope.launch(Dispatchers.IO) { auth.bootstrap() } }
}
