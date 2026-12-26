package eu.taxido.mobile.feature.registration

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import kotlinx.serialization.json.*

enum class PhotoKind { PROFILE, LICENCE_FRONT, LICENCE_BACK, VEHICLE;
    val path get() = "/api/v1/driver-registration/files/$name"
}

enum class RegistrationStep(val title: String) {
    PERSONAL("Osobné údaje"), PHOTO("Profilová fotografia"), LICENCE("Vodičský preukaz"), VEHICLE("Vaše vozidlo")
}

data class RegistrationVehicle(val brand: String = "", val model: String = "", val year: String = "",
    val color: String = "", val plate: String = "", val seats: String = "") {
    override fun toString() = "RegistrationVehicle[redacted]"

    /** Field name to message; empty when the server will accept it. */
    fun errors(currentYear: Int): Map<String, String> = buildMap {
        if (brand.isBlank() || brand.trim().length > 100) put("brand", "Zadajte značku.")
        if (model.isBlank() || model.trim().length > 100) put("model", "Zadajte model.")
        if (year.trim().toIntOrNull()?.let { it in 1950..currentYear + 1 } != true) put("year", "Zadajte rok výroby, napríklad $currentYear.")
        if (color.isBlank() || color.trim().length > 80) put("color", "Zadajte farbu.")
        if (!plate.replace(" ", "").replace("-", "").matches(Regex("[A-Za-z0-9]{5,10}"))) put("plate", "Zadajte EČV, napríklad BA123AB.")
        if (seats.trim().toIntOrNull()?.let { it in 1..8 } != true) put("seats", "Zadajte 1 až 8 miest bez vodiča.")
    }

    fun body(): String = buildJsonObject {
        put("brand", brand.trim()); put("model", model.trim()); put("year", year.trim().toInt())
        put("color", color.trim()); put("plate", plate.trim()); put("seats", seats.trim().toInt())
    }.toString()
}

data class Registration(val email: String, val firstName: String = "", val lastName: String = "", val phone: String = "",
    val termsAccepted: Boolean = false, val vehicle: RegistrationVehicle? = null,
    /** Server names of the stored photos; a new name means a new photo. */
    val files: Map<PhotoKind, String> = emptyMap(), val completed: Boolean = false) {
    override fun toString() = "Registration[redacted]"

    fun done(step: RegistrationStep) = when (step) {
        RegistrationStep.PERSONAL -> firstName.isNotEmpty() && lastName.isNotEmpty() && phone.isNotEmpty() && termsAccepted
        RegistrationStep.PHOTO -> PhotoKind.PROFILE in files
        RegistrationStep.LICENCE -> PhotoKind.LICENCE_FRONT in files && PhotoKind.LICENCE_BACK in files
        RegistrationStep.VEHICLE -> vehicle != null && PhotoKind.VEHICLE in files
    }
    /** Where a resumed registration continues. */
    fun resumeStep() = RegistrationStep.entries.firstOrNull { !done(it) } ?: RegistrationStep.VEHICLE

    companion object {
        fun parse(json: String): Registration = try {
            val value = Json.parseToJsonElement(json).jsonObject
            fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            fun JsonObject.flag(name: String) = getValue(name).jsonPrimitive.boolean
            val vehicle = (value["vehicle"] as? JsonObject)?.let {
                RegistrationVehicle(it.text("brand"), it.text("model"), it.getValue("year").jsonPrimitive.int.toString(),
                    it.text("color"), it.text("plate"), it.getValue("seats").jsonPrimitive.int.toString())
            }
            val files = value.getValue("files").jsonObject.map { (kind, id) ->
                PhotoKind.valueOf(kind) to id.jsonPrimitive.content
            }.toMap()
            Registration(value.text("email"), value.text("firstName"), value.text("lastName"), value.text("phone"),
                value.flag("termsAccepted"), vehicle, files, value.flag("completed"))
        } catch (_: IllegalArgumentException) { throw AuthException(Failure.PROTOCOL) }
        catch (_: NoSuchElementException) { throw AuthException(Failure.PROTOCOL) }
    }
}

