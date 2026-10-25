# Driver Arrival & Booking ARRIVED – etapa 3D.1

Projekt: `C:\Users\Sebastián Šatan\source\repos\TAXIDO1.0`, 24. 10. 2026.
Nadväzuje na [Booking State Machine](booking-state-machine.md), [Bookings](bookings-implementation.md),
[Dispatch acceptance](dispatch-acceptance-implementation.md), [Drivers/Vehicles](drivers-vehicles-implementation.md)
a [backend README](../../backend/README.md). Architektonické podklady target-architecture/domain-modules
zostávajú historickým návrhom; konkrétny synchrónny koordinátor vodičských operácií je Dispatch.

## Workflow a vlastníctvo

Arrival je **manuálne potvrdenie prideleného vodiča**, nie nezávisle overený fyzický príchod.
Nevzniká GPS dôkaz, geofencing, automatický príchod, začatie jazdy ani čakací poplatok.

Dispatch vlastní rezerváciu a vyhľadanie vlastnej aktívnej objednávky. Zo živej Identity session
a aktuálnej DRIVER roly odvodí Driver profil; nepreberá ho od klienta. Vyberie iba jeho ACTIVE
rezerváciu. Bookings vlastní jediný state machine, status, `arrived_at`, serverový Clock a transition audit.
Drivers poskytuje zámok a aktuálne overenie APPROVED profilu. Cudzie repositories/doménové entity
sa neimportujú, Dispatch repository nevykonáva Booking SQL a Bookings neimportuje Dispatch.

Príkaz `DispatchService.arrive(bookingId)`:

1. Overí živú identitu/DRIVER rolu a nájde vlastnú ACTIVE rezerváciu pre daný Booking.
2. Zamkne účet vodiča FOR NO KEY UPDATE a cez existujúce Bookings aplikačné rozhranie Booking.
3. Znovu overí živú identitu/rolu, zamkne a refreshne Driver a vyžaduje APPROVED profil.
4. Znovu načíta vlastnú ACTIVE rezerváciu pod Booking zámkom.
5. Zavolá MANDATORY `BookingService.arrive`. Tá znovu overí aktéra/rolu, používa už držaný Booking
   zámok a porovná reservation ID/Driver/Booking s nemenným ASSIGN auditom.
6. Pre ASSIGNED pečiatkuje serverový čas na mikrosekundy; nesmie byť pred časom acceptance.
   Jediný BookingStateMachine musí povoľovať ASSIGNED → ARRIVED.
7. Podmienené UPDATE mení iba status a arrived_at, vyžaduje ASSIGNED a pôvodný NULL arrived_at.
   Vloží ARRIVE/DRIVER_ARRIVED audit s tým istým časom, účtom, Driver ID a reservation ID.
8. Spoločný commit potvrdí čas, status aj audit. Chyba ktoréhokoľvek zápisu rollbackne všetko.

Vozidlo pochádza z pôvodnej rezervácie. Jej existujúci composite deferred FK viaže Booking, Driver,
Vehicle a pôvodnú ACCEPTED ponuku; Booking audit FK viaže rezerváciu aj skutočný Driver/Account.
Aktuálny administratívny DriverVehicleAssignment nie je dôkaz prijatej jazdy a neprepisuje jej vozidlo.
Arrival nemení assignment, ponuku ani rezerváciu. Ich identifikátory, časy, ACTIVE stav a história zostávajú.
Nevzniká ďalšia rezervácia ani Dispatch audit; vzniká iba jeden nový Booking transition audit.

## API a read model

| Endpoint | Kontrakt |
|---|---|
| POST `/api/v1/drivers/me/bookings/{bookingId}/arrive` | DRIVER, vlastná aktívna rezervácia, ASSIGNED alebo oprávnený retry ARRIVED; prázdne telo alebo `{}` |
| GET `/api/v1/drivers/me/active-booking` | DRIVER, vlastná objednávka z jedinej ACTIVE rezervácie, podporované stavy ASSIGNED/ARRIVED/IN_PROGRESS |

