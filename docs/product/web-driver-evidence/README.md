# I17 — Driver Web evidencia

Vykonané 26. 10. 2026, Europe/Bratislava. Východiskový checkout bol čistý `dev` na `08cfd3e`. Fetch našiel dokumentačné commity `ddf96ef` a `a44c8e0cb1306477e962d3919968653f27e058bf`; pred implementáciou prebehol bezpečný fast-forward na `a44c8e0`. Bez novej vetvy, worktree, PR alebo GitHub Actions. Produkčný Java backend ani V1–V23 sa nemenili.

## Výsledky a príkazy

| Príkaz | Skutočný výsledok | PASS / FAIL / SKIP |
|---|---|---|
| `npm run typecheck` vo web | Exit 0 vrátane novej real konfigurácie | kontrola / 0 / 0 |
| `npm run lint` vo web | Exit 0 | kontrola / 0 / 0 |
| `npm run test` vo web | 19 Vitest/RTL súborov | 479 / 0 / 0 |
| `npm run build` vo web | Vite production build, exit 0 | kontrola / 0 / 0 |
| `npm run test:browser` vo web | Plná mock browser regresia, 3.8 min vrátane 20 nových I17 scenárov | 303 / 0 / 0 |
| `TAXIDO_REAL_DRIVER_E2E=yes` a `node node_modules/@playwright/test/cli.js test --config=playwright.driver-real.config.ts` | Skutočný Spring/PostgreSQL/browser; accept, decline a response loss | 3 / 0 / 0 |
| `sh mvnw -B -ntp verify` v dokumentovanom Linux runneri | BUILD SUCCESS, celý JAR/repackage, 15:36 min | 1714 / 0 / 0 |

Použité Node 24.19.0, npm 10.9.0, Microsoft Edge/Playwright, JDK 21, `maven:3.9.9-eclipse-temurin-21` a PostgreSQL `17.11-alpine`. Bez nových dependencies alebo lockfile zmien. Logy, Surefire XML, build output a syntetický fixture ready súbor sú iba v ignored `backend/target/` alebo Playwright output. Nie sú súčasťou commitu.

Prvý celý mock browser beh: 302 PASS/1 FAIL. Jediný problém bol pôvodný keyboard test s pevnými ôsmimi Shift+Tab krokmi pred pridaním DRIVER navigácie. Oprava čaká na session/heading focus a počíta skutočné viditeľné header targets + skip link; assertions focus/viewport/outline/Enter-to-main zostali zachované. Staré placeholder/no-business-control a traffic fixtures boli aktualizované na presné nové DRIVER reads. Neoslabovali sa business/authorization assertions.

## Vitest/RTL a mock dôkazy

Nové testy parsujú DriverView, VehicleView, AssignedVehicleView, OfferView, OfferPage, AcceptanceView a minimálny ActiveBooking. Overujú povinné polia, UUID/kalendárne UTC dátumy, explicitné null, boolean, kategórie, approximate points, page/size/hasNext a receipt mismatch. Aktívny read zahodí presné stops pred uložením feature state.

Hook testy overujú 10-sekundový foreground interval po dokončení read, žiadne prekrytie pri pomalom transporte, hidden pause, návrat/reconnect, 503 backoff, ručný refresh, out-of-order výsledky, unmount a zastavenie po 401/403. Command testy overujú single-flight, immutable offer identity, matching offer + active reconciliation, active 404/foreign active bez falošného úspechu, remount bez POST, pôvodný explicitný retry, decline/presence response loss, 409 read refresh, storage failure, 403 a zrušenie za letu.

20 nových **explicitných mock backend** Playwright scenárov pokrýva anonymous/CUSTOMER/ADMIN-only zákaz, DRIVER navigáciu, approval a chýbajúci profil/vozidlo, ONLINE/OFFLINE a lost PATCH, list/detail/page pagination, obe explicitné confirmation, double click, prázdne POST bez key, neakčné EXPIRED/REVOKED/ACCEPTED/DECLINED, 409/503/401, account switch počas detailu, stratu accept response a reload/identický retry, mobile/desktop/light/dark/keyboard/axe/200 % text. Mock nie je Spring/PostgreSQL integračný dôkaz.

## Reálne izolované prostredie

`DriverWebBrowserFixture` je test-only main odvodený z overeného I16 vzoru. I16 zdroje a evidencia sa nemenia. I17 má vlastné explicitné opt-in `TAXIDO_I17_BROWSER_FIXTURE=yes`, náhodný suffix databázy `taxido_i17_browser_<suffix>` a kontajnera `taxido-i17-postgres-<suffix>`, PostgreSQL 17.11, nezmenené migrácie V1–V23 a runtime taxido_app (overené pg_stat_activity spojenia).

Offline infra bootstrap vytvorí iba syntetické identity/credentials/role: CUSTOMER, ADMIN a dvoch DRIVER. Náhodné heslá zostávajú v izolovanom runtime a ignored ready súbore. Syntetická tarifa sa vytvorí a aktivuje cez skutočné ADMIN HTTP. V testoch Customer profil, quote/CASH SEARCHING booking, driver/vehicle onboarding/approval/activity/assignment, presence, I14 offer, accept/decline a cleanup abort používajú výlučne existujúce HTTP operácie. Žiadny DispatchService.offer bridge, debug endpoint alebo SQL business writer. SQL počas scénarov iba overuje invariants.

Routing je výslovne nakonfigurovaný GOOGLE provider v isolated-test móde, lokálny GoogleRoutesMock HTTP stub a syntetická coverage/tarifa. Žiadne platené ani produkčné Google volania. Spring používa local/test profily, striktne loopback 127.0.0.1:18107 a existujúci HTTP development cookie režim. Testovací TCP hop je publikovaný iba na host 127.0.0.1:18106; static Node proxy na 127.0.0.1:4187 povoľuje iba tento presný backend. Browser test odmietne každý odlišný origin. I02/I06/I16 databázy ani cudzie kontajnery sa nepoužívajú.

