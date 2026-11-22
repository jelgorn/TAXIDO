# I07 — Zákaznícka objednávka a priebeh jazdy

Implementované na `dev` nad `b53aeee`. Zákazník zostaví trasu na `/jazda`, získa I06 serverovú cenu, skontroluje trasu a vedome potvrdí CASH. Úspešný create otvorí `/jazdy/{bookingId}`. `/moje-jazdy` zostáva pravdivým placeholderom pre I08.

## Overený kontrakt

- `POST /api/v1/bookings`, JSON **iba** `{ "quoteId": "uuid", "paymentMethod": "CASH" }`, presne jedna hlavička `Idempotency-Key` s náhodným UUID. Očakáva sa 201.
- `GET /api/v1/bookings/{id}`, 200, vlastnícky BookingView. Chýbajúci aj cudzí booking majú rovnakú 404 `BOOKING_NOT_FOUND`.
- `POST /api/v1/bookings/{id}/cancel`, bez tela, 200. Žiadny cieľový status, dôvod ani driverId.
- Všetky volania idú cez existujúci `AuthSession.request`: same-origin cookie session, no-store, aktuálny CSRF pre mutácie. Po 401 transport automaticky neopakuje business POST.

`BookingService` už vykonáva transakčné vytvorenie immutable snapshotu ponuky, ceny, bodov a kontaktu. Pred novým create autoritatívne kontroluje profil, vlastníctvo, platnosť a použitie quote. Dokončený idempotentný receipt vyhľadáva pred opätovnou kontrolou expirácie. Backendové production triedy, Google adaptéry, Pricing ani migrácie sa v I07 nemenia.

Frontend overuje skutočný BookingView: UUID booking/customer/quote, CASH, createdAt, voliteľné nullable arrivedAt/startedAt/completedAt/abortedAt, kontakt, tarifná verzia a kategória, EUR a sumy, usporiadané stop body s position/kind/latitude/longitude. Jackson môže prázdne časové polia vynechať; historický záznam nemusí mať všetky lifecycle časy. Nepridávajú sa požiadavky na driverId, auto, ŠPZ, GPS, ETA alebo adresné labely. Detail nevolá Google ani Driver API.

## Potvrdenie ceny a profilu

I06 RouteDraft a QuotePanel zostávajú zdrojom výberu trasy a ceny. Potvrdenie ukazuje cenu s DPH, EUR, kategóriu, všetky body vrátane zastávok ako súradnice, odhad cestovania, expiresAt a Hotovosť (CASH). Používateľ otvorí kontrolu, zaškrtne výslovný súhlas a odošle finálnym tlačidlom. Nejde o vnorený HTML form.

Pokračovanie je možné až po pozitívnom `GET /customers/me`. Chýbajúci aj neoveriteľný profil odkazujú na `/profil`; chyba sa nepovažuje za platný profil. Zmena trasy/kategórie zruší potvrdenie aj quote. Klientský expiresAt kontroluje aktuálnosť zobrazenia a tesne pred kliknutím, konečné rozhodnutie robí server. Nevzniká automatická nová cena ani náhradná objednávka.

## Jeden zámer a obnova výsledku

`BookingRecovery` koordinuje iba technický príkaz. Nevytvára BookingStateMachine ani vlastnú identitu. Synchrónny guard sa nastaví pred prvým await; dvojklik aj súbežné explicitné overenie odošlú iba jeden POST.

Pred prvým POST sa uloží jediný `sessionStorage` záznam `taxido-pending-booking-v1`:

```json
{
  "accountId": "verified-account-uuid",
  "quoteId": "server-quote-uuid",
  "key": "random-uuid",
  "createdAt": "ISO timestamp",
  "bookingId": "optional-server-booking-uuid"
}
```

Schéma prijíma iba tieto polia. Neobsahuje cenu, kontakt, body, adresy, Google údaje, kompletný request, cookies ani tokeny. Nie je to história ani cache BookingView. Pri blokovanom úložisku sa nový POST neodošle, aby reload nestratil kľúč.

Timeout 15 s, strata odpovede, neoveriteľný receipt a 503 ponechajú pôvodné ID/kľúč/čas. UI oznámi **„Výsledok objednávky sa nepodarilo potvrdiť“** a ponúkne explicitné overenie toho istého create s rovnakým key a `{quoteId, CASH}`. Reload sám POST nespúšťa. Editor počas pending zámeru ustúpi recovery panelu, takže zmena návrhu nevytvorí druhú objednávku.

Jednoznačné prvé zamietnutie vstupu/profilu/CSRF/quote záznam odstráni a vysvetlí chybu. `IDEMPOTENCY_CONFLICT` ponechá kontext. Po už nejasnom pokuse sa zachová aj pri neskoršom zamietnutí: napríklad CSRF 403 pri obnove nedokazuje, že skorší POST nebol commitnutý. Kľúč sa pri chybe ani podľa klientského času automaticky neotáča. Čas slúži len ako technická metadata; záznam žije v karte do reconciliácie, logoutu alebo zmeny účtu. Automatická časová expirácia by mohla stratiť dôkaz commitnutého create.

