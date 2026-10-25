# TAXIDO 1.0 – F03 Immutable Historical Closures, etapa 3S.2D

24. 10. 2026, root `C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0`.
Východisko: V18, 1 166 testov. Predimplementačný SHA-256 baseline: `backend/target/f03-baseline.json`.
Git: No commits yet on main; bez stagingu/commitu. Historický audit, F01/F02 reporty a V1–V18 sa nemenia.

## Analýza a matica UPDATE pred implementáciou

F03 vzniká tým, že stĺpcové UPDATE granty a CHECK overujú nový riadok, ale neporovnávajú ho s OLD.
Runtime preto vie vrátiť ended_at/ended_by na NULL alebo zmeniť oba časy ACCEPTED Offer v rámci TTL.
Append-only audit a reservation FK tým zostanú v rozpore so zdrojovým historickým faktom.

| Tabuľka / OLD | Povolené UPDATE | Zakázané UPDATE |
|---|---|---|
| driver_vehicle_assignment otvorený | prvé ended_at + ended_by, pri zachovaní pôvodného CHECK; identický no-op | id, driver_id, vehicle_id, assigned_by, assigned_at |
| fleet_membership otvorené | prvé ended_at + ended_by; identický no-op | id, fleet_id, account_id, role, started_by, started_at |
| fleet_driver_affiliation otvorená | prvé ended_at + ended_by; identický no-op | id, fleet_id, driver_id, started_by, started_at |
| fleet_vehicle_affiliation otvorená | prvé ended_at + ended_by; identický no-op | id, fleet_id, vehicle_id, started_by, started_at |
| všetky štyri uzavreté (OLD.ended_at non-NULL) | iba identický no-op | reopen, iný koniec/aktér a akýkoľvek iný rewrite; obnovenie vyžaduje nový interval |
| dispatch_offer OFFERED | last_checked_at podľa pôvodného finite/>=created_at CHECK; prvé ACCEPTED/DECLINED/EXPIRED/REVOKED a koherentné responded_at/closed_at/reason_code; identický no-op | id, booking_id, driver_id, vehicle_id, assignment_id, created_at, expires_at, route_preview, vehicle_category |
| dispatch_offer ACCEPTED/DECLINED/EXPIRED/REVOKED | iba identický no-op | status, response/closure/reason, technické last_checked_at aj všetky identity/snapshoty |

Pri prvom uzavretí OFFERED môže zostať alebo sa platne aktualizovať last_checked_at; po uzavretí
je zmrazené. Nie je pridané nové pravidlo monotónnosti last_checked_at: pôvodný CHECK zostáva.
Repository.checked používa WHERE status='OFFERED'; close takisto podmieňuje pôvodný OFFERED.
Java retry nič neprepisuje; COMPLETE/ABORT menia Booking/Reservation, nikdy historickú ponuku.
JPA assignment.end zapisuje iba ended_by/ended_at. Fleet promotion uzavrie starý interval a vloží nový.

## Zvolený mechanizmus

V19 pridá dve SECURITY INVOKER BEFORE UPDATE funkcie, päť triggerov, pevný pg_catalog,taxido search_path.
Intervaly majú spoločný presný kontrakt: JSONB porovnanie celého riadka bez dvoch closure polí pri
otvorenom OLD, celý riadok pri uzavretom OLD. Offer má rovnaké porovnanie bez piatich existujúcich
mutable polí iba počas OFFERED. Žiadne SELECT FOR UPDATE, advisory/global zámky ani nové granty.
Identické zápisy zostávajú prípustné; nezakazuje sa každé UPDATE. Bez backfillu, tvorby auditov,
zmeny Booking state machine či druhého Offer lifecycle. Pôvodné CHECK/FK/partial UNIQUE zostávajú.

Dôvod ukončenia intervalov je vo fleet/driver audite, nie v intervalovom riadku. Runtime audit nemá
UPDATE/DELETE a tento kontrakt sa nemení. Fleet audit target_id je account/resource, nie membership
UUID; nemožno z neho bezpečne rekonštruovať každé historické členstvo ani dokázať, že NULL koniec
nebol v minulosti neoprávnene znovuotvorený. V19 zmrazí existujúce fakty, nevymýšľa chýbajúcu históriu.
Pre-V7 assignment bez auditu je prípustná historická výnimka; NULL koniec intervalu znamená otvorený,
nie automaticky poškodený riadok. V16/V17 NULL terminálne Booking fakty zostávajú mimo zásahu.

