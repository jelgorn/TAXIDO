# I19 — Evidencia a reprodukcia

Základ I18: `d27f066fd222f47f011296bc11bc59373c1455fa`. Vetva `dev`, čistý checkout pred implementáciou, origin/dev overený fetchom. [Implementácia a audit](../full-ride-integration.md). Historická evidencia I03–I18 sa neprepisuje.

## Stav kontrol

**I19 dokončená a overená 26. 10. 2026.** Finálny Gate B skončil o 22:13 Europe/Bratislava. Gate A (HTTP) a Gate B (React/browser) sú nezávislé disposable prostredia. Mock browser regresia nie je reálny integračný dôkaz.

| Skutočne vykonaná kontrola | PASS | FAIL / ERROR | SKIP |
|---|---:|---:|---:|
| `npm run typecheck` | 1 | 0 | 0 |
| `npm run lint` | 1 | 0 | 0 |
| `npm run test` — Vitest/RTL | 541 | 0 | 0 |
| `npm run build` — production build | 1 | 0 | 0 |
| `npm run test:browser` — explicitný mock backend | 314 | 0 | 0 |
| Gate A — focused HTTP JUnit | 2 | 0 | 0 |
| `sh mvnw -B -ntp verify` — úplný backend vrátane JAR | 1 716 | 0 | 0 |
| Gate B — reálny Spring/PostgreSQL/Mailpit/React/Edge | 3 | 0 | 0 |

Node 24.19.0/npm 10.9.0, Maven 3.9.9/Temurin 21 Linux runner, Testcontainers/Ryuk. Úplný verify trval 16:58 a jeho Surefire XML potvrdili 1 716 testov, 0 failures/errors/skipped; zahŕňa aj dva nové Gate A testy. Nepoužili sa skip flags ani oslabené assertions. Typecheck/lint sa po opravách nového fixture zopakovali; production React zdroje sa nemenili. Historické PNG znovu vygenerované mock suite sa obnovili z pôvodného HEAD.

**Ako jeden integrovaný scenár cez skutočný backend a browser prešlo:** register → scheduled SMTP delivery → verify → login → profile → quote → CASH booking → ADMIN I16 offer → DRIVER I17 accept → I18 arrive → start → complete → CUSTOMER logout/relogin/history/detail. Všetky jadrové úkony vykonalo existujúce React UI; iba infra bootstrap a oprávnený ADMIN HTTP provisioning bez dostupného UI sú výslovne oddelené.

Gate B navyše preukázal CUSTOMER ADMIN read/unsafe command 403 bez ďalšej ponuky, CUSTOMER/ADMIN-only lifecycle 403, cudzie booking/assignment/contact/offer 404, zlý CSRF, anonymný request, živú suspension a revokovanú session. ADMIN queue/candidate/receipt sú bez kontaktu a bodov, JS storage bez citlivého contact/route payloadu. Cookies zostávajú HttpOnly a unsafe UI requesty majú existujúci CSRF; žiadny bearer ani lifecycle body/key.

SQL výsledok hlavnej jazdy `COMPLETED|0|1|1|1|1|1` = status, ACTIVE rezervácie, RELEASED rezervácie, ARRIVE, START, COMPLETE a RIDE_COMPLETED release audity. `1|1|1|1|1|1|1|0` = owner booking, creation receipt, owner CREATE, driver ASSIGN, ADMIN OFFER_CREATED, DRIVER_ACCEPTED, konzistentný accepted context/timestamps a voľná driver/vehicle kapacita. Všetky creation/lifecycle/audit počty sú presne jeden; customer assignment po complete a driver active/contact sú 404, historický customer detail zostáva 200.

Gate A uvoľnil dva skutočné HTTP ACCEPT požiadavky bariérou: presne 200/409, jeden ASSIGN a ACTIVE rezervácia správneho víťaza. Gate B vytvoril dve ponuky, prvý UI accept uspel a druhý vodič dostal 409. Booking a pair replay nevytvorili duplicity; ARRIVE/START replay zachovali timestamp a COMPLETE rovnaký receipt/release. Pri response loss sa až po skutočnom 200/SQL commite zahodila COMPLETE odpoveď; active 404 nepotvrdil úspech, reload neposlal POST, explicitný replay A vrátil pôvodný receipt a novú ACTIVE B nezmenil.

