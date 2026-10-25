# Dispatch Offers – etapy 3C.1 a 3C.2

Projekt aj Git root: `C:\Users\Sebastián Šatan\source\repos\TAXIDO1.0`.
Modul `eu.taxido.backend.dispatch` má api/application/domain/repository/infrastructure.
Nadväzuje na [doménové hranice](domain-modules.md), [Bookings](bookings-implementation.md),
[stavový automat](booking-state-machine.md), [Drivers/Vehicles](drivers-vehicles-implementation.md)
a [Fleet](fleet-implementation.md). Aktuálne spustenie a overenie: [backend README](../../backend/README.md).

## Rozsah a lifecycle

F03/V19 pridáva BEFORE UPDATE ochranu historického Offer kontextu a terminálneho riadka.
Po ACCEPTED/DECLINED/EXPIRED/REVOKED je prípustný iba identický no-op; nemení sa ani last_checked_at.
Počas OFFERED zostávajú povolené pôvodné štyri uzavretia a technický last_checked_at podľa doterajších
CHECK. Pri prvom uzavretí môže byť last_checked_at platne doplnené; potom je zmrazené.
Identita, assignment, created/expires, kategória a route preview sú nemenné od vzniku.
Acceptance retry, COMPLETE a ABORT historickú ponuku neaktualizujú. V18 deferred receipts zostávajú
bez zmeny; V19 bráni neskoršiemu rozpojeniu ich acceptance času. [F03 report](stabilization-f03-fix.md).

DispatchOffer je adresná ponuka konkrétneho Booking konkrétnemu Driver profilu s konkrétnym
Vehicle a historickým administratívnym assignment ID. Vytvorenie ponuky nemení Booking status
ani nerezervuje vodiča/vozidlo. Atómové prijatie 3C.2 rezervuje kapacitu a cez Bookings priradí Booking. Online neznamená voľnú jazdnú kapacitu.
Vytvorenie ponuky zatiaľ znamená uloženie pre driver polling, nie push/e-mailové doručenie.

| Prechod | Aktér / podmienka | Audit reason |
|---|---|---|
| vznik → OFFERED | SYSTEM, dôveryhodný backendový kandidát a overené eligibility | OFFER_CREATED |
| OFFERED → ACCEPTED | adresát DRIVER, aktuálna eligibility a atómová kapacita/Booking prechod | DRIVER_ACCEPTED |
| OFFERED → DECLINED | adresát DRIVER, stále aktuálna ponuka | DRIVER_DECLINED |
| OFFERED → EXPIRED | SYSTEM, now >= vlastné expires_at | OFFER_TTL_ELAPSED |
| OFFERED → REVOKED | SYSTEM reconciliation alebo acceptance konkurenta; neplatný Booking/kandidát/kapacita | BOOKING_NOT_READY / CANDIDATE_NOT_ELIGIBLE / CAPACITY_UNAVAILABLE / BOOKING_ASSIGNED |

DECLINED/EXPIRED/REVOKED/ACCEPTED sú terminálne pre Offer. V13 povoľuje ACCEPTED a pridáva
atómový acceptance use case; kompletný kontrakt a kapacita: [Atomic Driver Acceptance](dispatch-acceptance-implementation.md).
Ponuky viacerým vodičom pre rovnaký Booking sú povolené. Jeden vodič môže dostať ponuky viacerých
Bookingov; nepredstavuje to viac rezervovaných jázd.

## Dôveryhodný kandidát a eligibility

`DispatchService.offer(bookingId,driverId)` je interná aplikačná operácia, bez HTTP controlleru.
Klient CUSTOMER nemôže vybrať vodiča. Neexistuje random/GPS/nearest matching ani automatický fan-out.
Bez výslovne zapnutej politiky operácia zlyhá DISPATCH_DISABLED.

Verejné aplikačné hranice poskytujú:

- Bookings.dispatchContext a nový lockForDispatch: existenciu, vlastníka pre poradie Account zámkov,
  SEARCHING/CASH, aktívneho Customer, kategóriu, trasu a serverový search deadline. Platnosť quote
  po vytvorení Booking sa nepoužíva. Booking status zostáva výhradne v Bookings.
- Drivers.dispatchCandidate a nový lockForDispatch: aktívny Identity Account a DRIVER rolu,
  APPROVED a online profil, aktuálny assignment, aktívne APPROVED vozidlo a povolený Fleet kontext.
- Vehicles.lockForDispatch: riadkový zámok a refresh vozidla bez administračného HTTP oprávnenia;
  ide o dôveryhodné interné rozhranie vyžadujúce transakciu a predchádzajúce zámky.
