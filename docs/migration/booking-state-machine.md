# Booking State Machine – etapy 3B.2 až 3D.4

Pracovný aj Git root: vlastný checkout `<repo>`.
Nadväzuje na [Bookings 3B.1](bookings-implementation.md), [domény](domain-modules.md)
a [backend README](../../backend/README.md). Bookings je jediný vlastník stavu objednávky.

Aktuálny dispatch vytvára výlučne automatické ponuky s DB deadline 15 sekúnd.
V35 vyradila ADMIN recovery API a priamy runtime zápis `aborted_at`. V44 dopĺňa úzko
ohraničený Driver prechod podľa DEC-04. Lease, expiráciu a reconciliation opisuje
[ADR-003](../architecture/adr-003-postgis-automatic-dispatch.md).

Aktuálna tvorba je CARD-only: durable intent a serverom overené AUTHORIZED predchádza vzniku SEARCHING Bookingu.
WAITING_PAYMENT nie je nový implementovaný Booking tok. Presný kontrakt vlastní [payment lifecycle](../architecture/web-payment-intent-lifecycle.md)
a [ADR-004](../architecture/adr-004-card-only-gopay.md); pôvodné CASH create/recovery a ADMIN abort detaily nižšie sú historické etapy, nie aktuálna aktivácia.
V35/V36–V40 majú prednosť pred staršou maticou. [Aktuálna revízia a gates](../STATUS.md#cleanup-15).

## Storno a ukončenie podľa DEC-04

| Aktér | Serverový prechod | Dôkaz |
|---|---|---|
| Customer | SEARCHING → CANCELLED | Pôvodný owner cancel a jeden audit CANCEL |
| Driver | ASSIGNED alebo ARRIVED → ABORTED | Ten istý booking, Driver a vozidlo z ACCEPTED/ASSIGN, dôvod, čas `abortedAt`, audit ABORT a RELEASED kapacita |

Pri Driver abort Dispatch drží Account → Booking → Driver → pôvodné Vehicle → Reservation.
Bookings zapisuje stav, dôvod a čas. V44 ponecháva zákaz priameho zápisu `aborted_at` z runtime roly.
SQL funkcia vykoná povolenú hranu a odložené DB kontroly spoja audit, pôvodnú rezerváciu a release.
Payments rozhodne o kompenzácii v tej istej transakcii. Tracking a kontakt sa podľa existujúcich
stavových kontrol prestanú čítať a zapisovať. Nové priradenie vyžaduje samostatnú jazdu.

Driver POST s totožnou rezerváciou a dôvodom vráti pôvodné potvrdenie. Owner GET vykoná iba čítanie.
Konflikt pri inom dôvode, START, COMPLETE či oneskorenom ACCEPT rešpektuje už uloženú fázu.
Storno z IN_PROGRESS a incidentové ukončenie patria do otvoreného produktového rozhodnutia.
[Driver API a recovery](../product/android-driver-active-ride.md#predštartové-storno-demo-07) ·
[Platby](../architecture/web-payment-intent-lifecycle.md#states-settlement-and-compensation)

## Kanonické stavy a matica — historické etapy

WAITING_PAYMENT, SEARCHING, ASSIGNED, ARRIVED, IN_PROGRESS, COMPLETED, CANCELLED, EXPIRED, ABORTED.
Enum ani stavový stĺpec sa nezdvojujú v inom module.

| Pôvodný stav | Cieľ | Aktér a pravidlo | Stav implementácie |
|---|---|---|---|
| vznik | SEARCHING | CUSTOMER, vlastný platný nepoužitý quote, okamžité TAXI/CASH | existujúca tvorba 3B.1 |
| SEARCHING | CANCELLED | aktívny CUSTOMER, vlastník Booking | implementované 3B.2 |
| SEARCHING | EXPIRED | SYSTEM, neprázdny serverový deadline dosiahnutý podľa Clock | implementované 3B.2 |
| WAITING_PAYMENT | SEARCHING / CANCELLED / EXPIRED | platobná podmienka / oprávnené storno / samostatný potvrdený limit | iba návrh |
| SEARCHING | ASSIGNED | vlastná platná ponuka, aktuálne eligibility, atómová rezervácia Driver/Vehicle, DRIVER_ACCEPTED audit | implementované 3C.2 |
| ASSIGNED | ARRIVED | skutočne pridelený APPROVED vodič, živá DRIVER identita, ACTIVE rezervácia a acceptance audit | implementované 3D.1 |
| ASSIGNED | CANCELLED | oprávnené storno po pridelení | iba návrh |
| ASSIGNED | ABORTED | historická admin intervencia | historické záznamy, príkaz odstránený |
| ARRIVED | IN_PROGRESS | pridelený APPROVED vodič, ACTIVE rezervácia, ARRIVE dôkaz | implementované 3D.2 |
| ARRIVED | CANCELLED | oprávnené storno alebo no-show | iba návrh |
| ARRIVED | ABORTED | historická admin intervencia | historické záznamy, príkaz odstránený |
| IN_PROGRESS | COMPLETED | pridelený APPROVED vodič, úplná história, atómový release a dva audity | implementované 3D.3 |
| IN_PROGRESS | ABORTED | historická admin intervencia | historické záznamy, príkaz odstránený |
| COMPLETED / CANCELLED / EXPIRED / ABORTED | žiadny | terminálne, bez reaktivácie | bez ďalších operácií |

`BookingStateMachine.permits` eviduje deväť historicky definovaných hrán: tri zo SEARCHING,
ASSIGNED → ARRIVED, ARRIVED → IN_PROGRESS, IN_PROGRESS → COMPLETED a z ASSIGNED/ARRIVED/IN_PROGRESS do ABORTED. ARRIVED → ARRIVED ani IN_PROGRESS → IN_PROGRESS
nie sú nové prechody; retry spracúva služba osobitne bez mutácie.
Všetky ostatné, vrátane koncepčných budúcich hrán a neznámych hodnôt, nemajú vykonávacie API.
Opakovanie storna CANCELLED je úspešný no-op služby, nie nový stavový prechod.
Žiadny všeobecný changeStatus/PATCH ani verejné nastavenie EXPIRED neexistuje. Driver accept/decline/arrival/START/COMPLETE koordinuje Dispatch; Bookings.assignDriver, Bookings.arrive, Bookings.startRide a Bookings.completeRide vlastnia príslušné autorizované prechody.

## Customer storno a API

`POST /api/v1/bookings/{id}/cancel`, Bearer alebo existujúca web cookie + CSRF.
Vyžaduje živú session, aktívnu CUSTOMER rolu a vlastníctvo Booking. ADMIN ani DRIVER nemajú bypass.
Telo môže chýbať alebo byť prázdne `{}`; DTO nemá nastaviteľné polia. Status, Customer ID,
deadline, cena ani voľný dôvod sa neprijímajú. Dôvod auditu je serverový `CUSTOMER_CANCELLED`.
Neznáme polia/nesprávne UUID/JSON sa odmietajú 400, nevhodný Content-Type tela 415.
Voľný text sa neukladá, takže nevzniká nový zdroj neobmedzených osobných údajov.

| Situácia | Výsledok |
|---|---|
| vlastný SEARCHING | 200 s BookingView v stave CANCELLED, jeden nový audit |
| vlastný CANCELLED | 200 s rovnakým Booking výsledkom, bez nového auditu |
| vlastný EXPIRED alebo iný nepodporovaný stav | 409 BOOKING_STATE_CONFLICT |
| cudzí alebo neexistujúci Booking | zhodné 404 BOOKING_NOT_FOUND |
| neautorizovaný prístup | existujúce 401/403; anonymný POST bez CSRF dostane 403 pred autentifikáciou |
| chyba úložiska | 503 BOOKINGS_UNAVAILABLE bez SQL/PII detailov; transakcia sa rollbackne |

Príklad:

```http
POST /api/v1/bookings/<own-booking-UUID>/cancel
Authorization: Bearer <access-token>
Content-Type: application/json

{}
```

Odpoveď má Cache-Control: no-store. Storno nemení cenu, kontakty, trasu, stops ani quote väzbu
a nemaže objednávku. Storno poplatok, platba, refund, e-mail alebo Ride sa nevytvárajú.
Na storno nie je potrebný Idempotency-Key: jediný terminálny CANCELLED a row lock poskytujú
bezpečné opakovanie konkrétnej operácie nad konkrétnym zdrojom bez vstupných variantov.
Creation idempotency naďalej vracia **pôvodnú SEARCHING odpoveď** aj po storne/expirácii;
aktuálny stav sa číta cez zachovaný `GET /api/v1/bookings/{id}`.
Quote zostáva trvalo spotrebovaný aj po storne alebo expirácii Booking.

## Deadline a konfigurovateľná politika

PriceQuote expiry obmedzuje iba okamih vytvorenia Booking. Existujúci Booking nemení stav kvôli quote expiry.
Nový nullable `booking.search_deadline` je serverový údaj uložený pri prvom vytvorení Booking:
`created_at + explicitne nakonfigurovaný search timeout`. Nie je odvodený od quote expiresAt.
V10 záznamy zostávajú bez deadline; V11 ich neprepočítava ani nedopĺňa.
Zmena politiky spätne nemení uložené deadliny. Runtime nemá UPDATE právo na tento stĺpec.
Existujúci BookingView ostáva kompatibilný; deadline poskytuje interný DispatchContext, nie creation response.

| Property / premenná prostredia | Default a význam |
|---|---|
| taxido.bookings.search.enabled / TAXIDO_BOOKING_SEARCH_ENABLED | false; povolí pečiatkovanie deadline aj internú expiráciu |
| taxido.bookings.search.timeout / TAXIDO_BOOKING_SEARCH_TIMEOUT | prázdne, žiadny produkčný timeout; pri enabled povinné ISO Duration |
| taxido.bookings.search.worker-enabled / TAXIDO_BOOKING_EXPIRATION_WORKER_ENABLED | false; samostatný opt-in plánovaného workera |
| taxido.bookings.search.batch-size / TAXIDO_BOOKING_EXPIRATION_BATCH_SIZE | 100, technický limit 1–500 |
| taxido.bookings.search.poll-delay / TAXIDO_BOOKING_EXPIRATION_POLL_DELAY | PT30S, technický fixed delay medzi dokončenými dávkami |

Timeout musí byť kladný, s mikrosekundovou presnosťou, najviac P1D ako technická ochranná hranica;
žiadna hodnota sa tým neschvaľuje ako obchodný timeout. Enabled bez timeoutu alebo neplatná
konfigurácia zlyhá pri štarte. Worker-enabled vyžaduje enabled politiku.
Produkčné aj local defaulty zostávajú vypnuté. Testy používajú explicitné PT10M v izolácii;
nejde o pilotné rozhodnutie. Žiadny produkčný .env sa neupravoval.

Vypnutá politika nevytvorí nový deadline a interná expirácia vráti 0 aj pre staršie uložené deadline.
Dispatch readiness však odmietne dosiahnutý neprázdny deadline aj pri vypnutej politike;
neprázdny deadline sa neignoruje pri posudzovaní prijatia. Historický NULL znamená, že
automatický limit nebol stanovený, nie že Booking už automaticky expiroval.

## Expiration worker

`BookingService.expireDueBatch()` je interná transakčná operácia, bez HTTP endpointu.
Vyberá iba SEARCHING s `search_deadline <= Clock.instant()`, zoradené deadline/UUID,
do limitu batch-size, s `SELECT FOR UPDATE SKIP LOCKED`.
NULL deadline a všetky ostatné stavy sú z výberu vylúčené. Nevykonáva Identity, routing ani iné HTTP volanie.
Každý vybraný záznam prejde centrálnym guardom a podmieneným UPDATE pôvodného SEARCHING.
Status a SYSTEM audit sú v rovnakej krátkej transakcii; pri chybe sa rollbackne celá ohraničená dávka.
Nasledujúci pokus ich môže bezpečne spracovať znova. Vyčerpaná dávka vráti počet skutočných prechodov.

Voliteľný `BookingExpirationWorker` používa existujúce Spring scheduling a volá iba túto aplikačnú
operáciu cez proxied službu. Jeden tick spracuje jednu dávku; nevykonáva neobmedzený drain loop.
Súbežné inštancie preskočia navzájom zamknuté Bookingy a ďalší tick znovu skúsi preskočené riadky.
Žiadny distribuovaný scheduler, Redis ani Kafka. Dlhodobo držané zámky a interval/pokrytie dávok
treba pri budúcom nasadení sledovať; presnosť expirácie závisí od worker dostupnosti a backlogu.

## Transakcie, súbeh a poradie zámkov

READ_COMMITTED, rovnaký Booking riadok pre všetky operácie nad stavom:

- Create zachováva Account → quote advisory lock a pôvodnú atomickú tvorbu/idempotency.
- Cancel zamkne cez Customers aktívny Account, potom vlastný Booking `FOR UPDATE`, znovu overí živú identitu a pôvodný stav.
- Expiration zamyká iba vybrané Bookingy, bez následného získavania Account/Driver/Vehicle zámkov.

Po zámku sa validuje `BookingStateMachine`; podmienené UPDATE navyše vyžaduje aktuálny SEARCHING.
Zmenu statusu a insert auditu commitne iba jedna transakcia. Druhý cancel vráti 200 bez auditu;
cancel po úspešnom expire vráti 409; worker po cancel/expire nenájde vhodný riadok.
Ak už deadline uplynul, zákazník stále smie zrušiť **aktuálny SEARCHING**, pokiaľ worker ešte nevyhral.
Rozhoduje prvý úspešný prechod pod zámkom, nie priorita aktéra; storno nevyvoláva skrytú expiráciu.
Nie je zavedený automatický retry transakcie; bezpečný nový pokus nepovolený prechod nevynúti.

Dispatch zachováva jadro poradia **Booking → Driver kapacita → Vehicle kapacita**,
ako stanovuje domain-modules.md. Ak potrebuje Account zámky pre aktuálnu spôsobilosť/revokáciu,
všetky príslušné existujúce Account riadky sa získajú **pred Booking**, zoradené UUID.
Nesmie po Booking zámku volať rozhranie, ktoré dodatočne zamyká Account: s dnešným cancel
Account → Booking by vzniklo opačné poradie. Viac zdrojov rovnakého typu sa zamyká vzostupne.
Pod zámkami sa nevykonáva externé HTTP. Readiness mimo zámku je informatívna, nie rezervácia kapacity.

## V11 a append-only audit

`V11__booking_state_transitions.sql` pridáva nullable search_deadline s CHECK (>created_at, finite)
a partial index (search_deadline,id) pre SEARCHING s neprázdnym deadline.
Jediné nové runtime UPDATE oprávnenie je **UPDATE(status)** na booking.
Žiadne všeobecné UPDATE, DELETE, DDL, prepisovanie snapshotov/stops/quote väzby/deadline/creation idempotency.
Verzia agregátu sa nepridáva: row lock a podmienené UPDATE postačujú pre tento rozsah.

Audit zachováva pôvodné ID, Booking ID, actor_account_id, previous/new state a occurred_at.
V11 klasifikuje staré CREATE riadky actor_type=CUSTOMER a reason_code=BOOKING_CREATED.
Nové audity:

| Operácia | From → to | actor_type / account ID | reason_code |
|---|---|---|---|
| CREATE | NULL → SEARCHING | CUSTOMER / vlastník | BOOKING_CREATED |
| CANCEL | SEARCHING → CANCELLED | CUSTOMER / vlastník | CUSTOMER_CANCELLED |
| EXPIRE | SEARCHING → EXPIRED | SYSTEM / NULL | SEARCH_DEADLINE_ELAPSED |
| ASSIGN (V13) | SEARCHING → ASSIGNED | DRIVER / účet adresáta, profil a rezervácia viazané FK | DRIVER_ACCEPTED |
| ARRIVE (V14) | ASSIGNED → ARRIVED | DRIVER / skutočný účet/profil a pôvodná reservation_id | DRIVER_ARRIVED |
| START (V15) | ARRIVED → IN_PROGRESS | DRIVER / skutočný účet/profil a pôvodná reservation_id | DRIVER_STARTED_RIDE |

CHECK chráni konkrétne kombinácie hrán, aktéra a reason code; composite FK ďalej viaže CUSTOMER
aktéra na vlastníka Booking. SYSTEM nemá fiktívny Account ID. Časy sú serverové cez injektovaný Clock.
Existujúci UNIQUE booking/operation zostáva; nový partial UNIQUE booking pre previous_state=SEARCHING
je posledná poistka proti dvom auditom odchodu z SEARCHING. Audit má naďalej iba SELECT/INSERT.
Existujúci systém nemá zavedený correlation ID kontrakt; nový neoverený klientsky identifikátor sa nevymýšľa.
Budúce hrany potrebujú novú migráciu rozširujúcu audit CHECK a konkrétny use case, nie obchádzanie kontroly.

## Dispatch integration a acceptance 3C.2

`dispatchContext(UUID)` vracia existenciu, stav, kategóriu, usporiadané body, nullable searchDeadline
aj readiness SEARCHING/CASH/aktívny Customer/neuplynutý deadline. `lockForDispatch` pridáva Booking
row lock v transakcii volajúceho. Neodhaľuje kontakty a nič nerezervuje.

Dispatch koordinuje spoločnú transakciu: Fleet shared context → zoradené Account FOR NO KEY UPDATE
→ Booking → Driver → Vehicle → zoradené Offers → ACTIVE rezervácia → ACCEPTED + audit
→ `BookingService.assignDriver` → konkurenčné REVOKED + audity → commit.
Bookings.assignDriver vyžaduje existujúcu transakciu, živého DRIVER aktéra, znovu validuje Booking,
vykoná iba SEARCHING → ASSIGNED cez jediný BookingStateMachine a uloží vlastný transition audit.
Audit FK viaže rezerváciu/Booking/Driver aj Driver/Account; deferred rezervačný FK vyžaduje zhodnú
ACCEPTED ponuku pri commite. Bookings neimportuje Dispatch a Dispatch nevolá Booking repository.

Cancel naďalej zamyká Account → Booking; expiration worker iba due SEARCHING Booking a používa
SKIP LOCKED. Ak cancellation/expiration vyhrá, acceptance zlyhá bez rezervácie. Ak acceptance vyhrá,
ASSIGNED sa nedá zákaznícky stornovať alebo expirovať. Retry úspešnej ponuky rieši Dispatch samostatne,
bez povolenia ASSIGNED → ASSIGNED a bez ďalšieho auditu. Price/customer/route snapshoty sa nemenia.

V13 ponecháva jediný runtime UPDATE(status), audity SELECT/INSERT a všetky pôvodné unikátne poistky.
Ochrana CUSTOMER aktéra pôvodným owner FK je zachovaná cez generovaný customer_actor_account_id;
DRIVER prechod má actor_account_id, actor_driver_id a reservation_id. Pôvodné auditné hodnoty zostávajú.
Kapacitu vlastní Dispatch; administratívny DriverVehicleAssignment nie je kapacitná rezervácia.

Presná hierarchia vrátane FK audit zámkov, REST, retry, constraints, riadené súbehy a kontrakt budúceho
uvoľnenia: [Atomic Driver Acceptance](dispatch-acceptance-implementation.md).
Od 3D.1 je implementované manuálne ARRIVED a od 3D.2 manuálny START/IN_PROGRESS. COMPLETED/ABORTED, storno po ASSIGNED a release API sa nevykonávajú.

## Driver Arrival 3D.1

POST `/api/v1/drivers/me/bookings/{bookingId}/arrive` používa iba vlastnú ACTIVE rezerváciu a
pôvodný ASSIGN audit. Aktuálny administratívny assignment nenahrádza rezervované vozidlo.
Dispatch odvodí Driver zo security contextu a získa Account vodiča FOR NO KEY UPDATE → Booking FOR UPDATE
→ Driver PESSIMISTIC_WRITE + refresh. Fleet/Vehicle/Offer zámky pre tento príkaz netreba; stav ich nemení.
BookingService prechod používa už držaný Booking zámok, nevytvára opačné poradie zámkov.

Bookings.arrive vyžaduje spoločnú transakciu a živú DRIVER identitu. Overí dôkaz pôvodného priradenia,
ASSIGNED → ARRIVED cez jediný state machine, uloží Clock čas arrived_at a ARRIVE/DRIVER_ARRIVED audit
s rovnakým časom. Chyba auditu rollbackne čas aj status. Opakované ARRIVED neprepisuje čas a nepridáva audit.
Neskorší stav sa nevydáva za nový úspech ARRIVED. Capacity reservation zostáva bez zmeny ACTIVE.

V14 pridáva arrived_at, konečný čas >= created_at, požiadavku nenulového času pre ARRIVED a úzke
UPDATE(arrived_at). Pôvodné audity, snapshots, quote a kapacitné constraints sa nemenia.
GET `/api/v1/drivers/me/active-booking` vyberá iba vlastnú ACTIVE rezerváciu, overí acceptance audit
cez Bookings a vracia status, arrivedAt, rezervované Driver/Vehicle ID a usporiadanú pôvodnú trasu.
Read-only REPEATABLE_READ drží jeden snapshot rezervácie, stavu/času a stops.

Pozastavený profil nemôže vykonať arrival ani jeho retry. Pri platnej roli/session môže stále čítať
vlastné pridelenie; odobratie DRIVER roly alebo deaktivácia účtu zastaví aj GET. Offline alebo
zmena administratívneho vozidla kapacitu neuvoľňujú. ARRIVED je manuálna deklarácia bez GPS validácie.
Presná autorizácia, REST, transakcie, audit a výsledky: [Driver Arrival](ride-arrival-implementation.md).

## Start Ride 3D.2

POST `/api/v1/drivers/me/bookings/{bookingId}/start` vyžaduje vlastnú ACTIVE rezerváciu,
živého DRIVER aktéra a APPROVED profil. START aj arrival používajú spoločnú konkrétnu prípravu
Account FOR NO KEY UPDATE → Booking FOR UPDATE → Driver PESSIMISTIC_WRITE + refresh,
bez dodatočných skorších zámkov. Bookings.startRide v tej istej transakcii overí ASSIGN audit,
ARRIVED, arrived_at aj zhodný ARRIVE audit a jedným podmieneným UPDATE zapíše IN_PROGRESS/started_at.
START audit má ten istý čas a DRIVER_STARTED_RIDE. StartedAt nesmie predchádzať ArrivedAt.

Retry rovnakého stále oprávneného vodiča v IN_PROGRESS vracia pôvodný výsledok bez nového zápisu.
Neskorší stav dostane 409; ARRIVE po START tiež 409 bez regresie alebo prepísania arrived_at.
Suspension/role/account/session strata sa neobchádza. ACTIVE kapacita zostáva pôvodná;
administratívne nové vozidlo nenahrádza vehicle_id prijatej rezervácie.

V15 pridáva iba started_at, časové/stavové CHECK, START audit a UPDATE(started_at).
Historické platné V14 ARRIVED zostávajú s pôvodným arrived_at a NULL started_at.
GET vlastnej aktívnej objednávky podporuje ASSIGNED/ARRIVED/IN_PROGRESS, oba časy a pôvodnú trasu.
PriceQuote, cena, kontakty, route snapshot, quote väzba, pôvodné audity a payment_method CASH sa nemenia.
Manuálny START nie je GPS dôkaz ani platba. COMPLETED a atómový release dopĺňa 3D.3; ABORTED/recovery zostáva ďalšia etapa.
Kontrakt, riadené súbehy a otvorené riziká: [Start Ride](ride-start-implementation.md).

## Complete Ride 3D.3

POST `/api/v1/drivers/me/bookings/{bookingId}/complete` povoľuje iba IN_PROGRESS → COMPLETED,
serverový completed_at>=started_at a súčasný ACTIVE → RELEASED s released_at=completed_at,
release_reason RIDE_COMPLETED, COMPLETE a Dispatch release auditom. Jedna READ_COMMITTED transakcia.
Bookings vlastní status/čas/audit, Dispatch rezerváciu a release audit.

Zámky: Account FOR NO KEY UPDATE → Booking FOR UPDATE → Driver + refresh → pôvodné rezervované
Vehicle + refresh → Reservation FOR UPDATE → audity. Bez neskorého Fleet/Account/Offer zámku.
Commit je linearizačný bod; ďalší accept vodiča alebo Vehicle nepoužije necommitnutý release.

Retry vyžaduje živú DRIVER identitu, APPROVED profil, pôvodnú historickú RELEASED rezerváciu a úplnú
zhodnú acceptance/arrival/start/completion/release históriu. Nepridáva audit, neprepisuje časy
a nedotkne sa neskoršej novej ACTIVE jazdy. COMPLETED bez dokladov sa odmietne.
V16 viaže nové fakty odloženými FK, chráni immutable IDs/časy a rozširuje iba potrebné stĺpcové práva.
Historické neznáme časy/dôvody sa nevymýšľajú a nie sú úspešným retry.

Customer Booking GET ukazuje tri lifecycle časy v REPEATABLE_READ snapshote. Driver active-booking
ukazuje len ACTIVE rezervácie. Cena, quote, trasa, kontakty aj CASH zostávajú nezmenené;
COMPLETED nie je PAID. Suspension bráni dokončeniu aj retry; recovery/ABORTED sa nepridáva.
Presný kontrakt, constraints a súbehy: [Complete Ride](ride-completion-implementation.md).

## Administrative Recovery 3D.4

Táto časť zachytáva pôvodný kontrakt 3D.4. V35 príslušné HTTP endpointy odstraňuje.

Pilotné ABORTED znamená administratívne ukončenie nedokončenej služby z ASSIGNED, ARRIVED alebo
IN_PROGRESS. Oproti pôvodnému domain-modules návrhu rozširuje fázy a obmedzuje aktéra na globálny ADMIN;
vyžaduje produktové potvrdenie pred produkciou. DRIVER ani Fleet Manager nemajú toto oprávnenie.
SEARCHING používa existujúce CANCELLED/EXPIRED; COMPLETED sa neprepisuje a ABORTED sa nereaktivuje.

POST `/api/v1/admin/bookings/{bookingId}/abort` vyžaduje živú ADMIN session/účet/rolu, cookie CSRF,
povinný Idempotency-Key, pevný reasonCode a voliteľnú validovanú note do 500 znakov.
Jedna READ_COMMITTED transakcia: Bookings zapíše ABORTED/aborted_at a ADMIN rozhodnutie;
Dispatch uvoľní pôvodnú rezerváciu s released_at=aborted_at, RIDE_ABORTED a naviazaným release auditom.
Pôvodné časy, immutable snapshoty a CASH sa nemenia, CompletedAt zostáva NULL.

Zámky: distinct ADMIN/Driver Accounts zoradené rovnakým UUID poradím ako acceptance FOR NO KEY UPDATE
→ Booking FOR UPDATE → Driver + refresh → pôvodné Vehicle + refresh → Reservation FOR UPDATE → audity.
Žiadny neskorý Account, Fleet alebo Offer writer lock. Commit je linearizačný bod.
Pôvodný Driver môže byť suspended, disabled alebo bez role/session; ADMIN sa overuje aj po čakaní.
Recovery nič neaktivuje ani neskrýva chybnú históriu; nekonzistentné dáta dostanú konflikt na vyšetrovanie.

Audit rozhodnutia zároveň transakčne uchováva ADMIN-scoped key/request hashe. Rovnaký kľúč/request
vráti pôvodné rozhodnutie; odlišný obsah, nový príkaz po ABORTED alebo iný ADMIN nevytvoria nový prechod.
Retry overí RELEASED históriu a nedotkne sa novšej ACTIVE jazdy. V17 viaže rozhodnutie/release/Booking
odloženými FK a chráni terminálne fakty; V1–V16 zostávajú nezmenené.
Customer GET ukazuje abortedAt bez internej note/reason; Driver active-booking ABORTED vynechá.
Minimálny ADMIN GET podľa ID overí aktívne pridelenie bez kontaktov/ceny/poznámok.
ABORTED nie je COMPLETED ani PAID a nerozhoduje o dlhu, poplatku, refunde alebo odmene.
Kontrakt, súbehy, testy a limity: [Administrative Recovery](ride-recovery-implementation.md).

## F02 – databázový kontrakt V18

`V18__booking_state_receipt_integrity.sql` posilňuje existujúce implementované hrany bez zmeny
BookingStateMachine alebo vlastníctva modulov. Nový Booking musí začínať SEARCHING; WAITING_PAYMENT
nemá novú vstupnú ani výstupnú operáciu. CANCELLED/EXPIRED/COMPLETED/ABORTED sa nedajú reaktivovať.
Nové COMPLETED/ABORTED vyžadujú svoj timestamp aj pri SQL zápise vlastníkom schémy.
Nový arrived_at smie vzniknúť iba pri ASSIGNED → ARRIVED, started_at iba pri ARRIVED → IN_PROGRESS;
nesmú sa dodatočne pripojiť k storne alebo abortu. Nepridelené stavy nemajú execution časy.

Odložené constraint triggery na Booking, kapacitnej rezervácii a vložení Booking auditu overia
pri COMMIT (alebo SET CONSTRAINTS ALL IMMEDIATE) úplný výsledný receipt reťazec. SEARCHING,
CANCELLED a EXPIRED nemajú rezerváciu; ASSIGNED/ARRIVED/IN_PROGRESS majú presne jednu ACTIVE
rezerváciu naviazanú na rovnaký Booking/Driver/Vehicle, ACCEPTED Offer a acceptance audity.
ARRIVED/IN_PROGRESS navyše vyžadujú presné ARRIVE/START dôkazy a chronológiu. Moderné terminálne
jazdy majú zodpovedajúci RELEASED stav a zachovaný deferred COMPLETE/ABORT graf V16/V17.
Chýbajúce, predčasné alebo nesúvisiace audity spôsobia rollback; trigger audity nevytvára.

Staré COMPLETED.completed_at=NULL, ABORTED.aborted_at=NULL a rezervovaný WAITING_PAYMENT zostávajú
explicitnými historickými výnimkami, bez backfillu alebo automatického release. V18 ich nedovolí
novým prechodom vytvoriť. Nelegacy nekonzistentná história zastaví migráciu; read-only preflight
je [stabilization-f02-preflight.sql](stabilization-f02-preflight.sql).

Autorizácia, živá session/rola, eligibility a serverový pôvod času zostávajú aplikačné pravidlá.
DB overuje konzistentnosť uložených časov, nie dôveryhodnosť hodín SQL klienta. Validátory sú
SECURITY INVOKER, s pevným search_path a bez nových row/advisory zámkov; nenahrádzajú existujúce
poradie Account → Booking → Driver → Vehicle → Offer/Reservation. F03 ani F04 sa tým neopravujú.
Invariantná matica, historické výnimky, súbehy a výsledky: [F02 report](stabilization-f02-fix.md).
Overené 24. 10. 2026 o 22:01 CEST: úplný Maven verify **BUILD SUCCESS, 1 166 testov,
0 failures/errors/skipped** (1 116 pôvodných + 50 SQL scenárov). 19/19 Hikari poolov zatvorených,
bez zvyšných Testcontainers/procesov. Predchádzajúci TCP BindException a samostatný celý úspešný
opakovaný beh sú transparentne zaznamenané v F02 reporte.

## Legacy: potvrdené zdroje a otvorené rozhodnutia

Read-only zdroje v `C:\Users\Sebastián Šatan\source\repos\TAXIDO`:

- `deployment/subdomains_20261001/customer/order_flow_common.php:401–439`: storno rozlišuje ZRUSENA/STORNOVANA podľa načítaného stavu, prepisuje cena/cena_odhad; UPDATE storna nekontroluje pôvodný stav. Expirácia NOVA má podmienený UPDATE a NO_DRIVER_FOUND.
- `deployment/subdomains_20261001/customer/objednavka_caka.php`: prehliadač odpočítava 60 sekúnd a volá GET ajax=expire. Nie je to potvrdený autoritatívny serverový timeout pre novú platformu.
- `deployment/subdomains_20261001/driver/vodic.php:708–765`: accept zamyká objednávku a podmieňuje UPDATE NOVA; obsadenosť vodiča sa však číta COUNT pred Booking zámkom, bez spoločnej kapacitnej poistky pre rôzne objednávky.
- `app/src/main/java/eu/taxido/taxido/OrderTransition.kt`: deväť legacy stavov; neznámy old status sa povoľuje a EXPIRED je prípustný aj z niektorých už prijatých/jazdných fáz.
- Externý textový export `C:\Users\Sebastián Šatan\Desktop\taxido_schema1.sql`: objednavky enum od riadku 2761, price-lock trigger od 2985 a pricing_events AFTER UPDATE od 3098. Pricing events agregácia nie je nemenný audit OLD → NEW; zapisuje NEW.stav aj ako initial.

Legacy PHP, Android a triggery teda netvoria jeden autoritatívny automat. Najmä storno po read bez
podmienenia pôvodného stavu môže prebiť súbežný accept; aktuálne nasadenie ani reálny incident sa tým nedokazujú.
Nová implementácia zachováva cenu a centralizuje transakciu/guard/audit. Legacy 60 s, fee alebo
expirácia po prijatí sa automaticky nepreberajú. Žiadne operácie proti starej databáze sa nevykonali.

Otvorené: schválený search timeout a pilotné zapnutie, prevádzkové batch/poll nastavenie,
storno po ASSIGNED/ARRIVED, no-show, poplatky/refund, terminálne právne/billing údaje,
retenčná politika, budúce uvoľnenie kapacity a korelácia požiadaviek.

## Overenie

PostgreSQL 17.11/Testcontainers, izolovaná tarifa a lokálny OSRM mock, injektovaný Clock.
Nové testy zahŕňajú celú maticu implementovaných hrán, konfiguráciu, storno/expiráciu, retry,
vlastníctvo/RBAC/cookies/CSRF, skutočné súbehy a SKIP LOCKED, ohraničené dávky,
rollback statusu aj auditu vrátane predchádzajúceho riadka dávky, immutable históriu,
creation replay po storne, V10→V11 s uloženou históriou, constraints a runtime práva.
Celý build sa reprodukuje z backend cez `.\mvnw.cmd -B -ntp verify` s bežiacim Docker enginom
a prípadným Windows NIO workaroundom z README. Výsledok je uvedený v backend README.

Overené 2026-10-24: **Maven verify BUILD SUCCESS, 626 testov, 0 failures, 0 errors, 0 skipped**,
vrátane Spring Boot repackage. Zachovaných 569 pôvodných; pridaných 43 integračných scenárov,
13 konfigurácia/matica a 1 architektonický test vlastníctva Booking SQL. Staré migračné očakávania a checksum fixture
sa aktualizovali na V11, pôvodné scenáre sa neodstránili.
Log: `backend/target/booking-state-verify.log`, reporty: `backend/target/surefire-reports/`.
V1–V10 a tri pôvodné architektonické dokumenty majú zachované SHA-256.
Legacy, React, Android, produkčná databáza a trvalý Compose volume sa nemenili.
Bez Git commitu; migrácie prebehli výhradne v izolovaných Testcontainers databázach.

Etapa 3C.2, 24. 10. 2026: Maven `verify` **BUILD SUCCESS**, **777 testov, 0 failures/errors/skipped**.
Zachovaných všetkých 710 pôvodných scenárov + 67 acceptance integračných; V1–V12 majú nezmenené SHA-256.
Výsledky, presná lock hierarchy, V13 a kontrakt budúcej kapacity: [Atomic Driver Acceptance](dispatch-acceptance-implementation.md).

Etapa 3D.1, 24. 10. 2026: Maven `verify` **BUILD SUCCESS**, **823 testov, 0 failures/errors/skipped**.
Zachovaných 777 pôvodných + 46 arrival integračných; SHA-256 V1–V13 nezmenené. Arrival nemení ACTIVE kapacitu,
acceptance výsledok ani historické audity. Kontrakt a súbehy: [Driver Arrival](ride-arrival-implementation.md).

Etapa 3D.2, 24. 10. 2026: Maven `verify` **BUILD SUCCESS**, **875 testov, 0 failures/errors/skipped**,
823 pôvodných + 52 START scenárov. SHA-256 V1–V14 nezmenené. Pri shutdown po testoch vznikol Surefire/Hikari
timeout; úplný výsledok, diagnostika a kontrakt: [Start Ride](ride-start-implementation.md).

Etapa 3D.3, 24. 10. 2026, 16:21 CEST: Maven `verify` **BUILD SUCCESS**, **966 testov,
0 failures/errors/skipped**. Zachovaných 875 pôvodných v 26 sadách + 91 completion scenárov.
V1–V15 majú nezmenené SHA-256; 18/18 poolov riadne uzavretých bez Surefire forced-exit a zvyšných procesov.
Podrobnosti a strojové dôkazy: [Complete Ride](ride-completion-implementation.md).

Etapa 3D.4, 24. 10. 2026, 17:23 CEST: Maven `verify` **BUILD SUCCESS**, **1 095 testov,
0 failures/errors/skipped**. Zachovaných 966 pôvodných v 27 sadách + 129 recovery scenárov.
V1–V16 majú nezmenené SHA-256; 19/19 poolov riadne uzavretých, bez forced shutdown alebo zvyšných procesov/kontajnerov.
Kontrakt, dôkazy a otvorené pilotné/finančné rozhodnutia: [Administrative Recovery](ride-recovery-implementation.md).
