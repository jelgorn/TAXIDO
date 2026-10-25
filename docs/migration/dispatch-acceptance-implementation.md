# Atomic Driver Acceptance & Capacity Reservation – etapa 3C.2

Projekt: `C:\Users\Sebastián Šatan\source\repos\TAXIDO1.0`, 24. 10. 2026.
Nadväzuje na [Dispatch Offers](dispatch-offers-implementation.md), [Booking state machine](booking-state-machine.md),
[Bookings](bookings-implementation.md), [Drivers/Vehicles](drivers-vehicles-implementation.md), [Fleet](fleet-implementation.md)
a [backend README](../../backend/README.md). Architektonické návrhy target-architecture/domain-modules sú historické podklady;
aktuálny konkrétny koordinátor acceptance je Dispatch, bez spätnej závislosti Bookings na Dispatch.

## Vlastníctvo a transakcia

`DispatchService.accept(offerId)` je synchronný use case v jednej Spring READ_COMMITTED transakcii.
JPA aj JDBC používajú existujúci datasource a transaction manager. Žiadne REQUIRES_NEW,
asynchrónne udalosti, HTTP/provider volania alebo druhý Booking state machine.

Dispatch vlastní Offer, kapacitnú rezerváciu, Offer audit a zneplatnenie konkurentov.
Bookings ako jediný vlastní status a transition audit. `BookingService.assignDriver` je MANDATORY aplikačné
rozhranie, overuje živého DRIVER aktéra a SEARCHING/CASH/aktívneho Customer/neuplynutý search deadline,
potom použije jediný BookingStateMachine, podmienené UPDATE a vlastný audit. Dispatch neimportuje Booking
repository ani domain a nevykonáva SQL nad Booking. Bookings pre autorizáciu používa Identity.application;
neimportuje Dispatch. Rezervačný dôkaz v audite sa vynucuje medzimodulovým FK, nie importom cudzieho repository.

## Acceptance flow

1. Zo security contextu a aktuálnej Identity session/DRIVER roly sa odvodí vlastný Driver profil.
   SQL predbežného čítania obsahuje offer ID aj driver ID. Cudzia ponuka je rovnaká 404 ako neexistujúca.
2. Získa sa zdieľaný Fleet context lock, nezamykajúcimi čítaniami sa zistia immutable Account IDs.
3. Zamknú sa odlišné účty vlastníka Booking a vodiča v Java UUID poradí, potom cez Bookings Booking.
   Po čakaní sa znovu overí živá identita a vlastníctvo.
4. Ak ide o už ACCEPTED ponuku, vráti sa pôvodný výsledok jej rezervácie. Nevzniká ďalšia akcia ani audit.
5. Nové prijatie vyžaduje OFFERED, SEARCHING/readiness a serverové now < expires_at. Nečaká na worker.
6. Cez Drivers sa zamkne a refreshne Driver a cez Vehicles jeho aktuálne Vehicle. Znovu sa overí aktívny
   overený účet/DRIVER rola, APPROVED/online Driver, presný aktuálny assignment ID aj vehicle ID,
   APPROVED/active Vehicle, presná kategória a spoločná active Fleet alebo oba nezávislé zdroje.
7. Všetky ponuky Booking sa zamknú podľa PostgreSQL UUID poradia. Znovu sa overí stav vybranej ponuky,
   TTL, Booking readiness/deadline a živá identita. `confirmedAt` je serverový Clock s mikrosekundovou presnosťou.
8. Pod rodičovskými Driver/Vehicle zámkami sa overí obsadenosť a vloží ACTIVE rezervácia so serverovým UUID.
   Partial UNIQUE indexy sú konečná ochrana aj pred writerom, ktorý by vynechal Java kontrolu.
9. Offer prejde OFFERED → ACCEPTED a uloží sa DRIVER_ACCEPTED Offer audit.
10. Bookings vykoná SEARCHING → ASSIGNED a vloží DRIVER_ACCEPTED transition audit s rezerváciou a vodičom.
    Revaliduje aj deadline; jeho uplynutie počas čakania pred prechodom rollbackne celú acceptance.
