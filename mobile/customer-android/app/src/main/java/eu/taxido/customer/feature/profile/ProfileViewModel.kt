package eu.taxido.customer.feature.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.auth.authorizes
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
    /** Loaded content is being read again and stays usable; [busy] covers only the first load and a save. */
    val refreshing: Boolean = false,
) { override fun toString() = "ProfileState[redacted]" }

class ProfileViewModel(private val auth: AuthRepository, private val profiles: ProfileRepository) : ViewModel() {
    private val mutable = MutableStateFlow(ProfileState())
    val state = mutable.asStateFlow()
    private var revision = 0L
    init {
        viewModelScope.launch {
            auth.state.collect { session ->
                if (session.epoch != mutable.value.epoch || (session.status != SessionStatus.AUTHENTICATED && !session.status.keepsOwner)) {
                    revision++
                    mutable.value = ProfileState(epoch = session.epoch)
                }
                // A save in flight keeps its own outcome across revalidation of the same epoch.
                if (mutable.value.busy && mutable.value.loaded) return@collect
                if (session.status == SessionStatus.AUTHENTICATED) load()
                else if (session.status.keepsOwner) {
                    revision++
                    mutable.value = mutable.value.copy(busy = false, refreshing = false)
                }
            }
        }
    }
    fun edit() { if (!mutable.value.busy && mutable.value.profile != null) mutable.value = mutable.value.copy(editing = true, message = null, saveConfirmed = null, errors = emptyMap(), failure = null) }
    fun cancel() { if (!mutable.value.busy && mutable.value.profile != null) mutable.value = mutable.value.copy(editing = false, form = mutable.value.profile!!.form(), message = null, saveConfirmed = null, errors = emptyMap(), failure = null) }
    fun change(value: ProfileForm) { if (!mutable.value.busy) mutable.value = mutable.value.copy(form = value, message = null, errors = emptyMap(), saveConfirmed = null, failure = null) }
    /** User refresh: ignored while a load, refresh or save is already in flight. */
    fun reload() { if (!mutable.value.busy && !mutable.value.refreshing) load() }
    private fun load() {
        val session = auth.state.value
        val epoch = session.epoch
        val before = mutable.value
        if (before.epoch != epoch || !session.authorizes(epoch, session.revision)) return
        val ticket = ++revision
        val keep = before.loaded && (before.profile != null || before.form != ProfileForm())
        mutable.value = if (keep) before.copy(refreshing = true, failure = null, saveConfirmed = null,
            message = before.message.takeIf { before.errors.isNotEmpty() }) else ProfileState(epoch = epoch, busy = true)
        // A result read under an older authorization is dropped; the session collector reads again.
        fun current() = ticket == revision && auth.state.value.authorizes(epoch, session.revision)
        viewModelScope.launch {
            try {
                val profile = withContext(Dispatchers.IO) { profiles.load(epoch) }
                if (current()) mutable.value = mutable.value.withServer(profile)
            } catch (error: AuthException) {
                if (!current()) return@launch
                val failed = ProfileState(message = error.failure.message(), epoch = epoch, failure = error.failure)
                mutable.value = if (!keep || error.failure in setOf(Failure.UNAUTHORIZED, Failure.FORBIDDEN, Failure.STALE)) failed
                    else mutable.value.copy(refreshing = false, message = failed.message, failure = failed.failure)
            }
        }
    }
    /** Takes the server profile and keeps only the fields the user has changed since the previous one. */
    private fun ProfileState.withServer(fresh: CustomerProfile?): ProfileState {
        val old = profile?.form() ?: ProfileForm()
        val new = fresh?.form() ?: ProfileForm()
        val dirty = loaded && editing && form != old
        val merged = if (!dirty) new else ProfileForm(
            if (form.firstName == old.firstName) new.firstName else form.firstName,
            if (form.lastName == old.lastName) new.lastName else form.lastName,
            if (form.phoneNumber == old.phoneNumber) new.phoneNumber else form.phoneNumber,
            if (form.preferredLanguage == old.preferredLanguage) new.preferredLanguage else form.preferredLanguage)
        return ProfileState(fresh, merged, loaded = true, epoch = epoch,
            editing = fresh == null || (editing && (if (dirty) merged.normalized() != new else profile != null)),
            message = message.takeIf { errors.isNotEmpty() }, errors = errors)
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
        // The save supersedes a refresh in flight.
        mutable.value = current.copy(busy = true, refreshing = false, message = null, errors = emptyMap(), saveConfirmed = null)
        viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { profiles.save(current.form, current.profile, epoch) }
                if (ticket == revision && auth.state.value.epoch == epoch) mutable.value = ProfileState(
                    saved.profile, saved.profile?.form() ?: current.form, loaded = true, editing = saved.profile == null,
                    message = if (saved.confirmed) "Profil bol uložený." else "Uloženie nebolo potvrdené. Načítali sme aktuálny stav; skontrolujte údaje pred ďalšou zmenou.", epoch = epoch, saveConfirmed = saved.confirmed)
            } catch (error: AuthException) {
                if (ticket == revision && auth.state.value.epoch == epoch) mutable.value = current.copy(busy = false, refreshing = false, message = error.failure.message(), failure = error.failure)
            }
        }
    }
}
