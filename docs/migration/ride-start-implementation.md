# Start Ride & IN_PROGRESS – etapa 3D.2

Projekt: `C:\Users\Sebastián Šatan\source\repos\TAXIDO1.0`, 24. 10. 2026.
Podklady: [architektúra](target-architecture.md), [domény](domain-modules.md),
[Booking State Machine](booking-state-machine.md), [Bookings](bookings-implementation.md),
[acceptance](dispatch-acceptance-implementation.md), [arrival](ride-arrival-implementation.md)
a [backend README](../../backend/README.md).

## Výsledné správanie a vlastníctvo

Pridaný je iba **ARRIVED → IN_PROGRESS**. Začatie je manuálne potvrdenie prideleného vodiča,
nie nezávislý dôkaz fyzického nástupu alebo jazdy. Žiadny GPS/geofencing trigger, meter, platba,
čakací poplatok, COMPLETED/ABORTED alebo release workflow.

Bookings naďalej vlastní jediný state machine, status, arrived_at/started_at a transition audit.
Dispatch koordinuje príkaz a overuje vlastnú ACTIVE rezerváciu. Identity dodáva aktuálny účet,
session a DRIVER rolu. Drivers poskytuje APPROVED profil pod zámkom. Vehicles/Fleet si zachovávajú
profily a organizačné pravidlá. Dispatch repository nemení Booking a Bookings neimportuje Dispatch;
medzimodulové volania používajú iba verejné application rozhrania, bez cyklických závislostí.

## START workflow a čas

1. `DispatchService.startRide(bookingId)` zo security contextu odvodí účet a Driver profil.
2. SQL filtrom booking_id/driver_id/status=ACTIVE overí vlastnú existujúcu rezerváciu.
3. Získa Account FOR NO KEY UPDATE → Booking FOR UPDATE → Driver PESSIMISTIC_WRITE + refresh.
   Po čakaní znovu overí živú identitu, DRIVER rolu a APPROVED profil a opätovne načíta rezerváciu.
4. MANDATORY `BookingService.startRide` overí aktéra/rolu a dôkaz priradenia cez ASSIGN audit,
   actor_driver_id a reservation_id. Používa ten istý už držaný Booking zámok.
5. Prvý START vyžaduje ARRIVED, arrived_at a skutočný ARRIVE audit rovnakého vodiča/rezervácie
   s časom zhodným s arrived_at. Samotná klientská deklarácia alebo chýbajúci audit nestačia.
6. Injektovaný Clock vytvorí started_at s mikrosekundovou presnosťou. Čas pred arrived_at je
   409 BOOKING_STATE_CONFLICT; rovnaký okamih je povolený. Čas Android/web klienta sa nepoužíva.
7. Jediný BookingStateMachine musí povoľovať ARRIVED → IN_PROGRESS. Podmienené UPDATE vyžaduje
   ARRIVED, pôvodný started_at=NULL a arrived_at<=now, mení iba status a started_at.
8. Bookings vloží START audit s rovnakým serverovým časom a reason DRIVER_STARTED_RIDE.
9. Spoločný commit potvrdí prechod/čas/audit. Výnimka rollbackne všetky zápisy; zostáva ARRIVED,
   pôvodný arrived_at, ACTIVE rezervácia a žiadny started_at/START audit.

ArrivedAt zostáva manuálne potvrdený príchod, StartedAt je samostatné manuálne potvrdenie začiatku.
Pôvodná cena, kontakty, trasa/stops, quote väzba a idempotency creation snapshot sa nemenia.
PriceQuote sa neaktualizuje, CASH zostáva iba payment_method. Neexistujúci payment-status model
sa nevymýšľa; START neoznačuje hotovosť za zaplatenú a nezakladá platobnú transakciu ani vyúčtovanie.

## REST a aktívny Booking

`POST /api/v1/drivers/me/bookings/{bookingId}/start`, autentifikovaný DRIVER, prázdne telo alebo `{}`.
Neprijíma Driver/Vehicle ID, status, arrivedAt/startedAt, reservation ID, cenu alebo payment status.
Unknown fields a neplatné UUID/JSON sú 400 INVALID_REQUEST; nevhodný Content-Type 415.
ADMIN bez DRIVER nemá override; DRIVER+ADMIN naďalej potrebuje vlastnú rezerváciu a APPROVED profil.

