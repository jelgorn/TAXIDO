package eu.taxido.customer.core.ui

import eu.taxido.customer.core.network.Failure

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
