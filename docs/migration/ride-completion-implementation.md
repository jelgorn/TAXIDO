# Complete Ride & Atomic Capacity Release – etapa 3D.3

Pracovný a Git root: `C:\Users\Sebastián Šatan\source\repos\TAXIDO1.0`.
Java 21, Spring Boot 4.1.2, PostgreSQL 17.11, Flyway V16. Nadväzuje na
[acceptance](dispatch-acceptance-implementation.md), [arrival](ride-arrival-implementation.md),
[START](ride-start-implementation.md) a [stavový automat](booking-state-machine.md).

## Povinná diagnostická brána

Pred implementáciou sa nezmenených **875 testov** spustilo znovu. Všetky prešli, ale Surefire
opäť po 30 sekundách vynútene ukončil testovaciu JVM pri shutdown. Pôvodný dump
`backend/target/surefire-reports/2026-10-24T13-02-20_025-jvmRun1.dump` zachytil
SpringApplicationShutdownHook čakajúci v HikariPool.shutdown/awaitTermination.
Nový log je `backend/target/completion-shutdown-reproduction.log`.

Príčina: všetkých 17 SpringBootTest integračných tried malo class-scoped PostgreSQL Testcontainer,
ale ich Spring kontexty sa ukladali v cache. Po zastavení jednotlivých databáz zostali ich Hikari pooly
a web servery živé až do shutdown JVM. Medzibehový jcmd dump
`backend/target/completion-shutdown-mid-suite-threads.log` ukázal vlákna skorších Tomcat/Hikari
kontextov po ukončení príslušných kontajnerov. Pooly sa pokúšali obnoviť spojenia na už zastavené DB;
hromadné zatváranie prekročilo Surefire limit. Testové executory používali try-with-resources,
OSRM mock zatváral server/executor a provider AutoCloseable; chýbajúce zatvorenie týchto executorov
sa nepotvrdilo. Nepridával sa nový proces ani externá služba.

Oprava je testová: `@DirtiesContext(classMode=AFTER_CLASS)` na každej kontajnerovej Spring triede,
vrátane novej completion sady. Spring zatvorí kontext/pool po triede, ešte pred zastavením jej DB.
Bez zmeny timeoutov, počtu pripojení, produkčnej konfigurácie, fork exit kontrol alebo preskočených testov.

Samostatná diagnostická kontrola pred business zmenami: **875/0 failures/0 errors/0 skipped,
BUILD SUCCESS**, 17 pool štartov a 17 riadnych shutdown completed. Bez connection-refused/validation
varovaní, vynúteného JVM shutdown alebo zostávajúcich Maven/fork procesov a dočasných kontajnerov.
Log `backend/target/completion-shutdown-fixed-verify.log`; strojový dôkaz
`backend/target/completion-shutdown-diagnostic.json`. Existujúce nesúvisiace Docker služby sa nemenili.
Tým bola brána splnená pred implementáciou COMPLETE.

## Workflow a vlastníctvo

Jediná nová hrana je **IN_PROGRESS → COMPLETED** v existujúcom BookingStateMachine.
Nevzniká Ride tabuľka ani druhý automat. DispatchService.completeRide je synchronný orchestrátor
s jednou Spring READ_COMMITTED transakciou. Bookings.completeRide má MANDATORY propagation,
vlastní Booking status, completed_at a COMPLETE audit. Dispatch repository vlastní rezerváciu
a nový dispatch_capacity_release_audit. Moduly používajú cudzie application rozhrania;
Dispatch nepíše Booking SQL a Bookings nezávisí od Dispatch. Žiadne REQUIRES_NEW,
async uvoľnenie, AFTER_COMMIT callback alebo externé HTTP počas držania zámkov.

1. Aktuálna autentifikovaná DRIVER identita sa odvodí z existujúcej session/SecurityContext.
2. Predbežné vlastné historické reservation čítanie obmedzí IDOR; nevyžaduje ACTIVE, lebo retry je RELEASED.
3. Pod spoločnými zámkami sa znovu overí účet/session/rola, APPROVED Driver profil a vlastná rezervácia.
4. Accepted Offer musí mať totožný Booking/Driver/Vehicle, ACCEPTED status, responded_at zhodný
   s reservation.created_at a zodpovedajúci driver acceptance audit. Existujúci kompozitný FK zostáva.
5. Bookings vyžaduje ASSIGN audit rovnakého Driver/reservation s časom reservation.created_at,
   ARRIVE a START audity zhodné s arrived_at/started_at a chronologickú históriu.
