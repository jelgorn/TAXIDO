# Stavy jazdy, storno a expirácia

Stavy (`BookingStatus`): `WAITING_PAYMENT`, `SEARCHING`, `ASSIGNED`, `ARRIVED`, `IN_PROGRESS`, `COMPLETED`, `CANCELLED`, `EXPIRED`, `ABORTED`. Prechody vlastní backend a migrácie.

## Storno a ukončenie podľa DEC-04

| Aktér | Serverový prechod | Dôkaz |
|---|---|---|
| Customer | SEARCHING → CANCELLED | Pôvodný owner cancel a jeden audit CANCEL |
| Driver | ASSIGNED, ARRIVED alebo (potvrdený incident) IN_PROGRESS → ABORTED | Ten istý booking, Driver a vozidlo z ACCEPTED/ASSIGN, dôvod, čas `abortedAt`, audit ABORT a RELEASED kapacita |
| ADMIN (iba incident) | ASSIGNED, ARRIVED alebo IN_PROGRESS → ABORTED | To isté, navyše povinná poznámka, `Idempotency-Key` a očakávaný stav |

Pri Driver abort Dispatch drží Account → Booking → Driver → pôvodné Vehicle → Reservation.
Bookings zapisuje stav, dôvod a čas. V44 ponecháva zákaz priameho zápisu `aborted_at` z runtime roly.
SQL funkcia vykoná povolenú hranu a odložené DB kontroly spoja audit, pôvodnú rezerváciu a release.
Payments rozhodne o kompenzácii v tej istej transakcii. Tracking a kontakt sa podľa existujúcich
stavových kontrol prestanú čítať a zapisovať. Nové priradenie vyžaduje samostatnú jazdu.

Driver POST s totožnou rezerváciou a dôvodom vráti pôvodné potvrdenie. Owner GET vykoná iba čítanie.
Konflikt pri inom dôvode, START, COMPLETE či oneskorenom ACCEPT rešpektuje už uloženú fázu.
Zákazník rozbehnutú jazdu zrušiť nemôže. Incidentové ukončenie, stav vodiča po ňom a zadržanie platby
určuje [výnimka v ADR-003](../architecture/adr-003-postgis-automatic-dispatch.md#výslovná-výnimka-riešenie-incidentov-ride-lifecycle-01).
Driver API a recovery ·
[Platby](../architecture/web-payment-intent-lifecycle.md#states-settlement-and-compensation)

## Integrita jazdy (RIDE-INTEGRITY-01)

Server pri ACCEPT, ARRIVE, START a COMPLETE uloží vzdialenosť poslednej prijatej polohy vodiča od nástupu
a cieľa, jej presnosť a vek (`booking_ride_evidence`). Súradnice sa neukladajú. Poloha vodiča ostáva
údajom od klienta: pravidlá odstraňujú zjavne fiktívne jazdy, nie sfalšované GPS.

**ARRIVE.** STANDARD bez zmeny (100 m, 30 s, 50 m). MANUAL sa odmietne (`ARRIVAL_OUTSIDE_ZONE`) iba vtedy,
keď `vzdialenosť − presnosť − maximálna rýchlosť × vek` presahuje 500 m. Bez akejkoľvek polohy je MANUAL
povolený, jazda sa však bez ďalšieho dôkazu nezaúčtuje automaticky.

**COMPLETE** jazdu vždy dokončí, uvoľní vozidlo a neurčuje minimálnu dĺžku ani trvanie. Platba sa iba zadrží
(AUTHORIZED, disposition `REVIEW`, žiadny CAPTURE, zárobok v stave REVIEW), ak platí:

| Dôvod | Podmienka |
|---|---|
| `PRESENCE_UNVERIFIED` | Príchod nebol STANDARD, pri ARRIVE ani START nebol vodič do 500 m od nástupu (poloha najviac 300 s) a pri COMPLETE nie je do 500 m od cieľa (poloha najviac 30 s). |
| `IMPOSSIBLE_MOVEMENT` | Medzi ACCEPT, ARRIVE a START by vodič musel prekročiť 50 m/s (s rezervou presnosti a 30 s). Skoky po START sa neposudzujú. |
| `NO_RIDE_MOVEMENT` | Čerstvá poloha pri COMPLETE je do 100 m od nástupu a cieľ je ďalej ako 100 m. |

Zadržanú platbu rozhodne ADMIN cez `POST /api/v1/admin/bookings/{id}/payment-hold`
(`decision` CAPTURE alebo VOID, `approvalReference`); prvé rozhodnutie je konečné. Bez rozhodnutia sa po 72 h
rezervácia uvoľní (VOID). TAXIDO bez dôkazu alebo rozhodnutia nikdy neúčtuje.

| Property / env `TAXIDO_…` | Default, rozsah | Zdôvodnenie |
|---|---|---|
| `taxido.rides.integrity.nearby-radius-meters` | 500, 150–2000 | Okolie nástupu pre uzávierku alebo iné miesto čakania: päťnásobok štandardného rádia. |
| `…stationary-radius-meters` | 100, 50–150 | Zhodné s rádiom príchodu. |
| `…max-speed-meters-per-second` | 50, 40–100 | 180 km/h, nad diaľničným limitom 130 km/h. |
| `…sample-max-age-seconds` | 30, 1–60 | Zhodné s čerstvosťou polohy pri príchode. |
| `taxido.payments.capture-hold.void-after` | PT72H, PT1H–PT95H | Kratšie ako 4-dňové okno CAPTURE, s rezervou na vykonanie VOID. |

Hodnoty 500 m a 72 h sú návrh na potvrdenie vlastníkom produktu, nie overené prevádzkovou štatistikou.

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
je [stabilization-f02-preflight.sql](../migration/stabilization-f02-preflight.sql).

Autorizácia, živá session/rola, eligibility a serverový pôvod času zostávajú aplikačné pravidlá.
DB overuje konzistentnosť uložených časov, nie dôveryhodnosť hodín SQL klienta. Validátory sú
SECURITY INVOKER, s pevným search_path a bez nových row/advisory zámkov; nenahrádzajú existujúce
poradie Account → Booking → Driver → Vehicle → Offer/Reservation. F03 ani F04 sa tým neopravujú.
Invariantná matica, historické výnimky, súbehy a výsledky: F02 report.
Overené 24. 10. 2026 o 22:01 CEST: úplný Maven verify **BUILD SUCCESS, 1 166 testov,
0 failures/errors/skipped** (1 116 pôvodných + 50 SQL scenárov). 19/19 Hikari poolov zatvorených,
bez zvyšných Testcontainers/procesov. Predchádzajúci TCP BindException a samostatný celý úspešný
opakovaný beh sú transparentne zaznamenané v F02 reporte.

