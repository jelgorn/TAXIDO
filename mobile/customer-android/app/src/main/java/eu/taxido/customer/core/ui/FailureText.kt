package eu.taxido.customer.core.ui

import eu.taxido.customer.core.network.Failure

/** The server says how long to wait; without it the message stays general. */
fun rateLimitedText(retryAfterMillis: Long): String {
    if (retryAfterMillis <= 0) return Failure.RATE_LIMITED.message()
    val minutes = (retryAfterMillis + 59_999) / 60_000
    return "Príliš veľa pokusov. Skúste to znova o $minutes ${if (minutes == 1L) "minútu" else if (minutes < 5) "minúty" else "minút"}."
}

fun Failure.message(): String = when (this) {
    Failure.BAD_REQUEST, Failure.UNPROCESSABLE -> "Skontrolujte zadané údaje. Služba ich neprijala."
    Failure.UNAUTHORIZED -> "Prihlásenie alebo overenie sa nepodarilo. Skontrolujte údaje a platnosť kódu."
    Failure.FORBIDDEN -> "Táto akcia nie je pre váš účet dostupná."
    Failure.NOT_FOUND -> "Požadované údaje nie sú dostupné."
    Failure.CONFLICT -> "Údaje sa medzičasom zmenili. Načítajte ich znova."
    Failure.RATE_LIMITED -> "Príliš veľa pokusov. Počkajte a skúste to neskôr."
    Failure.UNAVAILABLE -> "Služba je dočasne nedostupná. Skúste to neskôr."
    Failure.NETWORK -> "Spojenie sa prerušilo. Skontrolujte pripojenie."
    Failure.PROTOCOL -> "Údaje sa nepodarilo overiť. Načítajte ich znova."
    Failure.STORAGE -> "Bezpečné úložisko nie je dostupné. Prihláste sa znova."
    Failure.STALE -> "Vaše prihlásenie sa zmenilo. Načítajte údaje znova."
}