## Reálne scenáre a SQL invariants

1. **Accept:** ADMIN cez HTTP pripraví dvoch schválených vodičov/vozidlá/assignment. Primárny DRIVER sa prihlási v React browseri, cez UI prejde ONLINE. CUSTOMER cez cookie HTTP vytvorí quote/SEARCHING booking; ADMIN I14 vytvorí dve skutočné ponuky (testovací fallback). Primárny DRIVER otvorí vlastnú ponuku a explicitne ju prijme. Response 200 má správny acceptedOfferId, cookie CSRF, HttpOnly session, no-store, žiadny bearer/body/Idempotency-Key. SQL `booking status | ACTIVE reservation count | ASSIGN audit count` = **`ASSIGNED|1|1`**. Reload nič nevytvorí. Druhý DRIVER accept svojej konkurenčnej ponuky vráti 409 OFFER_NOT_ACTIONABLE; stále jediná rezervácia. OFFLINE primárneho vodiča cez UI rezerváciu nezruší. Následný oprávnený ADMIN HTTP abort je iba cleanup medzi samostatnými scenármi.
2. **Decline:** Nový SEARCHING booking a ADMIN I14 ponuka. DRIVER UI explicitne odmietne; 200 OfferView má DECLINED. SQL **`SEARCHING|0|0`**, bez assignmentu/rezervácie.
3. **Response loss:** Nová ponuka, skutočný DRIVER UI accept. Playwright `route.fetch()` odošle request do Springu, počká na 200 a SQL **`ASSIGNED|1|1`** po commite a až potom odpoveď zahodí cez route.abort. UI potvrdí výsledok iba kombináciou GET pôvodnej ACCEPTED ponuky a zodpovedajúceho active-booking; odoslaný je jeden POST. Reload ponechá jedinú rezerváciu/audit a nevytvorí druhý POST. Žiadne route/contact údaje v browser storage.

[Sanitizované strojové výsledky](real-results.json) neobsahujú credentials. Test má aj skutočné CUSTOMER → driver API 403 a ADMIN-only → offers 403. Toto nie je celý I19 customer-to-completion gate ani produkčný Google smoke.

## Reprodukcia fixture a real testu

Najprv vykonajte [celý Linux Maven verify s anonymným target volume](../google-routes-pricing.md#testy-evidencia-a-reprodukcia), bez skip flagov a test filtrov. Potom z koreňa repozitára:

```powershell
$taxidoRoot = (Get-Location).Path
docker run --rm --name taxido-i17-browser-runner `
  --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal `
  --env TAXIDO_I17_BROWSER_FIXTURE=yes `
  -p 127.0.0.1:18106:18106 `
  --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock `
  --mount "type=bind,source=$taxidoRoot,target=/workspace" `
  --mount "type=bind,source=$taxidoRoot/backend/target,target=/host-results" `
  --mount type=volume,target=/workspace/backend/target `
  --mount "type=bind,source=$env:USERPROFILE/.m2,target=/root/.m2" `
  --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 `
  sh /workspace/web/e2e-real/driver-fixture.sh
```

Po `ISOLATED_I17_BROWSER_FIXTURE_READY`, v druhom termináli so zvoleným Node 24:

```powershell
Set-Location web
npm run build
$env:TAXIDO_REAL_DRIVER_E2E = 'yes'
node node_modules/@playwright/test/cli.js test --config=playwright.driver-real.config.ts
```

Každý celý beh potrebuje čerstvý fixture. Real config bez opt-in zlyhá, nepreskočí testy ako falošný PASS. Traces/video/failure screenshots sú vypnuté; dôkazové obrázky sú explicitne iba syntetické. Cleanup: `docker stop taxido-i17-browser-runner`; Testcontainers/Ryuk odstráni vlastnú PostgreSQL. Žiadny global prune/down alebo cudzie volumes. Fixture má 30-minútový limit; prípadný zvyšný ignored ready súbor patrí iba tomuto behu.

Prvý vykonaný real beh použil immutable compiled classes exportované z aktuálneho verify runnera a samostatný javac nového fixture, bez druhého Maven nad tým istým target. Následný beh spustil priamo versionovaný `driver-fixture.sh` s vlastným anonymným target a novou DB, čím sa overuje aj reprodukčný postup.

## Screenshoty, súbory a limity

- Dashboard: [desktop light](real-dashboard-1440-light.png), [desktop dark](real-dashboard-1440-dark.png), [mobil light](real-dashboard-375-light.png), [mobil dark](real-dashboard-375-dark.png).
- Ponuky/detail: [desktop light](real-offers-1440-light.png), [desktop dark](real-offers-1440-dark.png), [mobil light](real-offers-375-light.png), [mobil dark](real-offers-375-dark.png).
- [Presný zoznam súborov a účel](changed-files.md).

Vizuálna kontrola potvrdila oddelenie approval/presence/vehicle, čitateľné UUID, jeden mobilný stĺpec a jasné približné route labels. Regresné screenshoty iných etáp sa do zmeny nezaraďujú; historické I16 dôkazy zostávajú zachované.

I18 lifecycle/contact UI, I19 úplný gate a automatický matching zostávajú oddelené. Pending metadata sú len lokálny hint tej istej karty/účtu; vymazanie storage nemožno klientsky vrátiť späť. Profil/presence nie sú garancia dispatch eligibility. Fyzický screen reader a produkčná prevádzka nie sú týmto lokálnym testom certifikované. Produkčné secrets/config ani Google API sa neaktivovali.
