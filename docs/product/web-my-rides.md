# I09 — Moje jazdy a obnova na inom zariadení

Implementované na `dev` nad `8126137`. `/moje-jazdy` je skutočná CUSTOMER stránka nad [I08 API](customer-booking-list-api.md). Zákazník nepotrebuje predtým uložené bookingId, quoteId ani cursor. Zoznam objaví objednávky zo servera; klik otvorí existujúci aktuálny `/jazdy/{bookingId}` detail z I07.

## Kontrakt a zobrazovanie

I09 používa iba GET cez existujúci `AuthSession.request`, same-origin cookies a no-store transport:

```http
GET /api/v1/bookings?scope=ACTIVE&limit=20
GET /api/v1/bookings?scope=HISTORY&limit=20
GET /api/v1/bookings?scope=HISTORY&limit=20&cursor=<nextCursor>
```

Limit je v UI 20; adapter overuje povolený rozsah 1–50. Scope je presne uppercase ACTIVE/HISTORY. Neposiela accountId/customerId ani akýkoľvek owner filter. Response je `{items,nextCursor}` bez totalCount.

`list-api.ts` runtime validuje celý envelope a presne osem polí každej položky: bookingId, quoteId, status, createdAt, paymentMethod, vehicleCategory, currency, grossTotal. Overuje UUID, platný UTC ISO timestamp vrátane skutočného kalendárneho dátumu, finite kladnú cenu, EUR/CASH, známu kategóriu a status patriaci do požadovaného scope. Chýbajúce/extra polia, neplatné DTO, priveľká stránka a prázdna stránka s ďalším cursorom sa odmietnu. Nenahrádzajú sa prázdnym zoznamom ani syntetickými údajmi.

| Záložka | Serverové stavy |
| --- | --- |
| Aktívne | SEARCHING, ASSIGNED, ARRIVED, IN_PROGRESS |
| História | COMPLETED, CANCELLED, EXPIRED, ABORTED |

WAITING_PAYMENT nie je podporované CASH list flow. Používajú sa existujúce `statusText`, `vehicleCategories`, formátovanie meny a času. Každá karta má čas vytvorenia, status, kategóriu, cenu s DPH/EUR, Hotovosť a odkaz Zobraziť detail. Nemá kontakt, GPS, adresu, auto, ŠPZ, vodiča ani ETA. Zoznam pre každú kartu nesťahuje detail a nepoužíva dekoratívnu mapu.

## Pagination lifecycle

Každý scope má vlastnú lokálnu in-memory množinu položiek, nextCursor, dokončené cursor pozície a technický loading/error stav. Nie je to globálna cache; nezavádza sa state manager ani ďalší HTTP transport. Prepnutie záložky zruší rozbehnuté čítanie pôvodnej záložky. Oneskorená odpoveď nemôže prepísať druhý scope ani výsledok novšieho mountu.

Cursor zostáva opaque: frontend ho nedekóduje, neodvodzuje dátum/ID a nevytvára vlastné keyset pozície. Overí iba bounded URL-safe transport string (1–512 znakov), potom ho nezmenený prenesie cez URLSearchParams. Neukladá ho do localStorage, sessionStorage ani URL stránky.

Tlačidlo **Načítať ďalšie jazdy** existuje len pri nextCursor !== null. Načítava jednu stránku po výslovnej akcii; nejde o nekonečné automatické scrollovanie. Synchrónny in-flight guard bráni dvojkliku a súbežnému čítaniu v scope. Úspešne použité pozície sa sledujú iba v pamäti. Ak server vráti rovnaký alebo už použitý ďalší cursor, chain sa zastaví s chybou a vyžaduje Obnoviť zoznam.

Položky sa deduplikujú podľa bookingId pri zachovaní poradia prvého serverového výskytu. Novšie opakovanie existujúcej položky aktualizuje jej údaje na pôvodnej pozícii; nové položky sa pripájajú v poradí servera. Klient ich znovu netriedi.

**Obnoviť zoznam** zahodí staré položky aj pagination chain aktuálneho scope a začne novú prvú stránku. Nevyužíva starý cursor ako dôkaz úplnosti. Zmena stavu medzi HTTP stránkami môže premiestniť jazdu z ACTIVE do HISTORY; I08 negarantuje globálny snapshot. Text Načítané jazdy uvádza iba počet už načítaných položiek, nie celkový počet na serveri.

Zoznam nemá automatický foreground timer, polling histórie, WebSocket ani automatické mutácie. Aktuálnosť sa obnovuje výslovným tlačidlom a pri novom vstupe na stránku. Po návrate z detailu vznikne nový list mount a prvá ACTIVE stránka; História sa načíta po výbere záložky. Tak sa po zrušení SEARCHING zobrazí serverové rozdelenie ACTIVE/HISTORY.

## Cross-device a I07 recovery

