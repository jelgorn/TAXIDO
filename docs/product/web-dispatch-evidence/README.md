# I16 — evidencia Web Dispatch Console

Dátum vykonania: 26. 10. 2026, Europe/Bratislava. Checkout `dev`, východiskový commit `e2e580f111fcfe1023ea09b3e9652a77671ad7f2`; fetch pred implementáciou potvrdil zhodu s origin/dev a čistý strom. Bez novej vetvy/worktree/PR/GitHub Actions. Produktové backend source a migrácie sa nemenili.

## Overovacie príkazy a výsledky

| Príkaz | Skutočný výsledok | PASS / FAIL / SKIP |
|---|---|---|
| `npm run typecheck` vo web | Úspešná TypeScript kontrola vrátane novej real konfigurácie | exit 0 / 0 / 0 |
| `npm run lint` vo web | Bez lint chýb | exit 0 / 0 / 0 |
| `npm run test` vo web | 16 súborov, Vitest/RTL vrátane parsrov, command komponentov a cursor/race hooku | 388 / 0 / 0 |
| `npm run build` vo web | Vite production build | exit 0 / 0 / 0 |
| `npm run test:browser` vo web | Celá mock browser regresia vrátane 21 nových I16 scenárov, 3.6 min | 283 / 0 / 0 |
| `TAXIDO_REAL_DISPATCH_E2E=yes` a `node node_modules/@playwright/test/cli.js test --config=playwright.dispatch-real.config.ts` | Skutočný Spring/PostgreSQL/browser; scenáre A, B, C a C response loss | 4 / 0 / 0 |
| `sh mvnw -B -ntp verify` v Linux Maven runneri | BUILD SUCCESS, 16:05, JAR + repackage | 1714 / 0 / 0 |

Použitý Node 24.19.0/npm 10.9.0, Microsoft Edge cez existujúci Playwright channel, JDK 21 a Maven Linux image `maven:3.9.9-eclipse-temurin-21`. Bez dependency/lockfile zmien. Build/test logy a Surefire XML ostávajú v ignored `backend/target/`, nie vo versionovaných traces alebo payload dumpoch.

Prvé regresné behy odhalili starú navigačnú fixture očakávajúcu placeholder (379 PASS/1 FAIL) a mock boundary bez povoleného nového ADMIN čítania spolu s accessible-name chybou copy tlačidla (262 PASS/18 FAIL). Fixture sa rozšírila iba o presný autorizovaný queue read, navigačné/read assertions sa aktualizovali na I16 a accessible name obsahuje viditeľný text. Pôvodné business/security assertions sa neoslabovali. Záverečné počty v tabuľke predstavujú vykonané opravené behy.

## Reálne izolované prostredie a reprodukcia

`DispatchConsoleBrowserFixture` je standalone test-only main, nie produkčný Spring endpoint alebo service bridge. Vyžaduje `TAXIDO_I16_BROWSER_FIXTURE=yes`. Vytvorí nový PostgreSQL `postgres:17.11-alpine`, kontajner `taxido-i16-postgres-<náhodný suffix>` a DB `taxido_i16_browser_<suffix>`. Náhodné DB heslá zostávajú iba vo fixture runtime. Flyway aplikuje nezmenené V1–V23, Spring používa `taxido_app` (overené aj cez aktívne pg_stat_activity spojenia).

Offline infra bootstrap vytvorí izolované ACTIVE/verifikované CUSTOMER, DRIVER a ADMIN identity s heslovými hashmi/rolami. ADMIN bootstrap session slúži iba na skutočný HTTP create/activate syntetickej tarify. Browser fixture súbor obsahuje výlučne náhodné syntetické prihlasovanie a identifikátory; zapisuje sa iba do ignored `backend/target/i16-browser-fixture.json`.

Test cez cookie HTTP vytvorí Customer profil, quote/CASH SEARCHING booking, driver onboarding/approval, vehicle onboarding/approval/activity, assignment a I12 ONLINE. Žiadne priame SQL business zásahy. SQL počas scenárov iba číta invariants. Skutočný ADMIN React browser používa session cookies a CSRF; customer aj driver ADMIN HTTP prístup vracajú 403, chybný CSRF tiež 403.

Routing je výslovne nakonfigurovaný GOOGLE provider v izolovanom test móde s lokálnym GoogleRoutesMock HTTP stubom a syntetickou coverage/tarifou. Žiadny request nejde na produkčné Google API. Spring bind je 127.0.0.1:18097 s pôvodnou striktnou local/test cookie politikou. Iba testovací TCP hop je publikovaný Dockerom na host loopback 127.0.0.1:18096. Node server na 127.0.0.1:4186 servuje web build a proxyuje API iba do tohto presného endpointu. Staré I02/I06 kontajnery a databázy sa nepoužívajú.