6. Pri IN_PROGRESS + ACTIVE Bookings zapíše podmieneným UPDATE COMPLETED a serverový Clock čas,
   potom COMPLETE/DRIVER_COMPLETED_RIDE audit. Dispatch zmení tú istú rezerváciu na RELEASED,
   released_at=completed_at, release_reason=RIDE_COMPLETED a vloží jeden release audit.
7. Overí sa úplná release receipt. Commit potvrdí všetky odložené FK. Až potom môže odpoveď oznámiť úspech.

Chyba ktoréhokoľvek zápisu alebo commit constraint rollbackne celý status, completed_at,
release aj oba nové audity. História prijatia, arrival, start, pôvodná rezervácia a snapshoty zostávajú.

## REST a čítanie

`POST /api/v1/drivers/me/bookings/{bookingId}/complete`, Bearer alebo existujúca web cookie + CSRF.
Prázdny objekt `{}` alebo chýbajúce telo. Neznáme polia sa odmietajú: klient neurčuje Driver/Vehicle ID,
status, časy, reservation, cenu ani platbu. Server neakceptuje admin override alebo cudzí Driver.
Bez požiadavky na nový Idempotency-Key; jedna operácia je viazaná na konkrétny Booking a jeho históriu.

Odpoveď 200 s `Cache-Control: no-store`:

```json
{
  "bookingId": "<booking-UUID>",
  "status": "COMPLETED",
  "arrivedAt": "<server UTC time>",
  "startedAt": "<server UTC time>",
  "completedAt": "<server UTC time>",
  "driverId": "<assigned-driver-UUID>",
  "vehicleId": "<original-reserved-vehicle-UUID>",
  "completed": true
}
```

Interné reservation/offer/account ID, audity, kontakt, token, SQL a cena sa nevystavujú.
Chyby používajú existujúce jednotné handlery:

| Situácia | Výsledok |
|---|---|
| vlastníctvo rezervácie chýba, cudzí/neexistujúci Booking | zhodné 404 BOOKING_NOT_FOUND |
| nevhodný stav alebo neúplný historický doklad | 409 BOOKING_STATE_CONFLICT |
| conditional release nezasiahne riadok | 409 CAPACITY_STATE_CONFLICT, celý rollback |
| profil PENDING/SUSPENDED | 409 CANDIDATE_NOT_ELIGIBLE, aj pri retry |
| account/role/session/CSRF | existujúce 401/403; anonymný POST bez CSRF 403 |
| nesprávne UUID/JSON alebo neznáme polia | 400; nevhodný Content-Type 415 |
| DataAccess chyba | 503 DISPATCH_UNAVAILABLE; rollback bez citlivých detailov |
| DataIntegrity chyba | existujúce 409 OFFER_STATE_CONFLICT; rollback |

Zákaznícky `GET /api/v1/bookings/{id}` vracia lifecycle arrivedAt, startedAt a completedAt, ak existujú.
Read-only REPEATABLE_READ drží status a samostatne načítané časy v jednom konzistentnom snapshote.
Creation idempotency naďalej vracia pôvodnú SEARCHING odpoveď; nové nullable polia sa v nej neemitujú.
Driver `GET /api/v1/drivers/me/active-booking` filtruje iba ACTIVE reservation, takže dokončenú jazdu
vracia ako 404. Ak vodič prijal ďalšiu jazdu, GET ukáže túto novú jazdu. Nepridáva sa history ani release API.

## Časy, retry a kapacita

`created_at <= reservation.created_at <= arrived_at <= started_at <= completed_at = released_at`.
Clock časy sa normalizujú na PostgreSQL mikrosekundy. COMPLETE pred started_at sa odmietne;
rovnaký okamih je prípustný. Žiadny client timestamp. CompletedAt je manuálna deklarácia vodiča,
nie nezávislé overenie GPS alebo hotovostná platba.

Retry musí stále prejsť živou identitou, DRIVER rolou, APPROVED profilom a vlastníctvom.
Vyhľadáva **pôvodnú historickú RELEASED rezerváciu podľa Booking/Driver**, pôvodný accepted Offer,
ASSIGN/ARRIVE/START/COMPLETE históriu a release audit so zhodným actor/time/reason. Vyžaduje
COMPLETED/RELEASED, nenulový pôvodný completed_at a zhodný released_at. Samotný COMPLETED enum nestačí.
Nevytvára audit, nemení časy a neuvoľňuje novú aktívnu rezerváciu vodiča. Strata TCP odpovede je bezpečná.

