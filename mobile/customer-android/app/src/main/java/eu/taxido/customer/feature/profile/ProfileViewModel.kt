package eu.taxido.customer.feature.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.ui.message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ProfileState(
    val profile: CustomerProfile? = null, val form: ProfileForm = ProfileForm(), val busy: Boolean = false,
    val loaded: Boolean = false, val editing: Boolean = false, val message: String? = null, val epoch: Long = -1,
    val errors: Map<String, String> = emptyMap(), val saveConfirmed: Boolean? = null, val failure: Failure? = null,
) { override fun toString() = "ProfileState[redacted]" }

class ProfileViewModel(private val auth: AuthRepository, private val profiles: ProfileRepository) : ViewModel() {
    private val mutable = MutableStateFlow(ProfileState())
    val state = mutable.asStateFlow()
    private var revision = 0L
    init {
        viewModelScope.launch {
            auth.state.collect { session ->
                revision++
                mutable.value = ProfileState(epoch = session.epoch)
                if (session.status == SessionStatus.AUTHENTICATED) reload()
            }
        }
    }
    fun edit() { if (!mutable.value.busy && mutable.value.profile != null) mutable.value = mutable.value.copy(editing = true, message = null, saveConfirmed = null, errors = emptyMap(), failure = null) }
    fun cancel() { if (!mutable.value.busy && mutable.value.profile != null) mutable.value = mutable.value.copy(editing = false, form = mutable.value.profile!!.form(), message = null, saveConfirmed = null, errors = emptyMap(), failure = null) }
    fun change(value: ProfileForm) { if (!mutable.value.busy) mutable.value = mutable.value.copy(form = value, message = null, errors = emptyMap(), saveConfirmed = null, failure = null) }
    fun reload() {
        val epoch = auth.state.value.epoch
        val ticket = ++revision
        mutable.value = ProfileState(epoch = epoch, busy = true)
        viewModelScope.launch {
            try {
                val profile = withContext(Dispatchers.IO) { profiles.load(epoch) }
                if (ticket == revision && auth.state.value.epoch == epoch)
                    mutable.value = ProfileState(profile, profile?.form() ?: ProfileForm(), loaded = true, editing = profile == null, epoch = epoch)
            } catch (error: AuthException) {
                if (ticket == revision && auth.state.value.epoch == epoch) mutable.value = ProfileState(message = error.failure.message(), epoch = epoch, failure = error.failure)
            }
        }
    }
    fun save() {
        val current = mutable.value
        if (current.busy || !current.loaded || !current.editing || current.epoch != auth.state.value.epoch) return
        if (!current.form.normalized().valid()) {
            mutable.value = current.copy(errors = current.form.inputErrors(), message = "Meno a priezvisko: 1–100 znakov bez riadiacich znakov. Telefón: + a 7–15 číslic. Jazyk: sk alebo en.")
            return
        }
        if (current.profile?.form() == current.form.normalized()) {
            mutable.value = current.copy(editing = false, message = "Profil neobsahuje zmeny.")
            return
        }
        val epoch = auth.state.value.epoch
        val ticket = ++revision
        mutable.value = current.copy(busy = true, message = null, errors = emptyMap(), saveConfirmed = null)
        viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { profiles.save(current.form, current.profile, epoch) }
                if (ticket == revision && auth.state.value.epoch == epoch) mutable.value = ProfileState(
                    saved.profile, saved.profile?.form() ?: current.form, loaded = true, editing = saved.profile == null,
                    message = if (saved.confirmed) "Profil bol uložený." else "Uloženie nebolo potvrdené. Načítali sme aktuálny stav; skontrolujte údaje pred ďalšou zmenou.", epoch = epoch, saveConfirmed = saved.confirmed)
            } catch (error: AuthException) {
                if (ticket == revision && auth.state.value.epoch == epoch) mutable.value = current.copy(busy = false, message = error.failure.message(), failure = error.failure)
            }
        }
    }
}
