# AD03 — evidencia a reprodukcia

Základ `6fef97068d3fc0a1e7749cce0256f6b9466a1d14`, existujúci `dev`. Fetch pred prácou a pred záverečným commitom potvrdil rovnaký origin/dev. Skutočný checkout je `source/repos/TAXIDO1.0`; prázdny desktop priečinok ani nesúvisiaci nadradený home repozitár sa nemenili. Bez novej branch/worktree/PR/Actions.

[Orchestration](../automatic-dispatch-orchestration.md), [operations/rollout](../automatic-dispatch-operations.md), [lock graph pred migráciou](lock-order.md), [fault matrix](fault-matrix.md), [presné gates](gate-results.json), [benchmark a jeho limity](performance.md), [zmenené súbory](changed-files.md).

## Hlavný reálny dôkaz

**Áno:** customer registrácia → SMTP/Mailpit verification → login/profil → serverová cena → CASH booking → skutočný scheduler SYSTEM A → DRIVER UI decline → SYSTEM B → UI accept → arrive/start/complete → customer relogin/history prešiel. Bez ADMIN offer a bez priameho volania evaluate/process v hlavnom scenári. SQL potvrdzuje dve ponuky, žiadny ADMIN offer audit, po jednom ARRIVE/START/COMPLETE a jediné uvoľnenie rezervácie. [Reálne výsledky](real-results.json).

Fixture má dve samostatné Spring JVM a jednu disposable PostgreSQL 17.11 s V1–V25, skutočný runtime taxido_app, Mailpit v1.32.0 a presný localhost Matrix/Pricing HTTP stub. Jediný offline business bootstrap je prvý ADMIN účet/heslo; vodiči, vozidlá, profily, quotes a bookings vznikajú existujúcim HTTP. Browser je Microsoft Edge cez Playwright, bez trace/video/screenshot s credentials. GPS je výslovný test-only syntetický shim; nepovažuje sa za fyzický smoke.

Ďalšie browser scenáre overujú fyzickú expiráciu A pred B a provider outage SEARCHING → EXPIRED bez assignment. Tvrdé pády/lease/budget sa overujú samostatnými multi-JVM integračnými testami. [AD01 regresia](ad01-regression-results.json) a [I19 manuálny fallback](i19-regression-results.json) sa spustili nad V25; historické evidencie AD01/AD02/I03–I19 sa neprepisujú.

## Gates

Finálny stav zaznamenáva gate-results.json. Web: Node 24.22.1/npm 10.9.0; typecheck, lint, 560 unit, build a 314 browser testov. Focused backend: 118 testov, 0 FAIL/ERROR/SKIP; samostatný finálny provider gate 42/42 (prekrýva sa s focused). Reálny browser AD03 3, AD01 2, I19 3. Skutočné HTTP load workloady 10/100/1 000 prešli bez duplicít/deadlockov; [metodika](performance.md). Kompletný finálny `sh mvnw -B -ntp verify`: **1 893 testov, 0 FAIL/ERROR/SKIP**, BUILD SUCCESS, 19:18. JAR obsahuje 25 migrácií a AutomaticDispatchWorker, žiadne test-only fixture/peer/benchmark triedy ani test dependencies. Fixture kontajnery, credential manifests, provider-mode súbor a testovacie listen porty boli po gates odstránené; nesúvisiace kontajnery ostali zachované.

Backend sa vykonáva v maven:3.9.9-eclipse-temurin-21 s host Docker socketom, TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal, bind checkoutu na /workspace a bind lokálneho ignored backend/target na /host-results. /workspace/backend/target má samostatný disposable volume; Maven cache sa zdieľa. Nepoužívajú sa skip flags. Produkčný JAR neobsahuje fixture/peer/benchmark triedy. Surové logy/XML s generovanými lokálnymi konfiguráciami ostávajú v ignored target; evidencia obsahuje iba sanitizované súhrny.

## Reprodukcia

V Linux runneri so zapnutým Docker/Testcontainers:

```sh
cd /workspace/backend
sh mvnw -B -ntp verify
sh mvnw -B -ntp -Dtest=AutomaticOrchestrationIntegrationTest,AutomaticDispatchMultiJvmIntegrationTest,AutomaticOrchestrationConfigurationTest,AutomaticDispatchAd02IntegrationTest,AutomaticSystemOfferTest,GoogleRouteMatrixEtaTest,ModuleBoundaryTest test
```

Web v samostatnom termináli s Node 24 a npm ci dependencies:

```sh
cd web
npm run typecheck
npm run lint
npm run test
npm run build
npm run test:browser
```

Pre reálny AD03 gate spustiť runner s explicitným TAXIDO_AD03_BROWSER_FIXTURE=yes, publikovať iba loopback 18146/18148 a spustiť `docs/product/automatic-dispatch-ad03-evidence/browser-fixture.sh` z backend cwd. Po `ISOLATED_AD03_BROWSER_FIXTURE_READY` spustiť vo web:

```sh
TAXIDO_REAL_AUTOMATIC_E2E=yes npx playwright test --config=playwright.automatic-dispatch-real.config.ts
```

Fixture manifest vzniká iba v ignored backend/target/ad03-browser-fixture.json a má generované lokálne credentials. Nedávať ho do Git, reportu ani screenshotov. Provider-mode file je iba lokálny test control, nikdy produkčný endpoint. Runner musí spustiť script cez `exec sh ...`, aby SIGTERM dostal JVM proces. Po teste poslať SIGTERM, počkať na uzavretie peer/DB/Mailpit a overiť odstránenie ready/mode súborov; pri násilnom zastavení overiť presné fixture container IDs a odstrániť iba vlastné stale manifests.

Benchmark používa TAXIDO_AD03_BENCHMARK=yes a `benchmark.sh` v rovnakom izolovanom runneri; bez otvorených portov a platených providerov. Pôvodné AD01/I19 standalone fixtures a Playwright configs ostávajú použiteľné s ich explicitnými opt-inmi a portmi 18136/4190 a 18126+18128/4189. Regresné PNG/JSON vytvorené staršími browser skriptmi po archivácii nového výsledku v AD03 obnoviť z východiskového čistého HEAD, aby historický dôkaz ostal nemenný.

## Prevádzkové hranice

Worker aj automatic evaluator ostávajú default-off. V25 je aditívna; V1–V24 sa nemenia. Managed ETA má DB rolling-minute budget, ale Pricing a celá Google project quota vyžadujú externé caps a rezervu. Syntetická localhost latencia a query plan nie sú cloud/mobile SLA. Povinné zostávajú živý Google/coverage/secret restrictions, fyzický GPS smoke, mobilný príjem pri skrytej/zhasnutej obrazovke, notifikácie a explicitné pilotné schválenie.