Obe odpovede používajú 200, Cache-Control: no-store a `DriverBookingView`:

```json
{
  "bookingId": "<own Booking UUID>",
  "status": "ARRIVED",
  "arrivedAt": "<server Instant>",
  "startedAt": null,
  "driverId": "<authenticated Driver profile UUID>",
  "vehicleId": "<accepted reservation Vehicle UUID>",
  "stops": [
    {"position": 0, "kind": "PICKUP", "latitude": 48.1, "longitude": 17.1},
    {"position": 1, "kind": "DROPOFF", "latitude": 48.4, "longitude": 17.4}
  ]
}
```

Súradnice v príklade sú iba ilustrácia DTO. Runtime vracia nemennú skutočnú trasu zo svojho Booking
snapshotu: PICKUP, prípadné VIA a DROPOFF podľa position, s pôvodnou presnosťou potrebnou na obsluhu
prijatej jazdy. Aktuálny model nemá samostatné adresné texty; nové adresy sa nevymýšľajú.
ASSIGNED má arrivedAt=null; po potvrdení GET obsahuje uložený čas. Nevystavuje sa všeobecná história.
Odpoveď neobsahuje Account/Customer/Quote/Reservation/Offer ID, kontakty zákazníka, cenu,
interné audity, credentials alebo sessions. DriverBookingView aj Stop majú obmedzené toString.

GET nemá klientom určiteľné Booking/Driver ID. Query UUID iného vodiča nemení výber vlastnej rezervácie.
POST ownership je súčasťou SQL filtra pred mutáciou; cudzí/neexistujúci Booking alebo chýbajúca ACTIVE
rezervácia majú rovnaké 404 BOOKING_NOT_FOUND. GET bez vlastnej aktívnej jazdy vracia 404 ACTIVE_BOOKING_NOT_FOUND.
Podporovaný read model nenahrádza acceptance idempotency response ani Customer BookingView.

Neznáme POST polia vrátane driverId, vehicleId, status, arrivedAt a reservationId sú 400 INVALID_REQUEST;
neplatné UUID/JSON tiež 400, nevhodný Content-Type 415. Nepodporovaný stav alebo neplatný čas je
409 BOOKING_STATE_CONFLICT, nevyhovujúci profil 409 CANDIDATE_NOT_ELIGIBLE. Chyba úložiska používa
503 DISPATCH_UNAVAILABLE, DB integrita existujúce 409 OFFER_STATE_CONFLICT podľa spoločného Dispatch handlera.
Všetky chyby majú `{status,code,message}` bez SQL/tokenov alebo citlivých údajov.

Pôvodné Spring Security filtre, Bearer autentifikácia, cookie transport a CSRF zostávajú zachované.
Anonymný GET je 401; anonymný POST bez CSRF môže dostať existujúce 403 ešte pred autentifikáciou.
CUSTOMER a ADMIN bez DRIVER nemajú prístup. DRIVER+ADMIN stále potrebuje vlastnú rezerváciu
a vyhovujúci Driver profil. Žiadny admin override, nová CSRF výnimka ani CORS zmena.

## Autorizácia po acceptance a bezpečný retry

Pre **POST vrátane retry** je potrebný aktuálny aktívny overený účet, živá session, DRIVER rola
a APPROVED Driver profil. SUSPENDED/PENDING/REJECTED profil nový arrival ani retry nevykoná.
Ak suspension vyhrá Account/Driver zámky prvá, arrival po čakaní refreshne profil a vráti 409.
Ak arrival commitne prvá, neskoršia suspension ponechá ARRIVED, pôvodný čas a rezerváciu.

GET je čítanie vlastnej už prijatej jazdy: pri platnom účte/session/DRIVER role zostáva dostupný aj
pozastavenému vodičovi, aby vedel načítať svoje existujúce pridelenie. Odobratie roly, deaktivácia účtu
alebo revokácia/expirácia session zastavia obe API. Rezervácia sa tým neuvoľní a nevzniká ABORTED workflow.