201 je historický receipt, nie aktuálny status. Uloží sa len bookingId a naviguje sa na detail, ktorý **vždy vykoná nový GET**. Až úspešné načítanie zodpovedajúceho bookingId/quoteId vymaže pending záznam. Pri nedostupnom GET zostáva známe ID použiteľné na ďalšie načítanie detailu. Receipt nikdy neprepíše aktuálny detail.

Pri logout/anonymous sa kontext vymaže; pri inej overenej identite alebo strate CUSTOMER sa nepoužije. Prechodné loading pri revalidácii toho istého účtu zastaví request, ponechá pôvodný kľúč a vyžaduje explicitné overenie. Generation/accountId guard ignoruje oneskorené odpovede. Chránený detail sa pri zmene identity odmontuje aj s kontaktom a trasou v pamäti.

Samostatné karty majú samostatné sessionStorage a automaticky neposielajú cudzie zámery. Browser môže pri duplikovaní karty zdediť sessionStorage; zdedený pending stále používa rovnaký kľúč a čaká na explicitnú akciu. Toto neobnovuje všetky jazdy po zavretí karty, z iného zariadenia ani po logout. Vlastnícky zoznam patrí do I08.

## Zobrazenie stavu a polling

UI iba mapuje serverové SEARCHING, ASSIGNED, ARRIVED, IN_PROGRESS, COMPLETED, CANCELLED, EXPIRED, ABORTED na zrozumiteľný text. Stav sa nikdy neodvodzuje od času. SEARCHING výslovne nepotvrdzuje aktívny dispečing ani dostupnosť vodiča. WAITING_PAYMENT a ďalší neznámy stav sa bezpečne zobrazia bez ovládania, online platby a automatického pollingu.

GET slučka beží iba vo viditeľnej karte, každých 5 s po dokončení predchádzajúceho čítania, s 15 s timeoutom. Manuálne overenie zdieľa rozbehnutý GET. Chyby vrátane 429/503 majú riadený odstup 10/20/30 s. Údaje po zlyhaní sú označené ako neaktuálne a cancel je zablokovaný. Pri 401/403/404 sa starý detail odstráni. Návrat z hidden vyvolá aktuálny GET; terminálne stavy zastavia periodické čítanie. Unmount/logout/account switch zrušia časovače a requesty. Polling nemutuje dáta a nemá WebSocket.

## Zrušenie

Ovládanie sa zobrazí iba pri čerstvom serverovom SEARCHING. Potrebné je druhé výslovné potvrdenie. Pred POST sa pozastaví polling a ukončí rozbehnuté čítanie; guard bráni dvojkliku. Po úspechu aj po konflikte/strate odpovede nasleduje GET reconciliácia. UI nikdy optimisticky nenastaví CANCELLED. 409 `BOOKING_STATE_CONFLICT` vysvetlí zmenu a načíta napríklad ASSIGNED, kde cancel už nie je dostupný. Timeout automaticky neopakuje POST. Ak sa karta medzitým skryje, aktuálny GET počká na viditeľnosť.

Chyby QUOTE_EXPIRED, QUOTE_ALREADY_USED, QUOTE_NOT_FOUND, IDEMPOTENCY_CONFLICT, INVALID_IDEMPOTENCY_KEY, BOOKING_STATE_CONFLICT, BOOKING_CONFLICT, CUSTOMER_NOT_FOUND, INVALID_CUSTOMER_PROFILE a BOOKINGS_UNAVAILABLE majú lokálne bezpečné texty; neznáme chyby neutrálny fallback. Surové serverové správy sa nevypisujú ani nelogujú.

## Overenie a evidencia

[I07 evidencia](web-booking-evidence/README.md) rozlišuje syntetické browser kontrakty a skutočný lokálny Spring/PostgreSQL E2E. Obsahuje screenshoty desktop/mobile a light/dark, výsledky a prevádzkové hranice. Historické reporty a obrázky predchádzajúcich etáp zostávajú zachované.

Bežné kontroly z `web`: `npm run typecheck`, `npm run lint`, `npm run test`, `npm run build`, `npm run test:browser`. `e2e/bookings.spec.ts` používa explicitné API fixtures a lokálny Google bootstrap stub. Žiadna platená Google požiadavka sa nevykoná; kontext blokuje ostatný externý traffic.

Reálny test je opt-in `TAXIDO_REAL_BOOKINGS_E2E=yes` s `playwright.bookings-real.config.ts`. Rozširuje existujúci test-only `GoogleRoutesBrowserFixture`: nová PostgreSQL 17.11 DB, existujúci Flyway bootstrap, syntetické CUSTOMER/ADMIN identity a testová tarifa, lokálny Google Routes HTTP stub, vypnutý delivery, Spring local/test na loopback. Produkčné cookie guards zostávajú nezmenené. Metadata len v ignored target zahŕňajú ID vlastného disposable DB kontajnera pre read-only DB assertions. Žiadne DB heslo sa nepridáva do browser metadata.

