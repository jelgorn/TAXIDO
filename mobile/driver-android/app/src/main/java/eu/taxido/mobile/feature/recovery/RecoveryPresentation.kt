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
    pending?.operation?.isOfferDecision == false && canShowRecoveryIntent(accountId) && !busy

fun recoveryOperation(intent: PendingCommand): String = recoveryOperation(intent.operation, intent.online)

fun recoveryOperation(operation: DriverOperation, online: Boolean?): String = when (operation) {
    DriverOperation.PRESENCE -> if (online == true) "Prejsť ONLINE" else "Prejsť OFFLINE"
    DriverOperation.ACCEPT -> "Prijať ponuku"
    DriverOperation.DECLINE -> "Odmietnuť ponuku"
    DriverOperation.ARRIVE -> "Potvrdiť príchod"
    DriverOperation.START -> "Začať jazdu"
    DriverOperation.COMPLETE -> "Dokončiť jazdu"
    DriverOperation.ABORT -> "Zrušiť jazdu"
}

fun recoveryMessage(presentation: RecoveryPresentation): String = when (presentation) {
    RecoveryPresentation.PENDING -> "Ďalšie zmeny sú pozastavené, kým sa táto neoverí."
    RecoveryPresentation.VERIFYING -> "Overujeme výsledok. Počkajte chvíľu."
    RecoveryPresentation.NETWORK -> "Výsledok zatiaľ nepoznáme. Po obnovení spojenia ho overte."
    RecoveryPresentation.SERVER_UNAVAILABLE -> "Služba je dočasne nedostupná. Overte výsledok neskôr."
    RecoveryPresentation.STORAGE_FAILURE -> "Uloženú zmenu sa nepodarilo bezpečne načítať. Zopakovať sa zatiaľ nedá, skúste ju overiť znova."
    RecoveryPresentation.AUTH_INVALID -> "Prihlásenie alebo oprávnenie vodiča už neplatí. Prihláste sa znova."
    RecoveryPresentation.ACCOUNT_MISMATCH -> "Táto uložená zmena nepatrí aktuálnemu účtu. Jej údaje nie sú dostupné."
    RecoveryPresentation.PROTOCOL_FAILURE -> "Výsledok sa nepodarilo bezpečne overiť. Zmena zatiaľ nie je potvrdená."
    RecoveryPresentation.STILL_PENDING -> "Výsledok zatiaľ nie je potvrdený. Zmena zostáva uložená."
    RecoveryPresentation.CONFIRMED_RESULT -> "Zmena je potvrdená. Aktuálny stav jazdy sa overuje samostatne."
    RecoveryPresentation.NOT_COMMITTED -> "Posledná zmena sa nevykonala."
    RecoveryPresentation.RIDE_ENDED -> "Jazda je ukončená. Vykonanie poslednej zmeny nie je potvrdené."
    RecoveryPresentation.EMPTY -> "Žiadna zmena nečaká na overenie."
}
