# AD01 — Evidencia a reprodukcia

26. 10. 2026, `dev`, základ `95e9299ea38506025ce7c313a07046916fa0242a`. Čistý pracovný strom pred začiatkom; fetch potvrdil rovnaký origin/dev. Bez novej vetvy, worktree, PR, spustenia GitHub Actions alebo zásahu do pracovnej DB.

[API/DB/web kontrakt](../driver-location-foundation.md), [ADR pre AD02/AD03](../automatic-dispatch-architecture.md). **AD01 dokončená po všetkých povinných gates.** Rozlišujeme reálny backend/browser od mock browser testov a syntetickú Geolocation od fyzického GPS.

## Finálne výsledky

| Skutočne vykonaná kontrola | PASS | FAIL / ERROR | SKIP |
|---|---:|---:|---:|
| `npm run typecheck` | 1 | 0 | 0 |
| `npm run lint` | 1 | 0 | 0 |
| `npm run test` — Vitest/RTL | 553 | 0 | 0 |
| `npm run build` — production React | 1 | 0 | 0 |
| `npm run test:browser` — explicitné mock API | 314 | 0 | 0 |
| Focused backend location/policy | 40 | 0 | 0 |
| `sh mvnw -B -ntp verify` — celý backend + JAR | 1 756 | 0 | 0 |
| Nový reálny AD01 browser/HTTP/PostgreSQL | 2 | 0 | 0 |
| Reálny I19 register-to-history regression nad V24 | 3 | 0 | 0 |

Full verify trval 18:21; XML reporty potvrdili 1 756 tests, 0 failures/errors/skipped vrátane 40 nových AD01 kontrol. Finálne hook regresie prešli spolu so všetkými 553 unit tests; stable-build mock suite prešla 314/314 bez zmeny historických assertions. Reálny AD01: 2/2, I19: 3/3. Kontrola production JS bundle neobsahovala test-only `__ad01Gps` ani syntetický GPS bod. Node 24.19.0/npm 10.9.0, Maven 3.9.9/Temurin 21 Linux runner, PostgreSQL 17.11, Edge Chromium.

[Súhrn gates](gate-results.json), [AD01 reálne výsledky](real-results.json), [aktuálny I19 regresný záznam](i19-regression-results.json), [zmenené súbory](changed-files.md). Žiadne credentials, GPS payloady, raw logy, DB alebo build output v týchto výsledkoch.

Záverečný code review 69-súborového diffu, `git diff --cached --check` a credential/artifact audit: PASS. Väčšina historických testových zmien sú iba current-version/delta assertions. V1–V23, historické evidence a trusted DispatchService.offer nemajú diff. Staged zdroje/evidence neobsahovali skutočné vygenerované fixture heslá ani runtime/build artefakty. Cleanup oboch vlastných AD01/I19 browser runnerov, ich konkrétnych PostgreSQL/Mailpit kontajnerov a ready credential manifestov bol overený: PASS; bez global prune alebo zásahu do cudzích služieb.

## Skutočné dôkazy

`DriverLocationIntegrationTest` a `DriverLocationPolicyTest` používajú nový PostgreSQL 17.11, V1–V24, runtime taxido_app, skutočný Spring HTTP/security a existujúci testový clock. Nové driver/vehicle provisioning a ride capacity operácie používajú existujúce HTTP. Izolované account/session bootstrap a zámerné adversarial metadata/role fixtures sú privilegované test-only SQL podľa existujúcich security/read tests; nie public debug/grant-role API. Kapacitná rezervácia vznikne quote → CASH booking → ADMIN offer → DRIVER accept, nie SQL insertom rezervácie.

Pokrytie: vlastná DRIVER session, foreign-resource/extra identity field denial, CUSTOMER/ADMIN-only/anonymous, cookie/CSRF, strict JSON types, NaN/Infinity, geo/accuracy/time hranice, exact replay, order conflict, rate limit, concurrent updates, OFFLINE/suspend/role/account revocation, vehicle/category/assignment/Fleet, fresh/stale/no GPS, occupied capacity a zachovanie prijatej jazdy. Priamy runtime SQL overuje NaN/Infinity/range CHECK, monotónny trigger, grants a bezpečný 503 bez GPS/SQL detailu. Cleanup odstráni staré dáta; opakovaný cleanup nič nemení. PostGIS na testovanom PostgreSQL nie je prítomný.

`web/src/features/driver/location.test.tsx`: opt-in, permission denial, single-flight/throttle/coalescing, hidden/reconnect bez replay, account/generation/unmount, 401/403, neprípustný receipt, server expiry a untrusted future sample. Dve dodatočné regresie dokazujú ignorovanie callbacku zo starého watchu po resume a obnovenie príjmu po explicitnom 422 pre budúci timestamp. Celkové unit/RTL testy sa vykonávajú vrátane I03–I19.

