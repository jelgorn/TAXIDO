package eu.taxido.customer.feature.profile

import java.time.Instant
import java.util.UUID
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

data class CustomerProfile(
    val customerId: UUID, val accountId: UUID, val firstName: String, val lastName: String,
    val phoneNumber: String, val preferredLanguage: String, val createdAt: Instant, val updatedAt: Instant,
) {
    override fun toString() = "CustomerProfile[redacted]"
}

data class ProfileForm(val firstName: String = "", val lastName: String = "", val phoneNumber: String = "", val preferredLanguage: String = "sk") {
    fun normalized() = copy(firstName = firstName.trim { Character.isWhitespace(it) }, lastName = lastName.trim { Character.isWhitespace(it) }, phoneNumber = phoneNumber.trim { Character.isWhitespace(it) })
    fun valid(): Boolean = listOf(firstName, lastName).all { name ->
        name.isNotBlank() && name.length <= 100 && name.none { Character.getType(it) == Character.CONTROL.toInt() }
    } && Regex("\\+[1-9][0-9]{6,14}").matches(phoneNumber) && preferredLanguage in setOf("sk", "en")
    override fun toString() = "ProfileForm[redacted]"
}

fun CustomerProfile.form() = ProfileForm(firstName, lastName, phoneNumber, preferredLanguage)

object ProfileJson {
    fun body(form: ProfileForm, previous: CustomerProfile?): String {
        val current = form.normalized()
        if (!current.valid()) throw AuthException(Failure.BAD_REQUEST)
        val fields = linkedMapOf("firstName" to current.firstName, "lastName" to current.lastName,
            "phoneNumber" to current.phoneNumber, "preferredLanguage" to current.preferredLanguage)
        val old = previous?.form()?.let { mapOf("firstName" to it.firstName, "lastName" to it.lastName,
            "phoneNumber" to it.phoneNumber, "preferredLanguage" to it.preferredLanguage) }
        return JsonObject(fields.filter { (key, value) -> old?.get(key) != value }
            .mapValues { JsonPrimitive(it.value) }).toString()
    }
    fun parse(body: String): CustomerProfile = try {
        val json = Json.parseToJsonElement(body).jsonObject
        fun string(key: String): String = (json[key] as? JsonPrimitive)?.also { require(it.isString) }?.content ?: error("Missing field")
        fun id(key: String): UUID {
            val value = string(key)
            require(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}").matches(value))
            return UUID.fromString(value)
        }
        CustomerProfile(id("customerId"), id("accountId"), string("firstName"), string("lastName"),
            string("phoneNumber"), string("preferredLanguage"), Instant.parse(string("createdAt")), Instant.parse(string("updatedAt")))
            .also { require(it.form().valid() && !it.updatedAt.isBefore(it.createdAt)) }
    } catch (_: Exception) { throw AuthException(Failure.PROTOCOL) }
}