Najprv vykonajte celý [Linux verify s anonymným target volume](../google-routes-pricing.md#testy-evidencia-a-reprodukcia) podľa existujúceho runbooku, bez test filtrov alebo skip flags. Nasledujúci fixture runner má vlastný anonymný Linux target volume a smie bežať po verify:

```powershell
# Z koreňa repozitára; backend/target existuje po overení.
$taxidoRoot = (Get-Location).Path
docker run --rm --name taxido-i16-browser-runner `
  --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal `
  --env TAXIDO_I16_BROWSER_FIXTURE=yes `
  -p 127.0.0.1:18096:18096 `
  --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock `
  --mount "type=bind,source=$taxidoRoot,target=/workspace" `
  --mount "type=bind,source=$taxidoRoot/backend/target,target=/host-results" `
  --mount type=volume,target=/workspace/backend/target `
  --mount "type=bind,source=$env:USERPROFILE/.m2,target=/root/.m2" `
  --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 `
  sh /workspace/web/e2e-real/dispatch-fixture.sh
```

Po `ISOLATED_I16_BROWSER_FIXTURE_READY`, v druhom termináli:

```powershell
Set-Location web
npm run build
$env:TAXIDO_REAL_DISPATCH_E2E = 'yes'
node node_modules/@playwright/test/cli.js test --config=playwright.dispatch-real.config.ts
```

Použite nový fixture pre celý real test beh; opakovanie celého setupu proti už použitej fixture nie je podporované. Konfigurácia bez explicitného opt-in zlyhá a nepredstiera PASS cez skip. Trace/video/failure screenshots sú vypnuté; explicitné dôkazové screenshoty sú iba zo syntetických údajov. Po teste zastavte iba `docker stop taxido-i16-browser-runner`. Testcontainers uprace vlastnú DB; žiadne global prune, compose down ani cudzie volumes. Fixture má 30-minútový limit.

Prvý vykonaný integračný beh použil nezmenené compiled classes exportované z aktuálneho verify runnera a samostatný javac pre nový test fixture (žiadny druhý Maven nad tým istým target). Následný beh použil priamo versionovaný `dispatch-fixture.sh`, vlastný anonymný target a nový PostgreSQL kontajner; tým sa overuje aj reprodukčný postup.

## Skutočné scenáre

- **A:** ADMIN login → React queue → kandidát → explicitná ponuka 201 → receipt → identická dvojica cez UI 200 replay. SQL `offer count | creation audit count | ACTIVE reservations | booking status` = **`1|1|0|SEARCHING`** po oboch operáciách. Session cookie je HttpOnly, POST má CSRF, nemá bearer ani offer Idempotency-Key, response má no-store.
- **B:** Playwright route.fetch odošle požiadavku do skutočného Springu, počká na 201 a SQL potvrdenie commitnutého offer/auditu, až potom route.abort nedoručí odpoveď stránke. UI zostane nepotvrdené aj po reload; explicitný retry presnej dvojice vráti 200 s pôvodným offerId. Počet zostáva `1|1|0|SEARCHING`.
- **C:** Samostatný booking → ADMIN HTTP offer → skutočný DRIVER cookie HTTP accept → ASSIGNED a jedna ACTIVE rezervácia. Recovery v Reacte → dôvod → osobitné potvrdenie → cookie/CSRF abort so stabilným UUID key. Validný AbortView, rovnaký key/payload replay vráti rovnaké rozhodnutie, jeden ABORT audit a žiadna ACTIVE rezervácia.
- **C response loss:** Iný ASSIGNED booking, skutočný abort commit sa overí pred zahodením odpovede. Recovery GET 404 nezobrazí úspech. Reload zachová intent; explicitný identický POST/key vráti pôvodný decisionId. Jeden ABORT audit, `1|1|0|ABORTED`.

[Machine-readable výsledky](real-results.json) neobsahujú credentials. Tento dôkaz nie je kompletný zákaznícko-vodičský browser lifecycle gate I19 ani produkčný Google smoke.

## Negatívne a súbežné prípady

Vitest/RTL overuje mandatory polia, UUID/UTC dátumy a neplatné kalendárne dni, nullable deadline/fleet, neznáme reasons, cursory, neočakávaný JSON, status/created kombinácie a receipt identity mismatch. Hook testy pokrývajú loading, deduplication, prvú stránku po refresh, cursor loop, unmount a transport ignorujúci abort. Command komponenty pokrývajú explicitné potvrdenie, synchronický flight lock, immutable dvojicu, malformed success, response loss/remount, stabilný abort payload/key, storage failure a persistovaný diagnostický blok.

21 nových mock browser scenárov dopĺňa anonymous/CUSTOMER/DRIVER guards, ADMIN navigáciu, queue/candidate pagination, empty/unavailable/503, stale 409, delayed kandidátov, 401 bez automatického POST replay, nejednoznačnú 503, offer create/replay/reload, abort confirmation/response loss/404/reload, oba blokujúce recovery konflikty, storage failure, role/account switch vrátane POST za letu, mobile/light/dark/keyboard/axe/200 % text. Sú explicitne označené ako **mock backend**, nie reálny Spring E2E.

## Screenshoty a rozsah zmien

- [Reálny desktop light](real-1440-light.png), [desktop dark](real-1440-dark.png).
- [Reálny mobil light](real-375-light.png), [mobil dark](real-375-dark.png).
- [Presný zoznam súborov a účel](changed-files.md).

Vizuálna kontrola potvrdila čitateľné zalomenie UUID, jeden stĺpec na mobile, dva na desktope a oddelenie abortu. Historické screenshoty, ktoré bežné regresné testy znovu generujú, sa neodovzdávajú ako I16 zmeny.

## Obmedzenia a otvorené body

Snapshoty nie sú trvalo aktuálne a neautorizujú mutáciu. Konzola je manuálny fallback; automatický matching/distribúcia, driver frontend a I19 zostávajú mimo rozsahu. Pending hint je iba v rovnakej karte/účte; vymazanie storage nemôže klientsky rekonštruovať abort key. Diagnostický konflikt potrebuje oprávnené manuálne preverenie mimo UI. Produkčné Google/routing/dispatch nastavenia sa nemenili. Fyzický screen reader a produkčná prevádzka neboli týmto lokálnym testom certifikované.