/** E.164 from a dialling code and a national number; null when it cannot be one. The number stays unverified. */
fun e164(prefix: String, number: String): String? {
    fun digits(value: String) = value.filterNot { it in " -()/." }
    val code = digits(prefix).let { if (it.startsWith("00")) "+" + it.drop(2) else it }
    val national = digits(number).removePrefix("0")
    if (!code.matches(Regex("\\+[1-9][0-9]{0,3}")) || !national.matches(Regex("[0-9]+"))) return null
    return (code + national).takeIf { it.matches(Regex("\\+[1-9][0-9]{7,14}")) }
}

/** A number typed with its own dialling code wins over the prefix field. */
fun fullPhone(prefix: String, number: String): String? {
    if (!number.trim().startsWith("+")) return e164(prefix, number)
    return number.filterNot { it in " -()/." }.takeIf { it.matches(Regex("\\+[1-9][0-9]{7,14}")) }
}

fun splitPhone(phone: String): Pair<String, String> = listOf("+421", "+420").firstOrNull { phone.startsWith(it) }
    ?.let { it to phone.removePrefix(it) } ?: ("+421" to phone)

fun validEmail(email: String) = email.trim().let { it.length in 3..254 && Regex("[!-~]+@[!-~]+\\.[!-~]+").matches(it) }

fun personalBody(firstName: String, lastName: String, phone: String): String = buildJsonObject {
    put("firstName", firstName.trim()); put("lastName", lastName.trim()); put("phone", phone); put("acceptedTerms", true)
}.toString()

fun accountBody(email: String, password: String, firstName: String, lastName: String, phone: String): String = buildJsonObject {
    put("email", email.trim()); put("password", password)
    put("firstName", firstName.trim()); put("lastName", lastName.trim()); put("phone", phone); put("acceptedTerms", true)
}.toString()

fun emailBody(email: String): String = buildJsonObject { put("email", email.trim()) }.toString()

fun codeBody(email: String, code: String): String = buildJsonObject { put("email", email.trim()); put("code", code) }.toString()

/** The server says how long to wait; without it the message stays general. */
fun rateLimitedText(retryAfterMillis: Long): String {
    if (retryAfterMillis <= 0) return "Príliš veľa pokusov. Skúste to neskôr."
    val minutes = (retryAfterMillis + 59_999) / 60_000
    return "Príliš veľa pokusov. Skúste to znova o $minutes ${if (minutes == 1L) "minútu" else if (minutes < 5) "minúty" else "minút"}."
}

fun registrationError(failure: Failure) = when (failure) {
    Failure.NETWORK -> "Pripojenie zlyhalo. Skontrolujte sieť a skúste to znova."
    Failure.RATE_LIMITED -> "Príliš veľa pokusov. Skúste to neskôr."
    Failure.UNAVAILABLE -> "Služba je dočasne nedostupná. Skúste to o chvíľu."
    Failure.BAD_REQUEST -> "Skontrolujte zadané údaje."
    else -> "Zmenu sa nepodarilo uložiť. Skúste to znova."
}

/** What a failed photo upload means; a refused photo has to be replaced, anything else can be sent again. */
fun photoError(failure: Failure) = when (failure) {
    Failure.NETWORK -> "Fotografia sa nenahrala. Skontrolujte sieť a skúste to znova."
    Failure.RATE_LIMITED -> "Príliš veľa nahraných fotografií. Skúste to neskôr."
    Failure.BAD_REQUEST -> "Túto fotografiu nemožno použiť. Vyberte inú (JPEG alebo PNG do 8 MB, aspoň 200 × 200 bodov)."
    else -> "Fotografiu sa nepodarilo nahrať. Skúste to o chvíľu znova."
}