`web/e2e-real/driver-location.spec.ts` používa skutočný React production build, Spring, PostgreSQL a reálnu cookie/CSRF session. Test-only Geolocation/visibility zdroj je injektovaný iba z Playwright súboru, nikde v produkcii. Neinterceptuje ani nevyrába business odpovede. Dva scenáre:

- Vlastný DRIVER login/ONLINE, nula GPS volaní pred súhlasom, PUT 200 s presnými štyrmi fields a bez body identity/key/bearer, server receipt bez GPS a jedna DB poloha. Hidden zastaví watch, resume nereplayuje, nový sample znova prejde. Bounded polling reálneho PostgreSQL času dokáže expiráciu po 30 s, UI zobrazí stale. Stop/unmount/logout/account switch neposielajú GPS; browser storage bez bodov.
- Permission denied zastaví watch; reálny server odmietne nepresnú polohu 422, CUSTOMER/ADMIN 403, extra driverId 400 a zlý CSRF 403. ADMIN queue neobsahuje GPS, odmietnuté requests nemenia uložený bod.

Samostatne sa opakuje celý reálny I19 register → SMTP worker/Mailpit verification → profile → quote → booking → ADMIN offer → accept → arrive/start/complete → relogin/history gate na čerstvej V24 DB, vrátane security, response loss a concurrency. História I19 výsledkov ostáva zachovaná; aktuálny regresný záznam sa uloží v AD01 evidencii.

## Izolácia a privacy

AD01 standalone fixture má explicitné `TAXIDO_AD01_BROWSER_FIXTURE=yes`; Playwright config tiež vyžaduje opt-in. Reuse `FullRideTestEnvironment` zachováva default I19 správanie a pre AD01 volí vlastný namespace `taxido-ad01-postgres-<suffix>` / `taxido_ad01_<suffix>`. Každé prostredie je nové, účty ani DB sa nezdieľajú s inými fixtures. Iba prvý ADMIN vznikne offline. Driver/customer sa registrujú a overia cez skutočný SMTP worker/Mailpit, ADMIN vykoná onboarding/approval/vehicle assignment cez HTTP. Žiadne fake auth alebo GPS endpoints.

Backend bind je strict loopback s existujúcim local/test cookie guardom. Test-only TCP hop je publikovaný iba na 127.0.0.1:18136, Node proxy na 127.0.0.1:4190. Proxy odmieta iný backend, browser blokuje externé originy. Maps/Google OAuth sa nevolajú, routing fixture je iba lokálny isolated Google stub a SMTP nový Mailpit. Trace/video/automatické screenshoty a automatický failure DOM snapshot sú vypnuté. Výsledný JSON má iba statusy/counts/booleany, bez súradníc, telefónov, credentials, session tokenov alebo raw HTTP payloadov. Ready credentials, build a logy sú ignored.

## Reprodukčný runbook

Docker Desktop Linux engine, Node 24.19.0/npm 10.9.0, existujúci Edge, závislosti z lockfile. Z koreňa checkoutu `source/repos/TAXIDO1.0`. Nevykonávať súbežný build nad rovnakým target alebo prestavbu web/dist počas browser suite.

Backend focused a potom úplný verify; každý používa vlastný anonymný target volume a Ryuk:

```powershell
$taxidoRoot = (Get-Location).Path
New-Item -ItemType Directory -Force backend/target | Out-Null
foreach ($gate in @('focused', 'verify')) {
  docker run --rm --name "taxido-ad01-$gate-runner" `
    --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal `
    --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock `
    --mount "type=bind,source=$taxidoRoot,target=/workspace" `
    --mount "type=bind,source=$taxidoRoot/backend/target,target=/host-results" `
    --mount type=volume,target=/workspace/backend/target `
    --mount "type=bind,source=$env:USERPROFILE/.m2,target=/root/.m2" `
    --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 `
    sh /workspace/web/e2e-real/driver-location-verify.sh $gate
  if ($LASTEXITCODE -ne 0) { throw "AD01 $gate failed; inspect ignored target reports" }
}
```

Focused spúšťa `sh mvnw -B -ntp -Dtest=DriverLocationIntegrationTest,DriverLocationPolicyTest test`; verify presne `sh mvnw -B -ntp verify`, bez skip flags. Log aj Surefire XML sa zachovajú iba v ignored `backend/target/ad01-*-reports` a exit code sa propaguje.

Frontend postupne:

```powershell
Set-Location web
npm run typecheck
npm run lint
npm run test
npm run build
npm run test:browser
Set-Location ..
```

Nový skutočný AD01 fixture v samostatnom termináli:

```powershell
$taxidoRoot = (Get-Location).Path
docker run --rm --name taxido-ad01-browser-runner `
  --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal `
  --env TAXIDO_AD01_BROWSER_FIXTURE=yes -p 127.0.0.1:18136:18136 `
  --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock `
  --mount "type=bind,source=$taxidoRoot,target=/workspace" `
  --mount "type=bind,source=$taxidoRoot/backend/target,target=/host-results" `
  --mount type=volume,target=/workspace/backend/target `
  --mount "type=bind,source=$env:USERPROFILE/.m2,target=/root/.m2" `
  --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 `
  sh /workspace/web/e2e-real/driver-location-fixture.sh
```

Po `ISOLATED_AD01_BROWSER_FIXTURE_READY`:

```powershell
Set-Location web
$env:TAXIDO_REAL_DRIVER_LOCATION_E2E = 'yes'
node node_modules/@playwright/test/cli.js test --config=playwright.driver-location-real.config.ts
```

Pred každým celým behom nový fixture. Config bez opt-in zlyhá, nič sa nepreskočí ako PASS. Test má bounded readiness/mailbox/response/freshness waits. GPS body sú syntetické iba v testoch. I19 reálnu regresiu reprodukujte podľa [I19 runbooku](../full-ride-evidence/README.md) s aktuálnou V24 a novým vlastným fixture; po nej obnovte iba vygenerované historické evidence súbory, nie test/source úpravy.

## Cleanup a historické testy

Zastaviť iba vlastný `taxido-ad01-browser-runner`, resp. vlastný I19 regression runner, pomocou `docker stop <presný názov>`. Testcontainers/Ryuk odstránia ich vlastné PostgreSQL/Mailpit; `--rm` odstráni anonymný build volume. Overiť odstránenie podľa IDs z ignored ready manifestu; stale `backend/target/ad01-browser-fixture.json` odstrániť len po ukončení vlastného runnera. Žiadny global prune/down ani cudzie volumes. Fixture má 45-minútový limit.

Pridanie V24 vyžaduje aktualizovať iba presné current-version/migration delta assertions existujúcich tests/fixtures z V23 na V24. Pinned historické upgrade targets, všetky business/security assertions a V1–V23 ostávajú zachované. I16–I19 browser runtime metadata teraz pravdivo uvádzajú V24; staré commitnuté PNG/JSON/README výsledky sa neprepisujú. Po mock suite sa obnovia iba novovygenerované historické PNG/JSON zo známeho čistého východiskového HEAD.

## Diagnostika počas implementácie

- Prvý backend štart nového fixture zlyhal na príliš krátkom isolated routing key (2 policy PASS / 31 context ERROR / 0 SKIP). Opravený testový placeholder podľa existujúceho kontraktu; bez zmeny provider guardu.
- Ďalší focused beh: 32 PASS / 1 FAIL; nový Fleet test neposlal povinný reason pri deaktivácii. Opravené request body testu, produkčný Fleet sa nemení.
- Prvý nový hook unit beh: 9 PASS / 1 FAIL; test očakával upload ihneď po reconnecte, hoci throttle správne zostal aktívny. Opravený deterministický čas testu.
- Pri vlastnom review doplnený watch epoch proti oneskorenému callbacku a reset odmietnutého 422 observedAt watermarku, aby pokazený budúci timestamp neblokoval ďalšie platné vzorky. Doplnené konkrétne regresie; nemení sa Identity alebo ride recovery.
- Prvý mock browser beh: 313 PASS / 1 FAIL, timeout výberu objednávky v existujúcom I16 teste. Počas behu sa zároveň prestaval dist; samotný log nepreukázal presnú príčinu. Celá sada sa opakuje nad stabilným finálnym buildom, bez úpravy či oslabenia testu.
- Jedno spustenie nového real configu prišlo pred pripravením manifestu: 1 FAIL / 1 nevykonaný scenár. Doplnený bounded readiness poll, žiadny auth/DB fallback. Finálny nový fixture musí prejsť celý.

Tieto behy sa neoznačujú za úspešné finálne gates. Následné finálne gates v tabuľke prešli celé, bez skip flags alebo oslabenia assertions. Otvorené implementačné blokery AD01: žiadne. Skutočný fyzický GPS smoke **nebol vykonaný** a ostáva samostatný pilotný gate; syntetický Geolocation nepreukazuje fyzickú presnosť ani OS background príjem. AD02 ETA/automatické ponuky a AD03 distribúcia nie sú implementované v AD01.
