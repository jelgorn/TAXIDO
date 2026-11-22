# I08 — Customer Booking Discovery API

Implementácia na `dev` nad `27f8248`. Zákazník môže bez lokálne uložených ID objaviť svoje aktívne aj historické objednávky. I08 pridáva iba serverové read-only API; React `/moje-jazdy` a obnova na inom zariadení sú následná I09.

## Finálny HTTP kontrakt

```http
GET /api/v1/bookings
GET /api/v1/bookings?scope=ACTIVE&limit=20
GET /api/v1/bookings?scope=HISTORY&limit=20&cursor=<nextCursor>
```

Vyžaduje aktuálnu autentifikovanú CUSTOMER session: existujúci Bearer alebo web cookie transport. Všetky úspešné aj chybové odpovede majú `Cache-Control: no-store`. GET nepotrebuje CSRF a nepridáva sa žiadna CSRF výnimka.

| Parameter | Kontrakt |
| --- | --- |
| `scope` | Voliteľný, default `ACTIVE`; presne `ACTIVE` alebo `HISTORY`, rozlišuje veľkosť písmen. |
| `limit` | Voliteľný, default 20; celé číslo 1–50, bez znamienka, whitespace a vedúcich núl. |
| `cursor` | Voliteľný na prvej stránke; pokračovanie presne hodnotou predchádzajúceho `nextCursor`. Prázdny cursor nie je prvá stránka. |

Každý parameter môže byť najviac raz. Neznáme parametre vrátane `ownerAccountId`, `customerId`, `status`, `offset` sa odmietnu. Žiadne voľné SQL filtre, vyhľadávanie cudzieho zákazníka ani samostatný duplicitný active endpoint.

200 odpoveď:

```json
{
  "items": [
    {
      "bookingId": "server-booking-uuid",
      "quoteId": "server-quote-uuid",
      "status": "SEARCHING",
      "createdAt": "2026-10-26T10:00:00.123456Z",
      "paymentMethod": "CASH",
      "vehicleCategory": "ECONOMY",
      "currency": "EUR",
      "grossTotal": 1.23
    }
  ],
  "nextCursor": null
}
```

UUID placeholdery a suma v ukážke sú iba vysvetlenie schémy, nie reálna tarifa. Prázdny výsledok je `{ "items": [], "nextCursor": null }`. `nextCursor` je vždy prítomný, pri poslednej stránke explicitne null.

`BookingListItem` je samostatný kompaktný application DTO s presne uvedenými ôsmimi poľami. `grossTotal` je pôvodný snapshot ceny s DPH z relačného Booking stĺpca, nie nová kalkulácia. Neobsahuje customerId/accountId, kontakt, telefón, GPS, zastávky, quote JSON, Google dáta, driverId, auto, adresy, audit ani billing. Lifecycle timestampy sa do zoznamu nepridávajú. Vlastnícky `GET /bookings/{id}` zostáva samostatným zdrojom detailu.

## Stavové filtre

| Scope | Povolené serverové stavy |
| --- | --- |
| ACTIVE | SEARCHING, ASSIGNED, ARRIVED, IN_PROGRESS |
| HISTORY | COMPLETED, CANCELLED, EXPIRED, ABORTED |

WAITING_PAYMENT je rezervovaný a nezaradí sa do žiadneho scope. Zoznam číta aktuálny DB status, nie historický create receipt. Nevykonáva expire, cancel ani iný lifecycle prechod; SEARCHING sám nepotvrdzuje aktívny dispatch.

## Vlastníctvo a transakcia

SecurityConfiguration chráni aj presné GET `/api/v1/bookings` rolou CUSTOMER. DRIVER/ADMIN bez CUSTOMER nemajú bypass. `BookingService.list` zdedí read-only transakciu zo služby a získa ownera cez existujúce `CustomerService.currentAccountId` → `IdentityAccountAccess`: živá serverová session a aktuálne aktívny CUSTOMER účet. Klient ownera neurčuje. Zoznam nevyžaduje existujúci profil, ak aktívny zákaznícky účet zatiaľ nemá objednávky.

`BookingRepository.listOwn` pri každej stránke, aj s cudzím či upraveným cursorom, používa `WHERE owner_account_id=?`. Cursor nie je autentifikačný dôkaz ani prístup k riadku, na ktorý odkazuje. Cudzí cursor môže posunúť hranicu vlastných výsledkov, nikdy neodstráni vlastnícky filter. Iná session po revoke/deaktivácii sa musí opäť autorizovať; list nedrží account/booking row locks.

## Keyset a opaque cursor

