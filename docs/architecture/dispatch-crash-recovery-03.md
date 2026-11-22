# TAXIDO — DISPATCH-CRASH-RECOVERY-03

| Pole | Hodnota |
|---|---|
| type | EVIDENCE |
| status | HISTORICAL |
| owner | Backend/DB maintainer |
| scope | TC-01: hard-JVM crash po commitnutom ACCEPT/COMPLETE, recovery a idempotencia |
| sources | [Pôvodný review](postgis-correctness-review-02.md), [GPS oprava](dispatch-gps-fix-01.md), [DB overenie](dispatch-gps-db-verify-02.md), [ADR-003](adr-003-postgis-automatic-dispatch.md), [nové testy](../../backend/src/test/java/eu/taxido/backend/DispatchCrashRecoveryIntegrationTest.java) |
| checked_at | 2026-11-08 |
| checked_ref | c2c4ccda76cf21177135a0f0d7379deb33a449d5 + pôvodný dirty WIP + test-only zmeny TC-01, identita nižšie |

Historický dôkaz uvedeného checkpointu a jeho pôvodnej revízie; nejde o aktuálny Git stav ani nový testovací beh. Aktuálnu konsolidáciu a gates vlastní [STATUS](../STATUS.md#cleanup-15).

**CRASH_RECOVERY_VERIFIED.** TC-01 je uzavretý pre hard-process crash aplikačného JVM po commitnutom ACCEPT a COMPLETE. Finálny cielený gate: 183 PASS; full Maven verify: 1 895 PASS, 0 failures/errors, 1 existujúci opt-in skipped benchmark. Nejde o produkčnú release pripravenosť.

## Baseline a testovaný stav

Vetva `dev`, skutočný checkout HEAD `c2c4ccda76cf21177135a0f0d7379deb33a449d5` s necommitnutým WIP. PR head/base N/A, bez PR merge checkoutu. Vstupný Git stav: 129 modifikovaných, 16 odstránených a 39 untracked položiek; staging prázdny. Zachované root AGENTS, Ponytail/Karpathy, governance a Git workflow; v dotknutom backend/docs strome nie je ďalší AGENTS.

Lokálna evidencia je pod `backend/target/dispatch-crash-recovery-03/`. `baseline.json` a `status-before.txt` identifikujú pôvodný strom vrátane untracked a MISSING pre pôvodné deletions. `tested-source.json` identifikuje 3 298 položiek po finálnych testových úpravách a pred full verify; SHA-256 manifestu je **28EA38AE2C0C8F91E9943D3035BD89B63ABFD69267766C0A5B3B90D0DD4DF46D**. Report vznikol až po tomto manifeste; nie je produkčným testovacím vstupom. Žiadna produkčná trieda ani migrácia sa nemenila.

## Infraštruktúra a vlastníctvo procesov

Docker preflight: klient aj engine **29.9.2**, server OS linux. Použitý existujúci pinned PostgisTestContainer (PostgreSQL 17/PostGIS 3.6), náhodné credentials, vlastný bootstrap a dynamické mapped porty; žiadny reuse alebo bind chráneného demo volume. `Ad03TestEnvironment`/`FullRideTestEnvironment` vlastnia PostGIS, Mailpit a syntetické Routes/Matrix fixtures; ich JDBC URL pochádzajú z práve vytvoreného kontajnera. Runtime child aplikácie používa `taxido_app`, nezávislý testovací observer SQL používa migration owner iba na čítanie assertions. Pôvodné kontajnery/networks/volumes sa netargetujú podľa názvu.

Použitý existujúci `Ad03Peer`: ProcessBuilder spustí konkrétny child JVM, ktorý vytvorí nový Spring kontext a zapíše readiness port do vlastného náhodného súboru. `original.crash()` volá **Process.destroyForcibly()** výhradne na tomto uchovanom Process objekte a `waitFor(10s)` potvrdí ukončenie. Nejde o socket-loss simuláciu, gracefully closed Spring kontext alebo výber JVM podľa mena. Nový Ad03Peer má nový PID, readiness súbor a Spring kontext, ale tú istú isolated DB konfiguráciu. Cleanup pôvodného peer objektu sa nespolieha na shutdown hook násilne ukončeného JVM.

Rodičovská fixture aplikácia zostáva živá ako infra/setup owner a testovací observer; všetky posudzované ACCEPT/ARRIVE/START/COMPLETE a recovery HTTP požiadavky obsluhuje pôvodný a následne nový **child JVM**. Do nového procesu sa neposiela Booking/reservation/earning snapshot. Dostane iba existujúcu testovú server konfiguráciu a HTTP klient obnoví pôvodné session cookies. Autoritatívne dáta číta produkčný API z DB.

Tri malé zmeny existujúcich test helpers:

- FullRide Client má voliteľnú pevnú peer adresu; pôvodný default naďalej dynamicky sleduje `env.origin`, aj po existujúcom fixture reštarte.
- Ad03Peer odovzdá aktívne profily rodičovského isolated fixture cez testový environment kľúč.
- Ad03PeerProcess použije tieto profily; pôvodný fallback local/test ostáva. DEMO/test fixture tak môže používať existujúcu earnings policy bez produkčných zmien alebo nového frameworku.

## Commit pred pádom a DB assertions

Nový `DispatchCrashRecoveryIntegrationTest` má dva udržiavané @Test prípady. Každý používa vlastnú disposable DB. Setup vytvorí zákazníka, schváleného vodiča/vozidlo a CASH Booking. Trusted AutomaticOfferFixture vytvorí automatic Offer až po child readiness, aby platné HTTP prijatie prebehlo v skutočnom 15-sekundovom okne. Nemení sa TTL ani lock timeout.

**Commit dôkaz:** produkčný HTTP endpoint vráti 200 po návrate transakčnej služby. Ešte pred kill číta nezávislé JDBC spojenie mimo child transakcie Booking, Offer, reservation, audity a ledger. Overí sa `booking_lifecycle_violation(booking)=NULL`, cardinality, receipt stavy a zachytí sa stabilný JSONB snapshot. Tieto dáta sú teda viditeľné z iného spojenia po commit-e; kill sa nevykonáva podľa ľubovoľného sleepu. Po ukončení procesu aj po API retry v novom procese sa celý snapshot porovnáva vrátane pôvodných IDs a timestamps.

### A — committed ACCEPT

- Jeden ACCEPTED Offer a ACCEPTED audit, jeden Booking ASSIGN audit, jediná ACTIVE reservation, bez release/earning/event.
- Vlastný JVM je násilne ukončený až po potvrdenej SQL viditeľnosti; stav po páde sa rovná snapshotu pred pádom.
- Nový PID sprístupní pôvodnému vodičovi `/drivers/me/active-booking`, zákazníkovi detail a ACTIVE list.
- Opakovaný ACCEPT cez pôvodnú session vráti totožný receipt. Spustenie existujúcej orchestrácie v novom JVM nepridá ponuku ani nereaktivuje dispatch; snapshot a počet ponúk ostanú rovnaké.

### B — committed COMPLETE

- Ten istý child vykoná ARRIVE, START a COMPLETE. Pred kill je Booking COMPLETED, pôvodná reservation RELEASED/RIDE_COMPLETED, jeden COMPLETE a release audit, jeden driver_earning a jeden earning_event.
- Nový PID číta Booking detail a HISTORY, vodičov active endpoint je 404 a earnings história má práve jeden matching booking s EARNING_RECORDED.
- COMPLETE retry vráti totožný receipt; snapshot Booking/Offers/reservation/lifecycle a offer auditov/release/earning/event zostáva nezmenený. Orchestrácia nevytvorí ďalšiu ponuku ani nereaktivuje Booking.
- Quote snapshot bol zachytený **pred prvým ACCEPT**, porovnaný pred crash a po restart/retry. Ledger receipt FKs a V18 lifecycle diagnostic sa používajú spolu s počtami a plným snapshotom, nie iba statusom Booking.

DEMO podmienky: profily demo/test, `taxido.identity.web.development-http=false`, payments.demo a earnings.demo explicitne zapnuté, policy `SYNTHETIC_CRASH_V1`, commission rate `0.12345678`. Automatic/search/offer workery sú v nových crash fixtures vypnuté a orchestrácia sa vyvolá explicitne. Platba je po celý čas **UNSETTLED**: interný ledger nie je dôkaz PAID, settlementu, payoutu alebo reálnej platby.

## C — negatívna kontrola pred commitom

Znovu vykonané existujúce real-PostgreSQL HTTP testy:

- `DispatchAcceptanceIntegrationTest.storageFailureRollsBackAllAcceptanceWritesAndRetrySucceeds`: chyba po reserve alebo offer/booking/competitor audit zápise, HTTP 503, SEARCHING, žiadna reservation/ASSIGN/ACCEPTED persistencia; následný retry uspeje.
- `RideCompletionIntegrationTest.anyWriteFailureRollsBackBookingReleaseAndBothAudits` a `releaseReturningNoAffectedRowAlsoRollsBackCompletion`: pôvodný IN_PROGRESS/ACTIVE a snapshot zostávajú, žiadny terminal release audit, následný oprávnený retry uspeje.
- `DriverEarningsIntegrationTest.enabledLedgerFailureRollsBackCompletionReleaseAndSettlement`: ledger failure rollbackne aj COMPLETE/release; neostáva osamotený earning alebo release.

Toto je fault-injection rollback kontrola skutočných DB transakcií, **nie nový hard-JVM crash pred commitom**. Zadanie umožňuje opätovne použiť existujúcu autoritatívnu pre-commit coverage. Nové hard-crash tvrdenie sa vzťahuje výhradne na dve post-commit hranice. Strata HTTP odpovede nie je v nových testoch simulovaná; pôvodné socket-loss tests sa zachovali a vykonávajú osobitne.

## Vývojové zlyhania a opravy testov

Žiadna z nasledujúcich chýb sa nepripisuje produkčnému dispatch/recovery:

1. `new-1`: 2 tests, **1 PASS, 1 failure, 0 errors/skipped**, 01:17 min. COMPLETE už prežil hard crash, ale nový assertion nesprávne očakával terminálny Booking v predvolenom ACTIVE liste. Overený existujúci kontrakt `scope=HISTORY`; test používa správny HISTORY list a navyše kontroluje prázdny ACTIVE list. Žiadny DB assertion sa neodstránil.
2. `new-2`: **2 PASS**, 0 failures/errors/skipped, 01:25 min. `new-3`: **2 PASS**, 0 failures/errors/skipped, 01:22 min; doplnené porovnanie ceny od stavu pred lifecycle.
3. Prvý related gate `targeted`: **183 tests, 176 PASS, 0 failures, 7 errors, 0 skipped**, 04:52 min. Prvý klient helper zachytil defaultný port a existujúci earnings restart potom používal starý port; prvá chyba bola ConnectException v `restartPolicyChangesAndDisabledCompletionPreserveHistoricalSnapshots`, ostatné connection errors boli následné. Opravený výlučne helper tak, aby default zostal dynamický a pevná adresa bola iba explicitná peer voľba. Nešlo o zmenu timeoutu/retry ani oslabenie assertions.

## Finálne cielené overenie

Vo všetkých behoch len procesové Windows/JDK nastavenie; žiadna globálna zmena stroja:

```powershell
$env:JAVA_TOOL_OPTIONS=($env:JAVA_TOOL_OPTIONS+' -Djdk.net.unixdomain.tmpdir=C:/Windows/Temp').Trim()
.\mvnw.cmd --batch-mode --no-transfer-progress '-Dtest=DispatchCrashRecoveryIntegrationTest,AutomaticDispatchMultiJvmIntegrationTest,DispatchAcceptanceIntegrationTest,RideCompletionIntegrationTest,DriverEarningsIntegrationTest' test
```

| Suite | PASS | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| DispatchCrashRecoveryIntegrationTest | 2 | 0 | 0 | 0 |
| AutomaticDispatchMultiJvmIntegrationTest | 4 | 0 | 0 | 0 |
| DispatchAcceptanceIntegrationTest | 76 | 0 | 0 | 0 |
| RideCompletionIntegrationTest | 93 | 0 | 0 | 0 |
| DriverEarningsIntegrationTest | 8 | 0 | 0 | 0 |
| **Spolu** | **183** | **0** | **0** | **0** |

BUILD SUCCESS, exit 0, **04:57 min**. Log `targeted-fixed.log`, zachované XML v `targeted-fixed-reports/`. Finálny helper teda prešiel aj pôvodným earnings restart testom. `CRASH_RECOVERY` marker zaznamenáva odlišný starý/nový PID a úspešné commit/snapshot assertions; nejde o status získaný len zo socket-loss testu. Kritické scenáre boli vykonané opakovane v samostatných isolated fixtures; všetky vývojové failures vyššie zostávajú v evidencii.

## Plný gate a záverečná kontrola

Full `mvnw.cmd --batch-mode --no-transfer-progress verify` bol spustený až po úspešnom finálnom targeted gate, s rovnakým procesovým JAVA_TOOL_OPTIONS. **BUILD SUCCESS, exit 0; 1 896 test cases: 1 895 PASS, 0 failures, 0 errors, 1 skipped. Trvanie 18:30 min; dokončené 2026-11-08 04:54:02 Europe/Bratislava.** Prešiel aj packaging/repackage. Dnešné výsledky nepripočítavajú historické behy: oproti predošlým 1 893 PASS pribudli dva nové crash testy.

Jediný skipped je `GeographicDatabaseBenchmarkTest.compareDiscoveryAndAcceptedGpsWrites`, existujúci opt-in na chýbajúci `TAXIDO_GEO_BENCHMARK`; test nebol novo vypnutý. Žiadny correctness test sa nevylúčil. `verify.log`, XML v `verify-reports/` a `verify-results.json` zachovávajú výsledky. Súhrn JSON počíta iba suites uvedené ako Running v aktuálnom logu, nie staré neprebehnuté XML.

Nové hard-crash scenáre prešli aj vo full gate, teda s finálnymi helpers opakovane v cielenom a plnom behu. Ich PID markery vo full behu: ACCEPT **26016 → 4572**, COMPLETE **35672 → 2852**, v oboch prípadoch `committed_before_kill=true` a `receipts_unchanged=true` až po úspechu všetkých príslušných assertions. Samostatné new-2/new-3 a predchádzajúce targeted vykonania sú ďalšia evidencia; ich vývojové testové chyby sú zachované vyššie. V overených opakovaniach sa neprejavila timing nestabilita. Nový produkčný defect sa nepotvrdil.

Záverečná kontrola porovnala všetkých 3 297 pôvodných položiek: zmenené sú iba tri uvedené test helpers; ostatných 3 294 pôvodných položiek vrátane produkčných zdrojov, migrácií a pôvodných deletions zostalo obsahovo rovnakých. Finálny `tested-source.json` sa zhoduje vo všetkých 3 298 položkách, teda počas full gate sa zdroje nemenili. Nové neignorované súbory sú iba crash test a tento report. `git diff --check`: exit 0; staging prázdny.

Docker before/after snapshoty všetkých pôvodných kontajnerov porovnali ID, name, status, StartedAt, RestartCount a Mounts: **0 rozdielov**. Nezmizol žiadny pôvodný volume ani network. Logy zachytili **129 nových testových container ID**; pri záverečnej kontrole nezostal žiadny z nich. Cleanup vykonali iba vlastné fixture/Testcontainers/Ryuk lifecycle. Existujúce TAXIDO persistent demo, Supabase/ScandiTrack, portfolio a ostatné kontajnery sa nezastavovali, nereštartovali ani neodstraňovali. Protected volume sa k testom nepripájal. Ich interný dátový obsah nebol auditovaný/hashovaný; potvrdená je neprítomnosť zásahu a nezmenené resource metadata.

Bez commit/push/deploy, Git reset/clean/stash/checkout, broad Docker cleanup, zásahu do emulátora TAXIDO_API_37 alebo Android/Web WIP a existujúcich Google integrácií. Produkčná oprava, nová migrácia ani operator feature nevznikli.

## Inventár a dokumentačný dopad

Test-only existujúce zmeny: `backend/src/test/java/eu/taxido/backend/Ad03Peer.java`, `Ad03PeerProcess.java`, `FullRideTestEnvironment.java`. Nový udržiavaný test: `backend/src/test/java/eu/taxido/backend/DispatchCrashRecoveryIntegrationTest.java`. Nový vyžiadaný report: `docs/architecture/dispatch-crash-recovery-03.md`.

Lokálna evidencia v `backend/target/dispatch-crash-recovery-03/`: baseline/status a tested-source manifest, Docker before/after snapshoty, new-1/2/3 log/XML, oba targeted logy a XML, full verify log/XML a výsledkový súhrn, git diff check. Štandardné Maven classes/resources/JAR/surefire a existujúce ignored peer logy sa regenerujú. Vlastné konfigurácie s náhodnými test secrets upratuje existujúci peer lifecycle; do tohto reportu sa nevkladajú.

**Documentation impact:** tento nový výslovne vyžiadaný EVIDENCE dokument. Produkčná architektúra, pricing, schéma, state machine, ADR a operator-resolution politika zostávajú nezmenené. Historické reporty sa neprepisujú.

Zostávajúce hranice: nebol testovaný hard crash PostgreSQL servera, power loss hostiteľa, živý provider, fyzické zariadenie ani release/deployment. Pre-commit negatívna kontrola zostáva existujúca fault-injection DB coverage, nie nový fyzický JVM kill pred commitom. Nové testy nepredstierajú stratu pôvodnej HTTP odpovede: tú pokrývajú samostatné zachované socket-loss testy. Žiadne tvrdenie o PAID/payout alebo zmene B-01 recovery politiky sa z interného DEMO ledgeru nevyvodzuje.