Reservation ID, Booking/Driver/Vehicle/acceptedOffer ID a created_at zostávajú nemenné.
Pôvodný Offer je ACCEPTED. Rezervácia sa nemaže ani nereaktivuje; po uvoľnení sa zachová v histórii.
Partial UNIQUE pre ACTIVE Booking/Driver/Vehicle prestanú zahŕňať riadok až po transakčnom uvoľnení.
Ďalšia acceptance znovu overí aktuálnu eligibility, online, assignment aj Fleet. COMPLETE nikoho
nenastaví online a neaktivuje či neschváli Vehicle/Driver/Fleet.

## Zámky a linearizácia

Presné poradie COMPLETE vrátane historického retry:

`Account FOR NO KEY UPDATE → Booking FOR UPDATE → Driver PESSIMISTIC_WRITE + refresh
→ pôvodné rezervované Vehicle PESSIMISTIC_WRITE + refresh → vlastná Reservation FOR UPDATE → zápisy/audity`.

Account je skutočný driver account, Vehicle je z rezervácie, nie dnešné administratívne pridelenie.
Bookings si ten istý už držaný Booking zámok opätovne použije v MANDATORY volaní; nejde o nový skorší zámok.
Predbežné čítania nedržia iné row locks. COMPLETE nezískava Fleet gate, customer Account ani Offer locks.
Tým zostáva podmnožinou acceptance hierarchie
`Fleet shared → sorted Accounts FOR NO KEY UPDATE → Booking → Driver → Vehicle → sorted Offers → Reservation/Audit`.
Arrival/START zostávajú `Account → Booking → Driver`. Admin assignment používa Fleet exclusive pred
Account/Driver/Vehicle; suspension Account pred Driver. Vehicle admin serializuje na Vehicle.
Audit FK KEY SHARE na account je kompatibilný s Account NO KEY UPDATE; nepridáva sa neskorý Account writer lock.

Booking zámok serializuje lifecycle. Account/Driver a pôvodný Vehicle bránia acceptance použiť uvoľnenie
pred jeho commitom; pri inej identite a tom istom Vehicle sa acceptance zablokuje na Vehicle.
Podmienený status/release UPDATE je rozhodovací zápis, **externý linearizačný bod je úspešný commit**
všetkých štyroch faktov. Pri rollbacku zostáva pôvodná ACTIVE kapacita. Žiadny globálny Java synchronized,
nový deadlock retry alebo náhodný Thread.sleep.

## V16 a databázové poistky

V1–V15 sa nemenia. V16 pridáva completed_at, release_reason, release audit a úzke runtime granty:
`UPDATE(completed_at)` na Booking a `UPDATE(status,released_at,release_reason)` na reservation;
nový audit iba SELECT/INSERT. Bez broad UPDATE, DELETE, DDL, TRUNCATE alebo trigger-control grantov.

- CHECK completed_at je finite, >=started_at, started_at nenulový a status COMPLETED.
  V14/V15 naďalej vynucujú zvyšok časovej reťaze.
- Booking trigger chráni potvrdené runtime arrival/start časy a povolí prvý completed_at iba z IN_PROGRESS.
  Po completed_at je status a celá časová reťaz nemenná. Runtime INSERT aj UPDATE COMPLETED bez času sa odmietne.
- Reservation trigger povoľuje nové INSERT iba ACTIVE a UPDATE iba ACTIVE → RELEASED s RIDE_COMPLETED.
  Chráni všetky historické ID a created_at pre každého používateľa, aj bežného migration ownera.
  RELEASED sa nedá reaktivovať, prepisovať alebo znovu uvoľniť. Existujúci CHECK vyžaduje finite
  released_at>=created_at. ACTIVE má NULL release_reason.
- Booking audit CHECK obsahuje COMPLETE, z IN_PROGRESS do COMPLETED, DRIVER actor a pevný reason.
  Existujúce UNIQUE(booking_id,operation) zaručuje jeden COMPLETE; kompozitné actor/reservation FK zostávajú.
- Generated completion pointer + odložený FK vyžaduje COMPLETE audit pri nenulovom completed_at.
- COMPLETE audit má odložený kompozitný FK na tú istú RELEASED rezerváciu, Driver/Booking,
  released_at=occurred_at a RIDE_COMPLETED.