Poradie je vždy `created_at DESC, id DESC`. Nasledujúca stránka používa striktne menšiu dvojicu `(created_at, id) < (?, ?)`. UUID tiebreaker zachová stabilné poradie aj pri identických časoch. PostgreSQL mikrosekundy sa v cursore zachovávajú bez zaokrúhlenia na milisekundy.

Cursor je verzovaná opaque URL-safe Base64 hodnota bez paddingu, presne 39 ASCII znakov (29 binárnych bajtov: verzia 1, UTC epoch seconds, nanosecond fraction a UUID). Neobsahuje ownera, kontakt ani polohu. Formát je implementačný detail; I09 ho má iba prenášať. Parser striktne overí abecedu/dĺžku, verziu, kanonické kódovanie, platný UTC čas v rokoch 0001–9999 a mikrosekundovú presnosť. Odlišný padding, nekanonické posledné bity, nesprávna verzia a neplatná časová zložka sú 400. Služba surový cursor neloguje; `toString` pozície je redigovaný.

Úmyselné preskočenie pomocou inej platnej pozície nie je bezpečnostné oprávnenie. Nepotrebuje podpis, serverový cursor store ani nový secret, pretože owner a scope sa vždy aplikujú v SQL. Cursor nie je globálny snapshot a nie je viazaný na limit; ďalšiu stránku možno čítať s iným povoleným limitom.

## SQL a indexové rozhodnutie

```sql
SELECT id, quote_id, status, created_at, payment_method,
       vehicle_category, currency, gross_total
FROM taxido.booking
WHERE owner_account_id = ?
  AND status IN ('SEARCHING', 'ASSIGNED', 'ARRIVED', 'IN_PROGRESS')
  AND (created_at, id) < (?, ?) -- iba pokračovanie
ORDER BY created_at DESC, id DESC
LIMIT ?; -- validovaný limit + 1, maximálne 51
```

HISTORY mení iba pevný serverový status zoznam. Všetky hodnoty ownera/pozície/limitu sú parameterized; SQL text nevzniká z klientského vstupu. Nadbytočný posledný riadok určí existenciu ďalšej stránky, do response sa nevráti. Cursor sa odvodí z poslednej vrátenej položky. Žiadny COUNT všetkých objednávok, OFFSET, SELECT *, JOIN, načítanie JSON snapshotov ani N+1 stops.

Existujúci V10 index `booking_owner_created_idx(owner_account_id, created_at, id)` postačuje pre vlastnícky rozsah aj keyset order; PostgreSQL ho môže prechádzať odzadu. Cielený `EXPLAIN (ANALYZE, BUFFERS)` nad skutočnými syntetickými riadkami overuje prvú aj nasledujúcu ACTIVE stránku s `Index Scan Backward using booking_owner_created_idx` a bez dodatočného Sort. Ide o lokálny malý test, nie produkčné výkonové SLA. Filter statusu sa vykonáva nad vlastníckym rozsahom; pri veľkej histórii a riedkych aktívnych riadkoch treba neskôr merať rows removed by filter a reálne objemy.

**Žiadna nová migrácia ani index. V1–V22 zostali nezmenené.** Existujúce runtime SELECT oprávnenie na `booking` aj identity tabuľkách postačuje. I08 nepridáva DDL či write oprávnenia. Ak budú merania dokazovať potrebu nového indexu, patrí do samostatnej doprednej migrácie od V23.

## Konzistencia medzi HTTP stránkami

Na stabilnom datasete keyset neprodukuje duplicity a každý riadok sa prejde práve raz. Novšia objednávka vložená po prvej stránke patrí pred jej cursor a objaví sa až po obnove prvej stránky. Záznam zmenený napríklad zo SEARCHING na CANCELLED môže medzi požiadavkami prejsť z ACTIVE do HISTORY alebo vypadnúť z pokračovania ACTIVE. API negarantuje globálny snapshot všetkých stránok.

I09 má mať oddelený list stav pre aktuálny účet/scope, pri refreshi obnoviť prvú stránku, podľa bookingId deduplikovať položky a po mutácii obnoviť serverové čítanie. Po logout/account switch musí zahodiť staré položky aj cursor. Táto etapa klientský cache ani nové UI nevytvára.

## Chyby

Existujúci tvar `{ "status": number, "code": string, "message": string }`:

| HTTP | Code | Situácia |
| --- | --- | --- |
| 400 | INVALID_REQUEST | Nepodporovaný, duplicitný alebo chybný query parameter/cursor. |
| 401 | UNAUTHENTICATED | Chýbajúca, neplatná, revoked alebo pre deaktivovaný účet neplatná session vo filtri. |
| 403 | FORBIDDEN | Nedostatočná rola alebo živá aplikačná eligibility kontrola zlyhá. |
| 503 | BOOKINGS_UNAVAILABLE | Nedostupný Booking store/read. |