## Implementácia a výsledky

## V19, preflight a historická kompatibilita

`V19__immutable_historical_closures.sql` inštaluje `guard_historical_interval_closure()` a
`guard_dispatch_offer_history()`, triggery `assignment_history_guard`, `membership_history_guard`,
`driver_affiliation_history_guard`, `vehicle_affiliation_history_guard`, `dispatch_offer_history_guard`.
Odmietnutie je okamžité SQLSTATE 23514 pred uložením riadka, nie nový deferred receipt automat.
PUBLIC EXECUTE sa odoberá obom funkciám. Funkcie sú SECURITY INVOKER a nečítajú cudzie riadky.
Žiadne nové tabuľky, stĺpce, indexy, CHECK/FK/UNIQUE alebo širšie runtime granty.

[Preflight SQL](stabilization-f03-preflight.sql) je iba SELECT na V18 kópii. STOP_MIGRATION označuje
nesúlad ACCEPTED/Reservation/acceptance auditu, existujúceho Offer exit auditu alebo presne viazaného
END_ASSIGNMENT auditu. REVIEW označuje chýbajúci/nepriraditeľný historický dôkaz, možné znovuotvorenie
Fleet intervalu alebo známu NULL terminálnu Booking výnimku; nie pokyn na opravu/backfill.
Platná closure s matching auditom nepotrebuje review; pre-V7 assignment bez auditu sa zachová.
Fleet audity nemajú interval UUID, preto sú podozrivé otvorené intervaly iba kandidáti na manuálne
posúdenie. Preflight nedokáže rekonštruovať minulé neoprávnené prepísanie, ktoré už odstránilo dôkazy.

Po inštalovaní guardov V19 zopakuje autoritatívny STOP scan. Normálne DDL zámky sa držia už pred scanom;
migráciu treba plánovať v príslušnom okne. Pri chybe PostgreSQL rollbackne celé DDL a Flyway zostáva na
V18, bez opravy údajov. Preflight a migrácia nebežali proti produkcii ani trvalému Compose volume.

Nová sada porovnáva úplné uložené JSON fakty v 21 tabuľkách, runtime table/column ACL a definície
indexov pred/po V18 → V19. Dvanásť histórií pokrýva OFFERED/DECLINED/EXPIRED/REVOKED, aktívne
ASSIGNED/ARRIVED/IN_PROGRESS, COMPLETED/ABORTED s RELEASED, staré NULL completed_at/aborted_at a
starú RELEASED rezerváciu s NULL release_reason. Každá obsahuje staré uzavreté aj nové otvorené
intervaly všetkých štyroch typov. Legacy údaje vznikajú pred príslušnou starou migračnou hranicou,
potom prejdú do V18 a až následne V19; nové guardy sa nevypínajú. V19 nemení V18 funkcie/triggery.
Čistý V1 → V19 a opakované migrate=0/validate sú samostatne overené.

## SQL regresie a súbehy

`HistoricalClosureIntegrityIntegrationTest` má **97 scenárov** na PostgreSQL 17.11/Testcontainers:

| Skupina | Počet | Overenie |
|---|---:|---|
| štyri intervaly | 28 | runtime reopen/retime/actor, resource/start ACL, first close, nový interval, identický no-op, partial UNIQUE a owner identity guard |
| Offer história | 45 | všetky štyri terminálne stavy, paired/individual timestamp, reopen, prechod na iný terminal, reason/last_checked, context ACL a owner guard, platné prvé štyri close a technická kontrola |
| V18 receipts a snapshoty | 5 | odmietnutý ACCEPTED rewrite pri ASSIGNED/ARRIVED/IN_PROGRESS/COMPLETED/ABORTED; všetky pôvodné údaje a diagnostika zostávajú konzistentné |
| rollback celej transakcie | 1 | platný last_checked zápis pred neplatným reopen sa tiež rollbackne |
| V18 → V19 história | 12 | presná rovnosť dát, runtime práv a indexov, NULL výnimky, repeat/validate |
| poškodená história | 2 | retimed ACCEPTED a reopened assignment s END auditom zastavia migráciu, bez čiastočného DDL/backfillu |
| riadené priame SQL súbehy | 4 | membership/assignment close vs nový interval, ACCEPT vs DECLINE/EXPIRE writer |

