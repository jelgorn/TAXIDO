package eu.taxido.mobile.feature.registration

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.AuthJson
import eu.taxido.mobile.core.network.Failure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Sends a registration or recovery request that needs no session and returns its JSON, if there is any. */
typealias AnonymousPost = suspend (path: String, body: String) -> String

/**
 * The account part of a driver registration: e-mail, code, password. No account exists before the last step.
 * It outlives the screens, because signing in replaces them. [signIn] returns why the account was not created.
 */
class RegistrationAccount(private val post: AnonymousPost = { _, _ -> "" },
    private val signIn: suspend (PendingRegistration, String) -> Failure? = { _, _ -> null },
    private val store: PendingRegistrationStore? = null) {
    var pending by mutableStateOf(store?.load())
        private set
    var active by mutableStateOf(pending != null)
        private set
    /** Why the registration returned to an earlier step. */
    var notice by mutableStateOf<String?>(null)
        private set

    private suspend fun remember(value: PendingRegistration?) {
        withContext(Dispatchers.IO) { store?.save(value) }
        pending = value
    }
    suspend fun start(email: String) {
        val (token, expiresAt) = AuthJson.grant(post(BASE, emailBody(email)), "registrationToken")
        notice = null
        remember(PendingRegistration(email.trim(), token, expiresAt.toEpochMilli()))
        active = true
    }
    suspend fun resend() {
        val started = pending ?: return
        try { post("$BASE/resend", AuthJson.body("registrationToken" to started.token, "email" to started.email)) }
        catch (error: AuthException) {
            if (error.failure != Failure.BAD_REQUEST) throw error
            notice = "Registrácia vypršala. Zadajte e-mail znova. Ak ste účet už vytvorili, prihláste sa."
            remember(null)
        }
    }
    suspend fun verify(code: String) {
        val started = pending ?: return
        val (right, _) = AuthJson.grant(post("$BASE/verify",
            AuthJson.body("registrationToken" to started.token, "email" to started.email, "code" to code)), "completionToken")
        notice = null
        remember(started.copy(completionToken = right))
    }
    suspend fun complete(password: String) {
        val started = pending ?: return
        when (signIn(started, password)) {
            // The address belongs to an existing account; the sign-in screen says so.
            null, Failure.CONFLICT -> forget()
            Failure.BAD_REQUEST -> {
                notice = "Heslo sa už nedá nastaviť. Ak ste účet práve vytvorili, prihláste sa. Inak si vyžiadajte nový kód."
                remember(started.copy(completionToken = null))
            }
            else -> Unit
        }
    }
    suspend fun forget() { active = false; notice = null; remember(null) }

    private companion object { const val BASE = "/api/v1/auth/registration" }
}