- FleetPolicy.lockContext chráni organizačné affiliation a zmeny administratívnych assignmentov.

Kompatibilita kategórie je **presná zhoda**. Neexistuje potvrdená politika automatického upgrade triedy.
Fleet kontext povoľuje oba zdroje nezávislé, alebo spoločnú aktívnu Fleet. Account MEMBER/MANAGER
členstvo v portáli nie je prevádzková Driver/Vehicle affiliation a samo neudeľuje právo na ponuky.
Neúplný alebo neoveriteľný kontext sa odmietne. Pri acceptance sa všetko overuje znovu pod zámkami.

## Transakcia vytvorenia a retry

Jedna Spring READ_COMMITTED transakcia, spoločný PostgreSQL/JPA/JDBC transaction manager:

1. Vyžaduje zapnutú politiku a platné interné UUID vstupy.
2. Získa zdieľaný Fleet context advisory lock; načíta immutable Account ID vlastníka Booking a kandidáta.
3. Zamkne všetky odlišné príslušné Account riadky v deterministickom Java UUID poradí cez FOR NO KEY UPDATE (kompatibilné s FK audit KEY SHARE).
4. Cez Bookings zamkne Booking a znovu overí pripravenosť.
5. Cez Drivers zamkne Driver, refreshne profil, zistí aktívny assignment, cez Vehicles zamkne a refreshne Vehicle a overí aktuálne podmienky.
6. Po čakaní na Driver/Vehicle znovu overí Bookings readiness a deadline.
7. Nájde existujúcu dvojicu Booking/Driver alebo vloží nový Offer + SYSTEM audit. Commitne spolu.

DB `UNIQUE(booking_id,driver_id)` je **trvalý**, nielen partial pre OFFERED. Re-offer rovnakému
vodičovi v tejto etape nie je podporovaný ani po odmietnutí/expirácii. Technické opakovanie nevytvorí
nové ID/audit a nepredĺži expires_at; pri stále oprávnenom kontexte vráti existujúcu ponuku a jej stav.
Ak sa Booking/kandidát medzičasom stal nespôsobilým, retry môže byť odmietnutý; novú ponuku nevytvorí.
Nevzniká ďalší Idempotency-Key kontrakt pre internú dvojicu. Budúce opakované pokusy vyžadujú explicitný
attempt model, vlastnú deduplikáciu a novú migráciu, nie odstránenie ochrany ad hoc.
Zlyhanie insertu alebo auditu rollbackne celú operáciu bez zmeny Booking alebo kapacity.

## Driver REST API

| Endpoint | Výsledok |
|---|---|
| GET /api/v1/drivers/me/offers?page=0&size=20 | vlastná história, items/page/size/hasNext |
| GET /api/v1/drivers/me/offers/{offerId} | vlastná ponuka, 200 |
| POST /api/v1/drivers/me/offers/{offerId}/accept | vlastná stále platná OFFERED → ACCEPTED + kapacita + ASSIGNED; 200 s AcceptanceView, bezpečný retry |
| POST /api/v1/drivers/me/offers/{offerId}/decline | aktuálna OFFERED → DECLINED, 200 |

Driver ID sa vždy odvodzuje zo živej session cez Identity.application a Drivers.application.
Vyžaduje aktívny Account, DRIVER rolu a existujúci Driver profil. Historické čítanie nevyžaduje
aktuálny online/APPROVED stav; tie rozhodujú o actionable ponuke. ADMIN/CUSTOMER nemajú bypass.
Cudzia aj neexistujúca ponuka majú rovnaké 404 OFFER_NOT_FOUND; cudzí driver filter sa vynucuje v SQL.
Zoznam obsahuje všetky vlastné stavy, `created_at DESC,id DESC`, offset stránkovanie,
page 0–10000, size 1–100, default 20, jeden nadbytočný riadok pre hasNext bez drahého total count.
Poradie je jednoznačné; offset stránky nie sú nemenný snapshot počas súbežných nových insertov.

Response: offerId, bookingId, vehicleId, status, effectiveStatus, actionable, createdAt, expiresAt,
respondedAt, reasonCode, unavailabilityReason, vehicleCategory, routePrecision a routePreview.
Žiadne Customer/Account/Session ID, zákaznícke meno, telefón, e-mail, presná adresa, cena, odmena či provízia.
Route preview obsahuje pickup/via/dropoff v pôvodnom poradí, súradnice zaokrúhlené HALF_UP na dve
desatinné miesta (`APPROXIMATE_0_01_DEGREE`). Je to približná oblasť na rozhodnutie adresáta,
nie presná navigačná trasa, live poloha vodiča ani garantovaný kilometrový polomer.
Aj približná trasa je údaj určený iba adresátovi; jemnejší predaccept rozsah sa má posúdiť pred pilotom.

