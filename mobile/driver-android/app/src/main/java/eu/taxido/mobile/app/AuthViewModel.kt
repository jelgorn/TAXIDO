package eu.taxido.mobile.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.auth.AuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class AuthViewModel(private val auth: AuthRepository) : ViewModel() {
    val state = auth.state
    fun login(email: String, password: String) { viewModelScope.launch(Dispatchers.IO) { auth.login(email, password) } }
    fun logout() { viewModelScope.launch(Dispatchers.IO) { auth.logout() } }
    fun forgetLocal() { viewModelScope.launch(Dispatchers.IO) { auth.forgetLocal() } }
    fun revalidate() { viewModelScope.launch(Dispatchers.IO) { auth.revalidate() } }
}