Offline stav, neskoršia zmena administratívneho assignmentu alebo Vehicle approval/activity nemenia
autorizáciu k pôvodnej rezervácii. Arrival nerobí novú dispatch eligibility ani nové priradenie zdrojov;
zaznamenáva manuálne potvrdenie existujúceho pridelenia. Operačné riešenie neskoršej straty spôsobilosti
a oprávnené ukončenie zostávajú samostatnou etapou. Arrival tento stav nevydáva za schválenie štartu jazdy.

Rovnaký oprávnený vodič pri už ARRIVED Bookingu dostane pôvodný uložený čas a konzistentný snapshot.
Nemení sa timestamp, audit, reservation ani jej ID; netreba ďalší Idempotency-Key. Cudzí vodič dostane
404 aj pri retry. Pri chýbajúcej/released rezervácii retry zlyhá. Pri neskoršom IN_PROGRESS/COMPLETED/
CANCELLED/ABORTED stave sa POST nevráti na ARRIVED a vráti 409. Od 3D.2 GET podporuje IN_PROGRESS
a oba časy; terminálne neskoršie stavy tento minimálny GET nepodporuje. Customer creation replay a pôvodný acceptance replay zostávajú samostatné pôvodné výsledky.

## Transakcia a presná lock hierarchy

Jedna Spring READ_COMMITTED read-write transakcia v Dispatch; Bookings.arrive a Drivers.lockForBookingAction
vyžadujú existujúcu transakciu cez MANDATORY. JDBC a JPA používajú pôvodný datasource/transaction manager.
Žiadne REQUIRES_NEW, asynchrónna konzistencia, globálny Java lock ani externé sieťové volanie v transakcii.

Arrival používa iba potrebnú podmnožinu 3C.2 hierarchie:

**Account vodiča FOR NO KEY UPDATE → Booking FOR UPDATE → Driver PESSIMISTIC_WRITE + refresh
→ nezamykajúca revalidácia ACTIVE rezervácie → Booking UPDATE a append-only audit/FK kontroly → commit.**

Je iba jeden Account; viac Account ID sa teda nezamyká. Netreba Customer Account, pretože arrival
nemení zákaznícke údaje ani nevyžaduje opätovnú Customer eligibility. Existujúce lockForDispatch môže
načítať readiness kontext, ale arrival jeho SEARCHING/CUSTOMER readiness nepoužíva.
BookingService pri prechode používa ten istý už zamknutý Booking riadok, nezískava iný skorší zámok.
Po Driver nezamyká Account, Fleet, iný Booking ani Vehicle/Offer.

Arrival nezískava explicitné Fleet/Vehicle/Offer zámky; rezerváciu číta bez FOR UPDATE.
Insert auditu následne vykoná štandardné FK KEY SHARE kontroly vrátane rezervácie, v poslednej fáze
hierarchie. Arrival tieto zdroje nemení a nespolieha sa na ich aktuálnu prevádzkovú eligibility.
Reservation identity a prijatá ponuka sú immutable; runtime nemá
release UPDATE. Future release musí najprv zamknúť rovnaký Booking podľa existujúcej hierarchie,
potom príslušné zdroje a rezerváciu, nikdy Reservation → Booking. Preto sa nedá obísť ownership
kontrola počas budúcej autorizovanej zmeny rezervácie.

Account zámok serializuje Driver suspension a Identity writers. Jeho NO KEY UPDATE režim zostáva
kompatibilný s FK KEY SHARE kontrolami administračných auditov. Fleet writer môže čakať na Account,
ale arrival nečaká spätne na Fleet gate. Nezávislý Vehicle writer nemení rezervované Vehicle ID a arrival
naň nečaká. Test drží výlučný Fleet advisory gate počas úspešného arrival a potvrdzuje vynechanie tohto zámku.