- Generated release pointer + odložený FK vyžaduje release audit pri novom RIDE_COMPLETED release.
- Release audit má UNIQUE(reservation_id), Driver/Account FK, pevný RIDE_COMPLETED dôvod,
  finite čas a odložené FK na RELEASED rezerváciu aj COMPLETED Booking s tým istým časom.

Tento uzavretý graf odložených FK umožní zápisy v jednej transakcii, ale odmietne pri commite
COMPLETED s ACTIVE reservation, release bez COMPLETED Bookingu alebo chýbajúci/nesúvisiaci audit.
Generated polia neumožnia runtime zmeniť očakávaný status/reason. Kompozitné UNIQUE slúžia FK dôkazu;
tri existujúce ACTIVE partial UNIQUE zostávajú poslednou kapacitnou poistkou. DB nenahrádza živú autorizáciu.

Historické výnimky: pred V16 existoval enum COMPLETED a RELEASED, ale nie implementovaný dokončovací
use case. Existujúci owner-imported COMPLETED môže mať NULL completed_at a historické RELEASED NULL
release_reason. Migrácia nevymýšľa udalosti, časy ani dôvody. Nový runtime takýto výsledok nevytvorí
a API ho nepovažuje za úspešný retry. Neúplnú históriu treba samostatne preskúmať; automatický backfill/recovery
nie je súčasťou etapy. DDL owner je naďalej privilegovaná migračná dôveryhodná hranica, nie runtime účet.

## Súbehy a overenie

`RideCompletionIntegrationTest`: reálny HTTP/Spring Security, PostgreSQL Testcontainers, runtime/migration
roly a celý izolovaný quote → Booking → Offer → ACCEPT → ARRIVE → START → COMPLETE proces.

Riadené latch testy overujú skutočné lock waits cez pg_blocking_pids a konečný stav DB:

- dve COMPLETE: prvá transakcia potvrdí výsledok, druhá vráti tú istú historickú receipt;
- oba poradia COMPLETE/START retry: žiadna regresia, pôvodný started_at;
- oba poradia ďalšej acceptance rovnakého vodiča aj rovnakého Vehicle iným Driverom:
  predošlý víťaz acceptance dostane CAPACITY_UNAVAILABLE, po completion commite môže bezpečne zopakovať;
  completion víťaz uvoľní kapacitu až pri commite a čakajúci accept uspeje;
- suspension v oboch poradiach: ak vyhrá suspend, COMPLETE zlyhá bez release; ak vyhrá COMPLETE,
  jeho commit platí, neskorší retry už suspend neobíde;
- oba poradia vehicle deactivation a assignment výmeny: pôvodné rezervované Vehicle sa zachová,
  žiadna implicitná reaktivácia; nezávislá Fleet deaktivácia môže commitnúť počas COMPLETE;
- Fleet exclusive gate nezablokuje COMPLETE, ktorý nepotrebuje dnešnú dispatch eligibility;
- customer GET drží snapshot aj cez paralelný completion commit;
- zlyhanie po skutočnom release UPDATE, Bookings audite alebo Dispatch audite rollbackne všetko.

Kontroly počas dvoch držaných HTTP transakcií používajú samostatné migration testové spojenie;
vyžiadanie tretieho spojenia z dvojpripojového runtime test poolu by zastavilo samotný latch test.
Pool ani timeout sa kvôli tomu nezväčšoval. Testy nepotrebujú náhodné sleep ako dôkaz poradia.

Ďalej: TCP response loss, historický retry aj s novou ACTIVE jazdou, všetky nevhodné stavy,
chýbajúce/nezhodné acceptance/arrival/start doklady, neúplná legacy release receipt, vlastníctvo,
Bearer/cookie/CSRF/mixed-transport, nové security obmedzenia aj pri retry, client field injection,
Clock hranice, nemenné snapshots/CASH, FK commit rollback, úzke práva, immutable IDs/časy,
V15 → V16 s uloženým IN_PROGRESS aj starým neúplným COMPLETED/RELEASED bez vymyslených údajov.
Architektonický test zahŕňa aj SQL vlastníctvo novej release audit tabuľky.

