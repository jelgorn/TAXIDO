package eu.taxido.customer.feature.profile

enum class ProfilePresentation { LOADING, PROFILE_MISSING, PROFILE_READY, EDITING, SAVING, SAVED_CONFIRMED, SAVE_UNCONFIRMED, ERROR }

/** Derived meaning of the existing state, not a second state owner. */
fun ProfileState.presentation() = when {
    busy && editing && loaded -> ProfilePresentation.SAVING
    busy || (!loaded && message == null) -> ProfilePresentation.LOADING
    saveConfirmed == false -> ProfilePresentation.SAVE_UNCONFIRMED
    failure != null || errors.isNotEmpty() -> ProfilePresentation.ERROR
    !loaded -> ProfilePresentation.ERROR
    profile == null -> ProfilePresentation.PROFILE_MISSING
    editing -> ProfilePresentation.EDITING
    saveConfirmed == true -> ProfilePresentation.SAVED_CONFIRMED
    else -> ProfilePresentation.PROFILE_READY
}
fun ProfileForm.inputErrors(): Map<String, String> {
    val current = normalized()
    return buildMap {
        for ((key, name) in listOf("firstName" to current.firstName, "lastName" to current.lastName)) {
            if (name.isBlank() || name.length > 100 || name.any { Character.getType(it) == Character.CONTROL.toInt() })
                put(key, "Zadajte 1–100 znakov bez riadiacich znakov.")
        }
        if (!Regex("\\+[1-9][0-9]{6,14}").matches(current.phoneNumber))
            put("phoneNumber", "Použite medzinárodný formát: + a 7–15 číslic.")
        if (preferredLanguage !in setOf("sk", "en")) put("preferredLanguage", "Vyberte jazyk.")
    }
}
