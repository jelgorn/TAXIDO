# TAXIDO 1.0 – F02 Booking state/receipt integrity, etapa 3S.2C

Dátum: 24. 10. 2026. Root: `C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0`.
Git checkpoint pred implementáciou: `main`, **No commits yet**, bez HEAD; commit ani staging sa nevykonávajú.
Historický audit a implementácia F01 sa nemenia. Rozsah je iba F02.

## Invariantná matica – návrh pred implementáciou

Zodpovedá implementovaným hranám BookingStateMachine, nejde o aktiváciu nových business prechodov.
Všetky nové Bookingy začínajú SEARCHING. Aplikačnú autorizáciu/session/role/tarify vlastní naďalej Java.

| Stav | Povolený predchodca | Povinný čas | Povinné dôkazy pri potvrdenom stave | Kapacita | História / vynucovanie |
|---|---|---|---|---|---|
| WAITING_PAYMENT | žiadny nový prechod | existujúci created_at | iba zachovanie starého rezervovaného enumu | bez novej ACTIVE | historický read-only stav; žiadna nová payment operácia; DB guard |
| SEARCHING | INSERT | created_at | CREATE s rovnakým časom a owner | žiadna | DB deferred + aplikácia |
| ASSIGNED | SEARCHING | created_at, accepted čas v ASSIGN/R | CREATE, ASSIGN, ACCEPTED Offer a Offer audit; rovnaké Booking/Driver/Vehicle/Reservation | presne jedna ACTIVE | DB deferred + aplikácia |
| ARRIVED | ASSIGNED | arrived_at >= acceptance | predchádzajúce + ARRIVE na pôvodnú R/Driver, presný arrived_at | pôvodná ACTIVE | DB deferred + aplikácia |
| IN_PROGRESS | ARRIVED | started_at >= arrived_at | predchádzajúce + START na pôvodnú R/Driver, presný started_at | pôvodná ACTIVE | DB deferred + aplikácia |
| COMPLETED | IN_PROGRESS | completed_at >= started_at | celý reťazec + COMPLETE/release dôkazy V16/V17 | RELEASED/RIDE_COMPLETED | nové prechody DB + aplikácia; starý NULL completed_at explicitne zachovaný a nereaktivovateľný |
| CANCELLED | SEARCHING | čas CANCEL auditu >= created_at | CREATE, CANCEL | žiadna | terminálny DB guard + deferred audit + aplikácia |
| EXPIRED | SEARCHING | čas EXPIRE auditu >= created_at | CREATE, EXPIRE | žiadna | terminálny DB guard + deferred audit + aplikácia |
| ABORTED | ASSIGNED / ARRIVED / IN_PROGRESS | aborted_at >= posledný potvrdený fakt | CREATE/ASSIGN, prípadne ARRIVE/START podľa pôvodnej fázy, ABORT s presnou pôvodnou fázou, V17 release decision | RELEASED/RIDE_ABORTED | nové prechody DB + aplikácia; starý NULL aborted_at explicitne zachovaný a nereaktivovateľný |

Legacy NULL COMPLETED/ABORTED sa nesmú pri migrácii premeniť na vymyslený validný receipt. Nový INSERT
alebo nová hrana ich nesmie vytvoriť; starý riadok sa zachová bez opravy. Ak má aj starú ACTIVE kapacitu,
nie je to nové platné ukončenie a vyžaduje samostatné operátorské rozhodnutie, nie automatický release.

## Návrh mechanizmu

- V18, bez úprav V1–V17 a bez nových tabuliek: BEFORE guard iba implementovaných hrán, terminálnej
  monotónnosti a nemenných potvrdených lifecycle časov; audity sa automaticky nevytvárajú.
- INITIALLY DEFERRED constraint triggers na Booking INSERT/UPDATE, Reservation INSERT/UPDATE a audit INSERT
  overia výsledný stav po všetkých zápisoch. Kontrola používa aktuálny riadok, nie starú event kópiu NEW.
- Čítacia pomocná funkcia neberie dodatočné row/advisory zámky, je SECURITY INVOKER s pevným search_path.
  Existujúce FK/UNIQUE a runtime zákazy DELETE/identity UPDATE zostávajú súčasťou dôkazu súbežnej integrity.
- Migračná kontrola existujúcich dát odmietne nekonzistentné nelegacy stavy; žiadny backfill falošných dôkazov.
  Predmigračné SELECT SQL a presné výsledky budú uvedené nižšie.

## Implementácia, testy a konečné overenie

