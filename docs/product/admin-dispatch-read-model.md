# I13 — ADMIN Dispatch queue a kandidáti

Historický kontrakt I13. Queue a candidates endpointy boli odstránené podľa [ADR-003](../architecture/adr-003-postgis-automatic-dispatch.md).

Implementácia na `dev`, základ `1a7edc3`. I13 pridáva iba čítanie. Existujúce
`GET /api/v1/admin/bookings/{bookingId}` a `POST /api/v1/admin/bookings/{bookingId}/abort`
zostávajú recovery API s pôvodnou authorization. Nevzniká offer command, matching ani UI.

## HTTP kontrakt

- `GET /api/v1/admin/dispatch/queue?limit=20&cursor=...`
- `GET /api/v1/admin/dispatch/queue/{bookingId}/candidates?limit=20&cursor=...`

Oba parametre sú voliteľné. Limit: default 20, minimum 1, maximum 50; iba kanonické desiatkové
celé číslo bez úvodných núl. Každá úspešná aj chybová odpoveď má `Cache-Control: no-store`.

Queue response: `{items: DispatchQueueItem[], nextCursor: string|null}`.

| DispatchQueueItem | Typ |
|---|---|
| bookingId | UUID |
| status | string, vždy SEARCHING |
| createdAt | UTC Instant |
| searchDeadline | UTC Instant alebo null |
| vehicleCategory | existujúca kategória vozidla |
| paymentMethod | existujúca platobná metóda, aktuálne CASH |
| ready | boolean |
| unavailableReason | string alebo null |

Candidate response: `{items: DispatchCandidateItem[], nextCursor: string|null, ready: boolean, unavailableReason: string|null}`.

| DispatchCandidateItem | Typ |
|---|---|
| driverId | UUID |
| vehicleId | UUID |
| vehicleCategory | existujúca kategória vozidla |
| fleetId | UUID alebo null pre nezávislú dvojicu |
| eligibleSnapshot | boolean, pri vrátenom kandidátovi true |

Candidate page obsahuje readiness Bookingu, aby klient rozlíšil nepripravenú objednávku od
pripravenej objednávky bez kandidátov. Pri nepripravenosti vracia 200 s prázdnym `items`,
`nextCursor=null`, `ready=false` a dôvodom. Neznámy alebo už nie SEARCHING booking vracia
404 `BOOKING_NOT_FOUND`; nejde o univerzálny detail objednávky.

Chyby majú iba `{status,code,message}`: 400 `INVALID_REQUEST` (limit/cursor/UUID),
401 `UNAUTHENTICATED` (chýbajúca, expirovaná, revokovaná session alebo neaktívny účet),
403 `FORBIDDEN` (aktuálna rola neoprávňuje), 404 `BOOKING_NOT_FOUND`,
503 `DISPATCH_UNAVAILABLE` (nedostupné domain čítanie). Identity chyby zachovávajú existujúci bezpečný handler.

## Pripravenosť a konfigurácia

`SEARCHING` je uložený serverový stav. `ready` je read-only predbežný výsledok:

1. Stav SEARCHING, inak interné pravidlo `BOOKING_NOT_SEARCHING` (candidate HTTP dáva 404).
2. CASH, inak `PAYMENT_NOT_SUPPORTED` (súčasná DB už CASH vynucuje).
3. Nenulový deadline musí byť striktne v budúcnosti, inak `SEARCH_DEADLINE_ELAPSED`.
4. Existujúci profil a aktívny overený CUSTOMER s aktuálnou rolou, inak `CUSTOMER_NOT_ACTIVE`.
5. `DispatchPolicy.enabled`, inak `DISPATCH_DISABLED`.

Prvé štyri pravidlá zdieľajú `BookingService.DispatchContext.ready` a nová minimálna Booking
projekcia cez `DispatchBookingSnapshot.unavailableReason`. Priorita dôvodov je uvedené poradie.
`BookingSearchPolicy.enabled` určuje generovanie nových deadline a worker režim; neznamená
vypnutie dispatch pripravenosti starých objednávok. `searchDeadline=null` zostáva prípustný.
Dispatch default je vypnutý: queue je viditeľná s `DISPATCH_DISABLED`, kandidáti sú prázdni.
GET nikdy nevolá expiráciu ani reconciliation worker. Čas sa vyhodnotí aj po candidate SQL,
aby pomalý dotaz nevrátil kandidátov po deadline.