Na novom zariadení sa používateľ prihlási existujúcou cookie session, otvorí Moje jazdy a načíta serverovú prvú stránku. Ďalšie aktívne objednávky nájde pomocou pagination tlačidla. Odkazy používajú výhradne serverové bookingId. Detail vždy vykoná svoj vlastný owner-scoped GET; list položka nie je náhradou detailu ani zdrojom cancel oprávnenia.

Pôvodný [I07 BookingRecovery](web-booking-lifecycle.md), stabilný Idempotency-Key, sessionStorage pending zámer aj jeho guardy zostali zachované. `recovery.ts` sa nemení. Zoznam nevykonáva create/replay, negeneruje nový key a nevymaže pending po prázdnej odpovedi. Ak quoteId položky zodpovedá pending zámeru toho istého overeného účtu, karta upozorní na možnosť overiť detail. Až existujúci úspešný GET detail a `BookingRecovery.reconciled` môžu pending odstrániť.

PendingBookingNotice už odkazuje na skutočné Moje jazdy a vysvetľuje, že prázdny list nepotvrdzuje výsledok nejasného create. Táto etapa nevytvára druhý systém mutačnej obnovy; historický create receipt sa do listu nekopíruje.

## Session, privacy a chyby

Existujúci CUSTOMER guard zobrazuje stránku iba overenému oprávnenému účtu a keyuje chránené deti session generation/accountId. Logout, account switch alebo nová generation odmontujú všetky listy, zahodia položky/cursory a abortnú requesty. Každý výsledok navyše kontroluje aktuálnu identity/generation a životnosť vlastného mountu. DRIVER/ADMIN bez CUSTOMER nemajú odkaz ani list request. Google-only CUSTOMER používa rovnakú overenú identitu, nepotrebuje heslo v list flow.

401 sa rieši existujúcou koordináciou AuthSession. Po revokácii guard odstráni obsah a vráti login. Definitívna 401/403 odpoveď listu odstráni oba scope vrátane skrytej cache a ponúkne overenie prihlásenia. Nevzniká paralelná autentifikačná vrstva.

| Situácia | UI správanie |
| --- | --- |
| Prvé čítanie | Načítavame jazdy; ešte žiadny prázdny výsledok. |
| Potvrdený prázdny ACTIVE/HISTORY | Rozlíšený empty text a odkaz na `/jazda`. |
| Ďalšia stránka | Pôvodné karty zostávajú; loading text, tlačidlá blokované. |
| 400/chybný alebo opakovaný cursor/protocol DTO chyba | Chyba, zastavený chain, výslovný refresh od prvej stránky. |
| 503/network/15 s timeout prvej stránky | Chyba bez tvrdenia Nemáte žiadne jazdy. |
| 503/network/timeout ďalšej stránky | Karty zostávajú označené ako predchádzajúce čítanie; explicitný retry rovnakého cursoru alebo refresh. |
| 401/403 | Odstránenie všetkých list údajov, existujúca session obnova/overenie. |

Mutácie POST/PUT/PATCH/DELETE zoznam nevykonáva. Neukladá položky, ceny, kontakty, polohu, tokeny ani cursor do browser storage/analytics/logov. URL stránky zostáva `/moje-jazdy`; až detail má serverové bookingId v path. Surové serverové error správy sa používateľovi ani do nových logov nekopírujú.

## Navigácia a prístupnosť

Desktop aj mobilná navigácia ukazujú Moje jazdy iba overenému CUSTOMER. Malý zákaznícky odkaz na home nečíta API a nemení home na dashboard; verejné upozornenie o nespustenej taxi službe zostáva. Detail má návrat na Moje jazdy aj na editor novej jazdy.

Brand Kit v3 a existujúce CSS tokeny zostávajú zdrojom farieb, Inter/Inter Display a light/dark režimu. Layout funguje od 320 px. Záložky používajú tablist/tab/tabpanel, vybraný tab a klávesy šípok/Home/End; focus zostáva čitateľný. Loading/počet načítaných položiek a chyby majú zmysluplné status/alert hlásenia, samotné karty nie sú hlučný live región. Názvy kariet používajú dátum jazdy, nie technické UUID. Bez horizontálneho overflow pri 200 % texte.

## Overenie a evidencia

[I09 evidencia, screenshoty a cross-device výsledok](web-my-rides-evidence/README.md) rozlišuje syntetické browser kontrakty a skutočný lokálny Spring/PostgreSQL/browser E2E. Historická I07/I08 dokumentácia ani screenshoty sa neprepisujú.

`npm run typecheck`, `npm run lint`, `npm run test`, `npm run build` prešli; unit sada má **289 PASS**, vrátane 33 nových list API kontrol. Finálny `npm run test:browser` má **262 PASS, 0 zlyhaní/preskočení, 3,6 min**, vrátane pôvodného I07 lifecycle/recovery.

31 nových Playwright scenárov overuje empty/loading/error, scope a statusy, presné GET params/default limit, pagination/dedup/dvojklik/repeated cursor, oneskorené odpovede, 400/401/403/503/network/timeout/DTO, logout/account/generation, detail/cancel/return, pôvodný pending, Google-only a neprípustné roly. Samostatný označený **mock cross-device** používa dva izolované browser contexts, login B bez storage a 22 serverových fixture položiek naprieč stránkami.