### Problém a realizácia

F02 umožňoval runtime SQL reaktivovať CANCELLED/EXPIRED alebo uložiť aktívny Booking bez úplného
rezervačného/auditného dôkazu. Java guardy tieto požiadavky odmietali, DB však nemala opačnú väzbu
od stavu ku všetkým povinným receipts. V18 dopĺňa túto väzbu bez zmeny produkčného Java kódu.

Funkcie `guard_booking_lifecycle_edge`, `booking_lifecycle_violation(uuid)` a
`check_booking_lifecycle_receipts` majú SECURITY INVOKER a pevný `pg_catalog, taxido` search_path;
tabuľky sú kvalifikované schémou. PUBLIC nemá EXECUTE; runtime dostáva iba EXECUTE diagnostiky,
ktorú potrebuje vnorené volanie validátora. Trigger funkcie nemožno priamo zavolať ako bežnú funkciu.

| Trigger | Udalosť | Účel |
|---|---|---|
| booking_lifecycle_edge_guard | BEFORE INSERT/UPDATE Booking | SEARCHING pri vzniku, iba implementované hrany, terminálna nemennosť, vznik ARRIVE/START času iba na príslušnej hrane, čas nového ukončenia |
| booking_lifecycle_receipts | AFTER INSERT/UPDATE Booking, deferred | celý výsledný reťazec receipts |
| reservation_booking_receipts | AFTER INSERT/UPDATE Reservation, deferred | rovnaký reťazec a ACTIVE iba pri aktívnom pridelenom Bookingu |
| audit_booking_receipts | AFTER INSERT Booking audit, deferred | odmietnutie auditu bez zodpovedajúceho výsledného stavu |

Kontrola sleduje aktuálny stav riadka pri vyvolaní, nie zastaraný NEW.status odloženého eventu.
Preto ACTIVE vloženie a následný legitímny release v jednej transakcii nevytvára falošný konflikt.
Existujúce UNIQUE chránia počet rezervácií a auditov; deferred FK naďalej viažu identity,
ACCEPTED Offer a V16/V17 COMPLETE/ABORT release graf. Nové tabuľky, stĺpce, indexy alebo všeobecné
runtime UPDATE oprávnenia nevznikajú. Audity zostávajú append-only pre runtime.

### História a prevádzkový preflight

[stabilization-f02-preflight.sql](stabilization-f02-preflight.sql) je samostatný read-only SELECT
pre V17 kópiu. Výsledok STOP_MIGRATION treba vyšetriť pred plánovaním migrácie; upozornenie
REVIEW_LEGACY_NO_BACKFILL označuje známu NULL terminálnu výnimku alebo WAITING_PAYMENT.
Nie je to príkaz doplniť históriu či uvoľniť kapacitu. Nulový výsledok nie je dôkaz integrity
produkčných dát: skript tu bežal iba nad izolovanými testovacími databázami.

Samotná V18 po inštalácii triggerov vykoná autoritatívnu diagnostiku všetkých Bookingov.
DDL zámky sú už držané do konca migračnej transakcie, takže medzi scan a enforcement nevzniká
nechránené okno. Prvá nelegacy chyba zastaví celú migráciu s UUID a dôvodom. PostgreSQL rollbackne
aj nové funkcie/triggery; Flyway zostáva na V17. Žiadny historický riadok sa neopravuje.
Migráciu treba plánovať ako DDL operáciu s príslušným oknom, nie súbežne s neobmedzeným write loadom.

Test V17 → V18 zachováva porovnaním JSON všetky Booking/Reservation/Booking audit/Quote/release audit
riadky pre 11 histórií: SEARCHING, CANCELLED, EXPIRED, ASSIGNED, ARRIVED, IN_PROGRESS, moderné
COMPLETED a ABORTED s RELEASED, staré COMPLETED s NULL completed_at, staré ABORTED s NULL aborted_at
a ACTIVE kapacitou, WAITING_PAYMENT. Starú ACTIVE kapacitu výnimka nelegalizuje ako nový release;
zachováva existujúci problém na samostatné rozhodnutie. Nový ACTIVE zápis pri terminálnom Bookingu
je zakázaný. Nové NULL terminálne fakty nevzniknú ani zápisom vlastníka schémy cez normálne triggery.
Čistá V1 → V18, opakovaný migrate=0 a opakovaný validate sú overené osobitne.

### Súbeh a hranice záruky