## Authorization a PII

Security chain už chráni `/api/v1/admin/**` rolou ADMIN. Obe application operácie navyše
volajú `IdentityAccountAccess.requireAdministrator`: skutočný principal, živá serverová session,
aktívny overený účet a aktuálna ADMIN rola. CUSTOMER, DRIVER a scoped Fleet MANAGER bez ADMIN
nemajú prístup. Žiadne actor UUID, X-Admin ani test-only bypassy.
Cookie aj Bearer transport používajú existujúce pravidlá; GET nepridáva CSRF výnimky.

Projekcie ani HTTP DTO nenačítavajú kontakty, e-mail, mená, telefón, quote JSON, presné body trasy,
GPS, billing ani audity. Driver displayName neexistuje a nevymýšľa sa. Cursor neobsahuje PII ani
oprávnenie. Authorization sa vykoná na každej stránke.

## Pagination a konzistencia

Queue: `ORDER BY created_at ASC,id ASC`, pokračovanie `(created_at,id)>(?,?)`.
Candidates: `ORDER BY driver_id ASC`, pokračovanie `driver_id>?`.
Oba dotazy vracajú najviac `limit+1` riadkov; dodatočný riadok iba určuje `nextCursor`.
Žiadny OFFSET, COUNT, nearest-driver score ani vzdialenostné radenie.

Queue cursor je 29 bajtov: verzia 1, epoch seconds (8), nanos (4), UUID (16),
Base64URL bez paddingu, presne 39 znakov. Kandidátsky cursor: verzia 2 + UUID,
17 bajtov a presne 23 znakov. Dekódovanie overuje formát, verziu, opätovné kanonické zakódovanie,
mikrosekundovú presnosť a rozsah timestampov rokov 1–9999. Typy cursorov sa nedajú zameniť.
Vzorec z I08 je zachovaný samostatne bez závislosti Dispatch na customer-only `BookingListQuery`;
pre dva malé formáty nevzniká univerzálny cursor framework. Cursor nie je podpis ani prístupový token.

Jedna požiadavka používa read-only REPEATABLE_READ transakciu bez explicitných row/advisory lockov.
Medzi stránkami neexistuje globálny snapshot: stav/eligibility môže položku odstrániť alebo pridať.
Klient pri obnove začína prvou stránkou. Commitnutá zmena počas čítania sa môže prejaviť až ďalším GET.

## Candidate politika a modulárne hranice

Drivers vystavuje úzky parametrizovaný SQL relation read kontrakt
`DriverDispatchDiscovery.eligibleRelationSql()` (jediný parameter je kategória). Vlastná repository
projekcia reprodukuje `DriverService.dispatchCandidate` a `FleetPolicy.operationalContext` bez
používania cudzích repository implementácií ako business autority. Dispatch repository túto
projekciu zloží s vlastnými dvoma `NOT EXISTS ACTIVE reservation` filtrami pred LIMIT.
Tým zostáva SQL rezervácií vo vlastniacom module a nevzniká reverse dependency Drivers → Dispatch.
Neexistujú nové doménové agregáty ani business writery.

SQL vyžaduje aktívny overený účet s aktuálnou DRIVER rolou, APPROVED online profil,
aktuálny assignment, APPROVED active vozidlo správnej kategórie. Existujúce unikátne partial indexy
vynucujú jedno aktívne priradenie na vodiča aj vozidlo. Fleet kontext povoľuje obe null affiliation
alebo rovnakú aktívnu flotilu. Rôzne flotily, iba jedna affiliation a neaktívna flotila sú odmietnuté.
Driver aj vehicle musia byť bez ACTIVE rezervácie. OFFERED ponuka sama o sebe nerezervuje kapacitu.

Výsledok presne pokrýva dnešné persistované eligibility pravidlá v databázovom snapshote,
plus readiness a Dispatch enabled. Nevypočítava dynamickú GPS/ETA politiku, ktorá neexistuje.
`eligibleSnapshot=true` nezaručuje budúcu eligibility. I14 musí znova overiť všetky podmienky
pod existujúcimi transakčnými lockmi; I13 nič nerezervuje a neposkytuje oprávnenie na mutáciu.
Pri zmene owning politík treba aktualizovať aj SQL read kontrakt a parity testy.