Test vytvorí profil cez skutočné UI/API, quote cez skutočný HTTP adaptér voči stubu, CASH booking, overí DB booking/receipt, opakuje rovnaký create, overí CSRF 403, vykoná cancel a GET CANCELLED. Replay po cancel vráti historický SEARCHING; nový GET ponechá CANCELLED. DB dokazuje jednu objednávku, jeden receipt a po jednom CREATE/CANCEL audite.

### Opakovanie izolovaného E2E

Vyžaduje Docker Desktop Linux engine, Java 21 Maven image, Edge a Node 24. Použite existujúci I06 test classpath a compiled classes z tej istej revízie backendu. Pri čistom checkoute najprv pripravte `test-compile` a dependency classpath v Linux Maven kontajneri; úplný `verify` kvôli frontendovej zmene netreba. V vykonanom behu boli existujúce classes z overeného I06 a samostatne sa prekompiloval iba test fixture:

```powershell
# Koreň repozitára, rovnaké /workspace a /root/.m2 mounty ako pri I06.
$taxidoRepo = (Get-Location).Path
$taxidoM2 = Join-Path $env:USERPROFILE '.m2'
$taxidoReport = [xml](Get-Content -LiteralPath backend/target/surefire-reports/TEST-eu.taxido.backend.GoogleRoutesQuoteIntegrationTest.xml -Raw)
$taxidoClasspath = [string]($taxidoReport.testsuite.properties.property | Where-Object name -eq 'java.class.path').value
if (-not $taxidoClasspath.StartsWith('/workspace/backend/target/test-classes:')) { throw 'Vyžaduje sa zodpovedajúci I06 Linux test classpath.' }
Set-Content -LiteralPath backend/target/i06-browser-javac.args -Encoding utf8NoBOM -Value @('-cp', $taxidoClasspath, '-d', 'target/test-classes', 'src/test/java/eu/taxido/backend/GoogleRoutesBrowserFixture.java')
Set-Content -LiteralPath backend/target/i06-browser-java.args -Encoding utf8NoBOM -Value @('-Xmx512m', '-cp', $taxidoClasspath, 'eu.taxido.backend.GoogleRoutesBrowserFixture')
docker run --rm --mount "type=bind,source=$taxidoRepo,target=/workspace" --mount "type=bind,source=$taxidoM2,target=/root/.m2" --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 javac '@target/i06-browser-javac.args'
# V samostatnom termináli, stdout len do ignored target:
docker run --rm --name taxido-i07-browser-fixture --stop-timeout 30 -p 127.0.0.1:18086:18086 --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal --env TAXIDO_I06_BROWSER_FIXTURE=yes --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock --mount "type=bind,source=$taxidoRepo,target=/workspace" --mount "type=bind,source=$taxidoM2,target=/root/.m2" --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 java '@target/i06-browser-java.args' *> backend/target/i07-browser-fixture.log
# Po ISOLATED_I06_BROWSER_FIXTURE_READY, z web:
npm run build
$env:TAXIDO_REAL_BOOKINGS_E2E = 'yes'
npx playwright test --config playwright.bookings-real.config.ts
# Po teste iba vlastný fixture; Testcontainers odstráni vlastnú DB:
docker stop taxido-i07-browser-fixture
```

`target/i06-browser-java.args` obsahuje `-Xmx512m`, `-cp`, Linux test classpath a hlavnú triedu `eu.taxido.backend.GoogleRoutesBrowserFixture`. Konfig na 4174 používa existujúci `e2e-real/quote-server.mjs` a forwarduje iba na vlastný loopback 18086. Nikdy ho nesmerujte na pracovnú DB či server. Fixture má automatický limit 20 minút; ďalší beh potrebuje novú DB, pretože test vytvára reálny profil a dáta. Trace/video sú vypnuté, screenshoty obsahujú len testové kontakty a súradnice.

## Otvorené prevádzkové body

Pred produkciou zostávajú schválené Google credentials/Map ID, Routes coverage, tarifa, HTTPS a deployment konfigurácia; I07 ich nevytvára. Toto nie je živý Google test ani produkčný dispatch E2E. Automatický dispatch, Driver GPS/vozidlo/ETA, online platby, start/complete a customer cancel po ASSIGNED zostávajú mimo rozsahu. Potrebný je aj manuálny audit čítačiek obrazovky a fyzických mobilov.

Nevznikol automatický OSRM ani MapLibre fallback. Bez Google konfigurácie zostáva existujúce manuálne zadanie súradníc; bez dostupnej serverovej trasy/tarify nevznikne cena ani objednávka.