Sanitizovaný strojový záznam Gate B: [real-results.json](real-results.json), [súhrn gates](gate-results.json). Zmenené súbory: [changed-files.md](changed-files.md). Credentials, verification kódy, raw HTTP/SMTP payloady, runtime logy, DB a build výstupy sa necommitujú.

Záverečný vlastný code review 18-súborového diffu a kontrola `git diff --cached --check`: PASS. Staged audit nenašiel vygenerované fixture heslo, credentials súbor, runtime log/DB ani build output. Posledný fetch potvrdil nezmenený origin/dev. Vlastný runner bol zastavený; odstránenie jeho konkrétneho PostgreSQL aj Mailpit kontajnera cez Testcontainers/Ryuk bolo overené podľa ID a ignored credential ready súbor odstránený. Cleanup: PASS, bez zásahu do cudzích kontajnerov/volumes.

## Reprodukcia

Požiadavky: Docker Desktop Linux engine, Node 24.19.0/npm 10.9.0, existujúci Edge Chromium a nainštalované závislosti z lockfile. Maven/JDK beží v existujúcom bezpečnom Linux runneri. Žiadne test skip flags ani vypnutý Ryuk. Príkazy spúšťajte z koreňa `TAXIDO1.0` na vetve `dev`.

Gate A a potom úplný backend verify (každý run má vlastný anonymný target volume):

```powershell
$taxidoRoot = (Get-Location).Path
New-Item -ItemType Directory -Force backend/target | Out-Null
foreach ($gate in @('focused', 'verify')) {
  docker run --rm --name "taxido-i19-$gate-runner" `
    --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal `
    --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock `
    --mount "type=bind,source=$taxidoRoot,target=/workspace" `
    --mount "type=bind,source=$taxidoRoot/backend/target,target=/host-results" `
    --mount type=volume,target=/workspace/backend/target `
    --mount "type=bind,source=$env:USERPROFILE/.m2,target=/root/.m2" `
    --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 `
    sh /workspace/web/e2e-real/full-ride-verify.sh $gate
  if ($LASTEXITCODE -ne 0) { throw "I19 $gate failed; inspect ignored backend/target reports" }
}
```

`focused` vykoná `sh mvnw -B -ntp -Dtest=CustomerDispatchDriverHttpLifecycleIntegrationTest test`. `verify` vykoná presne `sh mvnw -B -ntp verify`, bez filtrov. Skript uchová ignored log aj Surefire XML v `backend/target/i19-<gate>-reports` a propaguje exit code.

Frontend regresia:

```powershell
Set-Location web
npm run typecheck
npm run lint
npm run test
npm run build
npm run test:browser
Set-Location ..
```

Existujúce mock screenshot testy môžu znovu vytvoriť historické evidenčné PNG/JSON. Porovnajte status a obnovte iba tieto testom vygenerované zmeny z pôvodného HEAD, aby I19 neprepisovalo historické výsledky. Neobnovovať cudzie úpravy; pred behom musí byť ich stav známy.

Nový Gate B fixture, v samostatnom termináli z koreňa:

```powershell
$taxidoRoot = (Get-Location).Path
docker run --rm --name taxido-i19-browser-runner `
  --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal `
  --env TAXIDO_I19_BROWSER_FIXTURE=yes `
  -p 127.0.0.1:18126:18126 -p 127.0.0.1:18128:18128 `
  --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock `
  --mount "type=bind,source=$taxidoRoot,target=/workspace" `
  --mount "type=bind,source=$taxidoRoot/backend/target,target=/host-results" `
  --mount type=volume,target=/workspace/backend/target `
  --mount "type=bind,source=$env:USERPROFILE/.m2,target=/root/.m2" `
  --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 `
  sh /workspace/web/e2e-real/full-ride-fixture.sh
```

Po `ISOLATED_I19_BROWSER_FIXTURE_READY`:

```powershell
Set-Location web
$env:TAXIDO_REAL_FULL_RIDE_E2E = 'yes'
node node_modules/@playwright/test/cli.js test --config=playwright.full-ride-real.config.ts
```