V18 nepridáva row/advisory/global runtime zámky ani neskoré FOR UPDATE z Reservation späť na Booking.
Taký opačný zámok by ohrozil existujúce Booking → kapacita poradie. Čítacie validátory používajú
READ_COMMITTED viditeľnosť; pôvodné write/FK zámky a UNIQUE zostávajú rozhodujúce pre serializáciu.
Runtime nemôže zmazať rezerváciu/audit ani prepísať identitu rezervácie. ACTIVE → RELEASED vyžaduje
existujúci deferred terminálny graf na tom istom Bookingu; nemôže nezávisle odstrániť kapacitný dôkaz.
Súbeh cancel/nová rezervácia navyše test pozoruje cez pg_blocking_pids: FK writer počká na Booking,
potom jeho neplatný commit zlyhá, bez čiastočnej rezervácie alebo ACCEPTED Offer.

Pôvodné HTTP súbehy dva Driver/one Booking, CANCEL vs ACCEPT a COMPLETE vs ABORT zostávajú reálne
databázové integračné testy. Trigger nezasahuje do Account zámku F01. Neprítomnosť nových explicitných
zámkov nie je univerzálna záruka nemožnosti PostgreSQL deadlocku; ľubovoľné priame SQL môže zvoliť
opačné poradie a existujúce FK stále zamykajú. Produkčný kód zachováva pôvodnú hierarchiu.

DB neoveruje živú HTTP session/rolu, schválenie vodiča, Fleet eligibility, aktuálny deadline Clock,
oprávnenosť ADMIN rozhodnutia ani skutočný serverový pôvod času. Overuje uložený receipt a chronológiu.
Tieto autorizačné a obchodné pravidlá naďalej vlastní aplikácia. Vlastník schémy je dôveryhodný:
jeho DELETE/UPDATE auditov alebo vypnutie triggerov nie je runtime kontrakt ani kryptografický ledger.
V18 neviaže trigger na ľubovoľný UPDATE Offer/Offer audit; úplná integrita ich časov je otvorený F03.
F04 a pôvodné pilotné/payment/billing rozhodnutia zostávajú mimo rozsahu.

### Regresné testy a úprava fixtures

Nová `BookingReceiptIntegrityIntegrationTest` obsahuje 50 PostgreSQL 17.11 scenárov:
8 terminálnych reaktivácií, 18 chybných SQL transakcií, 8 platných lifecycle stavov,
11 historických upgrade variantov a 5 samostatných testov (duplicita/payment, rollback/retry,
riadený cancel/reservation súbeh, zastavenie chybnej migrácie, clean install/práva).
Negatívne SQL používa skutočný taxido_app, kontroluje SQLSTATE 23514/23503/23505, rollback aj
nezmenený snapshot. Zahŕňa COMMIT aj SET CONSTRAINTS ALL IMMEDIATE, chýbajúcu rezerváciu/ASSIGN,
nesprávny Driver/Vehicle, ARRIVE/START bez auditu, CANCEL bez auditu, chýbajúci ACCEPTED audit,
predčasný audit, kapacitu bez priradenia a preskočenú fázu. Platné COMPLETE/ABORT používajú pôvodný
release graf; validné HTTP flow/retry zostávajú v pôvodných integračných sadách.
Štyri záverečné prípady navyše odmietajú storno s novým arrived_at a ABORT, ktorý by v tom istom
UPDATE doplnil ARRIVE/START časy bez prejdenia príslušných hrán. Ani vložené zdanlivo úplné audity
nesmú tieto vynechané hrany nahradiť. Preflight odmieta aj nelegacy historické execution časy pri storne.

Pôvodných 1 116 testovacích prípadov a parameter hodnôt sa neodstraňuje. Migračné očakávania
16 integračných tried prechádzajú na V18; Bootstrap checksum fixture obsahuje aj V18.
Starý V16 → V17 test má explicitný target 17, aby naďalej skúšal pôvodný upgrade kontrakt.
V šiestich lifecycle/Dispatch sadách predtým niektoré negatívne fixtures priamo ukladali neplatné stavy,
ktoré V18 už správne odmieta. Teraz najprv overujú odmietnutie DB a potom test-only spy na
read hranici vráti daný chybný/legacy record na overenie pôvodného Java/HTTP konfliktu.
`BookingReceiptTestFixtures` mení iba tento návratový record; nevypína constraints, nemení produkčný
kód a nepoužíva sa v platných flow alebo concurrency testoch. Expiration varianty tak overujú aj
guard proti chybnému kandidátovi; reálne historické DB stavy osobitne pokrýva nový upgrade test.
Toto je výslovná zmena prípravy negatívnych scenárov, nie tvrdenie, že pôvodné neplatné SQL zostalo platné.
Predchádzajúce testové vypínanie release guardu v completion/recovery fixtures bolo odstránené.