Dve arrival požiadavky sa serializujú a druhá spracuje ARRIVED no-op. Cancellation naďalej zamyká
Customer Account → Booking, ale povoľuje iba SEARCHING; neprebije ASSIGNED/ARRIVED.
Booking expiration worker vyberá iba SEARCHING a Offer worker iba OFFERED; prijatú jazdu neexpirujú.
Od 3D.2 START RIDE používa rovnaký Booking zámok, validuje ARRIVED/arrival audit a ukladá
IN_PROGRESS/started_at/audit spolu. Arrival z IN_PROGRESS nesmie vrátiť nový úspech ani prepísať čas.
Podrobný kontrakt: [Start Ride](ride-start-implementation.md).

GET používa read-only REPEATABLE_READ transakciu: vlastná rezervácia, acceptance audit, status, čas
a stops pochádzajú z jedného DB snapshotu. Nie je to zámok, rezervácia ani garancia budúceho stavu
po odoslaní odpovede. Nasledujúci request po revokácii má opäť aktuálnu autorizáciu.

## Flyway V14, audit a runtime práva

`V14__booking_driver_arrival.sql` pridáva nullable arrived_at bez historického backfillu.
Pôvodné ASSIGNED Bookingy majú NULL. CHECK vyžaduje konečný čas >= created_at a povoľuje nenulový
čas iba v ARRIVED alebo už existujúcich neskorších/ukončovacích enum stavoch. ARRIVED vyžaduje nenulový čas.
Nepribúda prechod do žiadneho z týchto neskorších stavov. Umelo vložený historický ARRIVED bez času
nie je platným výstupom V13 acceptance; V14 takú nekonzistenciu odmietne namiesto vymyslenia času.

Auditný CHECK ponecháva CREATE/CANCEL/EXPIRE/ASSIGN a pridáva iba:

| Operation | From → to | Actor | Reason |
|---|---|---|---|
| ARRIVE | ASSIGNED → ARRIVED | DRIVER, skutočný Account/Driver a pôvodná reservation_id | DRIVER_ARRIVED |

Existujúci UNIQUE(booking_id,operation) vynucuje najviac jeden ARRIVE audit. Pôvodné audit FK,
partial UNIQUE odchodu zo SEARCHING, kapacitné UNIQUE/FK, immutable snapshots/stops/quote a audity
zostávajú zachované. Timestamp auditu je ten istý ako arrived_at; kontroluje sa aj integračne.
Nový prístupový vzor používa existujúci active-driver partial UNIQUE index rezervácie a Booking PK,
preto V14 nepridáva ďalší index ani Ride tabuľku.

Jediný nový runtime grant je UPDATE(arrived_at) na booking. Existujúce UPDATE(status) ostáva;
ostatné Booking stĺpce sú bez UPDATE. Audity iba SELECT/INSERT, rezervácie stále iba SELECT/INSERT,
bez runtime DELETE/DDL/TRUNCATE. V1–V13 sa nemenia. Migrácie iba v izolovaných Testcontainers DB,
bez produkčnej migrácie alebo automatickej zmeny trvalého Compose volume.

## Legacy podklad a otvorené riziká

Read-only preskúmané iba `TAXIDO/deployment/subdomains_20261001/driver/vodic.php:1060–1114`,
akcia arrive_pickup. Zamyká objednávku a kontroluje id_vodic, ale PRIJATA mení na VYKONAVANA
a nastavuje datum_startu. Príchod dopĺňa ako text driver_arrived_pickup a následne zapisuje aj
VYKONAVANA → VYKONAVANA log a CAKA_NASTUP/ARRIVED_PICKUP cestový event. Tento tok mieša arrival
so štartom a nemá nový samostatný arrived_at kontrakt. Nový backend preberá zámer manuálneho potvrdenia,
nie tieto stavové/logovacie pravidlá. Žiadny legacy zápis alebo produkčné volanie sa nevykonalo.