11. Ostatné stále OFFERED ponuky rovnakého Booking prejdú na REVOKED/BOOKING_ASSIGNED so SYSTEM auditom.
    DECLINED/EXPIRED/REVOKED história sa neprepisuje.
12. Spoločný commit vrátane deferred FK potvrdí všetky záznamy. Chyba rezervácie, prechodu, ktoréhokoľvek
    auditu alebo commitu zruší všetky zápisy. Potvrdenie HTTP sa vytvorí až po návrate transakčného proxy.

Platnosť sa rozhoduje pod zámkami pri vykonaní prechodu, nie pri odoslaní odpovede. Commit alebo sieťová
odpoveď môže prísť po pôvodnom TTL; potvrdená jazda sa tým znovu neexpiruje. Quote expiry po vytvorení
Booking nie je search deadline. Cenový, kontaktný a route snapshot, stops aj quote väzba zostávajú nemenné.

## REST kontrakt a idempotencia

`POST /api/v1/drivers/me/offers/{offerId}/accept`, prázdne telo alebo `{}`. Vyžaduje autentifikovaného
DRIVER; DRIVER+ADMIN stále prijíma iba vlastnú ponuku. Samostatné ADMIN override API neexistuje.
Žiadny klientsky Booking status, Driver/Vehicle ID, cena, dôvod ani nový Idempotency-Key sa neprijíma.
Identitou operácie je trvalé offer ID a jeho adresát. Neznáme JSON polia sú 400 INVALID_REQUEST.

Úspech: HTTP 200, Cache-Control: no-store:

```json
{
  "bookingId": "<server Booking UUID>",
  "acceptedOfferId": "<own Offer UUID>",
  "status": "ASSIGNED",
  "driverId": "<authenticated Driver profile UUID>",
  "vehicleId": "<server Vehicle UUID>",
  "confirmedAt": "<server Instant>"
}
```

Nejde o druhé Booking status pole v databáze; ASSIGNED je pôvodný výsledok acceptance.
Retry rovnakej ACCEPTED ponuky vracia rovnaké ID a čas bez novej rezervácie alebo auditu, aj po TTL,
offline/suspension/zmene administratívneho assignmentu. Naďalej vyžaduje živú session a aktívnu DRIVER rolu.
Iná ponuka už priradeného Booking dostane 409, nie druhý prechod ASSIGNED → ASSIGNED.
Budúce Ride lifecycle zmeny nesmú meniť historický acceptance výsledok.

Chyby zachovávajú `{status,code,message}`: existujúce 401/403 pre autentifikáciu/role/CSRF,
404 OFFER_NOT_FOUND, 409 OFFER_NOT_ACTIONABLE/CANDIDATE_NOT_ELIGIBLE/CAPACITY_UNAVAILABLE,
409 BOOKING_STATE_CONFLICT pri neskoršej strate pripravenosti a OFFER_STATE_CONFLICT pri DB integrite,
400 INVALID_REQUEST, 415 UNSUPPORTED_MEDIA_TYPE, 503 DISPATCH_UNAVAILABLE pri chybe úložiska.
Anonymný POST bez CSRF môže dostať existujúce 403 pred autentifikáciou.
Bearer a web cookie používajú pôvodné filtre; cookie POST vyžaduje CSRF, zmiešané transporty sú odmietnuté.
SQL, credentials, surové tokeny ani zákaznícke kontakty sa do chyby/logovania nepridávajú.

Driver GET detail aj zoznam po commite ukazujú ACCEPTED alebo REVOKED a actionable=false pre daný Booking.
Pri iných Bookingoch rovnakého obsadeného Driver/Vehicle sa OFFERED projektuje ako
REVOKED/CAPACITY_UNAVAILABLE; reconciliation ho môže trvalo uzavrieť. GET je nezamykajúca aktuálna
projekcia, nie rezervácia. Operácia accept vždy opakuje autoritatívne kontroly pod zámkami.
Nepribudla push notifikácia ani garancia doručenia.

## V13 a kapacitný model