### Zmenené súbory a overenie

Produkčná zmena: iba `backend/src/main/resources/db/migration/V18__booking_state_receipt_integrity.sql`.
Nové testy: `BookingReceiptIntegrityIntegrationTest.java`, `BookingReceiptTestFixtures.java`.
Všetky pomenované Java testy sú v `backend/src/test/java/eu/taxido/backend/`.
Migračné očakávania: BookingCreation, BookingState, Bootstrap, Customer, DispatchAcceptance,
DispatchOffers, DriverArrival, DriverOnboarding, DriversVehicles, Fleet, PasswordReset, Pricing,
RefreshSession, RideCompletion, RideRecovery, RideStart IntegrationTest.
Z nich BookingState, DispatchOffers, DriverArrival, RideStart, RideCompletion, RideRecovery upravujú aj negatívne fixtures.
Dokumentácia: tento report, preflight SQL, booking-state-machine.md a backend README.
Historický audit, F01 produkčný kód/report a V1–V17 sa kontrolujú SHA-256 voči predimplementačnému baseline.
Kontrola počas overovania: **144 chránených súborov, 0 zmien**
(`backend/target/f02-protected-hashes.json`); zahŕňa celý pôvodný `src/main/java`, V1–V17 a oba reporty.

Priebežné behy: samostatná nová SQL sada najprv 45/45 a po doplnení riadeného súbehu 46/46.
Prvý kritický recheck po sprísnení DB mal 523 prípadov a 47 chýb pri príprave starých neplatných
fixtures; preto sa vyššie opísaná príprava upravila. Následný cielený recheck piatich upravených
sad skončil 24. 10. 2026 o 21:23 CEST: **361 testov, 0 failures/errors/skipped, BUILD SUCCESS**,
4:16 min (`backend/target/f02-fixtures-recheck.log`). Nie je náhradou úplného verify.
Počas vývoja bol opravený aj PL/pgSQL syntax error novej V18 pred úspešnými SQL testami.
Prvý úplný verify navyše odhalil rovnakú neplatnú prípravu ôsmich parameter variantov
`DispatchOffersIntegrationTest.onlySearchingBookingsCanBeOffered`; aj tie boli zmenené na
DB rejection + test-only read-boundary fault injection. Výsledok ďalšieho celého verify sa hodnotí
samostatne, nie súčtom čiastkových recheckov.
Prvý úplný beh skončil 21:32 CEST po 9:01 min: 1 162 testov, 0 failures, 8 errors,
0 skipped, BUILD FAILURE. Všetkých osem errors patrí uvedenej príprave DispatchOffers;
log bol zachovaný ako `backend/target/f02-verify-initial.log`.
Druhý úplný beh po úprave DispatchOffers skončil 21:41 CEST: **1 162 testov, 0 failures/errors/skipped,
BUILD SUCCESS**, 9:09 min, vrátane JAR repackage (`backend/target/f02-verify-before-timestamp-guard.log`).
Počas tohto behu záverečná kontrola našla a doplnila úzky guard vzniku execution časov a štyri SQL
varianty. Preto tento úspech ešte nepokrýva poslednú zmenu; konečný verify musí mať 1 166 prípadov.

V ďalšom úplnom behu s 50 novými SQL prípadmi vznikla 21:47 CEST v
`PasswordResetIntegrationTest.twoConcurrentConfirmationsCanSucceedOnlyOnce` chyba už vo fixture:
DriverManagerDataSource → PostgreSQL JDBC → `java.net.BindException: Address already in use: getsockopt`.
Nie je to odmietnutie V18 ani zlyhanie SQL invariantu; tento beh napriek tomu nie je úspešný verify.
Windows kontrola o 21:47 zaznamenala 5 159 TCP TIME_WAIT spojení a dynamický rozsah 49152–65535
(16 384 portov). To podporuje vyšetrenie lokálneho TCP správania po opakovaných testoch,
ale nedokazuje presnú príčinu ani úplné vyčerpanie portov. Socket-directory workaround bol aktívny;
tento TCP connect error sa nesmie vydávať za vyriešený zmenou adresára. OS nastavenia sa nemenia.
Po dobehnutí a cleanup nasleduje nový celý verify, nie iba samostatný recheck neúspešného testu.
Tento beh skončil 21:50 CEST po 8:49 min: **1 166 testov, 0 failures, 1 error, 0 skipped,
BUILD FAILURE** (`backend/target/f02-verify-bind-failure.log`, `f02-bind-verify-summary.json`).
Všetkých 50 nových SQL prípadov prešlo; počty všetkých 28 pôvodných sád zodpovedali baseline 1 116.
19/19 Hikari poolov sa zatvorilo, bez forced JVM shutdown, zvyšných Testcontainers alebo backend
Maven/Surefire procesov. Po ukončení bolo ešte 4 879 TIME_WAIT spojení; pred opakovaním sa čaká
na ich pokles, bez zmeny OS nastavení alebo pridávania retry do produkcie/testov.
O 21:51 bol počet TIME_WAIT 2 021, o 21:52 už 94; potom sa spustil nový celý verify s rovnakým
Windows workaroundom a nezmenenými zdrojmi. Samostatný úspešný recheck sa nepoužíva ako dôkaz.