ARRIVED zostáva deklarácia vodiča bez GPS overenia a bez potvrdenia zákazníka. Automatické no-show,
čakanie/poplatky, notifikácie, začatie/dokončenie jazdy, platby a release sú mimo rozsahu.
Treba samostatne definovať postup dispečingu pri suspension už prideleného vodiča/vozidla; kapacita
zostáva úmyselne blokovaná. Serverový Clock pri návrate pred acceptance spôsobí 409 bez backdatingu.
Pred produkciou zostáva potrebná kontrola existujúcich dát a meranie trvania transakcií a čakania na zámky.

## Overenie a pripravenosť na 3D.2

JUnit/Spring Security, reálny HTTP a PostgreSQL 17.11/Testcontainers. Fixture používa skutočné approval,
quote → Booking → Offer acceptance flows, izolované tarify a lokálny OSRM mock, bez produkčných služieb.
Testy kontrolujú DB status/čas/audity, byte-for-byte reservation/assignment a immutable snapshoty,
vlastníctvo, neplatné stavy, retry po zavretí TCP socketu, Bearer/cookie/CSRF, rollback po zlyhaní auditu,
V13 → V14 upgrade s historickým ASSIGNED Bookingom/ACCEPTED ponukou/ACTIVE kapacitou a runtime práva.
Súbehy používajú latches/bariéry a pg_blocking_pids; oba poradia suspension/arrival sa overujú pod
skutočnými zámkami, bez náhodných oneskorení. Pôvodné acceptance/cancellation/expiration testy zostávajú.

Reprodukcia z backend: `.\mvnw.cmd -B -ntp verify`, Docker a existujúci Windows NIO workaround z README.
Log: `backend/target/ride-arrival-verify.log`, reporty `backend/target/surefire-reports/`.
Výsledok úplného overenia je v backend README a na konci tohto reportu.
Pre 3D.2 je pripravený jednoznačný ARRIVED stav, nemenný čas a stále ACTIVE pôvodná rezervácia.
START RIDE pribudol v 3D.2 bez zásahu do arrived_at/kapacity; COMPLETED/ABORTED a release zostávajú samostatnou úlohou. Bez Git commitu, zmien React/Android/legacy.

Záverečné overenie 24. 10. 2026, 12:33 CEST: Maven `verify` **BUILD SUCCESS**, **823 testov,
0 failures, 0 errors, 0 skipped**, vrátane Spring Boot repackage. Zachovaných všetkých 777 pôvodných
scenárov v 24 sadách s rovnakým počtom v každej sade + 46 nových arrival integračných scenárov.
Všetky súbehové kontroly prešli; V1–V13 majú zhodné SHA-256 s východiskovým stavom.
Strojové porovnanie reportov a hashov: `backend/target/ride-arrival-verification.json`.
Staršie checksum/migračné očakávania sú na V14, historický V12→V13 test ostáva výslovne na V13.
V10 snapshot projekcia oddeľuje nový null arrived_at od pôvodných hodnôt. Staršie testovacie fixtures
nepodporovaných stavov dopĺňajú pri ARRIVED čas požadovaný novým CHECK; scenáre zostávajú zachované.

## Nadväzujúca etapa 3D.2

[Start Ride](ride-start-implementation.md) pridáva ARRIVED → IN_PROGRESS a samostatný started_at.
Obe vodičské mutácie používajú lockAssignedBooking a Drivers.lockForBookingAction s pôvodnou approval politikou.
GET teraz vracia aj startedAt (NULL pred START) a IN_PROGRESS. ARRIVE retry po START zostáva 409,
arrival timestamp/audit a pôvodná ACTIVE rezervácia sa nemenia. Pri súbehu rozhodujú tie isté Account/Booking zámky.
Žiadne automatické uvoľnenie, meter, platba alebo dokončenie jazdy.

Etapa 3D.2, 24. 10. 2026: Maven `verify` **BUILD SUCCESS**, **875 testov, 0 failures/errors/skipped**,
823 pôvodných + 52 START scenárov. SHA-256 V1–V14 nezmenené. Pri shutdown po testoch vznikol Surefire/Hikari
timeout; úplný výsledok, diagnostika a kontrakt: [Start Ride](ride-start-implementation.md).