## SQL/index analýza a migrácie

Audit V6/V8/V10/V12/V13/V20–V22 potvrdil existujúce SELECT grants runtime roly.
Queue používa partial `booking_searching_idx(created_at,id) WHERE status='SEARCHING'`.
Candidates využívajú existujúce PK/role indexy, `driver_vehicle_one_active_driver_idx`,
`driver_vehicle_one_active_vehicle_idx`, `fleet_driver_current_idx`, `fleet_vehicle_current_idx`,
`dispatch_capacity_active_driver_idx` a `dispatch_capacity_active_vehicle_idx` podľa rozhodnutia plannera.
Žiadna nová migrácia ani grant; V1–V22 sa nemenia.

Merací test používa 409 Bookingov, 3009 vodičov/vozidiel/assignmentov a 8 skutočne prijatých
ACTIVE rezervácií. `ANALYZE` vykoná fixture owner; presné produkčné SQL s bind parametrami
meria runtime rola cez `EXPLAIN (ANALYZE,BUFFERS)`, prvá aj cursor stránka, bez vynútenia indexu.
Plné plány a výsledky sú v [evidencii](admin-dispatch-read-evidence/README.md).
Syntetický dataset dokazuje tento plán, nie produkčné SLA pri ľubovoľnej distribúcii.

## Testy a skutočný HTTP E2E

`AdminDispatchReadIntegrationTest` používa disposable PostgreSQL 17 Testcontainers, runtime
`taxido_app`, nezmenené migrácie a lokálny OSRM stub. Samostatný scenár
`isolatedHttpDiscoveryPresenceAndNoMutations` rozlišuje setup od produktového HTTP toku:

- Offline infra fixture vytvorí syntetické identity, role, heslové hashe a sessions v izolovanej DB.
- CUSTOMER profile, ADMIN tarifa/aktivácia, quote a CASH booking vzniknú cez existujúce HTTP API.
- ADMIN onboarding/approval vozidiel a vodičov aj assignment idú cez existujúce HTTP API.
- I12 PATCH presence zapne vodiča ONLINE; druhý zostane OFFLINE.
- Skutočný ADMIN GET queue nájde booking; GET candidates vráti online vodiča a vylúči offline.
- Po I12 OFFLINE nový GET vodiča vylúči. Existujúci trusted offer po čítaní zlyhá na eligibility.
- Celé business JSON snapshoty pred/po GET sú totožné; nulové offers a reservations.

Cookie ADMIN login/read sa testuje samostatne; Bearer reads sú súčasťou hlavného scenára.
Negatívne fixture eligibility zmeny a hromadné performance dáta používa iba izolovaný DB owner;
nejde o nové verejné HTTP endpointy ani tvrdenie o úplnom HTTP provisioning identity.
Žiadne platené Google volania, existujúca lokálna DB, produkčné identity alebo credentials.

Ďalšie testy: prázdna queue, rovnaké timestamps, limity 1/20/50, kanonické cursory,
cancel/expire/assigned a zmena medzi stránkami, null/expired deadline, deaktivovaný CUSTOMER,
vypnutý Dispatch, fleet kombinácie, driver/vehicle approval/aktivita/rola/assignment/kategória,
busy driver a busy reassigned vehicle, kandidat pagination, konštantný počet SQL dotazov,
401/403/404/400/503, živé cookie/Bearer sessions, revoked/expired session a role revocation,
no-store, presné minimálne polia, bez read-side business mutácií a modulárne hranice.

Reprodukcia na Windows: existujúci [Linux Maven runner](google-routes-pricing.md) s anonymným
Linux target volume. Cielené: `sh mvnw -B -ntp -Dtest=AdminDispatchReadIntegrationTest,DispatchReadQueryTest,ModuleBoundaryTest test`.
Následne bez skip flags alebo filtrov `sh mvnw -B -ntp verify` vrátane JAR repackage.
Konkrétne výsledky a zoznam zmenených súborov sú v evidencii.

## Otvorené obmedzenia a ďalšie etapy

I14 ADMIN create-offer command a I16 React operátor zostávajú otvorené. Bez I14 nejde o
kompletný HTTP-only dispatch lifecycle. Snapshot môže zastarať okamžite po odpovedi.
GPS, ETA, matching, automatický dispatch, platby a nová DISPATCHER rola sú mimo I13.