Identity filter/hranica si zachovávajú existujúce chybové správanie pri nedostupnej samotnej Identity databáze; I08 nemení globálny error transport. SQL, heslá, tokeny, surové cursor hodnoty ani kontakty sa nepridávajú do error správ/logov.

## Overenie

`BookingListQueryTest` overuje defaulty, hranice, striktný scope/cursor, mikrosekundy, chybnú verziu/čas/presnosť a nekanonickú Base64 alias hodnotu. `BookingListIntegrationTest` používa novú PostgreSQL 17.11 Testcontainers DB, skutočný Spring HTTP/security/CSRF a explicitné syntetické dáta. Routing je DISABLED, delivery je vypnutý. Nevykonáva platený Google request a nepripája sa na pracovnú DB.

Pokryté sú prázdny/single/multiple list; všetky ACTIVE/HISTORY stavy, rezervovaný WAITING_PAYMENT a historické COMPLETED/ABORTED bez billing; limity 1/default 20/50; 55 riadkov so zhodnými timestampmi naprieč stránkami bez duplicít; cudzí owner/cursor; zmeny medzi stránkami; DRIVER/ADMIN/revoke/deaktivácia; skutočný Booking store access failure 503; jeden bounded read-only query bez stops/JSON a bez DB mutácií; EXPLAIN existujúceho indexu.

Samostatný pomenovaný HTTP E2E scenár v integračnej sade vykoná skutočné login A/B s oddelenými cookie jars, ACTIVE/HISTORY/keyset čítania, izoláciu účtov, nový stav po zrušení a skutočný Bearer login. Uložený SEARCHING receipt ostane historický, list po zrušení číta CANCELLED. Surové testové tokeny/heslá sa do evidencie nekopírujú. Historické výnimky sa pripravujú pred V16/V17 a prejdú skutočnými migráciami, bez vypínania triggerov či oslabovania DB invariantov.

Cielená sada: **52 PASS, BUILD SUCCESS, 0 failures/errors/skipped, 1:06 min**. Po aktualizácii pôvodnej Identity assertion pre nový povolený list prešiel rozšírený cielený beh **96 PASS, 1:19 min**. Finálny úplný `sh mvnw -B -ntp verify`: **BUILD SUCCESS, 1520 testov, 0 failures/errors/skipped, 11:54 min**, vrátane úspešného JAR repackage. [Evidencia vrátane skutočného HTTP E2E a EXPLAIN](customer-booking-list-evidence/README.md). Úplné overenie zahŕňa existujúce Booking/Dispatch lifecycle a least-privilege integračné sady; bez skip flagov alebo oslabenia assertions.

Reprodukcia z koreňa projektu (PowerShell, Docker Desktop Linux engine, existujúci Java 21 Maven runner):

```powershell
$taxidoRoot = (Get-Location).Path
docker run --rm --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock --mount "type=bind,source=$taxidoRoot,target=/workspace" --mount "type=bind,source=$taxidoRoot/backend/target,target=/host-results" --mount type=volume,target=/workspace/backend/target --mount "type=bind,source=$env:USERPROFILE/.m2,target=/root/.m2" --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 sh -c 'sh mvnw -B -ntp verify > /host-results/i08-verify.log 2>&1; result=$?; mkdir -p /host-results/i08-verify; cp -R target/surefire-reports /host-results/i08-verify/; cp target/i08-* /host-results/i08-verify/ 2>/dev/null || true; if [ "$result" -eq 0 ]; then cp target/taxido-backend-0.1.0-SNAPSHOT.jar /host-results/i08-verify/; fi; exit "$result"'
```

Pre cielený beh sa použilo `sh mvnw -B -ntp -Dtest=BookingListQueryTest,BookingListIntegrationTest test` s rovnakými mountmi. Čerstvý anonymný Linux target volume obchádza známu Windows bind-mount repackage chybu z I06; odstráni sa spolu s runnerom. Testcontainers odstráni vlastnú novú DB. Reporty/HTTP marker/query plan/JAR sú iba v ignored `backend/target`. Nevzniká nový Git worktree, produkčný debug endpoint ani GitHub Actions run.

## Rozsah a otvorené body

I09 musí pripojiť toto API k `/moje-jazdy` a serverovej obnove po relogine/inom zariadení. Produkčné objemy môžu neskôr vyžadovať meranie status selectivity; teraz nie je preukázaná potreba migrácie. Globálny snapshot naprieč stránkami sa nesľubuje.

Existujúce create/detail/cancel, idempotencia, audit a lifecycle prechody zostali zachované. Google Maps/Routes, Pricing, QuoteService a Customers pravidlá sa nemenili. Nevznikol MapLibre ani OSRM fallback, nový dispatch, GPS ani platobný systém.