Reprodukcia z backend: `.\mvnw.cmd -B -ntp verify`, Docker engine a existujúci Windows NIO workaround
z [README](../../backend/README.md). Celý log: `backend/target/ride-completion-verify.log`.
Záverečné overenie 24. 10. 2026, 16:21 CEST: Maven `verify` **BUILD SUCCESS**, exit 0,
**966 testov, 0 failures, 0 errors, 0 skipped**, vrátane Spring Boot JAR repackage.
Zachovaných všetkých **875 pôvodných scenárov v 26 sadách**, rovnaký počet v každej sade;
pridaných **91 COMPLETE integračných scenárov**. Všetky riadené súbehy, rollbacky a end-to-end flow prešli.
SHA-256 **V1–V15 zostali nezmenené**. Aktuálne startup/checksum očakávania sú V16;
historické V12→V13, V13→V14 a V14→V15 upgrade testy zostávajú na svojich výslovných cieľoch.
Staré pozitívne release fixtures teraz používajú skutočný ARRIVE/START/COMPLETE flow;
negatívne kontroly neautorizovaného release zostávajú zachované.

**18 pool štartov a 18 riadnych shutdown completed**, bez connection-refused/validation varovaní,
Surefire forced-exit alebo zostávajúcich Maven/fork JVM. Dočasné PostgreSQL a Ryuk kontajnery sa
odstránili automaticky; nesúvisiace služby zostali nedotknuté.
Strojové dôkazy: `backend/target/ride-completion-verification.json` a
`backend/target/ride-completion-process-check.json`. Kompletný log:
`backend/target/ride-completion-verify.log`. JAR: `backend/target/taxido-backend-0.1.0-SNAPSHOT.jar`.

## Legacy, platby a otvorené hranice

Read-only overený `TAXIDO/deployment/subdomains_20261001/driver/vodic.php`, finish_order od 1203:
legacy zamyká vlastnú PRIJATA/VYKONAVANA objednávku, podmieneným UPDATE nastaví UKONCENA a NOW,
loguje finish_by_driver, DORAZIL_CIEL a dopĺňa jazdy/distance/duration. Pri tomto bloku sa nachádza
výpočet z GPS alebo haversine fallback a ďalšie údaje jazdy. Nový model z toho preberá iba potrebu
vlastníctva, podmieneného prechodu a transakcie; preskočenie START, druhá Ride evidencia,
GPS/fallback výpočty, pricing a automatické billing správanie sa nepreberajú. Žiadna legacy DB operácia.

**COMPLETED != PAID.** Payment method ostáva CASH. PriceQuote, tarifa, cena, pôvodná plánovaná trasa,
zákaznícky kontakt/snapshot aj creation response sa nemenia. Nevzniká prijatie hotovosti, doplatok,
taxameter, settlement alebo platobná udalosť. Budúci Payments modul musí mať vlastné overené pravidlá.

Pozastavený Driver alebo zrušená identita nedokončí jazdu a kapacita zostáva konzistentne ACTIVE.
Budúci administratívny recovery/ABORTED proces musí riešiť dôvod, aktéra, audit a atómový release;
teraz neexistuje skrytý bypass. Otvorené zostávajú recovery pri strate oprávnení, pravidlá ukončenia
pri nehode/no-show, retencia histórie a prevádzkové merania záťaže/latencie pri paralelných zápisoch.
Každý nový writer musí dodržať túto lock hierarchy. Manuálne potvrdenie nedokazuje fyzický koniec jazdy.

Bez Git commitu, produkčnej migrácie, zmeny legacy, React, Android alebo trvalého Compose volume.
Etapa sa končí overením; ABORTED/recovery, platby a GPS/matching sa automaticky nezačínajú.

## Nadväzujúca etapa 3D.4

[Administrative Recovery](ride-recovery-implementation.md) dopĺňa ADMIN-only ASSIGNED/ARRIVED/
IN_PROGRESS → ABORTED so samostatným rozhodnutím a RIDE_ABORTED release v jednej transakcii.
Štandardný COMPLETE naďalej vyžaduje živého oprávneného APPROVED vodiča; suspension bypass sa doň nepridáva.
COMPLETED sa nikdy nemení na ABORTED, aborted_at a completed_at sa nevyskytujú súčasne.
Súbeh COMPLETE/ABORT skončí jediným platným terminálnym dokladom a jedným release.

V17 rozšíri V16 graf o administratívny aktér/rozhodnutie a spoločný generated terminal release čas;
pôvodné completion receipt, Driver/Account FK, audity a časové pravidlá zostávajú chránené.
ABORT retry má povinný ADMIN-scoped Idempotency-Key a nikdy sa nevydáva za COMPLETE retry.
Historický V15→V16 test je výslovne na V16; aktuálny startup/checksum reťazec je V1–V17.
V1–V16 SQL sa nemenia. Pricing/Payments sa recovery nedotkne; ABORTED ani COMPLETED nie sú PAID.
