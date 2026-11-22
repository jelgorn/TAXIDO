# TAXIDO — DISPATCH-GPS-FIX-01

| Pole | Hodnota |
|---|---|
| type | EVIDENCE |
| status | HISTORICAL |
| owner | Backend/DB maintainer |
| scope | Minimálna oprava A-01 a regresné overenie ACCEPT; bez zmeny recovery politiky |
| sources | [Pôvodný review](postgis-correctness-review-02.md), [DispatchService](../../backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java), [udržiavaný JVM test](../../backend/src/test/java/eu/taxido/backend/dispatch/application/DispatchAcceptTimingTest.java), [integračný test](../../backend/src/test/java/eu/taxido/backend/DispatchAcceptanceIntegrationTest.java) |
| checked_at | 2026-11-08 |
| checked_ref | c2c4ccda76cf21177135a0f0d7379deb33a449d5 + pôvodný dirty WIP + nižšie identifikovaná oprava A-01 |

Historický dôkaz uvedeného checkpointu a jeho pôvodnej revízie; nejde o aktuálny Git stav ani nový testovací beh. Aktuálnu konsolidáciu a gates vlastní [STATUS](../STATUS.md#cleanup-15).

## Verdikt

**FIX_PARTIALLY_VERIFIED.** Udržiavaná regresia preukázala prijatie stale GPS pred opravou. Po dvojriadkovom produkčnom doplnení prešlo všetkých 66 vybraných Maven testov. Reálna PostgreSQL/PostGIS integrácia a širší Maven verify gate sú **NOT_RUN**, pretože Docker engine nie je dostupný. Netvrdí sa plné integračné PASS.

## Git baseline a identita testovaných zdrojov

Vetva `dev`, HEAD aj skutočný testovaný checkout `c2c4ccda76cf21177135a0f0d7379deb33a449d5`, s existujúcimi necommitnutými zmenami. PR head/base: nezisťované; nešlo o PR merge checkout. Staging bol a zostáva prázdny.

Vstupný status mal 129 modifikovaných, 16 odstránených a 36 untracked položiek (Git môže untracked adresáre agregovať). Pred editovaním sa zachoval obsahový manifest 3 294 tracked a neignorovaných untracked súborov vrátane `MISSING` pre existujúce deletions. Lokálny manifest: `backend/target/dispatch-gps-fix-01/baseline-files.json`; SHA-256 `00CE9335B6C45A7258FB3C38EC0CF4942BFEC6F6496431AEBA1598B635B45EA0`. V rovnakom adresári je vstupný `baseline-status.txt` a kópie pôvodných dvoch upravovaných súborov.

Identita zdrojov použitých pri úspešnom behu po oprave (SHA-256):

| Súbor | SHA-256 |
|---|---|
| DispatchService.java | `B67F4E2C44468F018729BB8E336DF1B0440EDBCCB73AE6D47AA10E63BA04AB67` |
| dispatch/application/DispatchAcceptTimingTest.java | `F8CDC398BFB4F2C7BB38669F259B6947BBE349FC61A1A82AC87BA8F061DBDB67` |
| DispatchAcceptanceIntegrationTest.java | `F30DD0925D250DE944F062066D8124DD2B15A931C77BF5490BC1763E329CA39B` |

Kontrola manifestu po úprave zistila zmeny iba v pôvodnom `DispatchService.java` a `DispatchAcceptanceIntegrationTest.java`; ostatných 3 292 pôvodných položiek zostalo obsahovo rovnakých. Nové neignorované súbory sú JVM test a tento vyžiadaný report. Existujúce WIP/deletions sa neobnovovali ani neprepisovali.

## Root cause a presná oprava

Pôvodný `accept()` overil GPS po získaní Location zámku na riadku 248, potom čakal v `lockBookingOffers()` na riadku 254. Po tomto čakaní znovu kontroloval ponuku, deadline, Booking readiness a kapacitu, ale GPS nie. Uzamknutá vzorka zostáva rovnaká, jej časová platnosť však môže vypršať.

Jediný produkčný rozdiel voči vstupnému WIP je na `DispatchService.java:260–261`, po kontrole occupancy a bezprostredne pred `reserve()`:

```java
// Location remains locked, but waiting for Offers may outlive its GPS freshness.
if(offer.automatic() && !locations.hasMatchableLocation(driver,false)) throw conflict("CANDIDATE_NOT_ELIGIBLE","Driver location is no longer eligible.");
```

Výsledok stale revalidácie používa pôvodný DispatchException/HTTP 409 kontrakt `CANDIDATE_NOT_ELIGIBLE`. Vetva skončí pred reservation INSERT, uzavretím ponuky, ACCEPTED auditom alebo Booking ASSIGN. Zmena nemení endpoint, transakčnú anotáciu, offer TTL, databázové constraints, pricing ani Booking state machine. Úspešný ACCEPT naďalej vykoná pôvodné zápisy; už potvrdený ACCEPT replay sa vracia pred touto kontrolou.

## Transakcia a lock order

Aktuálna sekvencia podľa zdrojov:

1. Spring začne `READ_COMMITTED` transakciu; dispatch nastaví lokálny 5 s lock timeout.
2. Fleet shared advisory lock → zoradené Account `FOR NO KEY UPDATE` zámky → Booking `FOR UPDATE` v `lockContext()`.
3. Overenie živej identity, replay vetva a predbežný Offer/Booking stav. Driver → Vehicle zámky a nové operational eligibility čítania cez Driver owner.
4. Location `FOR UPDATE`, potom prvá kontrola GPS; kontrola operating zones.
5. `lockBookingOffers()` získa Offers `FOR UPDATE` zoradené podľa ID.
6. Nový offer čas, status/deadline a Booking readiness; aktuálna identita a occupancy.
7. **Nová kontrola GPS s `lock=false`**, potom pôvodný reservation INSERT → ACCEPTED offer/audit → Booking ASSIGNED/audit → revokácia konkurujúcich ponúk.
8. Commit vrátane pôvodných deferred DB kontrol. Pri výnimke platí pôvodný rollback.

Poradie **Fleet → Account → Booking → Driver → Vehicle → Location → Offers** sa nemení. `DriverLocationService.hasMatchableLocation(false)` používa `DriverLocationRepository.current(driver)` a obyčajný `SELECT` rovnakého driver ID, bez `FOR UPDATE`. Pôvodný Location lock zostáva držaný v tej istej transakcii; updater ani retention worker vzorku nemôžu súbežne prepísať alebo vymazať. Nezískava sa neskorý skorší resource lock a nepridáva sa provider I/O. Po novej kontrole nasleduje iba vytvorenie reservation UUID a nevyhnutné pôvodné persistence zápisy; nepridáva sa ďalšie čakanie pred assignment rozhodnutím.

JVM test explicitne overuje prvý Location lock pred Offers, druhé neblokujúce čítanie až po Offers a následné reserve/close/audit/assign volania. Nejde o dôkaz absencie deadlockov v PostgreSQL; relevantné súbežné DB testy zostávajú nevykonané.

## Timestamp a rozsah freshness záruky

Revalidácia helper naozaj znovu odčíta `Clock.instant()` až po opätovnom načítaní vzorky. Nepoužíva skorší boolean. Zachováva celú existujúcu policy: accuracy limit, received-at nie v budúcnosti, observed-at v povolenom future skew a striktne `now < min(observedAt,receivedAt)+freshness`. Rovnosť GPS deadline je zamietnutá.

GPS ostáva hodnotené existujúcimi JVM hodinami. Automatic offer deadline ostáva PostgreSQL `clock_timestamp()` cez `offerNow()`, vrátane nedotknutého V32 deferred commit guardu a presného 15-sekundového okna. Nevznikla nová time abstraction ani nový clock-skew kontrakt; samostatný clock-skew defect nebol v tejto úlohe preukázaný.

**Záruka opravy je freshness pri finálnej aplikačnej validácii po Offer lock wait a pred rezerváciou. Nie je to záruka GPS freshness až do commit-u.** Čas môže ďalej plynúť počas nevyhnutných zápisov/commit-u; GPS nemá nový DB commit-time guard. Existujúca commit-time záruka offer deadline zostala zachovaná, ale jej nový databázový beh nebol dostupný.

## Test-first regresia a nové testy

Pôvodný ignored `PostgisAcceptTimingProbe.java` aj celý predchádzajúci report boli prečítané a zachované. Ich historických 6 PASS/1 FAIL v dvoch behoch sa nepripočítava k dnešným výsledkom. Regresia sa povýšila do `backend/src/test/java/eu/taxido/backend/dispatch/application/DispatchAcceptTimingTest.java`; Gate A sa neopiera iba o staré triedy v ignored probe adresári.

Nový JVM test používa skutočný DispatchService, DriverLocationService a DriverLocationPolicy, s mocknutými ostatnými owners/persistence. Vzorka má pri začiatku vek 29 s, freshness 30 s, ponuka 15 s. CountDownLatch zastaví Offer lock boundary až po prvej GPS kontrole; riadený Clock sa posunie a execution sa uvoľní. Žiadne pevné sleeps.

| Požiadavka | Udržiavaná kontrola |
|---|---|
| A/C: GPS vyprší počas wait / presná rovnosť | `gpsExpiringDuringOfferLockRejectsAtAndAfterExactDeadline`, 2 prípady: +1000 ms a +1001 ms. Ponuka stále platná; vyžaduje CANDIDATE_NOT_ELIGIBLE a nulové reserve/close/audit/assign volania. |
| B: GPS zostáva fresh | `gpsRemainingFreshAfterOfferLockAssignsOnceWithAuditsAndExistingLockOrder`, +999 ms. Jedna reservation/assignment a pôvodný ACCEPTED audit; overené poradie čítaní a volaní. |
| Skorá stale GPS | `gpsAlreadyAtDeadlineIsRejectedBeforeOfferLocks`. |
| D: 15 s offer deadline | `offerAtExactFifteenSecondDeadlineIsRejectedAfterWait`: presná rovnosť vedie k OFFER_NOT_ACTIONABLE a žiadnym assignment zápisom. Toto je service-order kontrola, nie vykonanie DB triggeru. |
| E: Booking/Offer stav | `bookingReadinessIsRevalidatedAfterOfferLocks`, `offerStateIsRevalidatedAfterLock`: syntetické zmeny odpovedí owners, bez tvrdenia, že cudzí Booking writer prejde cez držaný DB lock. |
| Kapacita | `occupiedCapacityStillRejectsWithoutAssignment`. |
| Replay | `committedAcceptanceReplaySurvivesStaleGpsWithoutAnotherReservation`: zachovaný receipt a žiadne nové zápisy ani GPS lookup. |

Pred produkčnou editáciou sa spustilo všetkých 9 prípadov: **6 PASS, 3 FAIL, 0 errors, 0 skipped**. Dve behavioral failures boli `ASSIGNED` namiesto eligibility výnimky pri equality/+1 ms. Tretia failure bola chýbajúce druhé `samples.current()` po Offer locku v explicitnej kontrole poradia pozitívneho testu. Aj pred opravou sa teda pozitívne prijatie vykonalo; zlyhal jeho assertion požadovanej revalidácie. Testy ani assertions sa medzi red a green behom neoslabovali.

## Vykonané príkazy a počty

Z adresára `backend/`, pred opravou:

```powershell
.\mvnw.cmd --batch-mode --no-transfer-progress '-Dtest=DispatchAcceptTimingTest' test
```

Exit 1, 9 tests / 3 failures / 0 errors / 0 skipped. Log a zachovaný XML: `target/dispatch-gps-fix-01/before.log`, `before.xml`.

Po oprave:

```powershell
.\mvnw.cmd --batch-mode --no-transfer-progress '-Dtest=DispatchAcceptTimingTest,DriverLocationPolicyTest,DispatchConfigurationTest,BookingStateConfigurationTest,AutomaticSystemOfferTest,AutomaticDispatchRankingTest,AutomaticOrchestrationConfigurationTest,ModuleBoundaryTest' test
```

| Suite | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| DispatchAcceptTimingTest | 9 | 0 | 0 | 0 |
| DriverLocationPolicyTest | 2 | 0 | 0 | 0 |
| DispatchConfigurationTest | 6 | 0 | 0 | 0 |
| BookingStateConfigurationTest | 13 | 0 | 0 | 0 |
| AutomaticSystemOfferTest | 10 | 0 | 0 | 0 |
| AutomaticDispatchRankingTest | 1 | 0 | 0 | 0 |
| AutomaticOrchestrationConfigurationTest | 10 | 0 | 0 | 0 |
| ModuleBoundaryTest | 15 | 0 | 0 | 0 |
| **Spolu po oprave** | **66 PASS** | **0** | **0** | **0** |

Exit 0, BUILD SUCCESS. `after.log` potvrdzuje čerstvú kompiláciu **224 main a 135 test Java zdrojov s release 21** po zmene produkčného kódu; vykonal sa aktuálny Maven output, nie isolated compiled triedy starého probe. Nový integračný test sa pri testCompile skompiloval. Finálny JVM XML sa zachoval ako `target/dispatch-gps-fix-01/after.xml`; ostatné výsledky sú v štandardnom `target/surefire-reports/`.

`git diff --check`: exit 0. Skontrolovaný aj inkrementálny produkčný a integračný diff voči predúlohovým kópiám a celý nový JVM test. Pôvodný HEAD diff obsahuje aj cudzí WIP a nepovažuje sa celý za túto opravu.

## PostgreSQL integrácia a nevykonané gates

Preflight `docker ps --format '{{.Names}} {{.Image}}'` zlyhal na chýbajúcej pipe `dockerDesktopLinuxEngine`; výsledok je v `target/dispatch-gps-fix-01/docker-preflight.log`. Docker sa nespúšťal, nepoužila sa náhradná persistent DB. **Gate C: NOT_RUN. Gate D (full Maven verify): NOT_RUN.** NOT_RUN integračné testy nie sú započítané ako JUnit skipped ani PASS.

Do existujúcej isolated Testcontainers suite bol pridaný `DispatchAcceptanceIntegrationTest.gpsFreshnessIsRevalidatedAfterRealOfferLockWait:142`, parameter -1/0/+1 ms voči GPS deadline:

- Používa existujúci PostGIS container a runtime `taxido_app`. Samostatné JDBC spojenie drží skutočný Offer `FOR UPDATE`; existujúci `awaitBlockedBy()` overí čakanie HTTP ACCEPT transakcie cez `pg_blocking_pids`.
- Existujúci test fixture má mocknuté offer hodiny. Tento test ich výslovne vráti na reálny `AutomaticDispatchRepository.now()`, takže deadline aj V32 commit guard používa skutočný DB čas. Riadený JVM Clock posúva iba čas existujúcej GPS policy; nevytvára sa predstierané DB čakanie ani mock repository.
- Po vytvorení ponuky sa GPS Clock nastaví 1 s pred deadline skutočne uloženej vzorky. Až pri potvrdenom lock waite sa posunie na -1/0/+1 ms; overí sa aj stále platný deadline ponuky podľa PostgreSQL.
- Fresh prípad vyžaduje HTTP 200, presne jednu matching ACTIVE reservation, Booking ASSIGNED a audity; retry po GPS expiry vráti totožný receipt bez duplikácie.
- Equality/stale prípady vyžadujú HTTP 409/CANDIDATE_NOT_ELIGIBLE, SEARCHING, žiadnu reservation, OFFERED, žiadny ACCEPTED audit a žiadny ASSIGN audit. Test tým kontroluje DB stav, nielen status.

Tento test je **iba skompilovaný, nie vykonaný**. JVM mock kontroly sa nevydávajú za PostgreSQL transaction/rollback dôkaz.

F — existujúca DB concurrency/atomicity/rollback coverage zostala zachovaná, napríklad `DispatchAcceptanceIntegrationTest.concurrentRetryHasOneReservationAndOneTransition:304`, `storageFailureRollsBackAllAcceptanceWritesAndRetrySucceeds:389`, `partialUniqueIndexesBlockRealConcurrentReservationInserts:494`, `eligibilityMutationCommittedWhileAcceptanceWaitsIsRevalidated:516`. D — reálny commit-time offer deadline test ostáva v `AutomaticOrchestrationIntegrationTest.realWorkerAdvancesAfterTimeoutAndDecline:78` / `acceptAcrossDeadline:134`. E — cancel race ostáva na riadku 372 acceptance suite. Ich nový beh je **NOT_RUN**. Nie je preto nový dôkaz concurrent PostgreSQL ACCEPT ani absencie DB deadlockov.

Odporúčaný follow-up po sprístupnení isolated Docker infraštruktúry: najprv acceptance, driver-location a automatic-orchestration suites vrátane nového DB testu, potom štandardné `.\mvnw.cmd --batch-mode --no-transfer-progress verify`. Tým sa majú overiť aj rollback, súbehy, CASH/CARD syntetický lifecycle, pricing a Flyway. Historické výsledky tieto gates nenahrádzajú.

## Inventár, dokumentačný dopad a riziká

Úmyselne upravené existujúce zdroje:

1. `backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java` — 1 kontrola + 1 why komentár.
2. `backend/src/test/java/eu/taxido/backend/DispatchAcceptanceIntegrationTest.java` — 1 parametrizovaný reálny DB lock-wait test, 3 prípady.

Nové neignorované súbory:

3. `backend/src/test/java/eu/taxido/backend/dispatch/application/DispatchAcceptTimingTest.java` — 9 deterministických JVM prípadov.
4. `docs/architecture/dispatch-gps-fix-01.md` — tento výslovne vyžiadaný report.

Lokálne ignorované task artefakty v `backend/target/dispatch-gps-fix-01/`: `baseline-files.json`, `baseline-status.txt`, `DispatchService.before.java`, `DispatchAcceptanceIntegrationTest.before.java`, `docker-preflight.log`, `before.log`, `before.xml`, `after.log`, `after.xml`, `diff-check.log`. Maven tiež regeneroval štandardné compiled classes/resources a reporty ôsmich spustených suites; nejde o ďalšie source zmeny. Staré investigation adresáre a predchádzajúci report sa neupravovali.

**Documentation impact:** tento nový EVIDENCE report zachytáva opravu a obmedzené overenie; kontrakty ani produktové rozhodnutia sa nemenia. Predchádzajúci report zostáva dôkazom svojho pôvodného baseline. FEATURE_MATRIX/STATUS neboli prepísané na integračné PASS.

Zostáva chýbajúca nová DB/multi-JVM a plná verify evidencia. Oprava pridáva jedno neblokujúce čítanie Location na nový úspešne pokračujúci ACCEPT; replay ho nevyvoláva. Freshness až do commit-u sa negarantuje. B-01 recovery politika a TC-01 crash/restart rozšírenia sú mimo scope a neimplementovali sa. Ďalší nezávislý defect sa v tejto úlohe nepotvrdil.

Žiadny commit, push, deploy, reset/clean/stash/checkout, zmena stagingu, migrácie, pricing ani persistent DB/volume operácia sa nevykonali. `taxido_demo_local`, `taxido-persistent-demo-data`, `TAXIDO_API_37`, Android/Web WIP, existujúce Google/GPS integrácie a ScandiTrack resources zostali nedotknuté. Žiadne live platené provider volania, emulátory alebo screenshoty.