Vždy nový fixture pre celý Gate B; zdieľanie DB/účtov s I16–I18 nie je prípustné. Opt-in je v standalone Java fixture, shell skripte aj Playwright configu; chýbajúci opt-in zlyhá, nič sa nepreskočí ako falošný PASS. Mailpit API je prístupné iba test runneru na host loopback; browser nikdy nedostane mailbox ani credentials. Google Maps/Places nechajte bez `VITE_GOOGLE_MAPS_*` runtime konfigurácie a vykonajte nový production build.

## Bezpečný cleanup

Zastavte iba vlastný `taxido-i19-browser-runner`: `docker stop taxido-i19-browser-runner`. Testcontainers/Ryuk odstráni jeho vlastný PostgreSQL aj Mailpit, Docker `--rm` anonymný build volume. Nevykonávať global prune, compose down ani prácu s cudzími kontajnermi/volumes. Fixture má aj 45-minútový limit. Ready súbor je ignored a nie je evidencia; po násilnom ukončení overte, že sa jeho presná cesta `backend/target/i19-browser-fixture.json` odstránila, prípadný stale súbor odstráňte pred novým behom. Žiadne heslo ani kód nevypisovať.

## Priebežné diagnostické zlyhania

Prvý focused HTTP beh mal 1 PASS/1 FAIL/0 SKIP: fixture očakával anonymný unsafe 401, skutočný existujúci CSRF kontrakt vracia 403 CSRF_INVALID. Test teraz osobitne overuje anonymný GET 401 a unsafe 403, bez mutácie a bez úpravy produkcie. Nasledujúci focused beh: 2 PASS/0 FAIL/0 SKIP.

Prvé spustenie Playwrightu zastavila chybná deklarácia afterEach hooku ešte pred scenármi. Diagnostické behy sa nepovažujú za PASS:

| Pokus | Dôvod a oprava fixture | Výsledok |
|---|---|---|
| 1–2 | SQL assertion používala `status`/`email`; opravené podľa V2 na `state`/`email_normalized` | Každý 1 FAIL, 2 scenáre sa nevykonali |
| 3 | Očakávaný slovenský text assignment sa nezhodoval so skutočným UI | 1 FAIL, 2 sa nevykonali |
| 4–6 | Pomocný APIRequestContext zdieľal cookie jar so živým DRIVER UI. Sanitizovaná proxy diagnostika potvrdila odlišný CSRF cookie/header pri replay. Použité samostatné skutočné DRIVER HTTP sessions podľa I18; bez úpravy produkcie či CSRF bypassu | Každý 1 FAIL, 2 sa nevykonali |
| 7 | Test navigoval počas nedokončeného CUSTOMER logoutu. Doplnený wait na 204 aj editable login a bounded action/request timeouts | 1 FAIL, 2 sa nevykonali |
| 8 | Security prípad správne ponechal account-scoped nepotvrdený intent, ktorý blokoval ďalší accept. Loss scenár teraz používa druhého čistého DRIVER klienta; žiadne ručné mazanie recovery metadát | 2 PASS, 1 FAIL |
| Finálny nový fixture | Celý register-to-history tok, security a concurrency/loss | **3 PASS, 0 FAIL, 0 SKIP** |

Všetky opravy sa týkali nových I19 tests/fixtures. Žiadna produkčná regresia nebola odhalená; žiadny production endpoint, business algoritmus, migrácia, auth/generation/expiry pravidlo ani historický test sa nemenili. Dočasná proxy diagnostika bola odstránená. Automatický DOM failure snapshot je vypnutý, aby sa input/contact hodnoty nedostali do artefaktov. Surové diagnostické logy ostávajú ignored, nie sú súčasťou evidencie.

Otvorené blokery I19: **žiadne**. Produktové limity ostávajú explicitné: I16 je interný manuálny fallback, I17 ponuky, I18 lifecycle a I19 integračný gate. Automatický matching/distribúcia je budúca backendová etapa. Nie je overený živý Google, produkčný SMTP, platby/doklady, GPS, notifikácie, monitoring ani pripravenosť automatickej produkčnej taxislužby.