Runtime testy používajú skutočný `taxido_app`, explicitné transakcie, kontrolu current_user,
SQLSTATE 23514 (guard/CHECK), 42501 (zachované column ACL) alebo 23505 (partial UNIQUE), COMMIT/
SET CONSTRAINTS ALL IMMEDIATE a následný obsah DB. BEFORE chyba prirodzene vzniká už pri UPDATE;
ak by statement neočakávane prešiel, test skúsi COMMIT a zlyhá. Žiadna Java validačná výnimka
nenahrádza tento dôkaz. Owner varianty navyše vyžadujú konkrétnu správu nového guardu, nie náhodný FK error.

Súbehy čakajú na preukázaný blocker cez pg_blocking_pids. Nový interval počká na partial UNIQUE
zápis starého uzavretia a po commite vznikne s novým UUID/začiatkom; odmietnutý konkurenčný Offer
writer po čakaní vidí ACCEPTED a neprepíše jeho historický receipt. Žiadne deadlock retry/timeouts
sa nepridávajú. Guardy porovnávajú iba OLD/NEW už zamknutého riadka, nevytvárajú opačnú hierarchiu
Account → Booking → Driver → Vehicle → Offer/Reservation. Pôvodný Fleet shared/exclusive protokol sa nemení.

Existujúce HTTP súbehy acceptance/cancel, acceptance/suspension, COMPLETE/reassignment,
ABORT/Driver suspension a ABORT/Fleet changes zostávajú v pôvodných integračných sadách. Acceptance
retry nesmie vytvoriť nový audit; completion/recovery používajú pôvodný ACCEPTED čas a neupravujú Offer.

## Pôvodné testy, rozsah a hranice

Predchádzajúcich 1 166 prípadov sa neodstraňuje. Sedemnásť existujúcich integračných tried má iba
aktuálne migračné očakávania posunuté na V19; Bootstrap checksum fixture obsahuje aj V19.
F02 historické testy majú explicitný target 18, aby naďalej testovali presne V17 → V18.
Pôvodné negatívne fixtures nebolo nutné obchádzať ani meniť ich business scenáre. Nové guardy sa
nikde nevypínajú. Produkčný Java kód, Pricing, BookingStateMachine, REST, Android/React a Identity
granty/provisioning zostávajú bez zmeny. Audity a V1–V18 sú nemenné voči predimplementačnému baseline.

Zmenené existujúce testy (v `backend/src/test/java/eu/taxido/backend/`): BookingCreation, BookingState,
Bootstrap, Customer, DispatchAcceptance, DispatchOffers, DriverArrival, DriverOnboarding, DriversVehicles,
Fleet, PasswordReset, Pricing, RefreshSession, RideCompletion, RideRecovery, RideStart,
BookingReceiptIntegrity IntegrationTest. Nový test: HistoricalClosureIntegrityIntegrationTest.java.
Produkčná zmena je iba V19; dokumenty: tento report, preflight, Fleet/Drivers-Vehicles/Dispatch-Offers
implementácie a README. Historický audit ani F01/F02 reporty sa neprepisujú.

V19 nie je autorizačný systém ani nezmeniteľný externý ledger. SQL writer stále môže vložiť nový
riadok alebo povolený audit podľa existujúcich grantov; live oprávnenia kontroluje aplikácia.
Migration owner môže vedome meniť schému/audity alebo vypnúť triggery. Historické chýbajúce fakty
sa nevymýšľajú. V19 nevytvára nový obojsmerný Offer/audit protokol: pri prvom DECLINED/EXPIRED/REVOKED
close zabezpečuje vloženie auditu pôvodná aplikačná transakcia; samotný priamy SQL close bez auditu
nie je novým guardom zakázaný. Pri acceptance zostávajú V18 receipts a pôvodné FK/UNIQUE.
Ďalšie obmedzenie UPDATE grantov tu neprináša bezpečnú náhradu OLD/NEW guardu:
ended_at/by a päť Offer polí potrebujú legitímne existujúce služby. Širší Identity least-privilege
kontrakt F04 sa zámerne neotvára; môže nasledovať samostatne po review F03.

## Priebežné a konečné overenie