Úspech 200, Cache-Control: no-store, existujúci `DriverBookingView` rozšírený o startedAt:

```json
{
  "bookingId": "<own Booking UUID>",
  "status": "IN_PROGRESS",
  "arrivedAt": "<original server Instant>",
  "startedAt": "<server start Instant>",
  "driverId": "<authenticated Driver profile UUID>",
  "vehicleId": "<original accepted Vehicle UUID>",
  "stops": [
    {"position": 0, "kind": "PICKUP", "latitude": 48.1, "longitude": 17.1},
    {"position": 1, "kind": "DROPOFF", "latitude": 48.4, "longitude": 17.4}
  ]
}
```

Súradnice príkladu iba ilustrujú DTO. Runtime stops používajú pôvodné objekty
position/kind/latitude/longitude, nie nové dáta alebo klientsku trasu.
DTO neodhaľuje Account/Customer/Quote/Reservation/Offer ID, audity, credentials, cenu ani platobné údaje.
`GET /api/v1/drivers/me/active-booking` naďalej vyberá iba vlastnú ACTIVE rezerváciu a teraz podporuje
ASSIGNED, ARRIVED a IN_PROGRESS. Vracia oba časy (pred príslušným prechodom NULL), rezervované
Driver/Vehicle ID a pôvodné usporiadané stops v jednom read-only REPEATABLE_READ snapshote.
Nepribudla história jázd, všeobecný Ride API model ani generický PATCH status.

POST cudzích/neexistujúcich Bookingov alebo bez vlastnej ACTIVE rezervácie je rovnaká
404 BOOKING_NOT_FOUND. GET bez vlastnej aktívnej jazdy ostáva 404 ACTIVE_BOOKING_NOT_FOUND.
Nesprávny stav, chýbajúce potvrdenie arrival alebo neplatný čas je 409 BOOKING_STATE_CONFLICT;
nevyhovujúci profil 409 CANDIDATE_NOT_ELIGIBLE. Chyby úložiska používajú spoločný Dispatch handler:
503 DISPATCH_UNAVAILABLE, DB integrita 409 OFFER_STATE_CONFLICT. Tvar `{status,code,message}`
neobsahuje SQL, tokeny alebo PII. DTO má obmedzený toString.

Bearer, cookie session, aktuálne DB roly, odmietnutie zmiešaných transportov a web CSRF zostávajú
zachované. Nevzniká nová CSRF výnimka. Anonymný POST bez CSRF môže dostať pôvodné 403 pred auth;
CUSTOMER/ADMIN bez DRIVER majú 403. Žiadne nové externé služby alebo notifikácie.

## Idempotencia a pozastavený vodič

Rovnaký stále oprávnený vodič pri už IN_PROGRESS Bookingu dostane pôvodné arrived_at/started_at
a rovnaký snapshot bez nového UPDATE, auditu alebo rezervácie. Operáciu identifikuje vlastný Booking,
aktuálna rezervácia a stav; netreba nový Idempotency-Key framework. IN_PROGRESS → IN_PROGRESS nie je
nový povolený prechod state machine. Strata HTTP odpovede po commite nič neduplikuje.

Po COMPLETED/ABORTED/CANCELLED sa START nevráti na IN_PROGRESS a vráti 409, aj keby chybný alebo
budúci writer ponechal rezerváciu ACTIVE. Tieto neskoršie operácie sa teraz neimplementujú.
Opakovaný ARRIVE po úspešnom START je 409, neprepisuje arrived_at. Pôvodný acceptance retry stále
vracia svoj historický ASSIGNED výsledok; creation idempotency si zachováva pôvodnú odpoveď.

Aj retry vyžaduje aktívny overený účet, živú session, aktuálnu DRIVER rolu a APPROVED Driver profil.
SUSPENDED/PENDING/REJECTED nemajú bypass. Ak suspension commitne prvá, čakajúci START po refreshi
zlyhá bez zápisov. Ak START vyhrá Account/Driver zámky prvý, commitne pred suspension; neskoršia
suspension nevracia stav späť a nevytvára ABORTED. Pri platnej DRIVER identite môže pozastavený vodič
naďalej GETom čítať vlastné pridelenie, ale nemôže vykonať START/retry. Role/account/session revokácia
zastaví mutácie aj čítanie. Recovery už rezervovanej jazdy bude samostatný administratívny proces.

