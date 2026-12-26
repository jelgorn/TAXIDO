package eu.taxido.mobile.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.registration.PendingRegistrationStore
import eu.taxido.mobile.feature.registration.RegistrationAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class AuthViewModel(private val auth: AuthRepository, pending: PendingRegistrationStore? = null) : ViewModel() {
    val state = auth.state
    val post: suspend (String, String) -> String = auth::anonymous
    val registration = RegistrationAccount(post, { started, password ->
        auth.completeRegistration(started.token, started.completionToken.orEmpty(), started.email, password)
        if (signedIn()) null else auth.state.value.failure ?: Failure.NETWORK
    }, pending)
    private fun signedIn() = auth.state.value.status == SessionStatus.AUTHENTICATED
    fun login(email: String, password: String) {
        viewModelScope.launch(Dispatchers.IO) {
            auth.login(email, password)
            if (signedIn()) registration.forget()
        }
    }
    fun finishRegistration(password: String) { viewModelScope.launch(Dispatchers.IO) { registration.complete(password) } }
    fun logout() { viewModelScope.launch(Dispatchers.IO) { auth.logout() } }
    fun forgetLocal() { viewModelScope.launch(Dispatchers.IO) { auth.forgetLocal() } }
    fun revalidate() { viewModelScope.launch(Dispatchers.IO) { auth.revalidate() } }
}
