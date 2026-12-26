export const rideStatus: Record<string, string> = { SEARCHING: "Hľadá sa vodič", ASSIGNED: "Priradená", ARRIVED: "Vodič na mieste",
  IN_PROGRESS: "Prebieha", COMPLETED: "Dokončená", CANCELLED: "Zrušená", EXPIRED: "Vypršala", ABORTED: "Predčasne ukončená", WAITING_PAYMENT: "Čaká na platbu" };
export const incidentKind: Record<string, string> = { DRIVER_UNREACHABLE: "Nedostupný vodič", DRIVER_SIGNAL_LOST: "Strata signálu počas jazdy",
  DRIVER_SUSPENDED: "Pozastavený vodič", PICKUP_OVERDUE: "Neobslúžené vyzdvihnutie", RIDE_OVERDUE: "Dlhodobo neukončená jazda",
  CUSTOMER_END_REQUESTED: "Zákazník žiada ukončenie", CUSTOMER_PROBLEM: "Problém nahlásený zákazníkom", DRIVER_SAFETY: "Bezpečnostné hlásenie vodiča",
  PAYMENT_MISMATCH: "Nesúlad jazdy a platby", INTEGRITY: "Porušenie integrity", MANUAL_REVIEW: "Na preverenie" };
export const incidentStatus: Record<string, string> = { OPEN: "Otvorený", REVIEW: "Preveruje sa", RESOLVED: "Uzavretý" };
export const actionLabel: Record<string, string> = { CANCEL: "Zrušiť objednávku", RELEASE_ASSIGNMENT: "Ukončiť priradenie vodiča",
  RESUME_SEARCH: "Obnoviť hľadanie vodiča", END_STUCK_RIDE: "Ukončiť zaseknutú jazdu", MARK_REVIEW: "Označiť na preverenie", RESOLVE_INCIDENT: "Uzavrieť incident",
  CAPTURE_HELD: "Strhnúť celú sumu", RELEASE_HELD: "Uvoľniť rezerváciu" };
export const holdReason: Record<string, string> = { PICKUP_NOT_CONFIRMED: "Nepotvrdené vyzdvihnutie", NO_MOVEMENT: "Vozidlo sa nepohlo",
  EARLY_END_REQUESTED: "Zákazník žiadal skoršie ukončenie" };
export const holdDecision: Record<string, string> = { CAPTURE: "Strhnutie", RELEASE: "Uvoľnenie" };
export const abortReasons: Record<string, string> = { DRIVER_UNAVAILABLE: "Vodič je nedostupný", VEHICLE_BREAKDOWN: "Porucha vozidla",
  SAFETY_INCIDENT: "Bezpečnostný dôvod", OPERATIONAL_FAILURE: "Prevádzková porucha", OTHER: "Iný dôvod" };
export const paymentFilters: Record<string, string> = { UNRESOLVED: "Nevyriešené", AUTHORIZED: "Autorizácia", CAPTURED: "Capture",
  VOIDED: "Uvoľnenie", REFUNDED: "Refund", REVIEW: "REVIEW", UNKNOWN: "Neznámy výsledok",
  LOST: "Zrušené rezervácie", CAPTURE_FAILED: "Neúspešné stiahnutie", RECOVERY: "Nedokončená obnova", UNPAID: "Dokončené bez platby", ALL: "Všetky" };
export const errors: Record<string, string> = { AUTHENTICATION_REQUIRED: "Prihláste sa znova.", ACCESS_DENIED: "Účet nemá oprávnenie administrátora.",
  RATE_LIMITED: "Priveľa požiadaviek. Skúste to o minútu.", EVIDENCE_REQUIRED: "Jazdu možno ukončiť až po zaznamenaní incidentu.",
  INCIDENT_STATE_CONFLICT: "Incident sa medzitým zmenil.", OPERATION_CONFLICT: "Jazda sa medzitým zmenila. Načítajte ju znova.",
  BOOKING_STATE_CONFLICT: "Stav jazdy sa medzitým zmenil.", INCIDENT_SETTLEMENT_UNAVAILABLE: "Finančné vyrovnanie tejto jazdy zatiaľ nie je podporené.",
  NETWORK_UNAVAILABLE: "Server nie je dostupný.",
  PAYMENT_HOLD_DECIDED: "O platbe už bolo rozhodnuté. Načítajte jazdu znova.", PAYMENT_HOLD_EXPIRED: "Lehota na strhnutie uplynula. Rezerváciu možno už iba uvoľniť.",
  PAYMENT_NOT_HELD: "Táto jazda nemá zadržanú platbu.",
  PAYMENT_AUTHORIZATION_INVALID: "Rezervácia na karte už neplatí, sumu nemožno strhnúť." };
