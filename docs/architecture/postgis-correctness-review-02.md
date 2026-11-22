# TAXIDO — PostGIS correctness review 02

| Pole | Hodnota |
|---|---|
| type | EVIDENCE |
| status | HISTORICAL |
| owner | Backend/DB maintainer |
| scope | Lokálny review ACCEPT, kapacity a automatického recovery; bez produkčných opráv |
| sources | [DispatchService](../../backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java), [Bookings](../../backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java), [migrácie](../../backend/src/main/resources/db/migration), [ADR-003](adr-003-postgis-automatic-dispatch.md), [governance](../GOVERNANCE.md) |
| checked_at | 2026-11-08 |
| checked_ref | c2c4ccda76cf21177135a0f0d7379deb33a449d5 + existujúci necommitnutý PostGIS/Android/web WIP; identita obsahu nižšie |

Historický dôkaz uvedeného checkpointu a jeho pôvodnej revízie; nejde o aktuálny Git stav ani nový testovací beh. Aktuálnu konsolidáciu a gates vlastní [STATUS](../STATUS.md#cleanup-15).

CLEANUP-15 poznámka k dostupnosti: nižšie uvedené 40-znakové diff blob hashe nie sú commit SHA.
Prázdny blob `e69de29bb2d1d6434b8b29ae775ad8c2e48c5391` je lokálne dostupný; objekt
`58114c8d1a31de910d965dbbb723f30df83b7937` nie je v miestnej object DB a pôvodný pipeline diff
sa týmto znovu neoveril. Pôvodný hash a samostatný source manifest zostávajú historickým záznamom.

## 1. Verdikt a skutočný baseline

**CORRECTNESS_FINDINGS.** A je potvrdená chyba časovej revalidácie. Pri B sa nepotvrdilo poškodenie kapacity; zostáva konkrétne prevádzkové riziko pre jazdu, ktorú oprávnený pôvodný vodič nemôže dokončiť. Odstránenie admin abortu je schválené rozhodnutie, nie samo osebe chyba implementácie.

- Vetva `dev`; HEAD aj skutočný testovaný checkout: `c2c4ccda76cf21177135a0f0d7379deb33a449d5` **s dirty pracovným stromom**.
- PR head/base: nezisťované, žiadny PR/merge checkout sa netestoval.
- Vstupný Git status: 129 modifikovaných, 16 odstránených a 35 untracked položiek podľa `git status --porcelain=v1` (untracked adresáre môže Git agregovať). Staging prázdny.
- Git blob hash vstupného `git diff --binary` z PowerShell pipeline: `58114c8d1a31de910d965dbbb723f30df83b7937`; hash prázdneho staged diffu: `e69de29bb2d1d6434b8b29ae775ad8c2e48c5391`. Presnejšiu identitu obsahu, vrátane untracked súborov, poskytuje nasledujúci manifest.
- Pred testovaním bol vytvorený SHA-256 inventár **3 293 tracked a neignorovaných untracked súborov**, vrátane explicitného `MISSING` pre existujúce deletions: `backend/target/postgis-correctness-review-02/baseline-files.json`. SHA-256 manifestu: `93173F04C35448B73598181CB0C26F0F19B2D03C7B669E63AF2329E1630C3E05`.
- Kontrola po testoch: **0 zmien obsahu pôvodných 3 293 položiek**. Ignorované build výstupy nie sú súčasťou tohto manifestu. Inventár vlastných výstupov je v sekcii 10.

Použité pravidlá: root `AGENTS.md`, používateľom dodané globálne pravidlá, `docs/README.md`, `docs/GOVERNANCE.md`, `docs/development/workflow.md`, Ponytail a Karpathy. V dotknutom backend/docs strome sa nenašiel ďalší `AGENTS.md`; web sa nemenil.

Predchádzajúce sondy boli prečítané a zachované:

- `backend/target/postgis-red-team-01/PostgisRedTeamProbe.java` a `probe-direct.log`: log obsahuje `REDTEAM_RT01 HTTP=200 reservation=ACTIVE assigned_after_GPS_deadline=true`, `REDTEAM_RT02 complete=409 abort=404 cancel=409 booking=IN_PROGRESS capacity=ACTIVE`, úspešné odmietnutie ACCEPT po deadline a `REDTEAM_PROBES_COMPLETE`.
- `PostgisPlanProbe.java`: izolovaný PostGIS query-plan experiment; neoveruje ACCEPT ani lifecycle recovery. V tomto review sa nespúšťal. Jeho samotný zdroj nie je dôkazom úspešného behu.
- Starý `probe.log` obsahuje zlyhanie Java launcheru; úspešný historický výsledok pochádza z `probe-direct.log`, nie z tohto súboru.
- Historických 1 881 backend testov uvedených v `docs/STATUS.md` sa nepripočítava k dnešným výsledkom. Starý probe log nemá kompletný manifest svojho vtedajšieho dirty stromu; jeho výsledok je podporná evidencia, nie nový DB beh tohto checkoutu.

## 2. Finding A — GPS freshness pri ACCEPT

### A-01 — P2 / CONFIRMED_DEFECT

**Miesto:** `backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java:248`, následný lock na riadku 254 a rozhodnutie na riadkoch 256–262. Pomocná validácia: `drivers/application/DriverLocationService.java:45–49`.

**Root cause:** boolean výsledok GPS validácie sa použije aj po neskoršom blokujúcom získavaní Offer zámkov. Zámok polohy chráni hodnoty vzorky, ale nezastaví plynutie času. Po čakaní sa GPS freshness už nevyhodnotí.

Autoritatívna cesta:

1. `DriverOfferController.java:24–25` obsluhuje `POST /api/v1/drivers/me/offers/{offerId}/accept` a volá `DispatchService.accept()`.
2. `DispatchService.java:236–240`: jedna write transakcia `READ_COMMITTED`; `SET LOCAL lock_timeout=5s`; own offer read.
3. `lockContext()` na riadkoch 159–165: shared Fleet advisory lock, zoradené Account zámky, potom Booking `FOR UPDATE`. Account používa `FOR NO KEY UPDATE` cez Identity boundary.
4. Riadky 241–247: živá identita, replay vetva, predbežný status/deadline/readiness; Driver a Vehicle locks a nové eligibility čítanie. `DriverService.java:215–222` používa aj `entityManager.refresh(...PESSIMISTIC_WRITE)`, takže zmeny approval/assignment počas skorších čakaní sa nestratia v JPA cache.
5. Riadok 248: `locations.hasMatchableLocation(driver,true)` získa Location `FOR UPDATE`, **až potom** odčíta JVM `Clock.instant()`. Kontroluje accuracy, future skew, received time a striktne `now < min(observedAt,receivedAt)+freshness`. Čakanie na samotný Location lock teda toto poradie pokrýva.
6. Riadky 249–254: zóny a následne `lockBookingOffers()` — `ORDER BY id FOR UPDATE` v `DispatchRepository.java:40–41`.
7. Riadky 256–259: nové DB `clock_timestamp()`, status uzamknutej ponuky, striktne pred deadline, nová Booking readiness a occupancy. **Žiadna nová GPS validácia.**
8. Riadky 260–263: ACTIVE reservation, ACCEPTED offer a audit, Booking ASSIGNED a audit, revokácia konkurujúcich ponúk v rovnakej transakcii. `BookingService.assignDriver()` opakuje Booking readiness, nie GPS kontrolu.

**Actual vs expected:** GPS môže byť pri bode 5 platné a pri finálnom assignment rozhodnutí v bode 7 už expirované. ACCEPT napriek tomu rezervuje kapacitu a priradí booking. Očakávané je odmietnutie `CANDIDATE_NOT_ELIGIBLE` bez assignment/reservation, pokiaľ vzorka pred finálnym potvrdením vypršala.

### Časová a databázová sémantika

`AutomaticDispatchRepository.java:20` používa `SELECT clock_timestamp()`. Ten sa počas transakcie posúva; PostgreSQL `now()`/`CURRENT_TIMESTAMP` by ostal viazaný na začiatok transakcie. Deadline chyba preto **nie je spôsobená zamrznutým DB časom**. GPS helper používa čerstvý JVM čas, ale iba pri skoršej kontrole. `READ_COMMITTED` ani row lock automaticky znovu nespustia aplikačný boolean predikát po ďalšom čakaní. Tieto vlastnosti potvrdzuje [PostgreSQL 17 — čas](https://www.postgresql.org/docs/17/functions-datetime.html#FUNCTIONS-DATETIME-CURRENT) a [READ COMMITTED](https://www.postgresql.org/docs/17/transaction-iso.html#XACT-READ-COMMITTED).

V32 navyše obsahuje deferred `automatic_offer_response_commit_guard`: pri ACCEPT/DECLINE kontroluje `clock_timestamp() >= expires_at` ešte pri commit-e. GPS expiráciu tento trigger ani lifecycle receipt graf V18 nekontrolujú. Zmena PostGIS/H3 preto neposkytuje ďalšiu freshness záruku.

### Reprodukcia a jej hranice

**Existujúca databázová sonda:** `PostgisRedTeamProbe.staleGpsWhileWaiting()` používa reálne HTTP a runtime `taxido_app` v disposable `taxido_ad03_*` Testcontainers DB, s assertion aktuálneho názvu DB. Drží ponuku `FOR UPDATE`, čakajúci ACCEPT synchronizuje cez `pg_blocking_pids`, skontroluje platný GPS deadline pred čakaním a platný offer deadline po GPS expirácii. Uvoľní lock ešte pred 5-sekundovým lock timeoutom. Asserty vyžadujú HTTP 200 a `ACTIVE.created_at > min(observed_at,received_at)+5 seconds`. Historický priamy log zachytáva úspech týchto assertov. Nasledujúce ARRIVE/START cez HTTP prešli, čo podporuje skutočne commitnutý assignment, nielen návrat zo služby.

**Nová deterministická sonda:** `backend/target/postgis-correctness-review-02/PostgisAcceptTimingProbe.java:25–37`. Reálne `DispatchService.accept()`, `DriverLocationService` a `DriverLocationPolicy`; mocknutá persistence/ostatní domain owners; žiadne DB spojenie ani Spring proxy. Freshness je štandardných 30 s; vzorka má pri štarte vek 29 s. `CountDownLatch` zastaví execution pri Offer lock boundary až po skutočnej GPS kontrole. Riadený Clock sa posunie presne o 1 s a latch sa uvoľní. Offer má naďalej 14 s do deadline. Metóda vráti `ASSIGNED` a verifikované sú volania `reserve()` aj `assignDriver()` s časom už expirovanej GPS. Assertion vyžadujúci odmietnutie zlyhá.

Táto nová sonda dokazuje poradie a rozhodnutie služby; **nedokazuje nový DB commit, HTTP status ani finálny databázový stav**. Final booking/capacity DB evidencia patrí historickej sonde; jej nové vykonanie je blokované Dockerom. Zdrojová príčina a nový reprodukovateľný service-order fail spolu podporujú klasifikáciu CONFIRMED_DEFECT.

**Najmenšia oprava:** zachovať poradie zámkov Account → Booking → Driver → Vehicle → Location → Offers; po poslednom Offer locku znovu vyhodnotiť platnosť už uzamknutej vzorky tesne pred potvrdením assignmentu. Už existujúci `hasMatchableLocation(driver,false)` vie vykonať dodatočné čítanie bez získavania skoršieho zámku; použiť ho len pri zachovaní existujúceho Location locku a rovnakého chybového kontraktu. Prvé získanie Location locku ponechať pred Offers, v súlade so zavedeným poradím. Čas pre finálne eligibility a offer rozhodnutie treba mať konzistentný; posúdiť explicitné odovzdanie DB `confirmed` času namiesto miešania JVM a DB hodín. Ak produkt vyžaduje GPS platnosť až pri commit-e, je potrebná aj samostatná commit-time záruka; dnešný dôkaz a táto minimálna oprava riešia expiráciu počas zámkov pred assignmentom. Produkčná oprava nebola implementovaná.

**Regresia:** povýšiť túto situáciu na Testcontainers HTTP test s runtime rolou, potvrdeným lock waitom, `GPS expires <= final validation < offer deadline`, a po odmietnutí overiť `SEARCHING`, 0 reservation, žiadny ACCEPTED/ASSIGN audit. Pridať pozitívnu vetvu, kde GPS zostane fresh, aj hraničnú rovnosť GPS deadline. Oddelene ponechať V32 commit-time offer deadline test.

## 3. Finding B — kapacita a recovery

### Skutočný lifecycle a kapacita

| Stav/prechod | Kapacita a autorita |
|---|---|
| SEARCHING | Bez reservation. OFFERED nie je rezervácia jazdy; V32 však unikátne obmedzuje pending automatic offer na booking/driver/vehicle. |
| SEARCHING → ASSIGNED (ACCEPT) | Jedna ACTIVE reservation pre pôvodný driver/vehicle/offer, atómovo s offer a booking auditmi. |
| ASSIGNED → ARRIVED | Rovnaká ACTIVE reservation; nové arrival facts. |
| ARRIVED → IN_PROGRESS | Rovnaká ACTIVE reservation; nové start facts. |
| IN_PROGRESS → COMPLETED | Jedna transakcia: completed timestamp/audit, pôvodná reservation RELEASED s `RIDE_COMPLETED`, release audit a voliteľný earnings accrual. |
| SEARCHING → CANCELLED | Customer transition; nie je čo uvoľniť. Cancel po ASSIGNED/ARRIVED/IN_PROGRESS je odmietnutý. |
| SEARCHING → EXPIRED | Search worker s `FOR UPDATE SKIP LOCKED`; neexpiruje prijaté jazdy. Nie je čo uvoľniť. |
| ASSIGNED/ARRIVED/IN_PROGRESS → ABORTED | Povolené v enum/state-machine a historickom DB grafe, ale po V35 **bez runtime application commandu/API** a bez runtime UPDATE(aborted_at). Existujúce konzistentné ABORTED receipts majú RELEASED / RIDE_ABORTED. |
| Terminálny retry | Cancel/complete vracia existujúci receipt pri splnení aktuálnych oprávnení; nevytvára druhý release. Terminal stavy sa nereaktivujú. |

`BookingStateMachine.java:6–11` obsahuje aj ABORTED hrany; samotná prítomnosť hrany nie je dostupné API. WAITING_PAYMENT je historická/unimplemented booking fáza bez novej dispatch cesty; CARD používa existujúce payment-intent vlastníctvo. Tento review nemení finančné pravidlá.

### Databázové a transakčné invarianty

- V13 `dispatch_capacity_active_booking_idx`, `...driver_idx`, `...vehicle_idx` vynucujú najviac jednu ACTIVE reservation aj pri priamych súbežných INSERT-och. Accepted offer má tiež unikátny booking; reservation má deferred FK na matching ACCEPTED offer.
- V18 `booking_lifecycle_violation()` kontroluje: SEARCHING/CANCELLED/EXPIRED bez capacity; aktívne prijaté fázy s ACTIVE reservation; presne jednu matching reservation a ASSIGN/ACCEPTED receipts; COMPLETED/ABORTED s matching RELEASED faktmi. Deferred triggers sa spúšťajú pre booking, reservation aj transition audit.
- V16/V17 zväzujú booking terminal timestamp, release reason, release audit a terminal audit deferred FK grafom. Immutable receipt identity a zákaz opakovaného ACTIVE→RELEASED bránia dvojitému uvoľneniu.
- `DispatchService.java:201–221`: completion zamkne Account → Booking → Driver → pôvodný Vehicle → vlastnú reservation. Retry používa RELEASED históriu pôvodnej jazdy. `DispatchRepository.release()` má `WHERE id/booking/driver/vehicle/accepted_offer... AND status='ACTIVE'` a vyžaduje práve jeden zmenený riadok. Retry nesmie uvoľniť inú novú aktívnu jazdu.
- `earnings.completed()` je MANDATORY, volá sa iba pri prvom completion a po atómovom release. Ledger failure môže rollbacknúť celý completion; nevzniká automatický PAID fakt. V31 chráni ledger históriu. Aktuálny DB beh týchto kontrol nebol vykonaný.
- Strata HTTP odpovede po commit-e nemení autoritatívny Booking/reservation; retry číta receipt. Pád pred commit-om sa opiera o DB rollback; pád po commit-e o durable dáta, nie o pamäť workeru. Neexistuje TTL automaticky uvoľňujúci prijatú jazdu.
- V18 zachováva explicitné staré výnimky (`COMPLETED.completed_at=NULL`, `ABORTED.aborted_at=NULL`, WAITING_PAYMENT); tento review netvrdí, že ich historické dáta boli preverené alebo opravené.

### B-01 — P2 / HIGH_CONFIDENCE_RISK: chýbajúca politika riešenia nedokončiteľnej jazdy

**Presné miesta:** `DispatchService.java:206` a `drivers/application/DriverService.java:228–231` vyžadujú aktuálne APPROVED pre completion. `bookings/application/BookingService.java:93–108` a `bookings/repository/BookingRepository.java:125–130` obmedzujú cancel/expiry na SEARCHING. `dispatch/application/DispatchService.java:127–133` ukončí automatický workflow pre prijatú jazdu bez jej terminalizácie. `db/migration/V35__automatic_dispatch_only.sql:25` odoberá runtime zápis aborted_at.

**Root cause / rozsah:** jediným dnešným runtime úspešným ukončením prijatej jazdy je oprávnený pôvodný vodič a jeho COMPLETE. Po strate oprávnenia alebo možnosti konať automatický dispatch worker nie je náhradný lifecycle owner. Admin abort bol zámerne odstránený podľa ADR-003.

**Reprodukcia:** historická sonda najprv ACCEPT/ARRIVE/START, potom admin SUSPEND. COMPLETE=409, admin abort=404, customer cancel=409. Explicitné volania expiry, reconciliation a orchestrácie ponechali `IN_PROGRESS + ACTIVE`. Existujúci `RideCompletionIntegrationTest.driverSuspensionSerializesWithoutARecoveryBypass` na riadku 243 navyše výslovne očakáva odmietnutie completion po suspension a neporušený aktívny stav.

**Actual vs expected:** kapacita zostáva obsadená konzistentne so stále aktívnou jazdou. Automatické uvoľnenie po reštarte alebo strate GPS by porušilo dnešné pravidlá. Chýba schválené pravidlo, ako ukončiť jazdu, ak pôvodný vodič už nemôže oprávnene dokončiť; nejde o preukázaný leak pri úspešnej terminálnej transakcii ani o neočakávané porušenie ADR.

**Odporúčanie:** žiadna automatická zmena produkčného kódu ani obnova admin API v tejto úlohe. Produktový vlastník/Backend maintainer musia určiť politiku operator resolution. Pri dočasnej suspension existujúca admin approve cesta môže obnoviť spôsobilosť; samotná suspension teda nedokazuje nezvratný stav. Nemožno ju obchádzať iba kvôli release. Trvalo nedostupný vodič, neuskutočniteľná jazda alebo konflikt o dokončenie potrebujú osobitné rozhodnutie vrátane audit/finančných dôsledkov.

**Potrebná regresia:** po schválení politiky celý HTTP lifecycle vrátane actor loss, reštartu, práve jedného oprávneného terminal rozhodnutia/release a zachovania pôvodných receipts/earnings. Dnes aspoň test explicitne zachovávajúci ACTIVE pri reštarte/suspension bez predstierania COMPLETED.

### Čo sa obnovuje automaticky

Legitímna aktívna jazda sa po GPS expirácii/offline/reštarte ďalej drží v DB. Obnova klienta číta prijatý reservation/booking a vodič pokračuje cez ARRIVE/START/COMPLETE, ak je oprávnený. Zmena administratívneho vehicle assignmentu nepresmeruje pôvodnú rezerváciu.

Prerušené **SEARCHING dispatch workflow** používa trvalý `automatic_dispatch_state`, claim owner, generation, lease, backoff a kvóty. `AutomaticDispatchCoordination.claim()` je REQUIRES_NEW; Bookings/Offers sa revalidujú v krátkych business transakciách. Po offer commit-e nový proces prevezme existujúcu ponuku; nevytvára druhú. Stará generácia je fenced. V25 `guard_automatic_dispatch_commit()` na riadkoch 39–50 kontroluje aj expiráciu pôvodného lease pri commit-e OFFER_CREATED/OFFER_REPLAYED. Táto ochrana sa pri odstránení manual takeover nestratila.

Reconciler uzatvára iba OFFERED ponuky; search expiry mení iba SEARCHING. Žiadna z týchto automatických ciest nevolá odstránené admin služby. Historický MANUAL_TAKEOVER sa podľa ADR automaticky nepreberá. Toto je hranica automatického recovery, nie dôkaz celkového vyriešenia všetkých prerušených jázd.

## 4. Súvisiaca transakčná správnosť

| Kontrola | Záver a hranica dôkazu |
|---|---|
| Lost updates / booking po čakaní | JDBC číta Booking pod lockom; Driver/Vehicle sa refreshujú pod lockom; pred reserve je nové readiness čítanie a `assignDriver` readiness opakuje. Dodatočný defect nenájdený. |
| Offer 15 s / rovnosť deadline | V32 fixuje `expires_at=created_at+15s`; `!isBefore` odmieta rovnosť, deferred DB guard odmieta aj prekročenie pri commit-e. Nový service-order boundary test prešiel; nové DB overenie UNVERIFIED. |
| GPS po skorších zámkoch | Validácia je až po Driver/Vehicle/Location waitoch; chýbajúca revalidácia po Offer waitoch je A-01. |
| Duplicate assignment / kapacita | Resource locks + unikátne partial indexy + deferred receipt graf; ďalší reprodukovaný defect nenájdený. |
| Lock ordering | Fleet/shared → sorted Accounts → Booking → Driver → Vehicle → Location → Offers. Reconciler drží Offers a používa neblokujúce eligibility čítania; completion neberie Fleet ani Offers. V preskúmaných cestách nový konkrétny cyklus nenájdený; bez nového DB stress testu to nie je všeobecný dôkaz absencie deadlockov. |
| Stale worker writes | Generation/owner/lease revalidácia a V25 commit-time guard; existujú reálne multi-JVM crash/fence testy. Nový beh blokovaný. |
| Duplicate terminal side effects | Completion replay nevolá ďalší release/earnings accrual, audit/release identities sú unikátne a deferred previazané. Bez nového DB behu. |

Predchádzajúca RT03 sonda skúma priame SQL vytváranie automatic markeru/admin auditu. Nevyužíva ACCEPT alebo terminal recovery cestu a nie je v tomto review povýšená na ďalší aplikačný defect. Query-plan benchmarking je tiež mimo úzkeho rozsahu. **Ďalší potvrdený súvisiaci defect sa nezistil.**

## 5. Coverage — konkrétne testy a skutočné assertion scope

Nasledujúce integračné testy boli čítané, nie novo vykonané:

| Invariant | Existujúci test / assertion | Medzera |
|---|---|---|
| Stale GPS pred ACCEPT | `AutomaticOrchestrationIntegrationTest.offlineDriverIsSkippedAndStaleGpsCannotAccept:58` posunie aplikačný clock o 31 s, očakáva 409, revokované ponuky a 0 capacity. | Nevyprší počas čakania po GPS kontrole. |
| GPS expiry počas Offer wait | Starý `PostgisRedTeamProbe.staleGpsWhileWaiting`; nový `PostgisAcceptTimingProbe` vyžaduje odmietnutie a zlyháva. | A-01; v normálnej suite chýba DB regresia. |
| 15-sekundové okno vrátane commit-e | `AutomaticOrchestrationIntegrationTest.realWorkerAdvancesAfterTimeoutAndDecline:78`, helper `acceptAcrossDeadline:134`: presne 15 s, prijatie pred expiry v transakcii, čakanie do DB expiry, výnimka commit guardu a následne 0 reservations. | Nový DB beh nemožný. |
| Booking po locking / cancel race | `DispatchAcceptanceIntegrationTest.cancellationRacingAcceptanceHasOneFinalBookingTransition:334`: 200/409, 2 booking audity, capacity 0 alebo 1 podľa víťaza. `eligibilityMutationCommittedWhileAcceptanceWaitsIsRevalidated:478` mení driver/vehicle/assignment/fleet a po lock wait vyžaduje 409 a unassigned. | Druhý test nekryje časovú GPS expiráciu. |
| Kapacita a dva súbežné bookingy | `DispatchAcceptanceIntegrationTest.partialUniqueIndexesBlockRealConcurrentReservationInserts:456`: reálny runtime INSERT čaká, potom SQLSTATE 23505 pre booking/driver/vehicle index; kontrola jednej assignment. `onePendingOfferPreventsCompetingBookingAndDriverOffers:308` overuje pending-offer obmedzenia. | Aktuálne iba staticky skontrolované. |
| Atómový ACCEPT/rollback/retry | `acceptsOwnOfferAtomicallyWithServerIdentifiersAndBothAudits:237`, `concurrentRetryHasOneReservationAndOneTransition:266`, `storageFailureRollsBackAllAcceptanceWritesAndRetrySucceeds:351`, `closingSocketWithoutReadingCommittedHttpResponseDoesNotDuplicateAcceptance:251` v `DispatchAcceptanceIntegrationTest`. | Nekryjú GPS expiry po jej validácii. |
| COMPLETED release a história | `RideCompletionIntegrationTest.isolatedQuoteToCompletionReleasesCapacityPreservesSnapshotsAndDoesNotRecordPayment:140`: matching RELEASED identita, lifecycle audity, zachované snapshoty a CASH nie je PAID. | Nový beh blokovaný. |
| Terminal idempotency | `retryUsesReleasedHistoryAndCannotReleaseASeparateNewActiveBooking:153`, `parallelCompletionsWaitForTheSameCommitAndReturnOneReceipt:165` v `RideCompletionIntegrationTest`; `BookingStateIntegrationTest.repeatedCancellationReturnsSameResultWithoutAnotherAudit:151`, `parallelCancellationRequestsProduceOneTransition:224`. | Tieto scenáre neznamenajú dostupnú recovery pre neoprávneného vodiča. |
| Completion rollback | `RideCompletionIntegrationTest.anyWriteFailureRollsBackBookingReleaseAndBothAudits:282`, `releaseReturningNoAffectedRowAlsoRollsBackCompletion:287`. | Nový beh blokovaný. |
| Expiry / neprijaté stavy | `BookingStateIntegrationTest.expirationAtExactDeadlineWritesSystemAuditAndPreservesSnapshots:195`, `expirationNeverTouchesNonSearchingBooking:205`, `expirationAuditFailureRollsBackEntireBatchAndRetrySucceeds:261`. | Správne neuvoľňujú prijatú jazdu. |
| GPS strata po prijatí | `DriverLocationIntegrationTest.realReservationExcludesCapacityAndGpsDoesNotCancelAnAcceptedRide:182`: offline + 31 s, stále rovnaký active booking, ARRIVE uspeje. | Nezahŕňa pád JVM prijatej jazdy. |
| Worker crash/restart | `AutomaticDispatchMultiJvmIntegrationTest.hardProcessCrashAfterOfferCommitRecoversOriginalActiveOffer:44`: nový JVM zachová original offer ID a jediný creation audit. | Overuje OFFERED, nie crash po commit-e ACCEPT/COMPLETE. |
| Stará generácia / lease | `AutomaticDispatchMultiJvmIntegrationTest.suspendedOldJvmCannotCommitAfterLeaseTakenByNewJvm:58`: druhý JVM takeover, jediná ponuka, generation ≥2. `AutomaticOrchestrationIntegrationTest.leaseExpiringAfterInsertButBeforeCommitRollsBackBothRecords:193`: rollback offer aj coordination. | Nový beh blokovaný. |
| Earnings konzistencia | `DriverEarningsIntegrationTest.cashAndCardCompleteThenConfirmExactlyOnceThroughHttp:45`, `concurrentCompleteAndSettlementSerializeWithoutDuplicateEvents:90`, `enabledLedgerFailureRollsBackCompletionReleaseAndSettlement:127`. | Nekryjú budúcu operator-resolution politiku. |

**TC-01 — P3 / TEST_COVERAGE_GAP:** v preskúmaných relevantných suites sa nenašiel explicitný hard-JVM-crash test po commitnutom ACCEPT a po commitnutom COMPLETE, ktorý v novom procese overí tú istú reservation/booking/audits/earnings a retry bez duplicít. Miesta existujúceho čiastočného coverage: `AutomaticDispatchMultiJvmIntegrationTest.java:44`, `DispatchAcceptanceIntegrationTest.java:251`, `RideCompletionIntegrationTest.java:158`. Nejde o potvrdenú stratu dát: restart dizajn používa DB a existujú socket-loss/rollback testy. Minimálny ďalší test má rozšíriť existujúci peer fixture o tieto dve hranice, bez nového recovery systému.

Pozor na názvy testov: `DispatchAcceptanceIntegrationTest.committedAssignmentIsNotExpiredEvenWhenClockPassesDeadlineBeforeCommit:383` posúva testový JVM clock. Automatické offer deadline je dnes DB-clock-based; tento test nenahrádza reálne V32 commit-time overenie. To zabezpečuje vyššie uvedený real-clock helper.

## 6. Presne vykonané kontroly

Z `backend/`:

```powershell
.\mvnw.cmd --batch-mode --no-transfer-progress '-Dtest=DriverLocationPolicyTest,DispatchConfigurationTest,BookingStateConfigurationTest,AutomaticSystemOfferTest,AutomaticDispatchRankingTest,AutomaticOrchestrationConfigurationTest' '-Dsurefire.reportsDirectory=target/postgis-correctness-review-02/surefire-reports' test
```

| Suite | Tests | PASS | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|---:|
| DriverLocationPolicyTest | 2 | 2 | 0 | 0 | 0 |
| DispatchConfigurationTest | 6 | 6 | 0 | 0 | 0 |
| BookingStateConfigurationTest | 13 | 13 | 0 | 0 | 0 |
| AutomaticSystemOfferTest | 10 | 10 | 0 | 0 | 0 |
| AutomaticDispatchRankingTest | 1 | 1 | 0 | 0 | 0 |
| AutomaticOrchestrationConfigurationTest | 10 | 10 | 0 | 0 | 0 |
| **Maven spolu** | **42** | **42** | **0** | **0** | **0** |

Maven exit 0, BUILD SUCCESS. Log `backend/target/postgis-correctness-review-02/maven-unit.log`; surefire XML/TXT sú v štandardnom `backend/target/surefire-reports/`. Uvedený CLI property v tejto konfigurácii reports nepresmeroval. Maven hlásil main/test classes up-to-date a obnovil resource kópie v target; pôvodné surefire výsledky šiestich vybraných suites boli regenerované. Staré investigation sondy/logy zostali zachované.

Samostatná sonda: `javac @target/postgis-correctness-review-02/compile.args`, potom v PowerShell:

```powershell
$probeArguments=Get-Content -LiteralPath 'target/postgis-correctness-review-02/run.args'
$probeClasspath=$probeArguments[1].Trim('"')
java -cp $probeClasspath eu.taxido.backend.PostgisAcceptTimingProbe
```

Finálna kompilácia zahŕňala aktuálne zdrojové súbory `DispatchService.java`, `DriverLocationService.java`, `DriverLocationPolicy.java` do samostatného review adresára, ktorý je prvý na classpath. Ostatné závislosti sú existujúci Maven test classpath. Žiadny produkčný zdroj sa neupravoval.

| Nová kontrola | Výsledok finálneho behu |
|---|---|
| GPS_EXPIRES_DURING_OFFER_LOCK | **FAIL** — namiesto očakávanej výnimky vrátené ASSIGNED; reserve/assign verifikované |
| FRESH_GPS_AFTER_OFFER_LOCK | PASS |
| GPS_ALREADY_AT_EXPIRY | PASS |
| EXACT_15_SECOND_OFFER_DEADLINE_AFTER_LOCK | PASS |
| BOOKING_REVALIDATED_AFTER_OFFER_LOCK | PASS |
| OFFER_STATE_REVALIDATED_AFTER_LOCK | PASS |
| OCCUPIED_CAPACITY_REJECTED | PASS |

Posledné dve state-revalidation kontroly používajú syntetickú zmenu návratovej hodnoty repository; netvrdia, že iná Booking transakcia môže meniť riadok cez už držaný Booking lock.

Finálna sonda: **7 kontrol, 6 PASS, 1 FAIL, 0 errors, 0 skipped; exit 1**. Regresný assertion zostal červený; neprerobil sa na očakávanie chybného správania. Rovnakých 7 kontrol bolo vykonaných aj pred finálnou čerstvou kompiláciou služieb, s rovnakým výsledkom. Celkom teda **56 vykonaní kontrol: 54 PASS, 2 FAIL (rovnaký A-01 v dvoch behoch), 0 errors, 0 skipped**. Jedinečných prípadov je **49: 48 PASS a 1 FAIL**.

Prvý pokus spustiť sondu cez Java launcher `@run.args` skončil `ClassNotFoundException` pred vykonaním testov (rovnaký typ štartovacieho problému je v starom probe.log). Priame odovzdanie classpath fungovalo. Tento štartovací pokus nie je počítaný ako vykonaná kontrola a nemení výsledky assertionov. Kompilačný a finálny priamy log sú v review adresári.

Docker preflight `docker ps --format '{{.Names}} {{.Image}}'` zlyhal: chýba pipe `dockerDesktopLinuxEngine`. **Nové Testcontainers/DB a multi-JVM integračné behy: NOT_RUN / UNVERIFIED.** Neboli umelo označené JUnit skipped a ich počet test cases sa v tomto behu nezbieral. Docker sa nespúšťal ani sa neskúšala alternatívna DB. Nevykonali sa live/provider/device/deployment testy.

## 7. Zostávajúce neistoty a gates

- Na dnešnom dirty checkoute chýba nový PostgreSQL commit-level replay A-01, deadline rollback a capacity/earnings integračný beh pre nedostupný Docker. Historický probe nenahrádza tieto gates.
- Neoverovala sa nasadená schéma, reálne dáta, fyzické zariadenie, živé Google/platby ani produkčný release.
- Rozdiel JVM/DB wall clocks je relevantný pre budúcu konzistentnú časovú validáciu; samostatný clock-skew defect nebol reprodukovaný.
- B-01 vyžaduje produktovú politiku. Žiadna evidencia neoprávňuje automaticky označiť nedokončenú službu COMPLETED alebo uvoľniť capacity iba podľa veku/GPS/reštartu.
- TC-01 je coverage gap; z neho sa nevyvodzuje strata autoritatívneho Booking stavu.

## 8. Najmenšie odporúčané opravy

1. A-01: dodatočná GPS freshness validácia po Offer lock wait, bez obracania existujúceho lock order a bez zmeny dispatch/pricing pravidiel. Pridať izolovaný DB regresný test so správnymi audit/capacity assertionmi. Existujúce migrácie neprepisovať.
2. B-01: najprv schváliť riešenie jazdy bez oprávneného dostupného vodiča. V tomto review sa neodporúča neautorizované obnovenie odstráneného admin API ani oslabenie approval kontroly.
3. TC-01: doplniť dve crash/restart hranice do existujúceho peer test frameworku; zachovať pôvodné receipt identity a idempotenciu.

## 9. Bezpečnosť a dokumentačný dopad

Žiadny zápis do databázy, pripojenie k persistent demo DB, Docker volume operácia, reset, deploy, zmena emulátora, commit, push, stash, checkout alebo staging sa nevykonali. `taxido_demo_local` a `taxido-persistent-demo-data` zostali nedotknuté týmto review. Produkčný kód, existujúce migrácie a pôvodný WIP vrátane deletions zostali obsahovo zachované. Nevytvárali sa screenshoty. Neboli používané živé platené integračné služby ani testovanie prístupových obmedzení.

**Documentation impact:** nový výslovne vyžiadaný EVIDENCE report na tejto ceste. Nemení autoritu ADR, FEATURE_MATRIX ani STATUS a nevyhlasuje aktiváciu/release PASS. Žiadna produkčná oprava nebola implementovaná.

## 10. Presný inventár vlastných súborov

Jediný nový neignorovaný repozitárový súbor: `docs/architecture/postgis-correctness-review-02.md`. Žiadny existujúci tracked alebo neignorovaný untracked súbor nebol zmenený. Nasledujúci generovaný inventár rozlišuje nové izolované investigation artefakty a štandardné Maven výstupy regenerovaných suites.

Nové izolované investigation súbory (ignorované Gitom):

```text
backend/target/postgis-correctness-review-02/baseline-files.json
backend/target/postgis-correctness-review-02/baseline-status.txt
backend/target/postgis-correctness-review-02/compile.args
backend/target/postgis-correctness-review-02/compile.log
backend/target/postgis-correctness-review-02/eu/taxido/backend/dispatch/application/DispatchService.class
backend/target/postgis-correctness-review-02/eu/taxido/backend/dispatch/application/DispatchService$AutomaticOfferReceipt.class
backend/target/postgis-correctness-review-02/eu/taxido/backend/dispatch/application/DispatchService$OfferCreation.class
backend/target/postgis-correctness-review-02/eu/taxido/backend/dispatch/application/DispatchService$OfferPage.class
backend/target/postgis-correctness-review-02/eu/taxido/backend/drivers/application/DriverLocationPolicy.class
backend/target/postgis-correctness-review-02/eu/taxido/backend/drivers/application/DriverLocationService.class
backend/target/postgis-correctness-review-02/eu/taxido/backend/drivers/application/DriverLocationService$Receipt.class
backend/target/postgis-correctness-review-02/eu/taxido/backend/PostgisAcceptTimingProbe.class
backend/target/postgis-correctness-review-02/eu/taxido/backend/PostgisAcceptTimingProbe$Fixture.class
backend/target/postgis-correctness-review-02/eu/taxido/backend/PostgisAcceptTimingProbe$MutableClock.class
backend/target/postgis-correctness-review-02/eu/taxido/backend/PostgisAcceptTimingProbe$Scenario.class
backend/target/postgis-correctness-review-02/maven-unit.log
backend/target/postgis-correctness-review-02/PostgisAcceptTimingProbe.java
backend/target/postgis-correctness-review-02/probe-direct.log
backend/target/postgis-correctness-review-02/probe.log
backend/target/postgis-correctness-review-02/run.args
```

Regenerované surefire súbory (6 suites, 12 súborov; existujúci generovaný evidence obsah bol nahradený výsledkom tohto Maven behu):

```text
backend/target/surefire-reports/eu.taxido.backend.DriverLocationPolicyTest.txt
backend/target/surefire-reports/TEST-eu.taxido.backend.DriverLocationPolicyTest.xml
backend/target/surefire-reports/eu.taxido.backend.DispatchConfigurationTest.txt
backend/target/surefire-reports/TEST-eu.taxido.backend.DispatchConfigurationTest.xml
backend/target/surefire-reports/eu.taxido.backend.BookingStateConfigurationTest.txt
backend/target/surefire-reports/TEST-eu.taxido.backend.BookingStateConfigurationTest.xml
backend/target/surefire-reports/eu.taxido.backend.dispatch.application.AutomaticSystemOfferTest.txt
backend/target/surefire-reports/TEST-eu.taxido.backend.dispatch.application.AutomaticSystemOfferTest.xml
backend/target/surefire-reports/eu.taxido.backend.dispatch.application.AutomaticDispatchRankingTest.txt
backend/target/surefire-reports/TEST-eu.taxido.backend.dispatch.application.AutomaticDispatchRankingTest.xml
backend/target/surefire-reports/eu.taxido.backend.AutomaticOrchestrationConfigurationTest.txt
backend/target/surefire-reports/TEST-eu.taxido.backend.AutomaticOrchestrationConfigurationTest.xml
```

Maven resource plugin obnovil build kópie nasledujúcich vstupov; nejde o zmeny zdrojových súborov ani o produkčné nasadenie. Toto je zoznam výstupných ciest, nie tvrdenie o zmene ich predchádzajúcich bajtov:

```text
backend/target/classes/application-local.yaml
backend/target/classes/application.yaml
backend/target/classes/db/h3/V1__driver_location_h3_index.sql
backend/target/classes/db/migration/V1__create_application_metadata.sql
backend/target/classes/db/migration/V10__create_bookings.sql
backend/target/classes/db/migration/V11__booking_state_transitions.sql
backend/target/classes/db/migration/V12__create_dispatch_offers.sql
backend/target/classes/db/migration/V13__atomic_dispatch_acceptance.sql
backend/target/classes/db/migration/V14__booking_driver_arrival.sql
backend/target/classes/db/migration/V15__booking_ride_start.sql
backend/target/classes/db/migration/V16__booking_ride_completion.sql
backend/target/classes/db/migration/V17__administrative_ride_recovery.sql
backend/target/classes/db/migration/V18__booking_state_receipt_integrity.sql
backend/target/classes/db/migration/V19__immutable_historical_closures.sql
backend/target/classes/db/migration/V2__create_identity.sql
backend/target/classes/db/migration/V20__runtime_least_privilege.sql
backend/target/classes/db/migration/V21__google_external_identity.sql
backend/target/classes/db/migration/V22__email_verification_codes.sql
backend/target/classes/db/migration/V23__admin_dispatch_creation_audit.sql
backend/target/classes/db/migration/V24__driver_current_location.sql
backend/target/classes/db/migration/V25__automatic_dispatch_coordination.sql
backend/target/classes/db/migration/V26__mobile_device_registration_and_push_outbox.sql
backend/target/classes/db/migration/V27__ride_current_location.sql
backend/target/classes/db/migration/V28__demo_payments.sql
backend/target/classes/db/migration/V29__payment_intents_before_booking.sql
backend/target/classes/db/migration/V3__create_refresh_sessions.sql
backend/target/classes/db/migration/V30__bounded_demo_intent_retention.sql
backend/target/classes/db/migration/V31__driver_demo_earnings_ledger.sql
backend/target/classes/db/migration/V32__automatic_offer_response_window.sql
backend/target/classes/db/migration/V33__driver_location_h3_derivation.sql
backend/target/classes/db/migration/V34__mandatory_postgis_and_h3_retirement.sql
backend/target/classes/db/migration/V35__automatic_dispatch_only.sql
backend/target/classes/db/migration/V4__create_password_reset.sql
backend/target/classes/db/migration/V5__create_customers.sql
backend/target/classes/db/migration/V6__create_drivers_vehicles.sql
backend/target/classes/db/migration/V7__create_onboarding_audit.sql
backend/target/classes/db/migration/V8__create_fleet.sql
backend/target/classes/db/migration/V9__create_pricing.sql
backend/target/classes/db/spatial/V1__driver_geography_and_operating_zones.sql
backend/target/test-classes/application-test.yaml
backend/target/test-classes/META-INF/services/org.testcontainers.core.CreateContainerCmdModifier
backend/target/test-classes/pricing/pilot-coverage-fixture.json
backend/target/test-classes/pricing/public-ride-coverage-fixture.json
backend/target/test-classes/security/runtime-permissions.sql
```