`V13__atomic_dispatch_acceptance.sql` rozširuje Offer a jeho audit o ACCEPTED/DRIVER_ACCEPTED,
REVOKED dôvody BOOKING_ASSIGNED/CAPACITY_UNAVAILABLE a Booking audit o ASSIGN/DRIVER/DRIVER_ACCEPTED.
Booking enum/stĺpec už ASSIGNED poznal; rozšíril sa jediný aplikačný state machine.
V1–V12 sa nemenia. PostgreSQL názov pôvodného viacstĺpcového lifecycle CHECK je `dispatch_offer_check2`;
ostatné pôvodné časové/preview constraints zostávajú zachované.

| dispatch_capacity_reservation | Pravidlo |
|---|---|
| id | serverový UUID PK |
| booking_id / driver_id / vehicle_id | NOT NULL, FK na existujúce entity, ON DELETE RESTRICT |
| accepted_offer_id | NOT NULL, trvalý UNIQUE; technický retry nevytvorí ďalší záznam |
| accepted_offer_status | GENERATED ALWAYS ACCEPTED, klient/runtime ho neurčuje |
| status | ACTIVE alebo historický RELEASED |
| created_at | serverový konečný timestamptz |
| released_at | ACTIVE vyžaduje NULL; RELEASED konečný čas >= created_at |

Partial UNIQUE `dispatch_capacity_active_booking_idx`, `dispatch_capacity_active_driver_idx` a
`dispatch_capacity_active_vehicle_idx` vynucujú najviac jednu ACTIVE rezerváciu každého zdroja.
Históriu pokrývajú samostatné booking/driver/vehicle+created_at+id indexy.
Composite deferred FK viaže offer ID, Booking, Driver, Vehicle a ACCEPTED stav; nemožno commitnúť
rezerváciu cudzej kombinácie alebo ešte OFFERED ponuky. Odložené overenie umožňuje vložiť rezerváciu
pred prechodom Offer v jednej transakcii, nikdy v samostatnom commite.
Partial UNIQUE na dispatch_offer(booking_id) WHERE status='ACCEPTED' dodatočne chráni jediného víťaza.
Reassign/re-offer po prijatí táto etapa nepodporuje.

Booking audit obsahuje actor_account_id, actor_driver_id a reservation_id. Composite FK Driver/Account
vynucuje, že DRIVER aktér je skutočne účtom daného profilu; composite FK Reservation/Booking/Driver
viaže dôkaz rezervácie na prechod. CUSTOMER aktéri zostávajú viazaní na vlastníka cez generovaný
customer_actor_account_id. Pôvodné audity nemenia ID, aktéra, čas ani pôvodné hodnoty. Existujúci
partial UNIQUE na odchod zo SEARCHING a jeden odchod z OFFERED zostávajú zachované.

Runtime `taxido_app`: rezervácie iba SELECT/INSERT, bez akéhokoľvek UPDATE/DELETE/DDL/TRUNCATE.
Ponuky naďalej iba pôvodné úzke lifecycle UPDATE práva; audity iba SELECT/INSERT.
Booking iba existujúce UPDATE(status), bez snapshot/deadline/identity oprávnení.
Migračný účet nie je runtime účet. Migrácie sa spúšťajú výlučne v izolovaných Testcontainers DB;
trvalý Compose volume alebo produkcia vyžadujú samostatné explicitné migrate/validate V1–V13.

## Presná lock hierarchy a konflikty

| Operácia | Poradie a hranica |
|---|---|
| Offer creation / decline / acceptance | Fleet shared advisory → odlišné Account UUID zoradené Java UUID.compareTo, FOR NO KEY UPDATE → Booking FOR UPDATE → Driver PESSIMISTIC_WRITE + refresh → Vehicle PESSIMISTIC_WRITE + refresh → Offer FOR UPDATE; viac Offer podľa PostgreSQL UUID ASC → kapacitný insert/indexy a audity → commit |
| Cancellation | Customer Account FOR UPDATE → Booking FOR UPDATE → podmienený prechod a audit; bez ďalších Fleet/Driver/Vehicle/Offer zámkov |
| Booking expiration | bounded Booking FOR UPDATE SKIP LOCKED → prechod/audit; bez následných Account/Fleet/Offer zámkov |
| Offer reconciliation/expiration/revocation | priority výber bounded kandidátov; ich Offer riadky podľa UUID ASC, FOR UPDATE SKIP LOCKED; iba nezamykajúce cudzie čítania a vlastné zápisy/audity |
| Driver approval/suspension/online | target Account → Driver + refresh → audit; acceptance drží rovnaký Account/Driver |
| Vehicle approval/activity/suspension | Vehicle + refresh → audit; acceptance drží rovnaký Vehicle |
| Administratívny assignment | Fleet exclusive advisory → target Account → Driver → Vehicle → assignment/história/audit |
| Fleet activity/affiliation/membership | Fleet exclusive advisory pred prípadnými Account/resource operáciami; scope sa po čakaní znovu overí |