Decline telo môže chýbať alebo byť `{}`. Stav, identity, vozidlo ani voľný text dôvodu sa neprijímajú.
Rovnaký už DECLINED zdroj vráti 200 bez auditu, aj keď sa neskôr zmení prevádzková spôsobilosť.
Vyžaduje sa však živá session a DRIVER vlastníctvo aj pri opakovaní. EXPIRED/REVOKED alebo aktuálne
neplatný OFFERED vracajú 409 OFFER_NOT_ACTIONABLE alebo CANDIDATE_NOT_ELIGIBLE.
Neznáme polia, zlé UUID/JSON/stránkovanie: 400 INVALID_REQUEST; nevhodný typ tela: 415;
DB konflikt: 409 OFFER_STATE_CONFLICT; chyba úložiska: 503 DISPATCH_UNAVAILABLE bez SQL/PII.
Existujúce Bearer/cookie/CSRF a zákaz zmiešaných transportov zostali zachované, všetky odpovede no-store.
Nevzniká CSRF výnimka. Anonymný POST bez CSRF môže dostať existujúce 403 pred autentifikáciou.

## Aktuálna platnosť verzus uložená história

`status` je uložený stav. Pre uložený OFFERED sa pri každom čítaní vypočíta effectiveStatus/actionable:

1. Dosiahnuté vlastné expires_at → EXPIRED, actionable=false.
2. Booking nie je ready vrátane dosiahnutého search deadline → REVOKED, actionable=false.
3. Driver/Vehicle/Fleet už nie sú eligible, zmenilo sa vehicle alebo konkrétne assignment ID, alebo kategória → REVOKED, actionable=false.
4. Aktívna kapacitná rezervácia Driver alebo Vehicle → REVOKED/CAPACITY_UNAVAILABLE.
5. Inak OFFERED, actionable=true je aktuálna projekcia pre accept/decline; samotné čítanie kapacitu nerezervuje.

reasonCode patrí uloženému auditu, unavailabilityReason vysvetľuje aktuálnu projekciu. GET nič nezapisuje.
Čítacia projekcia je informácia z aktuálnych neblokujúcich modulových čítaní, nie transakčná rezervácia
ani sľub synchronizácie počas súbežnej zmeny. Operácia decline používa zámky a revalidáciu.
Bookings po cancel nevolá Dispatch; nevzniká cyklus ani neoverená garancia okamžitého doručenia udalosti.
Pri GET začatom po commite storna už Booking read označí ponuku ako neplatnú, hoci uložený Offer
môže ešte čakať na reconciliation. Acceptance vždy zamyká a znovu overuje Booking.

## TTL a worker

Vlastné `expires_at=created_at+offer TTL` je nezávislé od quote expiry aj Booking search deadline;
môže byť neskôr než search deadline, ale po ňom ponuka nikdy nie je actionable.
Clock je injektovateľný, serverové časy majú mikrosekundovú presnosť.

| Nastavenie / env | Default |
|---|---|
| taxido.dispatch.offers.enabled / TAXIDO_DISPATCH_OFFERS_ENABLED | false, vytváranie vypnuté |
| taxido.dispatch.offers.ttl / TAXIDO_DISPATCH_OFFER_TTL | prázdne, bez produkčnej hodnoty |
| taxido.dispatch.offers.worker-enabled / TAXIDO_DISPATCH_WORKER_ENABLED | false |
| taxido.dispatch.offers.batch-size / TAXIDO_DISPATCH_BATCH_SIZE | 100, rozsah 1–500 |
| taxido.dispatch.offers.poll-delay / TAXIDO_DISPATCH_POLL_DELAY | PT30S, technický fixed delay |

Enabled vyžaduje explicitný kladný ISO Duration TTL s mikrosekundovou presnosťou, technicky najviac P1D.
Testy používajú PT2M; nie je to schválený produkčný timeout. Worker môže byť zapnutý aj pri vypnutom
vytváraní, aby vedel dočistiť existujúce ponuky. Ani jedna operácia nevyberá ďalších kandidátov.