Šesť UI kombinácií 320/375/1440 px × light/dark má keyboard, axe WCAG 2 A/AA a 2.1 AA a 200 % text kontroly v oboch scope. Základné navigation/auth testy boli aktualizované len tam, kde je teraz namiesto placeholdera oprávnený GET list; neočakávané business mutácie zostávajú odmietnuté.

### Skutočný lokálny E2E

`TAXIDO_REAL_RIDES_E2E=yes` + `playwright.rides-real.config.ts`: **1 PASS, 8,3 s**, scenár 6,7 s. Existujúci nezmenený test-only `GoogleRoutesBrowserFixture` poskytol novú PostgreSQL 17.11 DB, syntetické identity/tarifu, lokálny Google Routes HTTP stub, vypnutý delivery a strict loopback local/test cookie režim.

Zariadenie A vytvorilo cez skutočné UI profil a dve CASH objednávky a skutočne sa odhlásilo cez `/prihlasenie` (existujúci prehľad účtu; `/ucet` je správa prihlasovacích metód). Nový browser context B začal s prázdnym storage, prihlásil sa do rovnakého účtu, cez GET list našiel obe objednávky a až po kliknutí čítal detail. Cancel sa vykonal existujúcim detailom; ďalší ACTIVE mal jednu a HISTORY jednu CANCELLED položku. B počas discovery neposlal create a po celom flow mal stále nulové local/sessionStorage položky. [Strojový výsledok](web-my-rides-evidence/real-results.json).

Backendové production zdroje, migrácie ani helper sa nemenili. Úplný Maven verify sa preto neopakoval; pre aktuálny I08 helper/classpath sa vykonalo iba `test-compile dependency:build-classpath` v existujúcom Java 21 Linux Maven runneri. Predchádzajúce [I08 backend overenie](customer-booking-list-evidence/README.md) zostáva historickou evidenciou.

Reprodukcia, z koreňa repozitára s Docker Desktop Linux engine, Node 24 a Edge:

```powershell
$taxidoRoot = (Get-Location).Path
$taxidoM2 = Join-Path $env:USERPROFILE '.m2'
docker run --rm --mount "type=bind,source=$taxidoRoot,target=/workspace" --mount "type=bind,source=$taxidoM2,target=/root/.m2" --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 sh -c 'sh mvnw -B -ntp test-compile dependency:build-classpath -Dmdep.outputFile=target/i09-browser-classpath.txt'
$taxidoClasspath = (Get-Content -LiteralPath backend/target/i09-browser-classpath.txt -Raw).Trim()
Set-Content -LiteralPath backend/target/i09-browser-java.args -Encoding utf8NoBOM -Value @('-Xmx512m','-cp',('target/test-classes:target/classes:'+$taxidoClasspath),'eu.taxido.backend.GoogleRoutesBrowserFixture')
# Samostatný terminál, iba vlastný disposable runner:
docker run --rm --name taxido-i09-browser-fixture --stop-timeout 30 -p 127.0.0.1:18086:18086 --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal --env TAXIDO_I06_BROWSER_FIXTURE=yes --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock --mount "type=bind,source=$taxidoRoot,target=/workspace" --mount "type=bind,source=$taxidoM2,target=/root/.m2" --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 java '@target/i09-browser-java.args' *> backend/target/i09-browser-fixture.log
# Po ISOLATED_I06_BROWSER_FIXTURE_READY, z web:
npm run build
$env:TAXIDO_REAL_RIDES_E2E = 'yes'
npx playwright test --config playwright.rides-real.config.ts
# Po teste iba vlastný runner:
docker stop taxido-i09-browser-fixture
```

Nový beh potrebuje čerstvú fixture DB. Server na 4174 používa existujúci `quote-server.mjs` a forwarduje iba na vlastný loopback 18086; neprepájajte ho na pracovnú DB/server. Žiadne platené Google požiadavky, reálne ceny ani bežné účty. Trace/video sú vypnuté, syntetické bootstrap metadata/logy sú iba v ignored target. Toto nie je živý Google ani produkčný dispatch E2E.

## Otvorené obmedzenia

API neposkytuje totalCount, globálny snapshot ani server push. Aktuálnosť zoznamu vyžaduje explicitný refresh alebo nový vstup; ďalšie stránky sa čítajú manuálne. Po zmene session generation sa resetuje aj vybraná záložka na ACTIVE. Fyzické mobily a manuálne čítačky obrazovky zostávajú samostatným auditom.

Produkčná prevádzka stále potrebuje schválené routing/coverage/tariff/HTTPS vstupy. I09 nepridáva tracking, dispatch, platby, nové Booking endpointy ani migrácie. Google Maps/Routes sa nemenili; nevznikol MapLibre ani automatický OSRM fallback.