Fleet shared/exclusive používa existujúci transaction advisory kľúč `812442901376`.
Zdieľaný režim povoľuje nezávislé Dispatch operácie súčasne; test dve nezávislé acceptance zastaví
v rezervácii na spoločnej bariére a obe úspešne prejdú. Neexistuje výlučný globálny Dispatch lock.
Organizačné zmeny a administratívne assignmenty stále potrebujú výlučný existujúci Fleet gate,
takže sa nemôžu vsunúť medzi kontrolu a commit acceptance. Fleet affiliation nemožno ukončiť pri
otvorenom administratívnom assignmente; autorizovaný presun musí najprv ukončiť assignment.
Testovaný je aj atómový endAssignment + endAffiliation pred commitom čakajúcej acceptance.
Dispatch pod zdieľaným gate nevolá administračných writerov a neupgraduje ho na výlučný režim.

Pred implementáciou boli vyhodnotené tri miesta možnej inverzie:

- Account → Booking pri cancellation zakazuje dodatočne získavať Account až po Booking. Acceptance získava oba účty vopred.
- Offer-only worker nesmie po Offer získavať Booking/Driver/Vehicle/Fleet zámky. Také volania nepribudli;
  výber priority a získanie viacerých Offer zámkov sú oddelené, aby bol ich poriadok jednotný.
- Vehicle admin môže pod Vehicle zámkom zapisovať audit s FK na účet prijímajúceho vodiča s ADMIN rolou.
  Account FOR UPDATE by blokoval FK KEY SHARE opačným smerom k čakajúcemu Vehicle. Dispatch preto
  používa FOR NO KEY UPDATE, kompatibilný s FK KEY SHARE, ale konfliktný s eligibility writermi.
  Pôvodné Identity lockAccount operácie sa nemenia; nový režim má samostatné úzke aplikačné rozhranie.

Aktuálne use cases zamykajú jedného Driver a jedno Vehicle; nevzniká batch/swap viac zdrojov.
Budúci use case s viacerými Driver/Vehicle musí pred prvým zámkom zostaviť a zoradiť všetky ID
rovnakého typu a dodržať Account → Booking → všetci Driver → všetky Vehicle → Offer poradie.
Žiadny current use case nesmie po Vehicle dodatočne získavať iného Driver alebo Account.

Pri A/B na rovnaký Booking rozhodne Booking zámok. Pri rôznych Bookingoch spoločné Account/Driver
alebo Vehicle zámky a partial UNIQUE zabránia dvojitej kapacite. Cancel vyhrávajúci prvý zanechá
CANCELLED bez rezervácie; acceptance vyhrávajúca prvá zanechá ASSIGNED a cancel dostane 409.
Expiration vyberá iba SEARCHING/OFFERED a preskočí uzamknuté riadky; po commite acceptance už nemá
čo expirovať. Decline/reconcile vyhrávajúce prvé zanechajú terminálnu ponuku, ktorú accept odmietne.
Admin zmena pred kontrolou sa revaliduje; neskoršia zmena spôsobilosti nemení prijatý Booking ani kapacitu.

## Nadväzujúci arrival 3D.1

[Driver Arrival](ride-arrival-implementation.md) pridáva manuálny ASSIGNED → ARRIVED,
serverový arrived_at, Booking audit a GET vlastného aktívneho Booking. Pôvodná rezervácia/Offer,
prijaté Driver/Vehicle ID, acceptance audit aj idempotency výsledok zostávajú zachované.
Arrival používa podmnožinu lock hierarchy Account vodiča FOR NO KEY UPDATE → Booking → Driver;
nezískava neskôr Fleet alebo Customer Account a nerobí nové kapacitné priradenie.
Aktívnu rezerváciu overuje Dispatch a dôkaz ASSIGN auditu Bookings, bez cudzieho repository alebo cyklu.
Pri suspension sa POST odmieta bez automatického uvoľnenia; GET vlastného pridelenia je pri živej DRIVER
identite dostupný. Role/account/session revokácia zastaví obe arrival API.