`DispatchService.reconcileBatch()` vyberá najviac batch-size OFFERED kandidátov a zamyká ich
podľa UUID ASC s FOR UPDATE SKIP LOCKED. Výber priority je oddelený od deterministického získania zámkov.
Uprednostní ponuky s dosiahnutým vlastným TTL, potom najmenej kontrolované last_checked_at (NULL prvé), UUID.
Tým sa zabráni opakovanému prezeraniu len prvých platných ponúk na úkor neskontrolovaných.
Platnej ponuke aktualizuje iba technický last_checked_at, neplatnej zapíše jeden terminálny stav + audit.
Pri súčasnom TTL a Booking invalidation je priorita EXPIRED; inak REVOKED s konkrétnym reason code.
Termálne ponuky už nevyberá. Worker nemení Booking a nevytvára novú ponuku po decline/timeout.

Jedna bounded transakcia zahŕňa dávku a audity; chyba rollbackne aj už spracované riadky dávky.
Viaceré inštancie preskočia zamknuté ponuky, ďalší tick ich skúsi znova. Jeden scheduled tick volá
jednu dávku cez proxied službu, bez neobmedzeného loopu a externých HTTP volaní.
Worker drží **iba Offer riadkové zámky** a cudzie moduly číta bez ich zámkov. Vďaka tomu nevytvorí
opačné poradie Offer → Booking/Driver. Reconciliation je opakovateľná, konzervatívna a eventual:
môže zaznamenať stratu eligibility pri kontrole, ale negarantuje okamžité spracovanie každej súbežnej zmeny.
Dostupnosť workera, backlog a dlhé zámky ovplyvňujú oneskorenie; pri väčšom objeme treba zmerať query/sort náklady.

## V12, integrita a oprávnenia

`V12__create_dispatch_offers.sql` nemení V1–V11 a vytvára:

| Tabuľka | Pravidlá |
|---|---|
| dispatch_offer | UUID, Booking/Driver/Vehicle FK RESTRICT, composite FK assignment/driver/vehicle, trvalý UNIQUE Booking/Driver, kontrolované stavy/časy/reason, immutable route preview/kategória |
| dispatch_offer_audit | UUID, Offer FK a composite owner Driver FK, previous/new state, CUSTOMER kontakty sa neukladajú, SYSTEM alebo DRIVER aktér, serverový čas a reason |

V12 dopĺňa UNIQUE(id,driver_id,vehicle_id) na historický driver_vehicle_assignment pre composite FK.
Offer indexy pokrývajú driver históriu/pending ponuky, Booking, TTL a reconciliation poradie.
CHECK vyžaduje koherentný status/responded_at/closed_at/reason; DECLINED pred vlastným expires_at,
EXPIRED po dosiahnutí expires_at, žiadne nekonečné closure timestamps.
Pôvodný V12 audit CHECK povoľuje štyri hrany; V13 pridáva ACCEPTED/DRIVER_ACCEPTED a nové REVOKED dôvody.
Aktér má kontrolovaný typ/ID; SYSTEM používa NULL.
Partial UNIQUE zaručuje jeden CREATE audit a jeden odchod z OFFERED celkovo, nielen jeden audit na cieľový stav.

Runtime: SELECT/INSERT na oboch tabuľkách; UPDATE iba status/responded_at/closed_at/reason_code/last_checked_at
na Offer. Žiadny UPDATE identít, assignment, kategórie, route preview, created/expires času.
Audit je append-only, bez UPDATE/DELETE. Žiadne runtime DELETE/DDL, automatické mazanie histórie,
kopírovanie hesiel/API kľúčov ani produkčný seed. V12 sa aplikuje iba v izolovaných testovacích DB.

## Locking a acceptance 3C.2

Vytvorenie/decline/acceptance: **Fleet shared context → zoradené Account FOR NO KEY UPDATE
→ Booking FOR UPDATE → Driver → Vehicle → Offer**. Viac Offer sa zamyká podľa PostgreSQL UUID ASC.
Administračné affiliation/assignment operácie naďalej získavajú výlučný Fleet context prvý;
nezávislé Dispatch operácie so zdieľaným režimom môžu prebiehať súčasne.
Driver/Vehicle lock refreshuje JPA entity. Worker získava iba Offer zámky a žiadne opačné cudzie zámky.
Account režim zostáva konfliktný s eligibility writermi, ale neblokuje FK audit KEY SHARE,
čo je potrebné aj keď prijímajúci vodič má súčasne ADMIN rolu.

Dispatch vlastní ACTIVE rezervácie s partial UNIQUE Booking/Driver/Vehicle, Bookings vlastní jediný
SEARCHING → ASSIGNED prechod a DRIVER_ACCEPTED audit. Offer ACCEPTED a revokácia ostatných
OFFERED/BOOKING_ASSIGNED sa commitnú spolu s rezerváciou aj Booking. Retry úspešnej ponuky vráti
pôvodnú rezerváciu/čas bez nových zápisov. Zlyhanie rezervácie alebo auditu rollbackne všetko.
GET neponúka pridelený Booking ako actionable. Neexistuje release API ani implicitné uvoľnenie
po offline/expirácii session/spotrebovaní ponuky.