## Kapacita a administratívna zmena vozidla

START nevykonáva žiadny zápis do rezervácií, Offers alebo DriverVehicleAssignment. Pôvodný Driver,
Vehicle, Booking a accepted_offer_id zostávajú rovnaké, rezervácia ACTIVE a ponuka ACCEPTED.
Logout, session expiry, offline stav a výpadok siete kapacitu neuvoľnia. Existujúce partial UNIQUE
Booking/Driver/Vehicle a composite FK na ACCEPTED ponuku zostávajú konečnou DB poistkou.

Identifikovaná vlastnosť modelu: ADMIN môže ukončiť administratívny assignment a priradiť iné vozidlo
aj počas existujúcej rezervácie. Toto administračné priradenie označuje aktuálne používanie vozidla,
nie prepis už prijatej jazdy. Najmenšie riešenie integrity je nemenná autorita pôvodnej rezervácie:
START/GET nepoužívajú vehicleId z dnešného assignmentu. Reservation composite FK ju viaže na rovnaké
Vehicle ako prijatá ponuka a jej historický assignment; Booking audit viaže reservation ID a Driver.
Nové vozidlo preto nemôže presmerovať Booking. Ani pôvodné vozidlo ani vodič sa tým neuvoľnia pre
druhú jazdnú rezerváciu. Obidva poradia súbežnej zmeny assignmentu a START sú integračne testované.

Zákaz akejkoľvek administračnej zmeny by bol nové business pravidlo a širšia medzimodulová integrácia;
nepridáva sa. Rovnako sa zachováva arrival politika: offline alebo zmena Vehicle approval/activity
nemenia identitu pôvodnej rezervácie. START nie je opätovný Dispatch matching/eligibility proces;
vyžaduje aktuálne oprávneného vodiča a konzistentnú prijatú kapacitu. Prevádzkové riešenie neskoršej
straty spôsobilosti rezervovaného vozidla patrí k budúcemu recovery procesu.

## Jedna transakcia a overená lock hierarchy

Zdrojové poradie acceptance: FleetPolicy.lockDispatchContext (shared advisory) → odlišné zoradené
Account IDs cez IdentityAccountAccess.lockExistingAccountForDispatch (FOR NO KEY UPDATE) →
Bookings.lockForDispatch (Booking FOR UPDATE) → Drivers.lockForDispatch (Driver lock/refresh) →
Vehicles.lockForDispatch (Vehicle lock/refresh) → Offers podľa UUID → rezervácia/audity.

Arrival aj START používajú spoločnú konkrétnu prípravu `DispatchService.lockAssignedBooking`:

**Account vodiča FOR NO KEY UPDATE → Booking FOR UPDATE → Driver PESSIMISTIC_WRITE + refresh
→ revalidácia ACTIVE rezervácie → Bookings status/timestamp a audit/FK kontroly → commit.**

Sú to kompatibilné podmnožiny jednej hierarchie. Jediný účet nepotrebuje zoradenie viacerých ID;
Customer účet, Fleet, Vehicle ani Offer sa pre tieto príkazy explicitne nezamykajú. Po Driver sa
nezíska nový Account/Fleet/Booking zámok; Bookings opakovane používa ten istý už držaný Booking.
Insert auditu vykonáva štandardné FK KEY SHARE kontroly vrátane rezervácie v poslednej fáze.
NO KEY UPDATE zostáva kompatibilný s audit FK kontrolami; existujúci 3C.2 fix sa zachováva.

Obe verejné Dispatch operácie sú jedna READ_COMMITTED read-write transakcia. Bookings mutácie
a `Drivers.lockForBookingAction` sú MANDATORY, používajú pôvodný spoločný JPA/JDBC datasource
a transaction manager. Drivers pôvodná lockForArrival bola pomenovaná podľa oboch reálnych použití;
approval politika ani poradie zámkov sa nemenia. Žiadne REQUIRES_NEW, Java synchronized,
asynchrónny audit alebo HTTP/provider volanie pod databázovými zámkami.

