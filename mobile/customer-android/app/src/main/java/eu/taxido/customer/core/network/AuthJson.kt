package eu.taxido.customer.core.network

import eu.taxido.customer.core.model.Identity
import eu.taxido.customer.core.model.Role
import eu.taxido.customer.core.model.Tokens
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray

object AuthJson {
    private val opaque = Regex("[A-Za-z0-9_-]{43}")
    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private fun JsonObject.string(name: String): String {
        val value = get(name) as? JsonPrimitive ?: error("Missing string")
        require(value.isString)
        return value.content
    }
    private inline fun <T> parse(body: String, block: (JsonObject) -> T): T = try {
        block(parseContractObject(body))
    } catch (_: Exception) { throw AuthException(Failure.PROTOCOL) }

    fun tokens(body: String, now: Instant = Instant.now()): Tokens = parse(body) { json ->
        val access = json.string("accessToken")
        val refresh = json.string("refreshToken")
        require(json.string("tokenType") == "Bearer" && opaque.matches(access) && opaque.matches(refresh) && access != refresh)
        val expires = Instant.parse(json.string("expiresAt"))
        val refreshExpires = Instant.parse(json.string("refreshExpiresAt"))
        require(expires.isAfter(now) && refreshExpires.isAfter(now))
        Tokens(access, expires, refresh, refreshExpires)
    }

    /** A one-use registration right and its end. */
    fun grant(body: String, name: String): Pair<String, Instant> = parse(body) { json ->
        json.string(name).also { require(opaque.matches(it)) } to Instant.parse(json.string("expiresAt"))
    }

    fun identity(body: String): Identity = parse(body) { json ->
        val id = json.string("accountId")
        require(uuid.matches(id))
        val email = json.string("email")
        require(email.length <= 254 && Regex("[!-~]+@[!-~]+\\.[!-~]+").matches(email))
        val values = json.getValue("roles").jsonArray
        require(values.isNotEmpty() && values.size <= Role.entries.size)
        val roles = values.map {
            val value = it as? JsonPrimitive ?: error("Invalid role")
            require(value.isString)
            Role.valueOf(value.content)
        }
        require(roles.distinct().size == roles.size)
        Identity(UUID.fromString(id), email, roles.toSet())
    }

    fun body(vararg fields: Pair<String, String>): String =
        JsonObject(fields.associate { it.first to JsonPrimitive(it.second) }).toString()
}
