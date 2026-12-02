package eu.taxido.mobile.core.push

import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.model.Role
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.network.parseContractObject
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

class PushBinding(val installationId: UUID, val accountId: UUID? = null, val contextId: UUID? = null, val token: String? = null,
    val installationSecret: String = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(java.security.SecureRandom().generateSeed(32))) {
    override fun toString() = "PushBinding[redacted]"
}
interface PushStore { fun load(): PushBinding; fun save(binding: PushBinding) }
enum class RegistrationStatus { NOT_CONFIGURED, SIGNED_OUT, PENDING, REGISTERED, FAILED, REVOCATION_UNCONFIRMED }

/** Uses the existing bearer/epoch owner. PUT/DELETE are never replayed after refresh. */
class PushRegistration(private val auth: AuthRepository, private val store: PushStore,
    private val applicationId: String, private val environment: String) {
    private val lock = Mutex()
    suspend fun synchronize(token: String, notificationsEnabled: Boolean) = lock.withLock {
        require(token.matches(Regex("[A-Za-z0-9_-]{22}")))
        val session = auth.state.value
        val identity = session.identity
        if (session.status != SessionStatus.AUTHENTICATED || identity == null || Role.DRIVER !in identity.roles) throw AuthException(Failure.UNAUTHORIZED)
        val old = store.load()
        val context = old.contextId?.takeIf { old.accountId == identity.accountId } ?: UUID.randomUUID()
        // Invalidate foreign routing locally before any network wait.
        if (old.accountId != identity.accountId) store.save(PushBinding(old.installationId, installationSecret = old.installationSecret))
        val response = auth.request("PUT", "/api/v1/drivers/me/devices/${old.installationId}", buildJsonObject {
            put("applicationId", applicationId); put("environment", environment); put("contextId", context.toString())
            put("firebaseInstallationId", token); put("notificationsEnabled", notificationsEnabled)
            put("installationSecret", old.installationSecret)
        }.toString(), expectedEpoch = session.epoch)
        try {
            val json = parseContractObject(response)
            val registrationId = json.getValue("registrationId").jsonPrimitive
            require(registrationId.isString && UUID.fromString(registrationId.content).toString() == registrationId.content)
            require(!json.getValue("active").jsonPrimitive.isString && json.getValue("active").jsonPrimitive.boolean)
            require(!json.getValue("generation").jsonPrimitive.isString && json.getValue("generation").jsonPrimitive.long > 0)
        } catch (_: Exception) { throw AuthException(Failure.PROTOCOL) }
        if (auth.state.value.epoch != session.epoch || auth.state.value.identity != identity || auth.state.value.status != SessionStatus.AUTHENTICATED) throw AuthException(Failure.STALE)
        store.save(PushBinding(old.installationId, identity.accountId, context, token, old.installationSecret))
    }
    fun accepts(signal: PushSignal): Boolean = acceptsContext(signal.contextId)
    fun acceptsContext(contextId: UUID): Boolean {
        val session = auth.state.value
        val binding = store.load()
        return session.status == SessionStatus.AUTHENTICATED && session.identity?.roles?.contains(Role.DRIVER) == true &&
            session.identity.accountId == binding.accountId && contextId == binding.contextId
    }
    fun clearContext() {
        val old = store.load()
        store.save(PushBinding(old.installationId, installationSecret = old.installationSecret))
    }
    fun installation(): UUID = store.load().installationId
    fun hasRegistration(): Boolean = store.load().accountId != null
    fun savedFid(): String? = store.load().token
    fun matchesStoredContext(contextId: UUID): Boolean = store.load().let { it.accountId != null && it.contextId == contextId }
}