### Konečný úplný verify – 24. 10. 2026, 22:01 CEST

**BUILD SUCCESS, exit 0, 1 166 testov, 0 failures, 0 errors, 0 skipped**, 8:41 min.
Prešiel aj JAR a Spring Boot repackage. Príkaz z backend bol `./mvnw.cmd -B -ntp verify`,
s procesovým `JAVA_TOOL_OPTIONS` pre `jdk.net.unixdomain.tmpdir` na krátku 8.3 cestu `target/nio`
podľa README. Produkčná DB, Compose volume ani globálne nastavenia Windows/JVM sa nemenili.

| Dôkaz | Výsledok |
|---|---|
| Surefire XML | 29 sád, 1 166 prípadov, všetky úspešné |
| Pôvodný F01 baseline | všetkých 28 sád / 1 116 prípadov, 0 rozdielov v počtoch; negatívne fixtures upravené vyššie uvedeným spôsobom |
| Nová SQL sada | 50/50 úspešných, reálny PostgreSQL 17.11 a taxido_app |
| Súbehy | dva Driver/one Booking, CANCEL vs ACCEPT, COMPLETE vs ABORT a priamy cancel/reservation writer prešli |
| Migrácie | čistá V1–V18, 11 reprezentatívnych V17–V18 histórií, validate/repeat a bezpečné zastavenie chybnej histórie prešli |
| Hikari | 19 štartov / 19 riadnych shutdownov |
| PostgreSQL/Testcontainers | po dobehnutí automatického Ryuk cleanupu o 22:01:54 CEST 0 označených kontajnerov vrátane PostgreSQL/Mailpit/Ryuk; bez manuálneho prune/delete |
| JVM | bez forced shutdown, nových Surefire dump/dumpstream alebo zvyšného backend Maven/Surefire procesu |
| BindException v konečnom behu | 0; predchádzajúci samostatný neúspešný beh je zdokumentovaný vyššie |
| SHA-256 | 144 chránených pôvodných súborov, 0 zmien: Java produkcia, V1–V17, historický audit a F01 report |

Strojové dôkazy v ignorovanom `backend/target`: `f02-verify.log`, `f02-verify-results.json`,
`f02-verify-summary.json`, `f02-protected-hashes.json`, `f02-changed-paths.json`, Surefire XML.
Neúspešné a priebežné behy ostali oddelené v uvedených logoch; konečný úspech je jeden celý verify.

### Stav odovzdania a ďalší krok

F02 je implementovaný v rozsahu uvedenej matice a runtime kontraktu. Autorizácia a serverový
pôvod časov zostávajú aplikačné; historické NULL výnimky, dôveryhodný schema owner a Offer-only
mutácie F03 majú explicitné hranice vyššie. Nové runtime lock poradie nevzniká, univerzálna
bezdeadlockovosť ľubovoľného priameho SQL sa nesľubuje. Zistený Windows TCP BindException zostáva
otvorená lokálna infra diagnostika; úspešný opakovaný celý beh nedokazuje opravu jeho príčiny.

Git zostáva **No commits yet on main**, bez stagingu alebo automatického commitu/checkpointu.
Odporúčaný ďalší krok je review V18 a read-only preflight na reprezentatívnej neprodukčnej V17
kópii, vrátane operátorského rozhodnutia o legacy upozorneniach. Produkčná migrácia sa nevykonala.
F03/F04, payment, React, Android ani legacy systém sa nemenili; práca sa po F02 zastavuje.