Driver suspension má Account → Driver. Administratívny assignment má Fleet exclusive → Account
→ Driver → Vehicle. Ak čaká na START účet, START už nepotrebuje Fleet/Vehicle a nevzniká spätná hrana.
Ak admin vyhrá prvý, START počká na účet a potom refreshne Driver; rezervované vozidlo zostáva pôvodné.
Concurrent acceptance môže držať Fleet shared a čakať na účet START, ale START sa nevracia na Fleet.
Cancellation má Customer Account → Booking a iba SEARCHING; Booking worker vyberá iba SEARCHING,
Offer worker iba OFFERED. Neprebíjajú ARRIVED/IN_PROGRESS a kapacitu neuvoľňujú.
V novom START toku sa neobjavila ďalšia opačná lock hrana; pôvodné locking pravidlá sa nerozširujú.

## V15, historické dáta a oprávnenia

`V15__booking_ride_start.sql` pridáva nullable started_at bez backfillu. Platné existujúce SEARCHING,
ASSIGNED a ARRIVED z V14 zostávajú s NULL started_at, ich arrived_at, audity a snapshoty sa nemenia.
CHECK pre nenulový started_at vyžaduje konečný čas, neprázdny arrived_at, started_at>=arrived_at
a stav IN_PROGRESS alebo už existujúci neskorší enum stav COMPLETED/CANCELLED/ABORTED.
IN_PROGRESS vyžaduje started_at. Skutočný V14 flow IN_PROGRESS nevytváral; umelo vložený IN_PROGRESS
bez dôveryhodného času migrácia odmietne namiesto vymyslenia historického started_at.

Audit CHECK ponecháva všetky CREATE/CANCEL/EXPIRE/ASSIGN/ARRIVE kombinácie a pridáva:

| Operation | From → to | Actor | Reason |
|---|---|---|---|
| START | ARRIVED → IN_PROGRESS | DRIVER, skutočný Account/Driver a pôvodná reservation_id | DRIVER_STARTED_RIDE |

UNIQUE(booking_id,operation) zaručuje jeden START audit; ostatné FK a kapacitné partial UNIQUE sa nemenia.
Jediný nový runtime grant je UPDATE(started_at) na Booking. Žiadne broad UPDATE, audit UPDATE/DELETE,
capacity UPDATE/DELETE, DDL/TRUNCATE alebo Ride tabuľka. Existujúce PK/audit unique indexy pokrývajú
prístupový vzor, ďalší index netreba. V1–V14 zostávajú nezmenené. Migrácie iba v izolovaných test DB;
produkcia a trvalý Compose volume sa automaticky nemigrujú.

## Legacy podklad, testy a zostávajúce úlohy

Read-only analyzované iba relevantné časti `TAXIDO/deployment/subdomains_20261001/driver/vodic.php`:
execute_order okolo 820–872 zamyká PRIJATA/vodiča, mení na VYKONAVANA a používa
datum_startu=COALESCE(datum_startu,NOW()); môže doplniť aktuálne auto a založiť jazdy riadok.
start_trip okolo 1163–1197 pri VYKONAVANA ukladá poznámku/start event a samostatné jazdy.start_time,
GPS a auto cez COALESCE, bez jednej viditeľnej transakcie nad celým blokom. Tieto rozdielne start
významy sa nepreberajú. Nový START vyžaduje samostatné ARRIVED, má jeden serverový čas/audit,
nemení pôvodné vozidlo a nezakladá druhý stavový automat. Legacy DB ani produkčné služby sa nepoužili.

Testy používajú JUnit, Spring Security, reálny HTTP a PostgreSQL 17.11/Testcontainers, skutočný
quote → Booking → Offer → ASSIGNED → ARRIVED → START flow, izolované tarify a lokálny OSRM mock.
Overujú skutočné DB stavy, časy, audity, snapshoty a rezervácie vrátane rollbacku po už vloženom audite,
cookie/CSRF/Bearer/ownership, TCP response-loss retry a V14 → V15 upgrade s historickými dátami.
Latches/bariéry a pg_blocking_pids riadia paralelné START, ARRIVE retry, oba poradia suspension aj
zmeny administratívneho vozidla a druhú acceptance. Test partial UNIQUE overuje aj súbežný pokus
vložiť ďalšiu rezerváciu vozidla počas necommitnutého START. Bez náhodných oneskorení ako dôkazu poradia.

