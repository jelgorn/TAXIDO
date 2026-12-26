package eu.taxido.customer

import eu.taxido.customer.core.model.*
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.security.*
import java.time.Instant
import java.util.UUID

internal val customer = Identity(UUID.fromString("23e4567e-e89b-12d3-a456-426614174000"), "customer@example.test", setOf(Role.CUSTOMER))
internal val profileBody = """{"customerId":"33e4567e-e89b-12d3-a456-426614174000","accountId":"${customer.accountId}","firstName":"Žofia","lastName":"Šťastná","phoneNumber":"+421900000001","preferredLanguage":"sk","createdAt":"2026-10-28T10:00:00Z","updatedAt":"2026-10-28T10:00:00Z"}"""

internal class MemorySession : SessionStore {
    var value: StoredRefresh? = null
    override fun load() = value
    override fun save(value: StoredRefresh) { this.value = value }
    override fun clear() { value = null }
}
internal class CustomerApi : AuthApi {
    var identity = customer
    var onMe: (suspend () -> Unit)? = null
    var respond: suspend (String, String?) -> String = { _, _ -> profileBody }
    var mutations = 0
    var reads = 0
    var refreshes = 0
    val bodies = mutableListOf<String?>()
    private fun tokens() = Tokens("a".repeat(43), Instant.now().plusSeconds(900), "r".repeat(43), Instant.now().plusSeconds(86400))
    override suspend fun login(email: String, password: String, epoch: Long) = tokens()
    var completions = 0
    var completionFailure: AuthException? = null
    override suspend fun completeRegistration(token: String, completionToken: String, email: String, password: String, epoch: Long): Tokens {
        completions++; completionFailure?.let { throw it }; return tokens()
    }
    override suspend fun refresh(token: String, attempt: String, epoch: Long): Tokens { refreshes++; return tokens() }
    override suspend fun me(access: String, epoch: Long): Identity { onMe?.invoke(); return identity }
    override suspend fun logout(refresh: String, epoch: Long) { }
    override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long): String {
        if (method == "GET") reads++ else mutations++
        bodies += body
        return respond(method, body)
    }
    override fun cancelBefore(epoch: Long) { } // Delayed responses deliberately ignore cancellation.
}