## Budúce uvoľnenie a zostávajúce riziká

RELEASED je pripravený dátový stav, bez runtime práva alebo verejného release API. Budúci autorizovaný
use case dokončenia/ukončenia jazdy musí zamknúť rovnaký Booking a zdroje v tejto hierarchii,
overiť jediný Booking lifecycle, v spoločnej transakcii zmeniť Booking, auditovať dôvod a uvoľniť
iba jeho ACTIVE rezerváciu so serverovým released_at. Vyžaduje samostatnú implementáciu a migráciu
úzkych UPDATE práv; history zostáva zachovaná a retry nesmie uvoľniť inú jazdu.

Offline, zavretá aplikácia, expirácia session alebo spotrebovanie Offer kapacitu neuvoľňujú.
Neexistuje automatický timeout prijatej jazdy, zákaznícke storno po ASSIGNED, IN_PROGRESS,
COMPLETED/ABORTED API, GPS matching, automatický výber vodiča, platby ani provízie.
Manuálne ARRIVED API pribudlo v 3D.1 bez release alebo štartu jazdy.

Zostávajúce konkrétne obmedzenia: globálny shared/exclusive Fleet gate môže pri organizačných zmenách
dočasne blokovať nesúvisiace prijatia; rovnaký Customer účet serializuje svoje konfliktné use cases.
Treba merať contention, trvanie transakcií a reconciliation backlog pred zmenou granularít.
Nezamykajúci GET nie je garantovaný budúci snapshot. Admin suspension/deactivation po prijatí môže
zneplatniť prevádzkovú spôsobilosť, ale zachová ASSIGNED a rezerváciu; operačné ukončenie jazdy patrí
do budúceho lifecycle. Produkčné timeouty, retencia, presnejší predaccept preview a pilotné zapnutie
zostávajú nerozhodnuté. Každý budúci writer musí rešpektovať lock hierarchy; DB constraints samy
nenahrádzajú autorizáciu ani celý business flow. Automatický deadlock retry sa nepridáva.

## Overenie

`DispatchAcceptanceIntegrationTest`: 67 scenárov, reálny HTTP/Spring Security a PostgreSQL 17.11 cez
Testcontainers s migration/runtime rolami. Zahŕňa oboch víťazov serializovaných administračných zmien,
Fleet removal, nezávislé paralelné prijatia, skutočné pg_blocking_pids lock waits a tri súbežné
kapacitné UNIQUE konflikty. Synchronizácia používa bariéry/latches a pozorovaný PostgreSQL stav,
nie náhodné časové oneskorenia. Výsledky kontrolujú finálne Booking/Offer stavy, väzby,
počty ACTIVE rezervácií a auditov aj absenciu čiastočných zápisov.

Overený je retry po zavretí TCP socketu bez čítania odpovede, TTL/deadline pred workerom,
cookie/CSRF/Bearer/RBAC/IDOR, zlyhanie rezervácie aj oboch auditov vrátane konkurenta,
deferred FK pri commite, runtime oprávnenia a upgrade V12 → V13 s uloženými ponukami,
stornovaným Booking a auditmi bez zmeny ich historických hodnôt.
Staršie migračné očakávania/checksum fixture sa posúvajú na V13, pôvodné scenáre sa neodstraňujú.
Historický test zakazujúci samotný accept endpoint teraz kontroluje zákaz ADMIN override;
state matrix obsahuje tri implementované hrany, bez ASSIGNED → ASSIGNED.

Reprodukcia z backend: `.\mvnw.cmd -B -ntp verify`, Docker engine a Windows NIO workaround z README.
Celkový výsledok overenia a počty pôvodných sád sú uvedené v backend README.
Log: `backend/target/dispatch-acceptance-verify.log`, reporty `backend/target/surefire-reports/`.
Bez Git commitu, zmeny legacy/React/Android, produkčných služieb alebo trvalého Compose volume.

