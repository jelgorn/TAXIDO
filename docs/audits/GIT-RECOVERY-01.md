# GIT-RECOVERY-01 — WIP audit, recovery a commit stratégia

| Pole | Hodnota |
|---|---|
| type | EVIDENCE |
| status | HISTORICAL |
| owner | Maintainer repozitára |
| scope | Recovery pôvodného WIP, statická inventúra a podmienený commit plán; nie release schválenie |
| sources | [Workflow](../development/workflow.md), [STATUS](../STATUS.md#ride-detail-finalization), [matica](../FEATURE_MATRIX.md), [migrácie](../../backend/src/main/resources/db/migration) |
| checked_at | 2026-11-19 |
| checked_ref | c2c4ccda76cf21177135a0f0d7379deb33a449d5 + pôvodných 422 dirty ciest; recovery d7d43cb90505c6bd7bba0b05b347d812dfd68873 |

Historický dôkaz uvedeného checkpointu a jeho pôvodnej revízie; nejde o aktuálny Git stav ani nový testovací beh. Aktuálnu konsolidáciu a gates vlastní [STATUS](../STATUS.md#cleanup-15). Pôvodných 422 WIP ciest, recovery vetva a návrh integračného commitu nižšie opisujú 19. november, nie súčasný `dev`. Lokálne používateľské cesty boli pri publikovaní nahradené `<USER_HOME>`.

## Verdikt

**INTEGRATION_COMMIT_REQUIRED** pre jadro backend + zákaznícky web. Nie SAFE_TO_SPLIT po jednotlivých
funkciách GoPay/dispatch/ride detail. Implementácia sa týmto auditom nemení. Feature commity na `dev`,
push ani deployment sa nevykonali. Recovery commit je výslovne WIP, nie schválený produkt.
Samostatnosť Android/ops je podmienený návrh, nie nový zostavovací/integračný PASS.

## Preflight a inventár

Repozitár `<USER_HOME>/source/repos/TAXIDO1.0`, jediný evidovaný worktree; `dev` na
`c2c4ccda76cf21177135a0f0d7379deb33a449d5`. Index bol prázdny a jeho fyzický obsah sa zachoval. Všetky pôvodné súbory a deletions
sa kontrolujú SHA-256 proti snapshotu pred auditom. Žiadny reset/clean/stash/switch, zmena historickej
migrácie, databázového volume alebo provider aktivácia.

Pôvodný status `--untracked-files=all`: **422 = 251 modified + 19 deleted + 152 untracked**.
Backend 222, web 78, Customer Android 18, Driver Android 38, ops/staging 40, dokumentácia 25,
GPS launcher 1. Kompletná tabuľka nižšie má každú cestu práve raz. Súborové skupiny sú commit kandidáti,
nie počet samostatných funkcií. Analyzované boli nulové hunks diffov, imports, API anotácie, SQL objekty,
zdrojové/testové kontrakty; extrahované fakty a hash každého diffu sú v súkromnom `diff-facts.json`.
Toto nie je tvrdenie o úplnom formálnom bezpečnostnom audite každej vetvy programu.

## Obnoviteľná záloha

Súkromný adresár mimo repozitára, ACL obmedzené na aktuálny Windows SID:
`<USER_HOME>/.codex/backups/TAXIDO1.0/git-recovery-01-20261119-215104`.

- `source.dpapi`: zašifrovaný ZIP cez Windows DPAPI CurrentUser. Obnova vyžaduje pôvodný používateľský
  profil/DPAPI kľúče; nejde o prenositeľnú heslovú zálohu. Zachovať profil aj tento adresár.
- `history.bundle`: pôvodná Git história/refs; `recovery.bundle`: história vrátane finálnej recovery vetvy.
  Oba bundle boli overené `git bundle verify`.
- `baseline.json`, `index-before.bin`, binary tracked/staged patch: presný stav, hashe, deletions a index.
- Obnova z dešifrovaného archívu bola skutočne rozbalená do `restored-private/tree` a overená:
  **3410 zdrojových ciest + 283 súkromných/referenčných súborov**, všetky hashe sedia, deleted cesty absentujú.
  Decrypt/encrypt roundtrip SHA-256 PASS. Obnovená privátna kópia ostáva len v súkromnom ACL adresári.
- Súkromné ignored konfigurácie (21) a referenčné podklady (262) sú v tejto zálohe, nie v Git checkpointe.
  Hodnoty credentials sa nevypisujú do tohto reportu. Build/cache/DB dáta sa necommitujú a živé volumes
  sa nekopírujú ani nemenia. Ostatné ignored výstupy nie sú deklarované ako zdrojový WIP.

Obnova bez zásahu do `dev`: overiť bundle, klonovať `recovery.bundle` do nového prázdneho priečinka,
zvoliť recovery branch tam; pre byte-for-byte pôvodný dirty stav dešifrovať `source.dpapi` cez
`ProtectedData.Unprotect(..., CurrentUser)`, rozbaliť do ďalšieho prázdneho adresára a porovnať
`manifest.json`/`baseline.json`. Aplikovať pôvodné deletions len v novom cieľovom adresári.
Súkromné konfigurácie vrátiť iba lokálne. Nespúšťať live poskytovateľov pri obnove.

### Secrets a generované dáta

Heuristický scan celého zdrojového snapshotu: 0 zhôd pre privátne kľúče/provider token formáty;
69 kandidátov priradení/URL v testoch, syntetických fixtures, bootstrap defaults, názvoch konštánt
alebo wrapper premenných. Triage neposkytuje záruku absencie každého možného tajomstva; pred pushom
má nasledovať nezávislý secrets scan. `.env`/lokálne kľúče sú ignorované a recovery ich nezahrnul.
Examples zostávajú verzionované, hodnoty sa tu nereprodukujú.

Nesledovaný `mobile/driver-android/scripts/__pycache__/run_integration_gate.cpython-312.pyc`
je **vylúčený z checkpointu/plánu**, ale fyzicky zachovaný v pôvodnom strome aj zálohe.
Dve pôvodne modified cesty (`DemoPaymentAdapter.java`, `web/src/app/globals.css`) nemajú po Git
normalizácii EOL obsahový rozdiel proti HEAD; pôvodné bajty sú v zálohe. Preto recovery diff obsahuje
**419 logických zmien**, nie 422. Nejde o stratu troch súborov.

## Recovery checkpoint

- Vetva: `backup/taxido-wip-20261119`
- Commit: `d7d43cb90505c6bd7bba0b05b347d812dfd68873`; parent `c2c4ccda76cf21177135a0f0d7379deb33a449d5`
- Strom: 3390 súborov, diff 419 ciest; iba zdroje, testy, schválené examples a dokumentácia.
- Vytvorený cez `GIT_INDEX_FILE`, `read-tree`, path-explicit `add`, `write-tree`, `commit-tree`,
  `update-ref` s kontrolou starého ref. Hlavný index ani HEAD `dev` sa nemenili.
- Git clean-filter blob porovnanie celého alternatívneho indexu PASS; export/restore a bundle PASS.
  Checkpoint uchováva Git-normalizované EOL; fyzické originály chráni privátna záloha.
- Checkpoint zachytáva pôvodný WIP pred týmto novým reportom. Report zostáva samostatná nová
  necommitnutá cesta; SHA checkpointu preto nie je kruhovo zapisované do vlastného stromu.

## Implementácia, verifikácia a schválenie

| Funkčná skupina | Zdrojové dôkazy a závislosti | Stav a riziká |
|---|---|---|
| PostGIS / automatický dispatch | V32 automatic ponuky/15 s, V33 H3, V34 geography/GiST + retirement H3, V35 automatic-only; DispatchDiscoveryRepository, AutomaticDispatchOrchestrator, DriverLocationService; PostGIS bootstrap | IMPLEMENTED; nový fresh-DB/bootstrap PASS; presný produkčný objem dát/migrácia NOT_RUN. V34 vyžaduje owner-provisioned extension. |
| GoPay / booking lifecycle | AuthorizedIntentAccess.lockOwnerForBooking/require → BookingService.create; PaymentService.bindAuthorized/lifecycle → GoPayOperationRepository; GoPay worker/notification/reconciliation, V36–V40 | IMPLEMENTED, aktivácia gated/OFF; historický full verify, nie nové finančné overenie. Live B a release otvorené. Finančné/idempotency riziko zakazuje izolovať polovicu lifecycle. |
| Ride profile / auto / fotografia | BookingRideData port → CustomerRideData → DispatchRepository.customerSnapshot + DriverCustomerProfile; V41 trigger na capacity reservation | IMPLEMENTED; historické owner/photo/immutable ACL testy. Retencia NEEDS_REVIEW, žiadne mazanie. |
| Adresy | Places label → QuoteService/BookingQuoteSnapshot → booking_stop; source/verification UNVERIFIED; swap prenáša celý bod | IMPLEMENTED pre klientsky opis; GPS/map/manual môžu mať null názov/adresu. Reverse geocoding je návrh, NOT_IMPLEMENTED; bez falošného backfillu. |
| Rating a Customer web | BookingController → completed/owner rating, DB uniqueness/checks; bookingApi.rate → ownedMutation; explicitný submit/GET reconcile; RideParticipants/StarRating | IMPLEMENTED, historické 217 unit + 234 browser PASS; APPROVED iba Moje jazdy/detail pre dev. COMMITTED iba vo WIP recovery vetve; nie v dev. |
| Web mapa/auth/checkout | ExperienceProvider, RouteTools/draft/pending ride, Places, Next proxy/config, payment-intent capability | IMPLEMENTED s existujúcimi flags; neznamená živý checkout alebo univerzálny vizuálny súhlas. Spoločné session/CSRF/consent owners. |
| Customer Android | PaymentIntentRequest/PaymentIntent, AuthApi/MobileHttpApi, PendingBookingStore a BookingCommands; testy PaymentIntentTest/BookingCreate/RideDetailCompatibility | IMPLEMENTED čiastočne pre card intent/recovery a kompatibilitu; nové ride-detail polia UI zatiaľ nemapuje. APK build/device v tomto audite NOT_RUN. |
| Driver Android | Manifest/Application → shift/location/tracking owners; DriverRepository/JSON/offers; debug/release DemoMap a GPS simulator | IMPLEMENTED WIP; nezávislá APK identita a session. Historické device výsledky majú vlastný scope; nová APK/GNSS/live verifikácia NOT_RUN. |
| Ops/staging | preflight*, Run/Test-GoPay*, scenario journals/ingress/OSRM, driver location runner; závisí od backend kontraktov a APK/runtime | Príprava IMPLEMENTED, živé B/finančné operácie NOT_RUN; runner/config nie sú aktivácia. Test fixtures a manuálne súhlasy sa neobchádzajú. |
| Dokumentácia | STATUS/FEATURE_MATRIX/architektúra/ADR/runbooky | Mieša datované dôkazy rôznych checkpointov; zachovať provenance, prepísať len nové overenie. Žiadny globálny produktový PASS. |

## Skutočné závislosti

Šípka znamená „potrebuje“; obojsmerná väzba je aplikačný kontrakt, nie povolenie volať cudzie repository.

```mermaid
graph TD
  A[PostGIS bootstrap owner] --> X[PostGIS extension taxido_geo]
  M34[V34 geography] --> X
  M34 --> M33[V33 H3 historický krok]
  D[DispatchService / orchestrator] --> M32[V32 automatic receipt window]
  D --> M35[V35 automatic-only]
  D --> M34
  D --> B[BookingService lifecycle]
  B --> P[AuthorizedIntentAccess / PaymentService]
  P --> B
  P --> G[V36-V40 durable GoPay]
  R[BookingRideData] --> S[CustomerRideData / reservation snapshot]
  B --> R
  S --> D
  S --> V[V41 profile/vehicle/image snapshot]
  Q[QuoteService labels] --> V
  B --> Q
  W[Customer web detail/rating/payment] --> B
  W --> P
  CA[Customer Android intent/recovery] --> P
  CA --> B
  DA[Driver Android offers/location] --> D
  O[Ops/staging gates] --> G
  O --> D
  O --> DA
```

Konkrétne kontrakty: BookingService používa nové `lockOwnerForBooking`, `cardEnabled`, `lifecycle`;
platby čítajú booking cez BookingPaymentAccess; dispatch accepted reservation vytvára V41 snapshot
v tej istej transakcii. Staré admin recovery súbory sú odstránené spolu s manual-dispatch API, preto
nemožno vziať iba novú DispatchRepository a ponechať starých callers z HEAD. V41 SQL nemá priamu
závislosť na GoPay tabuľkách; spoločný integračný celok vzniká cez aktuálny BookingService a dispatch
kontrakty, nie iba číslom migrácie. Rating má autoritu backend/DB, Android kompatibilita nie je nový rating UI.

Predchádzajúci izolovaný 90-path RIDE-DETAIL kandidát mal preukázané chýbajúce metódy a nezlučiteľný
DispatchOffer. Jeho zlyhanie nie je regresia celého stromu. Nový 300-path backend/web kandidát sa
zostavil na čistom HEAD; netvrdíme samostatnosť jeho jednotlivých feature podmnožín.

## Migrácie V32–V41

Flyway poradie musí zostať 32 → 33 → 34 → 35 → 36 → 37 → 38 → 39 → 40 → 41. Žiadne prečíslovanie,
squash SQL alebo úprava historickej V33 len preto, že V34 odstraňuje H3. Čistá DB bola novým testom
migrovaná s bootstrap ownerom/PostGIS. Upgrade pôvodného perzistentného finančného volume NOT_RUN.

| Verzia | Zmena / kontrakt | Podmienka |
|---|---|---|
| V32 | automatic boolean, unique pending indexes, commit receipt window | existujúce dispatch_offer + nové model/repository |
| V33 | odvodený H3 a guard lokácie | historický medzikrok pred V34 |
| V34 | geography/GiST, zóny, odstránenie H3 | PostGIS v taxido_geo provisionovaný bootstrap ownerom |
| V35 | runtime zákaz nových manual offers/takeover | automatic-only aplikačné callers; historické reads zachovať |
| V36 | card-only guard + durable payment/operation/audit | platobná aj booking aplikácia, runtime ACL |
| V37 | overená auth/receipt finančná väzba | V36 a verified provider observations |
| V38 | generated amount guard | nový payment_intent/GoPay režim |
| V39 | current proof/reconcile request | V36–V38 + reconciliation worker/repository |
| V40 | audit definer search_path | funkcia z V36, pg_temp posledné |
| V41 | place labels, driver PNG/vehicle snapshot, rating integrita | reservation/booking/driver/vehicle + nové porty; bez adresného spätného vymýšľania |

## Konkrétny commit plán — zatiaľ NEREALIZOVAŤ

Presný whitelist je tabuľka nižšie a súkromný `commit-plan-paths.json`.
Použiť celé finálne blobs vrátane uvedených deletions; nevytrhávať hunks z BookingService,
DispatchRepository, QuoteService, security, shared fixtures, ExperienceProvider alebo stylesheetov.
Tieto súbory už obsahujú vzájomne previazané predchádzajúce zmeny. Žiadny samotný 90-path commit.

| Krok | Presná skupina | Význam | Povinné gates pred feature commitom |
|---|---|---|---|
| C1 | 300 ciest s C1 nižšie (backend 222 + web 78; 2 canonical no-op sa pri stagingu nevytvoria) | Integračné jadro: automatic dispatch/PostGIS/card-only durable lifecycle + customer history/detail/rating, bezpečné defaults | Izolované Maven verify bez filtra + runtime ACL/migration/historical data tests; web type/lint/unit/build + celá browser sada; cookie/CSRF/owner/duplicate/lost response kontrakty. Nový compile/fresh DB proof nižšie nenahrádza plný verify pred skutočným feature commitom. |
| C2 | 18 Customer Android ciest | Card intent + pending recovery klient, kompatibilita additive API | testDebugUnitTest + assembleDebug; kontrakty against C1; session/account switch/process death; device gate samostatný. Nie tvrdenie nového ride-detail UI. |
| C3 | 37 Driver Android ciest, bez pyc | Automatic offers a vlastník GPS/shift/map recovery | JVM tests + assembleDebug + debug/release config/manifest checks; backend accept/ARRIVE/START/COMPLETE/replay + location guard; fyzický gate samostatne. |
| C4 | 41 ops/launcher ciest | Izolované runner/preflight nástroje, nie live enablement | Python unit tests + PowerShell parsovanie a existujúce Test-* fixture testy; secret/log redaction/ingress/journal/PAID guard. Žiadne spustenie live Run-* gate. |
| C5 | 25 dokumentačných ciest + tento report | Zosúladenie autorít s otestovanými C1–C4 | Odkazy a metadata, zachovať datované SHA a historické PARTIAL/UNKNOWN. Commit plán nie je release GO. |

C2 a C3 možno poradie zameniť; každý závisí od C1 a svojej vlastnej session/APK identity, nie od
zdrojov druhej APK. C4 integračné runnery potrebujú C1 a príslušné APK gates. C5 ide po uzavretí
výsledkov, aby nezamieňalo dirty dôkazy s novými commit SHA. Dokumentačné bloky patriace výhradne C1
možno zahrnúť už do C1 iba ako celé jednoznačne ohraničené sekcie; tento plán ich nepovažuje za
bezpečne oddelené hunks. Ak sa nedajú oddeliť bez nepravdivých medzi-stavov dokumentácie,
**zlúčiť C1–C5 do jedného väčšieho integračného commitu** po všetkých gates, nie automaticky stage-all.
Navrhovaný názov jadra: `feat(platform): integrate card lifecycle, automatic dispatch and customer ride details`.

## Skutočne vykonané overenia

- Nové: preflight branch/HEAD/worktree/index; bundle verify; DPAPI roundtrip; reálne rozbalenie,
  kontrola všetkých manifest hashov/deletions; secret heuristic triage bez vypisovania hodnôt.
- Nové: alternatívny index, commit export, úplná Git-normalizovaná blob kontrola a finálny bundle.
- Nové: exportovaný checkpoint `mvnw -Dtest=BootstrapIntegrationTest,ModuleBoundaryTest test`:
  **37 tests, 0 failures, 0 errors, 0 skipped, BUILD SUCCESS (32.399 s)**. Fresh Testcontainers
  PostGIS DB/migrácie po V41; pôvodné finančné volume sa nepoužilo. Finálny export sa líši iba
  vylúčením pyc; produkčné/testové zdroje boli rovnaké. Toto nie je plný Maven verify.
- Nové: čistý HEAD + presne C1 whitelist, `mvnw compile`: PASS. Tým sú preukázané prepojené
  produkčné Java kontrakty jadra; nie každý samostatný feature a nie Android zostaviteľnosť.
- Web C1 build: pozri finálny výsledok v dodatku; prvý pokus cez junction na node_modules
  skončil infra chybou Turbopack resolvera (balík mimo filesystem root), nie chybou produktu.
- Historické, v tomto audite NEOPAKOVANÉ: úplný backend verify 2000/0/0/1; web 217 unit,
  234 browser, type/lint/build PASS z RIDE-DETAIL finalizácie. Majú source identity v STATUS;
  jeden backend skip je existujúci opt-in benchmark. Nepredstavujú nové overenie Android/ops/live.

## Známe riziká a otvorené stavy

Žiadny nový live GoPay/Google, fyzický Android, finančná mutácia, deployment alebo release PASS.
Retention historických PNG a reverse provider zostávajú otvorené. Pôvodný 394/390 incident má
UNKNOWN príčinu/NOT_REPRODUCED; súčasné šírkové testy boli historicky PASS. Jediný nový súhlas
je už udelený dev vzhľad Moje jazdy/detail, nie celý produkt. Recovery branch COMMITTED neznamená
COMMITTED na dev. Pred pushom je potrebná samostatná secrets kontrola a úplné integračné gates.

Dokumentačný dopad: iba používateľom výslovne požadovaný audit; produktové autority/architektúra
sa týmto nemenia. Tento report nevydáva nové schválenie aktivácie.

## Kompletný inventár pôvodných 422 ciest

M/D/? sú pôvodné statusy; +/− vychádza z Git numstat; new je celý nový súbor, nie nulový diff.
EXCLUDE je zálohovaný generovaný pyc, ktorý sa nemá commitovať. Tabuľka určuje presný whitelist
C1–C5. Stav každej cesty zostal zachovaný; nový report do pôvodného počtu nepatrí.

| Status | Cesta | Plán | +/− |
|---|---|---|---|
| M | `backend/.env.example` | C1 | 23 / 0 |
| M | `backend/README.md` | C1 | 79 / 2 |
| M | `backend/compose.demo.yaml` | C1 | 4 / 2 |
| M | `backend/compose.yaml` | C1 | 4 / 2 |
| M | `backend/demo/Local-DemoDatabase.ps1` | C1 | 10 / 4 |
| M | `backend/demo/Read-GoogleDemoConfig.ps1` | C1 | 1 / 1 |
| M | `backend/demo/Run-LocalDemo.ps1` | C1 | 6 / 3 |
| M | `backend/pom.xml` | C1 | 7 / 1 |
| M | `backend/src/main/java/eu/taxido/backend/bookings/api/BookingController.java` | C1 | 11 / 0 |
| D | `backend/src/main/java/eu/taxido/backend/bookings/application/AbortDecision.java` | C1 | 0 / 10 |
| D | `backend/src/main/java/eu/taxido/backend/bookings/application/AbortReason.java` | C1 | 0 / 6 |
| M | `backend/src/main/java/eu/taxido/backend/bookings/application/BookingListItem.java` | C1 | 4 / 1 |
| M | `backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java` | C1 | 41 / 61 |
| M | `backend/src/main/java/eu/taxido/backend/bookings/application/BookingView.java` | C1 | 14 / 2 |
| M | `backend/src/main/java/eu/taxido/backend/bookings/repository/BookingRepository.java` | C1 | 17 / 23 |
| M | `backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java` | C1 | 12 / 2 |
| D | `backend/src/main/java/eu/taxido/backend/dispatch/api/AdminBookingController.java` | C1 | 0 / 32 |
| D | `backend/src/main/java/eu/taxido/backend/dispatch/api/AdminDispatchController.java` | C1 | 0 / 25 |
| D | `backend/src/main/java/eu/taxido/backend/dispatch/api/AdminOfferController.java` | C1 | 0 / 26 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/api/DispatchExceptionHandler.java` | C1 | 1 / 1 |
| D | `backend/src/main/java/eu/taxido/backend/dispatch/application/AbortView.java` | C1 | 0 / 6 |
| D | `backend/src/main/java/eu/taxido/backend/dispatch/application/AdminDispatchReads.java` | C1 | 0 / 59 |
| D | `backend/src/main/java/eu/taxido/backend/dispatch/application/AdminOfferReceipt.java` | C1 | 0 / 8 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchCoordination.java` | C1 | 1 / 1 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchEvaluation.java` | C1 | 3 / 2 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchSettings.java` | C1 | 1 / 1 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticOrchestrationSettings.java` | C1 | 3 / 3 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchPolicy.java` | C1 | 3 / 7 |
| D | `backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchReadQuery.java` | C1 | 0 / 40 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java` | C1 | 74 / 160 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/application/GeographicDriverDiscovery.java` | C1 | 17 / 7 |
| D | `backend/src/main/java/eu/taxido/backend/dispatch/application/MatchableDriverLocations.java` | C1 | 0 / 43 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/application/OfferView.java` | C1 | 1 / 1 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/application/PublicDriverAvailability.java` | C1 | 4 / 2 |
| D | `backend/src/main/java/eu/taxido/backend/dispatch/application/RecoveryBookingView.java` | C1 | 0 / 7 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/domain/DispatchOffer.java` | C1 | 1 / 1 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/AutomaticDispatchConfiguration.java` | C1 | 4 / 2 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/AutomaticDispatchWorker.java` | C1 | 4 / 4 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/EtaProviderGuard.java` | C1 | 1 / 1 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/repository/AutomaticDispatchRepository.java` | C1 | 15 / 18 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/repository/DispatchDiscoveryRepository.java` | C1 | 42 / 29 |
| M | `backend/src/main/java/eu/taxido/backend/dispatch/repository/DispatchRepository.java` | C1 | 19 / 23 |
| M | `backend/src/main/java/eu/taxido/backend/drivers/api/DriverAdministrationController.java` | C1 | 4 / 3 |
| M | `backend/src/main/java/eu/taxido/backend/drivers/api/DriverExceptionHandler.java` | C1 | 1 / 1 |
| D | `backend/src/main/java/eu/taxido/backend/drivers/application/DispatchCandidateSnapshot.java` | C1 | 0 / 6 |
| M | `backend/src/main/java/eu/taxido/backend/drivers/application/DriverLocationDiscovery.java` | C1 | 1 / 0 |
| M | `backend/src/main/java/eu/taxido/backend/drivers/application/DriverLocationService.java` | C1 | 7 / 0 |
| M | `backend/src/main/java/eu/taxido/backend/drivers/application/DriverService.java` | C1 | 0 / 13 |
| M | `backend/src/main/java/eu/taxido/backend/drivers/repository/DriverLocationRepository.java` | C1 | 1 / 0 |
| M | `backend/src/main/java/eu/taxido/backend/earnings/application/DemoCommissionPolicy.java` | C1 | 4 / 4 |
| M | `backend/src/main/java/eu/taxido/backend/identity/application/IdentityAccountAccess.java` | C1 | 7 / 0 |
| M | `backend/src/main/java/eu/taxido/backend/payments/api/PaymentController.java` | C1 | 10 / 9 |
| M | `backend/src/main/java/eu/taxido/backend/payments/api/PaymentExceptionHandler.java` | C1 | 1 / 1 |
| M | `backend/src/main/java/eu/taxido/backend/payments/api/PaymentIntentRetentionController.java` | C1 | 1 / 1 |
| M | `backend/src/main/java/eu/taxido/backend/payments/application/AuthorizedIntentAccess.java` | C1 | 11 / 8 |
| D | `backend/src/main/java/eu/taxido/backend/payments/application/DemoPaymentAdapter.java` | C1 | 0 / 10 |
| D | `backend/src/main/java/eu/taxido/backend/payments/application/DemoPaymentPolicy.java` | C1 | 0 / 21 |
| M | `backend/src/main/java/eu/taxido/backend/payments/application/PaymentIntentService.java` | C1 | 73 / 90 |
| M | `backend/src/main/java/eu/taxido/backend/payments/application/PaymentIntentView.java` | C1 | 1 / 1 |
| M | `backend/src/main/java/eu/taxido/backend/payments/application/PaymentService.java` | C1 | 42 / 69 |
| M | `backend/src/main/java/eu/taxido/backend/payments/application/PaymentView.java` | C1 | 1 / 1 |
| D | `backend/src/main/java/eu/taxido/backend/payments/application/ServerDemoPaymentAdapter.java` | C1 | 0 / 17 |
| M | `backend/src/main/java/eu/taxido/backend/payments/repository/PaymentIntentRepository.java` | C1 | 19 / 9 |
| M | `backend/src/main/java/eu/taxido/backend/payments/repository/PaymentRepository.java` | C1 | 20 / 13 |
| M | `backend/src/main/java/eu/taxido/backend/pricing/api/QuoteController.java` | C1 | 4 / 2 |
| M | `backend/src/main/java/eu/taxido/backend/pricing/application/BookingQuoteSnapshot.java` | C1 | 3 / 1 |
| M | `backend/src/main/java/eu/taxido/backend/pricing/application/QuoteService.java` | C1 | 17 / 5 |
| M | `backend/src/main/java/eu/taxido/backend/pricing/repository/PricingRepository.java` | C1 | 7 / 0 |
| M | `backend/src/main/java/eu/taxido/backend/vehicles/api/VehicleAdministrationController.java` | C1 | 5 / 2 |
| M | `backend/src/main/java/eu/taxido/backend/vehicles/application/VehicleService.java` | C1 | 13 / 1 |
| M | `backend/src/main/java/eu/taxido/backend/vehicles/application/VehicleView.java` | C1 | 2 / 1 |
| M | `backend/src/main/java/eu/taxido/backend/vehicles/domain/Vehicle.java` | C1 | 3 / 0 |
| M | `backend/src/main/resources/application.yaml` | C1 | 35 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/Ad03Peer.java` | C1 | 4 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/Ad03PeerProcess.java` | C1 | 4 / 3 |
| M | `backend/src/test/java/eu/taxido/backend/Ad03TestEnvironment.java` | C1 | 11 / 3 |
| M | `backend/src/test/java/eu/taxido/backend/AdminDispatchOfferIntegrationTest.java` | C1 | 18 / 443 |
| D | `backend/src/test/java/eu/taxido/backend/AdminDispatchReadIntegrationTest.java` | C1 | 0 / 339 |
| M | `backend/src/test/java/eu/taxido/backend/AndroidActiveRideDeviceFixture.java` | C1 | 5 / 5 |
| M | `backend/src/test/java/eu/taxido/backend/AndroidCrossAppFixture.java` | C1 | 0 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/AndroidCustomerTrackingFixture.java` | C1 | 1 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/AndroidDriverDeviceFixture.java` | C1 | 89 / 20 |
| M | `backend/src/test/java/eu/taxido/backend/AndroidEarningsDeviceFixture.java` | C1 | 2 / 3 |
| M | `backend/src/test/java/eu/taxido/backend/AndroidRideTrackingFixture.java` | C1 | 2 / 2 |
| M | `backend/src/test/java/eu/taxido/backend/AndroidShiftDeviceFixture.java` | C1 | 1 / 2 |
| M | `backend/src/test/java/eu/taxido/backend/AutomaticDispatchAd02IntegrationTest.java` | C1 | 59 / 11 |
| M | `backend/src/test/java/eu/taxido/backend/AutomaticDispatchBrowserFixture.java` | C1 | 1 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/AutomaticDispatchConfigurationTest.java` | C1 | 7 / 0 |
| M | `backend/src/test/java/eu/taxido/backend/AutomaticDispatchEvidenceFixture.java` | C1 | 1 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/AutomaticDispatchLoadBenchmark.java` | C1 | 10 / 6 |
| M | `backend/src/test/java/eu/taxido/backend/AutomaticDispatchMultiJvmIntegrationTest.java` | C1 | 1 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/AutomaticOrchestrationConfigurationTest.java` | C1 | 3 / 2 |
| M | `backend/src/test/java/eu/taxido/backend/AutomaticOrchestrationIntegrationTest.java` | C1 | 138 / 42 |
| M | `backend/src/test/java/eu/taxido/backend/BackendDemoIntegrationTest.java` | C1 | 20 / 20 |
| M | `backend/src/test/java/eu/taxido/backend/BookingCreationIntegrationTest.java` | C1 | 112 / 112 |
| M | `backend/src/test/java/eu/taxido/backend/BookingFulfillmentIntegrationTest.java` | C1 | 160 / 12 |
| M | `backend/src/test/java/eu/taxido/backend/BookingLifecycleBrowserFixture.java` | C1 | 9 / 11 |
| M | `backend/src/test/java/eu/taxido/backend/BookingListIntegrationTest.java` | C1 | 16 / 14 |
| M | `backend/src/test/java/eu/taxido/backend/BookingReceiptIntegrityIntegrationTest.java` | C1 | 27 / 12 |
| M | `backend/src/test/java/eu/taxido/backend/BookingStateIntegrationTest.java` | C1 | 10 / 7 |
| M | `backend/src/test/java/eu/taxido/backend/BootstrapIntegrationTest.java` | C1 | 3 / 3 |
| M | `backend/src/test/java/eu/taxido/backend/CustomerDispatchDriverHttpLifecycleIntegrationTest.java` | C1 | 32 / 21 |
| M | `backend/src/test/java/eu/taxido/backend/CustomerIntegrationTest.java` | C1 | 3 / 3 |
| M | `backend/src/test/java/eu/taxido/backend/D1DispatchIntegrationTest.java` | C1 | 2 / 2 |
| M | `backend/src/test/java/eu/taxido/backend/D1IntegratedDeviceFixture.java` | C1 | 0 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/DemoCommissionPolicyTest.java` | C1 | 14 / 8 |
| M | `backend/src/test/java/eu/taxido/backend/DemoPaymentPolicyTest.java` | C1 | 3 / 2 |
| M | `backend/src/test/java/eu/taxido/backend/DispatchAcceptanceIntegrationTest.java` | C1 | 90 / 40 |
| M | `backend/src/test/java/eu/taxido/backend/DispatchConfigurationTest.java` | C1 | 4 / 5 |
| D | `backend/src/test/java/eu/taxido/backend/DispatchConsoleBrowserFixture.java` | C1 | 0 / 109 |
| M | `backend/src/test/java/eu/taxido/backend/DispatchOffersIntegrationTest.java` | C1 | 46 / 25 |
| D | `backend/src/test/java/eu/taxido/backend/DispatchReadQueryTest.java` | C1 | 0 / 34 |
| M | `backend/src/test/java/eu/taxido/backend/DriverActiveRideBrowserFixture.java` | C1 | 2 / 2 |
| M | `backend/src/test/java/eu/taxido/backend/DriverArrivalIntegrationTest.java` | C1 | 15 / 8 |
| M | `backend/src/test/java/eu/taxido/backend/DriverEarningsIntegrationTest.java` | C1 | 85 / 128 |
| M | `backend/src/test/java/eu/taxido/backend/DriverLocationIntegrationTest.java` | C1 | 25 / 17 |
| M | `backend/src/test/java/eu/taxido/backend/DriverOnboardingIntegrationTest.java` | C1 | 3 / 3 |
| M | `backend/src/test/java/eu/taxido/backend/DriverWebBrowserFixture.java` | C1 | 2 / 2 |
| M | `backend/src/test/java/eu/taxido/backend/DriversVehiclesIntegrationTest.java` | C1 | 3 / 3 |
| M | `backend/src/test/java/eu/taxido/backend/FleetIntegrationTest.java` | C1 | 3 / 3 |
| M | `backend/src/test/java/eu/taxido/backend/FullRideTestEnvironment.java` | C1 | 34 / 4 |
| M | `backend/src/test/java/eu/taxido/backend/GeographicDriverDiscoveryIntegrationTest.java` | C1 | 12 / 10 |
| M | `backend/src/test/java/eu/taxido/backend/GoogleOidcIntegrationTest.java` | C1 | 2 / 2 |
| M | `backend/src/test/java/eu/taxido/backend/GoogleRoutesBrowserFixture.java` | C1 | 1 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/GoogleRoutesQuoteIntegrationTest.java` | C1 | 1 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/HistoricalClosureIntegrityIntegrationTest.java` | C1 | 23 / 10 |
| M | `backend/src/test/java/eu/taxido/backend/IdentityIntegrationTest.java` | C1 | 3 / 3 |
| M | `backend/src/test/java/eu/taxido/backend/Md01Peer.java` | C1 | 3 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/Md01PeerProcess.java` | C1 | 2 / 2 |
| M | `backend/src/test/java/eu/taxido/backend/MobilePushIntegrationTest.java` | C1 | 1 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/NextAuthBrowserFixture.java` | C1 | 8 / 18 |
| M | `backend/src/test/java/eu/taxido/backend/PasswordResetIntegrationTest.java` | C1 | 3 / 3 |
| M | `backend/src/test/java/eu/taxido/backend/PersistentLocalDemo.java` | C1 | 6 / 5 |
| M | `backend/src/test/java/eu/taxido/backend/PersistentLocalDemoProvisioningTest.java` | C1 | 1 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/PricingIntegrationTest.java` | C1 | 6 / 4 |
| M | `backend/src/test/java/eu/taxido/backend/PublicDriverAvailabilityTest.java` | C1 | 4 / 4 |
| M | `backend/src/test/java/eu/taxido/backend/RefreshSessionIntegrationTest.java` | C1 | 3 / 3 |
| M | `backend/src/test/java/eu/taxido/backend/RideCompletionIntegrationTest.java` | C1 | 97 / 54 |
| M | `backend/src/test/java/eu/taxido/backend/RideLocationIntegrationTest.java` | C1 | 17 / 12 |
| D | `backend/src/test/java/eu/taxido/backend/RideRecoveryIntegrationTest.java` | C1 | 0 / 509 |
| M | `backend/src/test/java/eu/taxido/backend/RideStartIntegrationTest.java` | C1 | 28 / 15 |
| M | `backend/src/test/java/eu/taxido/backend/RideTrackingLiveIntegrationTest.java` | C1 | 2 / 2 |
| M | `backend/src/test/java/eu/taxido/backend/RoutingQuoteIntegrationTest.java` | C1 | 1 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/RuntimeLeastPrivilegeIntegrationTest.java` | C1 | 5 / 4 |
| M | `backend/src/test/java/eu/taxido/backend/StagingConfigurationContractTest.java` | C1 | 1 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/WebAuthenticationIntegrationTest.java` | C1 | 1 / 1 |
| M | `backend/src/test/java/eu/taxido/backend/dispatch/application/AutomaticDispatchRankingTest.java` | C1 | 2 / 2 |
| M | `backend/src/test/java/eu/taxido/backend/dispatch/application/AutomaticSystemOfferTest.java` | C1 | 9 / 4 |
| M | `docs/FEATURE_MATRIX.md` | C5 | 109 / 23 |
| M | `docs/README.md` | C5 | 10 / 6 |
| M | `docs/STATUS.md` | C5 | 1489 / 5 |
| M | `docs/architecture/backend.md` | C5 | 153 / 32 |
| M | `docs/architecture/customer-android.md` | C5 | 15 / 1 |
| M | `docs/architecture/data-model.md` | C5 | 75 / 2 |
| M | `docs/architecture/overview.md` | C5 | 9 / 12 |
| M | `docs/architecture/web-demo-payment-system.md` | C5 | 2 / 0 |
| M | `docs/architecture/web-payment-intent-lifecycle.md` | C5 | 285 / 0 |
| M | `docs/architecture/web.md` | C5 | 175 / 5 |
| M | `docs/demo/README.md` | C5 | 160 / 41 |
| M | `docs/migration/booking-state-machine.md` | C5 | 10 / 4 |
| M | `docs/product/admin-dispatch-offer-command.md` | C5 | 2 / 0 |
| M | `docs/product/admin-dispatch-read-model.md` | C5 | 2 / 0 |
| M | `docs/product/android-driver-availability-operations.md` | C5 | 44 / 0 |
| M | `docs/product/automatic-dispatch-orchestration.md` | C5 | 35 / 10 |
| M | `mobile/customer-android/app/build.gradle.kts` | C2 | 1 / 0 |
| M | `mobile/customer-android/app/gradle.lockfile` | C2 | 1 / 0 |
| M | `mobile/customer-android/app/src/androidTest/java/eu/taxido/customer/BookingConfirmationDeviceTest.kt` | C2 | 7 / 5 |
| M | `mobile/customer-android/app/src/main/java/eu/taxido/customer/core/auth/AuthRepository.kt` | C2 | 3 / 0 |
| M | `mobile/customer-android/app/src/main/java/eu/taxido/customer/core/network/AuthApi.kt` | C2 | 1 / 0 |
| M | `mobile/customer-android/app/src/main/java/eu/taxido/customer/core/network/MobileHttpApi.kt` | C2 | 16 / 0 |
| M | `mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/Booking.kt` | C2 | 6 / 6 |
| M | `mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingCommands.kt` | C2 | 48 / 6 |
| M | `mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingScreen.kt` | C2 | 45 / 7 |
| M | `mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingViewModel.kt` | C2 | 4 / 4 |
| M | `mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/PendingBookingStore.kt` | C2 | 16 / 7 |
| M | `mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideScreen.kt` | C2 | 3 / 3 |
| M | `mobile/customer-android/app/src/test/java/eu/taxido/customer/BookingCreateTest.kt` | C2 | 54 / 24 |
| M | `mobile/customer-android/gradle/libs.versions.toml` | C2 | 1 / 0 |
| M | `mobile/driver-android/README.md` | C3 | 89 / 0 |
| M | `mobile/driver-android/app/build.gradle.kts` | C3 | 12 / 2 |
| M | `mobile/driver-android/app/src/androidTest/java/eu/taxido/mobile/DriverShellUiDeviceTest.kt` | C3 | 6 / 0 |
| M | `mobile/driver-android/app/src/androidTest/java/eu/taxido/mobile/LiveDriverDeviceTest.kt` | C3 | 44 / 1 |
| M | `mobile/driver-android/app/src/main/AndroidManifest.xml` | C3 | 1 / 1 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/app/TaxidoApplication.kt` | C3 | 4 / 1 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/auth/AuthRepository.kt` | C3 | 4 / 1 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/AndroidLocationSource.kt` | C3 | 13 / 2 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/DriverLocation.kt` | C3 | 48 / 9 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/DriverShift.kt` | C3 | 22 / 6 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/RideTracking.kt` | C3 | 5 / 2 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverJson.kt` | C3 | 7 / 5 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverNavigation.kt` | C3 | 3 / 2 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverOfferList.kt` | C3 | 5 / 3 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverRepository.kt` | C3 | 24 / 3 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverScreen.kt` | C3 | 1 / 1 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverUiMapper.kt` | C3 | 10 / 6 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverUiState.kt` | C3 | 2 / 1 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverViewModel.kt` | C3 | 5 / 5 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverWorkspace.kt` | C3 | 61 / 15 |
| M | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/offers/OfferModels.kt` | C3 | 10 / 1 |
| M | `mobile/driver-android/app/src/test/java/eu/taxido/mobile/AuthRepositoryTest.kt` | C3 | 19 / 3 |
| M | `mobile/driver-android/app/src/test/java/eu/taxido/mobile/DriverFixtures.kt` | C3 | 9 / 2 |
| M | `mobile/driver-android/app/src/test/java/eu/taxido/mobile/DriverLocationTest.kt` | C3 | 35 / 0 |
| M | `mobile/driver-android/app/src/test/java/eu/taxido/mobile/DriverOffersPresentationTest.kt` | C3 | 15 / 0 |
| M | `mobile/driver-android/app/src/test/java/eu/taxido/mobile/DriverPresentationTest.kt` | C3 | 7 / 7 |
| M | `mobile/driver-android/app/src/test/java/eu/taxido/mobile/DriverShiftTest.kt` | C3 | 61 / 10 |
| M | `mobile/driver-android/scripts/run_integration_gate.py` | C3 | 84 / 11 |
| M | `mobile/driver-android/scripts/test_integration_gate.py` | C3 | 19 / 1 |
| M | `ops/staging/Run-NextHttpsGate.ps1` | C4 | 90 / 14 |
| M | `ops/staging/backend.env.example` | C4 | 21 / 2 |
| M | `ops/staging/preflight.py` | C4 | 23 / 2 |
| M | `ops/staging/test_preflight.py` | C4 | 16 / 0 |
| M | `web/README.md` | C1 | 68 / 7 |
| M | `web/next-env.d.ts` | C1 | 1 / 0 |
| M | `web/next.config.ts` | C1 | 2 / 0 |
| M | `web/package-lock.json` | C1 | 48 / 48 |
| M | `web/package.json` | C1 | 2 / 2 |
| M | `web/src/app/globals.css` | C1 | ? / ? |
| M | `web/src/app/layout.tsx` | C1 | 2 / 1 |
| M | `web/src/components/design/AuthPanel.tsx` | C1 | 1 / 1 |
| M | `web/src/components/design/Checkout.tsx` | C1 | 33 / 92 |
| M | `web/src/components/design/CookieNotice.tsx` | C1 | 3 / 3 |
| M | `web/src/components/design/RidePicker.tsx` | C1 | 26 / 24 |
| M | `web/src/components/design/RouteControls.tsx` | C1 | 6 / 4 |
| M | `web/src/components/design/TaxidoLanding.tsx` | C1 | 15 / 18 |
| M | `web/src/components/layout/PageHeading.tsx` | C1 | 3 / 1 |
| M | `web/src/components/layout/SiteHeader.tsx` | C1 | 13 / 1 |
| M | `web/src/components/layout/TaxidoFrame.tsx` | C1 | 4 / 4 |
| M | `web/src/features/booking/BookingDetailScreen.tsx` | C1 | 47 / 20 |
| M | `web/src/features/booking/BookingResult.tsx` | C1 | 30 / 11 |
| M | `web/src/features/booking/CustomerBookingScreen.tsx` | C1 | 17 / 17 |
| M | `web/src/features/booking/DriverTrackingMap.tsx` | C1 | 1 / 1 |
| M | `web/src/features/booking/PaymentSummary.tsx` | C1 | 17 / 6 |
| M | `web/src/features/booking/booking-detail.ts` | C1 | 23 / 6 |
| M | `web/src/features/booking/create-booking.ts` | C1 | 20 / 17 |
| M | `web/src/features/booking/customer-booking-list.ts` | C1 | 6 / 6 |
| M | `web/src/features/experience/ExperienceProvider.tsx` | C1 | 15 / 5 |
| M | `web/src/features/route/GoogleRouteMap.tsx` | C1 | 57 / 25 |
| M | `web/src/features/route/PlaceSearch.tsx` | C1 | 4 / 4 |
| M | `web/src/features/route/RouteTools.tsx` | C1 | 1 / 1 |
| M | `web/src/features/route/draft.ts` | C1 | 8 / 5 |
| M | `web/src/features/route/pending-ride.ts` | C1 | 1 / 1 |
| M | `web/src/features/route/places.ts` | C1 | 2 / 2 |
| M | `web/src/features/screens/ConfirmScreen.tsx` | C1 | 1 / 1 |
| M | `web/src/features/screens/HelpScreen.tsx` | C1 | 6 / 6 |
| M | `web/src/features/screens/LegalScreen.tsx` | C1 | 2 / 2 |
| M | `web/src/features/screens/RideScreen.tsx` | C1 | 4 / 4 |
| M | `web/src/lib/api/bookings.ts` | C1 | 22 / 7 |
| M | `web/src/lib/api/contracts.ts` | C1 | 1 / 0 |
| M | `web/src/lib/api/payment-intents.ts` | C1 | 11 / 4 |
| M | `web/src/lib/api/payments.ts` | C1 | 12 / 6 |
| M | `web/src/lib/api/quotes.ts` | C1 | 1 / 1 |
| M | `web/src/lib/api/ride-options.ts` | C1 | 2 / 2 |
| M | `web/tests/backend-contract/booking-create.spec.ts` | C1 | 68 / 36 |
| M | `web/tests/backend-contract/booking-detail.spec.ts` | C1 | 48 / 31 |
| M | `web/tests/backend-contract/booking-list.spec.ts` | C1 | 13 / 13 |
| M | `web/tests/backend-contract/handoff.spec.ts` | C1 | 57 / 15 |
| M | `web/tests/backend-contract/production-pages.spec.ts` | C1 | 16 / 7 |
| M | `web/tests/backend-contract/proxy.spec.ts` | C1 | 4 / 2 |
| M | `web/tests/backend-contract/ride-options.spec.ts` | C1 | 9 / 9 |
| M | `web/tests/backend-contract/route.spec.ts` | C1 | 83 / 28 |
| M | `web/tests/booking-create-live/create.spec.ts` | C1 | 47 / 47 |
| M | `web/tests/booking-create.test.ts` | C1 | 42 / 29 |
| M | `web/tests/booking-detail.test.ts` | C1 | 35 / 0 |
| M | `web/tests/browser/ui.spec.ts` | C1 | 10 / 4 |
| M | `web/tests/fixtures/google-provider.js` | C1 | 4 / 2 |
| M | `web/tests/payment-intents.test.ts` | C1 | 13 / 2 |
| M | `web/tests/payments.test.ts` | C1 | 21 / 1 |
| M | `web/tests/public-rides-live/ride-options.spec.ts` | C1 | 7 / 6 |
| M | `web/tests/ride-handoff-live/handoff.spec.ts` | C1 | 4 / 4 |
| M | `web/tests/route-draft.test.ts` | C1 | 14 / 4 |
| ?? | `Start-TAXIDO-GPS-Simulator.cmd` | C4 | new / new |
| ?? | `backend/compose.spatial.yaml` | C1 | new / new |
| ?? | `backend/config/bratislava-operating-zone.draft.geojson` | C1 | new / new |
| ?? | `backend/config/gopay-04a-coverage.draft.json` | C1 | new / new |
| ?? | `backend/config/gopay-04a-route.draft.json` | C1 | new / new |
| ?? | `backend/config/gopay-04a-tariff.draft.json` | C1 | new / new |
| ?? | `backend/config/gopay-05b-coverage.draft.json` | C1 | new / new |
| ?? | `backend/config/gopay-05b-route.draft.json` | C1 | new / new |
| ?? | `backend/config/gopay-05b-tariff.draft.json` | C1 | new / new |
| ?? | `backend/docker/postgres/10-taxido-postgis.sh` | C1 | new / new |
| ?? | `backend/docker/postgres/import-operating-zone.sql` | C1 | new / new |
| ?? | `backend/docker/postgres/provision-postgis.sql` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/bookings/application/BookingRideData.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/dispatch/api/DriverDemoMapController.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/dispatch/application/CustomerRideData.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/dispatch/application/GeographicDiscoverySettings.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/OsrmDispatchSettings.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/OsrmTableEtaProvider.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/drivers/api/DriverCustomerProfileController.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/drivers/application/DriverCustomerProfile.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/drivers/repository/DriverCustomerProfileRepository.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/payments/api/GoPayNotificationController.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/payments/application/GoPayLifecycle.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/payments/application/GoPayNotifications.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/payments/infrastructure/GoPayConfiguration.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/payments/infrastructure/GoPayPaymentGateway.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/payments/infrastructure/GoPayWorker.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/payments/repository/GoPayOperationRepository.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/pricing/application/DemoRouteGeometry.java` | C1 | new / new |
| ?? | `backend/src/main/java/eu/taxido/backend/pricing/application/PlaceLabel.java` | C1 | new / new |
| ?? | `backend/src/main/resources/db/h3/V1__driver_location_h3_index.sql` | C1 | new / new |
| ?? | `backend/src/main/resources/db/migration/V32__automatic_offer_response_window.sql` | C1 | new / new |
| ?? | `backend/src/main/resources/db/migration/V33__driver_location_h3_derivation.sql` | C1 | new / new |
| ?? | `backend/src/main/resources/db/migration/V34__mandatory_postgis_and_h3_retirement.sql` | C1 | new / new |
| ?? | `backend/src/main/resources/db/migration/V35__automatic_dispatch_only.sql` | C1 | new / new |
| ?? | `backend/src/main/resources/db/migration/V36__card_only_gopay_durable_foundations.sql` | C1 | new / new |
| ?? | `backend/src/main/resources/db/migration/V37__verified_gopay_financial_bindings.sql` | C1 | new / new |
| ?? | `backend/src/main/resources/db/migration/V38__gopay_generated_amount_guard.sql` | C1 | new / new |
| ?? | `backend/src/main/resources/db/migration/V39__gopay_current_proof_and_reconciliation_requests.sql` | C1 | new / new |
| ?? | `backend/src/main/resources/db/migration/V40__harden_gopay_audit_search_path.sql` | C1 | new / new |
| ?? | `backend/src/main/resources/db/migration/V41__customer_ride_details.sql` | C1 | new / new |
| ?? | `backend/src/main/resources/db/spatial/V1__driver_geography_and_operating_zones.sql` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/DispatchCrashRecoveryIntegrationTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/FullAppE2eFixture.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/GeographicDatabaseBenchmarkTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/GeographicDiscoveryConfigurationTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/GoPayBProductionRuntimeIT.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/GoPayBReadinessIT.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/GoPayCardFixture.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/GoPayFoundationIntegrationTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/GoPayLifecycleIntegrationTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/GoPaySqlFixture.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/GoPayTestConfiguration.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/HistoricalEarningsFixture.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/HistoricalRideFixture.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/LocalOsrmTestRouter.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/OsrmDispatchCaptureIntegrationTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/OsrmTableEtaTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/OsrmTableHttpStub.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/PeerMessages.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/PeerMessagesTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/PostgisTestContainer.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/SpatialGeographyIntegrationTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/WebSecurityBrowserFixture.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/bookings/application/RetiredCardBookingTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/dispatch/api/DriverDemoMapControllerTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/dispatch/application/AutomaticOfferFixture.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/dispatch/application/DispatchAcceptTimingTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/drivers/application/DriverCustomerProfileTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/payments/api/GoPayNotificationControllerTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/payments/application/DemoPaymentAdapter.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/payments/application/DemoPaymentPolicy.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/payments/application/RetiredPaymentRuntimeTest.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/payments/application/ServerDemoPaymentAdapter.java` | C1 | new / new |
| ?? | `backend/src/test/java/eu/taxido/backend/payments/infrastructure/GoPayPaymentGatewayTest.java` | C1 | new / new |
| ?? | `docs/architecture/adr-002-driver-demo-map.md` | C5 | new / new |
| ?? | `docs/architecture/adr-003-postgis-automatic-dispatch.md` | C5 | new / new |
| ?? | `docs/architecture/adr-004-card-only-gopay.md` | C5 | new / new |
| ?? | `docs/architecture/dispatch-crash-recovery-03.md` | C5 | new / new |
| ?? | `docs/architecture/dispatch-gps-db-verify-02.md` | C5 | new / new |
| ?? | `docs/architecture/dispatch-gps-fix-01.md` | C5 | new / new |
| ?? | `docs/architecture/postgis-correctness-review-02.md` | C5 | new / new |
| ?? | `docs/design/drv-qa01-driver-review.md` | C5 | new / new |
| ?? | `docs/operations/gopay-sandbox.md` | C5 | new / new |
| ?? | `mobile/customer-android/app/src/main/java/eu/taxido/customer/core/network/PaymentIntentRequest.kt` | C2 | new / new |
| ?? | `mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/PaymentIntent.kt` | C2 | new / new |
| ?? | `mobile/customer-android/app/src/test/java/eu/taxido/customer/PaymentIntentTest.kt` | C2 | new / new |
| ?? | `mobile/customer-android/app/src/test/java/eu/taxido/customer/RideDetailCompatibilityTest.kt` | C2 | new / new |
| ?? | `mobile/driver-android/app/src/debug/java/eu/taxido/mobile/feature/driver/DriverDemoMap.kt` | C3 | new / new |
| ?? | `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverMapState.kt` | C3 | new / new |
| ?? | `mobile/driver-android/app/src/main/res/values/driver_demo_map.xml` | C3 | new / new |
| ?? | `mobile/driver-android/app/src/release/java/eu/taxido/mobile/feature/driver/DriverDemoMap.kt` | C3 | new / new |
| ?? | `mobile/driver-android/app/src/test/java/eu/taxido/mobile/DriverDemoMapTest.kt` | C3 | new / new |
| ?? | `mobile/driver-android/demo/driver_demo_network_security_config.xml` | C3 | new / new |
| ?? | `mobile/driver-android/scripts/__pycache__/run_integration_gate.cpython-312.pyc` | EXCLUDE | new / new |
| ?? | `mobile/driver-android/scripts/gps_simulator.py` | C3 | new / new |
| ?? | `mobile/driver-android/scripts/test_gps_simulator.py` | C3 | new / new |
| ?? | `ops/staging/Configure-GoPaySandboxSecrets.ps1` | C4 | new / new |
| ?? | `ops/staging/GoPay-QuoteConsent.ps1` | C4 | new / new |
| ?? | `ops/staging/Import-GoPaySandboxSecrets.ps1` | C4 | new / new |
| ?? | `ops/staging/Prepare-GoPay05BManifest.ps1` | C4 | new / new |
| ?? | `ops/staging/Run-GoPay04CScenarioA.ps1` | C4 | new / new |
| ?? | `ops/staging/Run-GoPay05BDriverLocation.ps1` | C4 | new / new |
| ?? | `ops/staging/Run-GoPay05BScenarioB.ps1` | C4 | new / new |
| ?? | `ops/staging/Run-GoPaySandboxGate.ps1` | C4 | new / new |
| ?? | `ops/staging/Run-GoPaySandboxTunnel.ps1` | C4 | new / new |
| ?? | `ops/staging/Start-GoPay04ALocal.ps1` | C4 | new / new |
| ?? | `ops/staging/Test-GoPay04CScenarioA.ps1` | C4 | new / new |
| ?? | `ops/staging/Test-GoPay05BClosedIngress.ps1` | C4 | new / new |
| ?? | `ops/staging/Test-GoPay05BDriverLocation.ps1` | C4 | new / new |
| ?? | `ops/staging/Test-GoPay05BScenarioB.ps1` | C4 | new / new |
| ?? | `ops/staging/Test-GoPaySandboxGate.ps1` | C4 | new / new |
| ?? | `ops/staging/Test-GoPaySandboxIngress.ps1` | C4 | new / new |
| ?? | `ops/staging/Test-GoPaySandboxPreflight.ps1` | C4 | new / new |
| ?? | `ops/staging/Test-GoPaySandboxTools.ps1` | C4 | new / new |
| ?? | `ops/staging/Test-GoPaySandboxTunnel.ps1` | C4 | new / new |
| ?? | `ops/staging/cloudflared-gopay04a.yml.example` | C4 | new / new |
| ?? | `ops/staging/compose.gopay-osrm.yaml` | C4 | new / new |
| ?? | `ops/staging/gopay-scenario-a.env.example` | C4 | new / new |
| ?? | `ops/staging/gopay-scenario-b.env.example` | C4 | new / new |
| ?? | `ops/staging/gopay-scenario-b.session.example.json` | C4 | new / new |
| ?? | `ops/staging/gopay05b_closed_ingress.py` | C4 | new / new |
| ?? | `ops/staging/nginx-gopay-osrm.conf` | C4 | new / new |
| ?? | `ops/staging/nginx-gopay-sandbox.conf.example` | C4 | new / new |
| ?? | `ops/staging/preflight_gopay04a.py` | C4 | new / new |
| ?? | `ops/staging/preflight_gopay05b.py` | C4 | new / new |
| ?? | `ops/staging/runtime-check-gopay04a.sql` | C4 | new / new |
| ?? | `ops/staging/scenario-b-state.sql` | C4 | new / new |
| ?? | `ops/staging/test_gopay05b_closed_ingress.py` | C4 | new / new |
| ?? | `ops/staging/test_gopay_scenario_a_ingress.py` | C4 | new / new |
| ?? | `ops/staging/test_preflight_gopay04a.py` | C4 | new / new |
| ?? | `ops/staging/test_preflight_gopay05b.py` | C4 | new / new |
| ?? | `ops/staging/verify_gopay04a_local.py` | C4 | new / new |
| ?? | `web/playwright.full-app.config.ts` | C1 | new / new |
| ?? | `web/playwright.security.config.ts` | C1 | new / new |
| ?? | `web/public/assets/gopay-logo.svg` | C1 | new / new |
| ?? | `web/src/app/driver-demo-map/route.ts` | C1 | new / new |
| ?? | `web/src/app/platba/navrat/page.tsx` | C1 | new / new |
| ?? | `web/src/components/design/CardPaymentMethod.tsx` | C1 | new / new |
| ?? | `web/src/features/booking/RideParticipants.tsx` | C1 | new / new |
| ?? | `web/src/features/booking/StarRating.tsx` | C1 | new / new |
| ?? | `web/src/features/route/DriverDemoMapPage.tsx` | C1 | new / new |
| ?? | `web/src/lib/api/ride-detail-fields.ts` | C1 | new / new |
| ?? | `web/src/styles/CustomerExperience.css` | C1 | new / new |
| ?? | `web/tests/backend-contract/ride-detail-data.spec.ts` | C1 | new / new |
| ?? | `web/tests/backend-contract/ride-detail-hardening.spec.ts` | C1 | new / new |
| ?? | `web/tests/backend-contract/ride-detail-parity.spec.ts` | C1 | new / new |
| ?? | `web/tests/fixtures/ride-parity.ts` | C1 | new / new |
| ?? | `web/tests/fixtures/route-ui.ts` | C1 | new / new |
| ?? | `web/tests/full-app-live/full-app.spec.ts` | C1 | new / new |
| ?? | `web/tests/ride-detail-fields.test.ts` | C1 | new / new |
| ?? | `web/tests/security-live/customer.spec.ts` | C1 | new / new |

## Finálny dodatok a aktuálny stav

- C1 web production build: **PASS** s fyzicky materializovanou lokálnou kópiou existujúcich
  node_modules, bez novej dependency alebo úpravy konfigurácie. Prvý junction pokus bol izolovaná
  infra/resolution chyba; testy/assertions sa nevypínali a nepribudol retry mechanizmus.
- Nový klon `recovery.bundle` na recovery branch bol skutočne checkoutnutý do samostatného
  `bundle-restored-repo`. HEAD zodpovedá finálnemu checkpoint SHA, pôvodné deletions aj vylúčenie pyc sedia.
- Finálne byte-for-byte porovnanie všetkých pôvodných súborov s baseline: PASS; pôvodný index
  byte-for-byte zachovaný; `dev`/HEAD zachované. Jediná nová repozitárová cesta je tento report.
- Aktuálny status `--untracked-files=all`: **423 = 251 modified + 19 deleted + 153 untracked**.
  Oproti pôvodným 422 pribudol len tento report; staging zostáva prázdny. Pôvodný pyc sa nezmazal.
- Feature commity na dev: 0. Push/deployment: 0. Recovery je lokálny záchranný WIP commit.
- Nové plné Maven verify, nové web unit/browser a Android/ops gate behy sa nerobili;
  uvedených 37 testov a dva izolované buildy nenahrádzajú všetky požadované budúce gates.

**Finálny verdikt: INTEGRATION_COMMIT_REQUIRED.** Obnoviteľnosť je overená. Bezpečná hranica
jadra je backend + web vrátane PostGIS/dispatch/GoPay/ride detail, nie jednotlivá funkcionalita.
Rozdelenie Android/ops/dokumentácie ostáva podmienené vlastnými gates a súladom dokumentácie;
žiadny navrhnutý feature commit sa v tejto úlohe nevykonal.