Prvý vývojový SQL beh: 95 prípadov, 75 errors v novej testovej snapshot funkcii, ktorá nesprávne
predpokladala id aj na identity_account_role/credentials. Opravené deterministickým radením JSON
celého riadka; produkčné guardy sa kvôli tomu nemenili. Upravený aj test, ktorý omylom očakával
odmietnutie identického DECLINED no-op. Následný cielený beh skončil 22:46 CEST: **384 testov,
0 failures/errors/skipped, BUILD SUCCESS** (3:50 min). Po doplnení dvoch požadovaných rollback/legacy
prípadov a porovnania ACL/indexov finálny SQL recheck 22:47 CEST: **97/97, BUILD SUCCESS** (35.174 s).
Logy: `backend/target/f03-sql-tests.log`, `f03-targeted-tests.log`, `f03-final-sql-recheck.log`.

### Úplný Maven verify – 24. 10. 2026, 22:59:56 CEST

**BUILD SUCCESS, exit 0, 1 263 testov, 0 failures, 0 errors, 0 skipped**, 11:08 min.
Prešli JAR aj Spring Boot repackage. Spustený jeden úplný beh `./mvnw.cmd -B -ntp verify` z backend,
s existujúcim procesovým Windows/JDK `jdk.net.unixdomain.tmpdir` workaroundom na krátku cestu target/nio.
Bez zmeny OS nastavení, testových timeoutov, bez preskočených testov alebo transakčných retry.

| Overenie | Výsledok |
|---|---|
| Surefire | 30 sád / 1 263 prípadov, všetky úspešné |
| Pôvodný baseline | 29 sád / 1 166 prípadov, 0 rozdielov v počtoch; žiadny pôvodný prípad ani parameter sa neodstránil |
| F03 SQL | 97/97 vrátane 12 historických upgradeov, 4 riadených súbehov, rollbacku a runtime ACL |
| F02 SQL | pôvodných 50/50 pod V19; V17 → V18 história zostáva explicitne zacielená na V18 |
| Acceptance / Offers | 67/67 a 70/70, retry/audity/concurrency bez regresie |
| Fleet / Drivers-Vehicles | 54/54 a 48/48, legitímne close/recreate, promotion a história bez regresie |
| Arrival / START | 46/46 a 52/52 |
| COMPLETE / ADMIN ABORT | 91/91 a 129/129, vrátane Vehicle reassignment a Fleet/Driver súbehov |
| Hikari / Spring | 19 štartov, 19 riadnych shutdownov, kontexty sa zatvárali po jednotlivých sadách |
| PostgreSQL / Testcontainers | po automatickom Ryuk cleanup 0 zvyšných označených kontajnerov vrátane PostgreSQL/Mailpit/Ryuk; bez manuálneho prune/delete |
| JVM | žiadny forced shutdown, nový Surefire dump/dumpstream alebo zostávajúci backend Maven/Surefire proces |
| BindException | 0 v úplnom F03 verify; predchádzajúca F02 infra chyba sa v tomto behu neopakovala, jej systémová príčina sa tým nepotvrdzuje ani neopravuje |
| Chránené súbory | 146 pôvodných súborov, 0 SHA-256 zmien: produkčný Java kód, V1–V18, audit a F01/F02 reporty |

Log a strojové dôkazy v ignorovanom `backend/target`: `f03-verify.log`, `f03-verify-results.json`,
`f03-verify-summary.json`, `f03-protected-hashes.json`, `f03-changed-paths.json`, `f03-cleanup.json`, Surefire XML.
Výsledok je jeden celý úspešný verify, nie súčet čiastkových recheckov.

### Odovzdanie a hranica F04

F03 je dokončené v rozsahu matice a zdokumentovaných historických výnimiek. Existujúce closure fakty
sú monotónne; prvé close a nové intervaly zostávajú legitímne. Zostáva dôvera v autorizáciu prvého
zápisu, pravdivosť auditov, migration owner a manuálne posúdenie neúplnej historickej evidencie.
Nie je deklarovaná univerzálna bezdeadlockovosť ľubovoľného SQL, ale guard nepridáva žiadny ďalší zámok.

Git: **No commits yet on main**, bez stagingu, commitu alebo checkpointu. Nový read-only preflight
treba pred plánovaním nasadenia posúdiť na reprezentatívnej neprodukčnej V18 kópii; produkčná migrácia
sa nevykonala. F04 je pripravené na samostatnú analýzu grantov podľa pôvodného auditu, nie je touto
etapou vyriešené ani začaté. F04–F10, Android/React, Pricing, BookingStateMachine a legacy zostali mimo zásahu.