Otvorené: fyzický začiatok jazdy sa nezávisle neoveruje; recovery pozastavenej už rezervovanej jazdy,
prevádzkové pravidlá po strate Vehicle eligibility, retencia a meranie záťaže zostávajú samostatné.
Budúci COMPLETED/riadený ukončovací use case musí pod rovnakým Booking zámkom autorizovať prechod,
zapísať koncový čas/audit a až v spoločnej transakcii uvoľniť správnu rezerváciu. START na to nedáva API
ani runtime release práva. Pripravený je IN_PROGRESS, nemenné arrived_at/started_at a pôvodná ACTIVE kapacita.

Reprodukcia z backend: `.\mvnw.cmd -B -ntp verify` s Dockerom a Windows NIO workaroundom z README.
Log `backend/target/ride-start-verify.log`, reporty `backend/target/surefire-reports/`.
Bez Git commitu, zmien legacy/React/Android, produkčnej migrácie alebo automatického pokračovania na 3D.3.

Záverečné overenie 24. 10. 2026, 13:08 CEST: Maven `verify` **BUILD SUCCESS**, **875 testov,
0 failures, 0 errors, 0 skipped**, vrátane Spring Boot repackage. Zachovaných všetkých 823 pôvodných
scenárov v 25 sadách s rovnakým počtom v každej sade + 52 nových START integračných scenárov.
Riadené súbehy a úplný HTTP flow prešli. SHA-256 V1–V14 zostali zhodné s východiskovým stavom.
Strojové porovnanie: `backend/target/ride-start-verification.json`. Staršie migračné/checksum očakávania
sú na V15, historické V12→V13 a V13→V14 testy zostali výslovne na svojich cieľových verziách.
V10 snapshot projekcia oddeľuje nový NULL started_at; fixtures nepodporovaných stavov dodávajú
pre IN_PROGRESS konzistentné časy a pôvodný arrival test používa pre tento stav skutočný START.

Poznámka k testovacej infraštruktúre: po dokončení všetkých 875 testov a System.exit(0) Surefire
vynútene ukončil fork JVM po 30 sekundách shutdown čakania. Dump
`backend/target/surefire-reports/2026-10-24T13-02-20_025-jvmRun1.dump` zachytáva
SpringApplicationShutdownHook v HikariPool.shutdown/awaitTermination. Výsledky testov sú úplné,
Maven skončil úspešne a JAR sa zabalil; nejde o čakanie START transakcie. Usporiadanie zatvárania
cached testovacích Spring/Hikari kontextov a Testcontainers ostáva samostatnou infraštruktúrnou úlohou.
Nevykonala sa širšia zmena pôvodných integračných fixture lifecycle alebo produkčnej konfigurácie.

## Nadväzujúca etapa 3D.3

[Complete Ride](ride-completion-implementation.md) dopĺňa IN_PROGRESS → COMPLETED a synchronný
atómový release pôvodnej rezervácie. START sám kapacitu stále neuvoľňuje. Po COMPLETE jeho retry
nenájde ACTIVE rezerváciu (404); súbeh sa serializuje na Account/Booking bez regresie a prepísania started_at.
V16 chráni už potvrdené runtime arrival/start časy; pôvodný V15 SQL sa nemení.
Historický upgrade test V14 → V15 zostáva výslovne na V15; aktuálne startup/checksum očakávania sú V16.

Vyššie uvedený shutdown problém je v 3D.3 vyriešený: zopakoval sa nad nezmenenými 875 testami.
Cached Spring/Hikari kontexty prežívali class-scoped Testcontainers DB. DirtiesContext AFTER_CLASS
na každej kontajnerovej Spring sade zabezpečí uzavretie poolu pred zastavením DB.
Samostatný fix verify prešiel 875/0/0/0, 17 poolov sa riadne zavrelo bez Surefire kill a zvyšných procesov.
Timeouty ani testy sa nevypínali. Dôkazy a konečný completion verify sú v novom completion reporte.
