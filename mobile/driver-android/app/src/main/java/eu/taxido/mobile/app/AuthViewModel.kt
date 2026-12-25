package eu.taxido.mobile.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.auth.AuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class AuthViewModel(private val auth: AuthRepository) : ViewModel() {
    val state = auth.state
    /** Kept in memory only, so a registration can sign in right after its e-mail is verified. */
    var pendingEmail: String? = null
        private set
    var pendingPassword: String? = null
        private set
    fun remember(email: String, password: String) { pendingEmail = email; pendingPassword = password }
    fun forgetPending() { pendingEmail = null; pendingPassword = null }
    val post: suspend (String, String) -> Unit = auth::anonymous
    fun login(email: String, password: String) {
        remember(email, password)
        viewModelScope.launch(Dispatchers.IO) {
            auth.login(email, password)
            if (auth.state.value.status == eu.taxido.mobile.core.auth.SessionStatus.AUTHENTICATED) forgetPending()
        }
    }
    fun logout() { viewModelScope.launch(Dispatchers.IO) { auth.logout() } }
    fun forgetLocal() { viewModelScope.launch(Dispatchers.IO) { auth.forgetLocal() } }
    fun revalidate() { viewModelScope.launch(Dispatchers.IO) { auth.revalidate() } }
}
