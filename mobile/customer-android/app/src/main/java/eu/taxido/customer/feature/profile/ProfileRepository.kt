package eu.taxido.customer.feature.profile

import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.auth.SessionStatus
import eu.taxido.customer.core.model.Role
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import java.util.UUID

class ProfileSave(val profile: CustomerProfile?, val confirmed: Boolean)

/** Only the server owns a profile. Every response must still belong to the live session epoch. */
class ProfileRepository(private val auth: AuthRepository) {
    private val path = "/api/v1/customers/me"
    private fun owner(epoch: Long): UUID {
        val state = auth.state.value
        if (state.epoch != epoch) throw AuthException(Failure.STALE)
        if (state.status != SessionStatus.AUTHENTICATED) throw AuthException(Failure.UNAUTHORIZED)
        val identity = state.identity ?: throw AuthException(Failure.UNAUTHORIZED)
        if (Role.CUSTOMER !in identity.roles) throw AuthException(Failure.FORBIDDEN)
        return identity.accountId
    }
    private fun checked(body: String, account: UUID, epoch: Long): CustomerProfile {
        if (owner(epoch) != account) throw AuthException(Failure.STALE)
        return ProfileJson.parse(body).also { if (it.accountId != account) throw AuthException(Failure.PROTOCOL) }
    }
    suspend fun load(epoch: Long): CustomerProfile? {
        val account = owner(epoch)
        return try { checked(auth.request("GET", path, expectedEpoch = epoch), account, epoch) }
        catch (error: AuthException) {
            owner(epoch)
            if (error.failure == Failure.NOT_FOUND && error.code == "CUSTOMER_NOT_FOUND") null else throw error
        }
    }
    suspend fun save(form: ProfileForm, previous: CustomerProfile?, epoch: Long): ProfileSave {
        val account = owner(epoch)
        if (previous != null && previous.accountId != account) throw AuthException(Failure.STALE)
        val body = ProfileJson.body(form, previous)
        try {
            val result = auth.request(if (previous == null) "POST" else "PATCH", path, body, expectedEpoch = epoch)
            return ProfileSave(checked(result, account, epoch), true)
        } catch (error: AuthException) {
            if (error.failure !in setOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.PROTOCOL, Failure.UNAUTHORIZED)) throw error
            // A lost response may follow a commit. Never automatically repeat a mutation.
            return ProfileSave(load(epoch), false)
        }
    }
}
