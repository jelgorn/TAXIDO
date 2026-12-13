package eu.taxido.mobile.feature.recovery

import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.DriverState
import eu.taxido.mobile.feature.offers.*
import java.util.UUID

/** Transient labels over existing state, never a command ledger or a server status. */
enum class RecoveryPresentation { PENDING, VERIFYING, NETWORK, SERVER_UNAVAILABLE, STORAGE_FAILURE,
    AUTH_INVALID, ACCOUNT_MISMATCH, PROTOCOL_FAILURE, STILL_PENDING, CONFIRMED_RESULT, NOT_COMMITTED, RIDE_ENDED, EMPTY }

fun DriverState.recoveryPresentation(accountId: UUID): RecoveryPresentation = when {
    pending != null && pending.accountId != accountId -> RecoveryPresentation.ACCOUNT_MISMATCH
    failure in setOf(Failure.UNAUTHORIZED, Failure.FORBIDDEN, Failure.STALE) -> RecoveryPresentation.AUTH_INVALID
    failure == Failure.STORAGE -> RecoveryPresentation.STORAGE_FAILURE
    pending != null && profile != null && pending.driverId != profile.driverId -> RecoveryPresentation.PROTOCOL_FAILURE
    busy -> RecoveryPresentation.VERIFYING
    pending == null && decisionOutcome == DecisionOutcome.CONFIRMED_COMMITTED -> RecoveryPresentation.CONFIRMED_RESULT
    pending == null && decisionOutcome == DecisionOutcome.TERMINAL_WITHOUT_PROOF -> RecoveryPresentation.RIDE_ENDED
    failure == Failure.NETWORK -> RecoveryPresentation.NETWORK
    failure in setOf(Failure.UNAVAILABLE, Failure.RATE_LIMITED) -> RecoveryPresentation.SERVER_UNAVAILABLE
    failure == Failure.PROTOCOL || pending != null && decisionOutcome == DecisionOutcome.INCONSISTENT -> RecoveryPresentation.PROTOCOL_FAILURE
    pending != null && fresh && !refreshing -> RecoveryPresentation.STILL_PENDING
    pending != null -> RecoveryPresentation.PENDING
    decisionOutcome == DecisionOutcome.CONFIRMED_NOT_COMMITTED -> RecoveryPresentation.NOT_COMMITTED
    completion != null || aborted != null || accepted != null || declined != null || lifecycleReceipt != null -> RecoveryPresentation.CONFIRMED_RESULT
    else -> RecoveryPresentation.EMPTY
}

fun DriverState.canShowRecoveryIntent(accountId: UUID): Boolean = pending?.accountId == accountId &&
    failure !in setOf(Failure.STORAGE, Failure.UNAUTHORIZED, Failure.FORBIDDEN, Failure.STALE) &&
    (profile == null || profile.driverId == pending.driverId)

fun DriverState.canRetryRecovery(accountId: UUID): Boolean =
    pending?.operation != DriverOperation.ACCEPT && canShowRecoveryIntent(accountId) && !busy

fun recoveryOperation(intent: PendingCommand): String = when (intent.operation) {
    DriverOperation.PRESENCE -> if (intent.online == true) "Prejsť ONLINE" else "Prejsť OFFLINE"
    DriverOperation.ACCEPT -> "Prijať ponuku"
    DriverOperation.DECLINE -> "Odmietnuť ponuku"
    DriverOperation.ARRIVE -> "Potvrdiť príchod"
    DriverOperation.START -> "Začať jazdu"
    DriverOperation.COMPLETE -> "Dokončiť jazdu"
    DriverOperation.ABORT -> "Zrušiť jazdu"
}

fun recoveryMessage(presentation: RecoveryPresentation): String = when (presentation) {
    RecoveryPresentation.PENDING -> "Nové príkazy sú zablokované, kým sa pôvodný zámer bezpečne neoverí."
    RecoveryPresentation.VERIFYING -> "Prebieha spracovanie alebo overovanie pôvodného príkazu. Počkajte na výsledok servera."
    RecoveryPresentation.NETWORK -> "Sieť nie je dostupná. Výsledok nepredpokladáme. Overenie skúste po obnovení pripojenia."
    RecoveryPresentation.SERVER_UNAVAILABLE -> "Server je dočasne nedostupný alebo obmedzuje požiadavky. Overte výsledok neskôr."
    RecoveryPresentation.STORAGE_FAILURE -> "Uložený príkaz sa nepodarilo bezpečne načítať alebo uložiť. Údaje aj opakovanie sú zablokované. Overenie skúsi úložisko znovu načítať."
    RecoveryPresentation.AUTH_INVALID -> "Prihlásenie alebo vodičské oprávnenie už nie je platné. Chránené údaje a opakovanie zostávajú neprístupné."
    RecoveryPresentation.ACCOUNT_MISMATCH -> "Tento uložený príkaz nepatrí aktuálnemu účtu. Jeho údaje ani opakovanie nie sú dostupné."
    RecoveryPresentation.PROTOCOL_FAILURE -> "Odpoveď alebo identitu sa nepodarilo bezpečne overiť. Nejde o potvrdenie výsledku."
    RecoveryPresentation.STILL_PENDING -> "Posledné čítanie zatiaľ nepotvrdilo pôvodný výsledok. Zámer zostáva nezmenený."
    RecoveryPresentation.CONFIRMED_RESULT -> "Server poskytol potvrdenie uvedenej operácie. Aktuálny stav jazdy sa overuje samostatne."
    RecoveryPresentation.NOT_COMMITTED -> "Server potvrdil, že pôvodný príkaz nebol vykonaný."
    RecoveryPresentation.RIDE_ENDED -> "Pôvodná jazda je ukončená. Server nepotvrdil vykonanie pôvodného príkazu."
    RecoveryPresentation.EMPTY -> "Nie je zobrazený žiadny neistý príkaz. Aktuálny stav overte na Domove alebo v aktívnej jazde."
}