Záverečné overenie 24. 10. 2026, 12:13 CEST: Maven `verify` **BUILD SUCCESS**, **777 testov,
0 failures, 0 errors, 0 skipped**, vrátane Spring Boot repackage. Zachovaných 710 pôvodných scenárov
v 23 sadách s rovnakým počtom v každej sade + 67 nových acceptance scenárov. Všetky súbehové kontroly prešli.
SHA-256 V1–V12 zostali nezmenené. Strojový výsledok porovnania s východiskovým stavom:
`backend/target/dispatch-acceptance-verification.json`. Implementácia poskytuje atómový ASSIGNED
základ pre ďalšiu Ride Execution etapu; vykonávanie jazdy a uvoľnenie kapacity zostávajú samostatnou úlohou.

Etapa 3D.1, 24. 10. 2026: Maven `verify` **BUILD SUCCESS**, **823 testov, 0 failures/errors/skipped**.
Zachovaných 777 pôvodných + 46 arrival integračných; SHA-256 V1–V13 nezmenené. Arrival nemení ACTIVE kapacitu,
acceptance výsledok ani historické audity. Kontrakt a súbehy: [Driver Arrival](ride-arrival-implementation.md).

## Nadväzujúca etapa 3D.3: autorizované uvoľnenie

[Complete Ride](ride-completion-implementation.md) implementuje jediný release use case pri
IN_PROGRESS → COMPLETED. V16 rozšíri runtime o UPDATE(status,released_at,release_reason) rezervácie,
ale trigger a odložené FK vyžadujú úplný completion/release/audit doklad v spoločnej transakcii.
Neexistuje samostatný release endpoint. ACCEPTED Offer a reservation ID/Booking/Driver/Vehicle/
acceptedOffer/createdAt zostávajú nemennou históriou. V13 SQL sa nemení.

COMPLETE: Account → Booking → Driver → pôvodné rezervované Vehicle → Reservation → audity,
kompatibilne s acceptance hierarchiou. ACTIVE partial UNIQUE zostávajú zachované.
Riadené testy oboch poradí acceptance a COMPLETE pre rovnakého vodiča aj Vehicle iným vodičom
potvrdzujú, že nová kapacita vznikne až po completion commite. Predtým accept dostane CAPACITY_UNAVAILABLE;
po commite znovu overí aktuálnu eligibility. COMPLETE neaktivuje vodiča, vozidlo alebo Fleet.
Historický COMPLETE retry používa pôvodnú RELEASED rezerváciu a nedotkne sa novej ACTIVE jazdy.
Suspension/identity obmedzenia nemajú recovery bypass. COMPLETED nemení cenu ani neznamená PAID.

## Nadväzujúca etapa 3D.4: administratívny recovery

[Administrative Recovery](ride-recovery-implementation.md) uvoľní pôvodnú ACTIVE rezerváciu pri
ADMIN rozhodnutí ASSIGNED/ARRIVED/IN_PROGRESS → ABORTED s dôvodom RIDE_ABORTED.
Všetky ID/created_at, accepted Offer a pôvodná história sa zachovajú. Neexistuje verejný všeobecný release.
V17 nerozširuje stĺpcové reservation práva; existujúci guard/constraints rozšíri o nový autorizovaný dôvod.

Distinct ADMIN a pôvodný Driver Accounts sa zamknú deterministicky v rovnakom Java UUID poradí
FOR NO KEY UPDATE pred Bookingom, potom Driver, pôvodné Vehicle a Reservation. Bez neskorého
Fleet/Account/Offer locku. Riadené testy oboch poradí novej acceptance rovnakého Driver aj rovnakého
Vehicle iným Driverom dokazujú jeden ACTIVE záznam a použitie uvoľnenia až po commite.
Nová acceptance znovu vyžaduje aktuálnu eligibility; recovery neaktivuje pôvodného suspended/offline
vodiča ani vozidlo/Fleet. Historický retry nezasiahne neskoršiu ACTIVE jazdu.
V13–V16 zostávajú nezmenené, ACTIVE partial UNIQUE sa zachovávajú a audity sú append-only.
