package eu.taxido.customer.core.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

private val jsonString = Regex(""""(?:[^"\\]++|\\.)*+"(\s*:)?""")

internal fun parseContractObject(body: String): JsonObject {
    val result = Json.parseToJsonElement(body).jsonObject
    // JsonObject collapses repeated keys, including equivalent escaped spellings.
    val wireMembers = jsonString.findAll(body).count { it.groups[1] != null }
    require(wireMembers == countMembers(result))
    return result
}

private fun countMembers(value: JsonElement): Int = when (value) {
    is JsonObject -> value.size + value.values.sumOf(::countMembers)
    is JsonArray -> value.sumOf(::countMembers)
    else -> 0
}