V13 rozširuje iba potrebné lifecycle/audit CHECK, pridáva kapacitný model a dôkaz rezervácie
v Booking audite. Runtime má na rezerváciách iba SELECT/INSERT, históriu nemôže meniť alebo mazať.
Presný REST/DB kontrakt, poradie, transakcie, testy a zostávajúce riziká:
[Atomic Driver Acceptance](dispatch-acceptance-implementation.md).

## Legacy podklady a otvorené rozhodnutia

Read-only: `C:\Users\Sebastián Šatan\source\repos\TAXIDO\deployment\subdomains_20261001\driver\vodic.php`:
markOffer okolo 286–299 aktualizuje poslednú ponuku alebo vkladá reakciu bez preukázaného trvalého
dedup kľúča; driver pool okolo 609–640 zobrazuje NOVA objednávky a filtruje predchádzajúce odmietnutia/
timeout/zrušenia, pričom vyberá aj zákaznícke kontakty. Reject okolo 782–813 môže meniť aj Booking na ZRUSENA.
Tieto legacy prístupy sa nepreberajú ako nový autorizačný kontrakt ani ako dôkaz finálneho matchingu.

Externý text `C:\Users\Sebastián Šatan\Desktop\taxido_schema1.sql`: order_offer od 3187 má nullable TTL,
pokus a FK CASCADE, bez UNIQUE Booking/Driver; cleanup_matching okolo 4523 maže expirované a staršie
než deň. Nový Dispatch ponecháva históriu, vyžaduje TTL, používa serverové eligibility a odmietnutím
nemení Booking. Aktuálne produkčné spúšťanie legacy routine ani finálna matching politika neboli overované.

Otvorené: produkčný TTL a zapnutie, dôveryhodný live tracking, výber/kandidátske poradie a fan-out,
prípadné re-offer pokusy, presnejší predaccept rozsah trasy, retencia/audit korelácia,
budúce uvoľnenie jazdnej kapacity a Ride Execution lifecycle. Bez automatického GPS/random výberu,
platieb, provízie, Ride Execution, Redis/Kafka alebo produkčnej migrácie.

## Overenie

JUnit, reálny HTTP/Spring Security a PostgreSQL 17.11/Testcontainers, izolované admin approval flows,
testovacie tarify a lokálny OSRM mock. Testy overujú eligibility, IDOR/RBAC, stránky/poradie,
privacy preview, Bearer/cookie/CSRF, retry, súbehy, storno/stratu eligibility počas tvorby,
TTL/deadline/reconciliation, SKIP LOCKED, rollback vrátane druhej položky dávky, V11→V12,
DB constraints/runtime práva a modulové hranice. Produkčné ponuky sa nerozosielajú.
Reprodukcia: z backend `.\mvnw.cmd -B -ntp verify` s Docker enginom a Windows workaroundom z README.
Úplný build log a počet testov sú uvedené v backend README.

Overené 2026-10-24: Maven `verify` **BUILD SUCCESS**, **710 testov, 0 failures, 0 errors, 0 skipped**,
vrátane Spring Boot repackage. Zachovaných všetkých 626 scenárov v 21 pôvodných sadách;
pridaných 70 Dispatch integračných + 12 konfigurácia + 2 architektonické kontroly.
Staršie migračné očakávania a checksum fixture sa aktualizovali na V12, bez odstránenia pôvodných scenárov.
Log: `backend/target/dispatch-verify.log`, XML/text reporty: `backend/target/surefire-reports/`.
SHA-256 V1–V11 a troch pôvodných architektonických dokumentov zostali nezmenené.
Legacy, React, Android, trvalý Compose volume a produkcia sa nemenili; bez Git commitu.
Žiadne produkčné rozosielanie, matching, acceptance ani kapacitná rezervácia sa neaktivovali.

Etapa 3C.2, 24. 10. 2026: Maven `verify` **BUILD SUCCESS**, **777 testov, 0 failures/errors/skipped**.
Zachovaných všetkých 710 pôvodných scenárov + 67 acceptance integračných; V1–V12 majú nezmenené SHA-256.
Výsledky, presná lock hierarchy, V13 a kontrakt budúcej kapacity: [Atomic Driver Acceptance](dispatch-acceptance-implementation.md).
