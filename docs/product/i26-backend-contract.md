# I26-BE01 — API a overenie

[Architektúra, audit a privacy](i26-live-tracking-architecture.md). Táto referencia zachytáva
pôvodný backend checkpoint s Flyway V27 a syntetickými príkladmi. Aktuálne zapojenie oboch
debug/UAT Android klientov je evidované v [DEMO-03](../STATUS.md#demo-03).

## DRIVER write

`PUT /api/v1/drivers/me/bookings/{bookingId}/location`, application/json.
Existujúca živá DRIVER bearer session alebo cookie + CSRF; žiadny nový credential transport.

```json
{"latitude":48.123456,"longitude":17.123456,"accuracyMeters":12.5,"observedAt":"2026-10-30T12:00:00Z"}
```

Presne štyri povinné polia. Čísla musia byť JSON numeric, nie string/boolean/null;
finite latitude -90..90, longitude -180..180, accuracy >0 a najviac configured max (default 100 m).
Timestamp je ISO-8601 instant string, normalizovaný na PostgreSQL mikrosekundy.
Age musí byť striktne menší než 45 s, povolená budúcnosť je najviac 2 s.
Unknown fields vrátane driverId/accountId/vehicleId sa odmietajú.

200 receipt obsahuje presne `observedAt`, `receivedAt`, `expiresAt` (ISO instant strings).
`expiresAt = min(observedAt,receivedAt) + freshness`; mierne budúci client clock nedostane dlhšiu platnosť.
Žiadne GPS v receipt. Presný duplikát v platnom okne vráti pôvodný receipt bez druhého DB zápisu.
Nepridáva sa Idempotency-Key. Žiadny offline replay ani automatický retry starej vzorky po sieti.
Novší sample pred uplynutím intervalu dostane 429; starší/konfliktný rovnaký čas 409.
Konkrétny súbežný najnovší sample môže byť rate-limited; žiadny prijatý novší bod však starší request neprepíše.

## CUSTOMER read

`GET /api/v1/bookings/{bookingId}/driver-location`, iba živý CUSTOMER vlastník konkrétneho Bookingu.
Bearer aj cookie používajú rovnakú ownership politiku; GET nepotrebuje CSRF token.

200 obsahuje presne:

```json
{"latitude":48.123456,"longitude":17.123456,"accuracyMeters":12.5,"observedAt":"2026-10-30T12:00:00Z","expiresAt":"2026-10-30T12:00:45Z"}
```

Neobsahuje driver/account/vehicle/session/reservation ID, receivedAt, kontakty, trasu ani ETA.
Žiadny bod znamená **204 s prázdnym telom**, nikdy súradnice 0,0 ani syntetický fallback.
Autorizovaný skutočný bod 0,0 nie je všeobecne neplatný geografický údaj.
Súradnice sa nepridávajú do existujúceho detailu/zoznamu/histórie Booking DTO.

| HTTP | Význam pre tento kontrakt |
|---|---|
| 200 | Prijatý write receipt alebo čerstvý autorizovaný snapshot |
| 204 GET | Žiadny prijatý bod, stale/nepresný bod alebo zdroj už nemá approval/rolu/živú session; odstrániť marker |
| 400 | INVALID_REQUEST: JSON typy/missing/extra/UUID; INVALID_LOCATION: neplatné finite/range hodnoty |
| 401 | UNAUTHENTICATED: session chýba, je revokovaná/expirovaná alebo účet neaktívny podľa existujúceho filtra |
| 403 | FORBIDDEN / CSRF_INVALID / existing mixed-credential guard; anonymný unsafe request môže skončiť na CSRF pred auth |
| 404 | BOOKING_NOT_FOUND: foreign/unknown Booking; PUT bez vlastnej rezervácie alebo approved profilu |
| 409 | RIDE_TRACKING_INACTIVE: vlastná nepriradená/terminálna/nepotvrdená jazda; LOCATION_OUT_OF_ORDER: staršia/konfliktná vzorka; DRIVER_NOT_ELIGIBLE pri suspension zistenej po lock wait |
| 415 | UNSUPPORTED_MEDIA_TYPE |
| 422 | LOCATION_STALE / LOCATION_IN_FUTURE / LOCATION_INACCURATE |
| 429 | LOCATION_RATE_LIMITED, ďalší pokus až po intervale a s aktuálnou vzorkou |
| 503 | TRACKING_UNAVAILABLE alebo existujúce IDENTITY_UNAVAILABLE; bounded backoff, nič nevydávať za čerstvý pohyb |

Chyba má iba `{status,code,message}` a bezpečný generický text. Všetky controller aj security odpovede
majú `Cache-Control: no-store`. Nie je public UUID read, public tracking token ani ADMIN/Fleet bypass.
Nový GET po terminal/revoke commite je neprístupný nezávisle od cleanupu. In-flight RR snapshot má
limity popísané v architektúre. Pri session refresh môže bod zo starej revokovanej source session zmiznúť;
publikovanie sa obnoví až novým platným uploadom, nie republish duplikátu pod novou session.

Klient má používať serverové expiresAt/receipt a monotónny elapsed čas; lokálne wall-clock posunutie
nesmie predĺžiť platnosť. Úspešný GET sám nezaručuje, že vodič práve meria alebo sa pohybuje.
204/401/403/404/409/expiry, zmena účtu a terminálny booking zrušia zobrazenie/poll podľa významu chyby.

## Nastavenia

Prefix Spring `taxido.tracking.location.`, env `TAXIDO_RIDE_LOCATION_`:

| Property / env suffix | Default | Validované hranice |
|---|---|---|
| freshness / FRESHNESS | PT45S | 5 s..2 min |
| future-skew / FUTURE_SKEW | PT2S | 0..5 s |
| max-accuracy-meters / MAX_ACCURACY_METERS | 100 | finite >0..10000 |
| min-interval / MIN_INTERVAL | PT10S | 1..30 s, striktne menej než freshness |
| retention / RETENTION | PT5M | aspoň freshness + future-skew, najviac 24 h |
| cleanup-enabled / CLEANUP_ENABLED | true | Vypnutie neobíde freshness/authorization |
| cleanup-delay / CLEANUP_DELAY | PT1M | Scheduler fixed delay; max 500 delete/cyklus |

Validované durations majú najviac mikrosekundovú presnosť. Neplatná GPS politika odmietne štart.
Tieto defaults sa **nepremietajú do AD01**. V27 technické stropy nie sú aplikačná konfigurácia.
Nasadenie: explicitné `mvn -P migration flyway:validate flyway:migrate` podľa existujúceho DB runbooku
s migration credential; až potom nový runtime build. Žiadne automatické DDL pri štarte/reset starých migrácií.

GPS/JSON sa nelogujú v controllery/service/repository/handleri; request/sample/snapshot toString je redigovaný.
Prevádzkový access log má mať templated path, status a trvanie, bez body/query GPS; SQL bind TRACE,
request/response body capture a APM payload capture na týchto endpointoch nesmú byť zapnuté.
Metriky nesmú mať súradnice, raw SQL parametre, credentials alebo osobné identifikátory v labels.

## Request a finančný model

Nasledujúci model predpokladá 30 min aktívne sledovanej jazdy, jednu session zákazníka,
pravidelný interval a žiadne retry; počíta intervalové requesty bez úvodného načítania a ostatných API.

| Model | PUT | GET | Spolu | Platené GPS provider calls |
|---|---:|---:|---:|---:|
| Pohyb upload 10 s, poll 10 s | 180 | 180 | 360 | 0 |
| Pohyb upload 10 s, poll 15 s | 180 | 120 | 300 | 0 |
| Pohyb upload 15 s, poll 15 s | 120 | 120 | 240 | 0 |
| Stationary heartbeat 30 s, poll 15 s | 60 | 120 | 180 | 0 |
| Bez otvoreného tracking pohľadu, upload 15 s | 120 | 0 | 120 | 0 |
| 100 súčasných jázd, upload/poll 15 s | 12000 | 12000 | 24000 | 0 |

Vzorec: PUT ≈ duration/uploadInterval, GET ≈ watchingDuration/pollInterval.
Úvodný immediate request môže pridať po jednom PUT/GET; viac watcherov násobí GET.
Retried/odmietnuté requesty sa účtujú ako HTTP/SQL záťaž; limity nezaručujú nulové náklady na flooding.
Server default dovolí najviac jednu **zmenu** každých 10 s na jazdu, približne 6/min plus prvý bod.
Android polling /me/status a existujúce Google quote/ETA/navigation nie sú zahrnuté.
Cena za GPS provider API je nulová; CPU, PostgreSQL, storage/WAL, sieť a observability zostávajú infra náklady.

## Overenie a merania

Testy používajú skutočný Spring Boot HTTP server, PostgreSQL 17.11 Testcontainers, Flyway V1–V27,
runtime taxido_app a izolovaný lokálny routing stub iba pre vytvorenie quote. Business fixture
profile/approval/vehicle/offer/ACCEPT/ARRIVE/START/COMPLETE/ABORT ide cez produkčné HTTP.
Syntetické identity a zásahy do času/práv sú obmedzené na disposable DB. Screenshoty sa nevytvárajú.

`RideLocationIntegrationTest` overuje ownership/role/CSRF, tri aktívne stavy, terminal A→B,
strict payload/accuracy/time, idempotenciu podľa nemenného xmin/ctid, interval a súbehy,
revokáciu/approval/OFFLINE, retention, runtime grants, composite FK, safe 503,
20 opakovaných GET a 24 súbežných GET, SQL budget a žiadny nárast provider call countera.
SQL counter je test-only DataSource proxy s HTTP filter scope pred security: počíta prepared aj plain
statements vrátane autentifikácie a DB času. Background workers sú mimo merania; counter neuchováva
bind hodnoty a nepočíta JDBC BEGIN/COMMIT ani connection setup.

Focused gate: **111 testov PASS, 0 FAIL/ERROR/SKIP**, z toho 55 ride-tracking PostgreSQL/HTTP scenárov
plus 2 tracking policy testy; zvyšok je AD01 a module-boundary regresia. Fixture pre quotes má iba
v tejto testovacej triede lokálny stub budget 120/min; produkčné provider limity sa nemenia.
Identity delivery worker je v I26 aj AD01 GPS fixture vypnutý, aby background SQL nesúťažilo s fixture TRUNCATE;
existujúce Identity/delivery testy zostávajú zachované.

| Meraná HTTP operácia | SQL executions | GPS DML |
|---|---:|---:|
| Nový PUT | 22 | 1 upsert |
| Identický PUT | 20 | 0 |
| Rate-limited PUT | 20 | 0 |
| Čerstvý owner GET | 13 | 0 |

Regresné ceilings sú PUT ≤25 a GET ≤13; repeated/concurrent GET musia mať presne násobok
jedného read rozpočtu. 20 sekvenčných nezmenených GET = **260 SQL / 307 ms celkovo**;
24 súbežných GET = **312 SQL / 208 ms celkovo**, Hikari pool 2, virtuálne HTTP threads,
Linux Maven/Temurin 21 v Docker Desktop proti PostgreSQL 17.11. Čas zahŕňa lokálny HTTP client overhead;
nevykazuje produkčné p95/p99 ani batériu. Meraná tabuľka má jeden riadok, nie produkčnú populáciu.
Počet provider calls v GPS uploadoch/readoch sa nezvýšil: **0**.

Relevantný prirodzený plán bez vypínania seqscan (EXPLAIN ANALYZE, BUFFERS):

```text
Index Scan using ride_current_location_pkey on ride_current_location
  Index Cond: (booking_id = '[synthetic-booking-id]'::uuid)
  actual rows=1, loops=1, Buffers: shared hit=2
  Planning Time: 0.378 ms; Execution Time: 0.027 ms
```

Je to dôkaz indexed single-ride lookupu na izolovanej fixture, nie veľkého load testu.
Pri meranom query rozpočte model 30 min upload/poll 15 s znamená približne **4200 SQL / jazda**;
100 takých sledovaných jázd asi 420000 SQL/30 min (~233/s), bez retry a ostatných API.
Model 10 s/10 s má približne 6300 SQL/jazda; stationary 30 s/15 s približne 2880.
Tieto výpočty sú plánovanie kapacity, nie nameraná produkčná priepustnosť.

Celý backend `sh mvnw -B -ntp verify`: **1970 PASS, 0 FAIL/ERROR/SKIP**, vrátane JAR a Spring Boot repackage.
Samostatný finálny retest I26 fixture: **55/55 PASS**. Diff/security review bez otvoreného blokujúceho nálezu.
Ignored výsledky tejto realizácie:
`.cache/i26/focused.log`, `focused-reports/`, `focused-budget.txt`, `focused-plan.txt`,
`verify.log`, `verify-reports/`, `budget.txt`, `plan.txt`.
Počiatočný broad run odhalil pevné V26 migračné počty v existujúcich testoch; očakávania sa posunuli
presne o V27, bez odstránenia checksum/idempotency/receipt/permission assertions.
Počiatočný rozšírený focused run prekročil 60/min quota lokálneho quote stubu; fixture budget je opravený.
Ďalší broad run odhalil deadlock AD01 fixture TRUNCATE s nesúvisiacim Identity delivery workerom.
Iba GPS fixtures dostali explicitné delivery-enabled=false; následný čistý úplný verify prešiel bez chýb.
Identity/delivery ani GPS assertions sa neodstránili alebo neoslabili.


Reprodukcia z koreňa repo cez dokumentovaný Linux Maven runner, Docker socket, existujúci `.m2`
a samostatný anonymous target volume, rovnako ako [AD01](driver-location-evidence/README.md).
Nasledujúce príkazy bežia v runneri s pracovným adresárom `/workspace/backend`:

```sh
sh mvnw -B -ntp -Dtest=RideLocationIntegrationTest,RideLocationPolicyTest,ModuleBoundaryTest,DriverLocationIntegrationTest,DriverLocationPolicyTest test
sh mvnw -B -ntp verify
```

Bez skip flags pri verify. Ignored Surefire XML/logy a `target/i26-budget.txt` zachovať v lokálnych
výsledkoch. Fyzické/live a I26-DRV01 gates zostávajú NOT RUN podľa architektúry.
