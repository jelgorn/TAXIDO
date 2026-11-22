# AD02 — izolovaný dôkaz a reprodukcia

Východisko `0d454cdbc44f9c1b5d2734fe97d66155dabb73c9`, `dev`, čistý existujúci `source/repos/TAXIDO1.0`. Fetch pred zmenami potvrdil HEAD = origin/dev; nesúvisiaci nadradený home repozitár ani prázdny desktop project priečinok sa nemenili. Bez novej branch/worktree/PR alebo GitHub Actions. [ETA](../automatic-dispatch-eta.md), [SYSTEM command](../automatic-dispatch-system-offer.md), [architektúra](../automatic-dispatch-architecture.md).

**AD02 dokončená a overená 27. 10. 2026.** Finálne počty sú v [gate-results.json](gate-results.json). AD01 GPS je hotový. AD03 sekvenčná distribúcia/workeri chýbajú; neexistuje dôkaz automatického background dispatchu, fyzickej presnosti GPS alebo produkčného Google SLA.

| Finálny gate | PASS | FAIL | ERROR | SKIP |
|---|---:|---:|---:|---:|
| Focused backend vrátane module boundaries/Pricing | 130 | 0 | 0 | 0 |
| Celý `sh mvnw -B -ntp verify`, 53 suites a JAR | 1862 | 0 | 0 | 0 |
| Samostatný AD02 E2E/metrics fixture, scenáre | 11 | 0 | 0 | 0 |
| `npm run typecheck` | 1 | 0 | 0 | 0 |
| `npm run lint` | 1 | 0 | 0 | 0 |
| `npm run test` | 553 | 0 | 0 | 0 |
| `npm run build` | 1 | 0 | 0 | 0 |
| `npm run test:browser`, mock API | 314 | 0 | 0 | 0 |
| Reálny AD01 browser/HTTP/PostgreSQL | 2 | 0 | 0 | 0 |
| Reálny I19 register-to-completion browser | 3 | 0 | 0 | 0 |

Maven verify trval 16:58 a finálne Surefire XML potvrdili 1862 tests, 0 failures/errors/skipped. Obsahuje 106 nových AD02 testov, 80 ADMIN offer regresií, 70 historických trusted offer testov, 40 AD01 a 2 reálne I19 HTTP lifecycle scenáre. Focused je podmnožina plného gate, preto sa počty nesčítavajú ako unikátne testy. Samostatný fixture uvádza počet scenárov, nie dodatočné JUnit testy. [AD01 browser regresia](ad01-regression-results.json), [I19 browser regresia](i19-regression-results.json), [benchmark](benchmark.md), [zmenené súbory](changed-files.md).

## Dôkaz A–D

`AutomaticDispatchAd02IntegrationTest` má vlastný disposable PostgreSQL 17.11-alpine, Flyway V1–V24, taxido_app, skutočný Spring Boot/HTTP security, Mailpit a localhost `MatrixHttpStub`. Iba bootstrap prvého ADMIN je offline výnimka prevzatá z I19. CUSTOMER aj DRIVER sa registrujú a overujú cez SMTP a reálne HTTP; onboarding, approval, vozidlá, assignment, ONLINE, GPS, quotes, CASH bookings, ADMIN ponuky, DRIVER get/accept/decline/lifecycle používajú skutočné HTTP. SQL v tejto fixture overuje invarianty alebo drží testové SELECT locky, nevkladá business stavy/ponuky/rezervácie. Testový clock umožňuje posúvať čas bez čakania minút; dlhšie posuny používajú reálny HTTP session refresh, bez zmeny Identity limitov.

- A: bližší geografický vodič je prvý v SQL, ale lokálny Google model mu vráti dlhší cestný čas. Unordered response vyberie druhého podľa road duration. Samostatný geo test má 100 vodičov a najbližšieho s UUID až na konci celej relation, mimo pôvodnej prvej UUID stránky.
- B: test priamo zavolá Spring bean `AutomaticDispatchEvaluation.evaluate(bookingId)` v test JVM. Overí SYSTEM/OFFER_CREATED bez ADMIN/DRIVER actor ID, správny offer/driver/vehicle, SEARCHING a nula rezervácií. Skutočná vlastná DRIVER cookie session vykoná GET offers a POST accept/replay. DB má ASSIGNED a presne jednu ACTIVE rezerváciu. Jazda sa dokončí existujúcim lifecycle.
- C: provider hook odošle nové GPS cez skutočné HTTP pred vrátením ETA. Staré rozhodnutia sa odmietnu. Ďalšie scenáre overujú OFFLINE/suspension/vehicle/Fleet/assignment zmeny, nové assignment ID rovnakého vozidla, GPS/ETA/search expiry, cancellation a rezerváciu po ETA. Skutočné GPS/presence/suspension/retention transakcie sa v test-only Mockito spy pozastavia **po skutočnej mutácii pred commitom**; pg_blocking_pids dokáže lock wait a SYSTEM po commite odmietne pôvodný snapshot. Spy nevyrába HTTP success ani DB dáta.
- D: paralelné SYSTEM/SYSTEM aj SYSTEM/ADMIN vytvorenia vrátia jediný pár a creation audit, bez rezervácie. DECLINED/EXPIRED/REVOKED replay nemení receipt/TTL/identitu. ACCEPT inej ponuky proti novému create stále zanechá jednu ACTIVE rezerváciu iba v prijatom bookingu. Nejde o dôkaz jednej aktívnej OFFERED per booking medzi workermi.

`AutomaticOfferTestBridge` je iba testový Java zdroj v `src/test`, ktorý umožní udržať konkrétnu internú capability pre race/replay scenáre. Nemá controller a nie je v produkčnom JAR. Produkčný use case získava capability po korelácii/rankingu, nie z client body. `AutomaticSystemOfferTest` osobitne overuje owning-module denials pre Identity stavy bez verejného administračného endpointu; tieto unit dôkazy sa nezamieňajú s reálnou zmenou Identity účtu v HTTP E2E. Existujúce AD01/ADMIN/Identity integračné regresie ďalej testujú skutočné role/account locky a revokácie.

`GeographicDriverDiscoveryIntegrationTest` je **oddelený syntetický SQL benchmark**, nie HTTP lifecycle dôkaz. Na inom disposable PostgreSQL generuje 100/1000/10000 umelých profilov/vozidiel/assignmentov/poloh a spúšťa skutočný query cez taxido_app. Overuje top K, radius/accuracy envelope, antimeridián/póly, stale/accuracy/kategóriu/rolu, pomalý read a absenciu PostGIS. SQL fixture sa nepoužíva na predstieranie business API úspechu. [Sanitizovaný benchmark](geo-benchmark.json) zachováva plánové uzly, index names, actual rows/loops, sort memory a planning/execution ms; odstráni Output/Filter/Index Cond s bodmi a internými identitami. Nová migrácia/index sa nezavádza, preto neexistuje fiktívne before/after zlepšenie.

Provider unit/guard testy pokrývajú presný wire request, unordered/duplicate/missing/out-of-range indexy, partial/element errors, malformed/trailing/duplicate-key JSON, invalid/zero metriky, content-type/encoding/body cap, timeout/429/5xx, bounded retry, budgety, rezervu Pricingu, concurrency, sliding circuit/half-open a endpoint/credential redaction. Žiadne skutočné Google API volanie alebo production key.

`AutomaticDispatchEvidenceFixture` spúšťa samostatne 11 scenárov A–D a failure/budget vetvy nad ďalším novým prostredím. [Runtime metriky](runtime-metrics.json) sú priamo z jeho Micrometer registry: HTTP calls a elementy vrátane retry, success/no-route/timeout/provider/budget, trvanie, stale evaluation/create, SYSTEM created/conflict/replay. Celý standalone run má 11 PASS / 0 FAIL / 0 ERROR / 0 SKIP. Súbehy môžu zmeniť presný pomer create/replay; zaznamenané čísla sú reálnym výsledkom konkrétneho izolovaného behu. Ide o in-process invocation, nie scheduler.

## Reprodukčný runbook

Docker Desktop Linux engine, Node 24.19.0, npm 10.9.0, nainštalované `web` závislosti z lockfile a Edge Chromium. Predvolený host Node 22.11.0 nespĺňa engines; použiť dostupný Node 24 v PATH. Maven 3.9.9/JDK 21 beží v disposable Linux runneri. Z koreňa checkoutu:

```powershell
$taxidoRoot = (Get-Location).Path
New-Item -ItemType Directory -Force backend/target | Out-Null
foreach ($gate in @('focused','verify')) {
  docker run --rm --name "taxido-ad02-$gate-runner" `
    --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal `
    --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock `
    --mount "type=bind,source=$taxidoRoot,target=/workspace" `
    --mount "type=bind,source=$taxidoRoot/backend/target,target=/host-results" `
    --mount type=volume,target=/workspace/backend/target `
    --mount "type=bind,source=$env:USERPROFILE/.m2,target=/root/.m2" `
    --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 `
    sh /workspace/docs/product/automatic-dispatch-ad02-evidence/verify.sh $gate
  if ($LASTEXITCODE -ne 0) { throw "AD02 $gate failed; inspect ignored target reports" }
}
Set-Location web
npm run typecheck
npm run lint
npm run test
npm run build
npm run test:browser
```

`verify` vykoná presne `sh mvnw -B -ntp verify`, bez skip flags. Každý runner má samostatný anonymný target volume; XML a logy sa kopírujú do ignored host `backend/target`. Komitujú sa iba agregované, redigované výsledky, nikdy raw logy, DB alebo credentials.

Samostatný dôkaz A–D a export agregovaných metrík z koreňa checkoutu:

```powershell
docker run --rm --name taxido-ad02-evidence-runner `
  --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal `
  --env TAXIDO_AD02_EVIDENCE_FIXTURE=yes `
  --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock `
  --mount "type=bind,source=$taxidoRoot,target=/workspace" `
  --mount "type=bind,source=$taxidoRoot/backend/target,target=/host-results" `
  --mount type=volume,target=/workspace/backend/target `
  --mount "type=bind,source=$env:USERPROFILE/.m2,target=/root/.m2" `
  --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 `
  sh /workspace/docs/product/automatic-dispatch-ad02-evidence/fixture.sh
if ($LASTEXITCODE -ne 0) { throw 'AD02 standalone evidence failed' }
```

Fixture failuje pri chýbajúcom opt-in alebo nesplnenej assertion a uloží JSON iba po úplnom úspechu. Výstup je ignored `backend/target/ad02-runtime-metrics.json`; do evidencie sa prenáša až po privacy kontrole. Obsahuje iba scenario výsledky a agregáty, žiadne provider body, GPS, booking/driver ID, heslo alebo e-mail.

Reálne AD01 a I19 browser regresie používajú aktuálny build/V24 a **nové oddelené fixtures** podľa [AD01 runbooku](../driver-location-evidence/README.md#reprodukčný-runbook) a [I19 runbooku](../full-ride-evidence/README.md#reprodukcia). Názvy vlastných runnerov pri tomto gate majú prefix `taxido-ad02-`; porty/opt-in zostávajú pôvodné. Mock/browser testy nedokazujú automatický worker. Neprestavovať `web/dist` počas browser sady.

## Rollout, limity a cleanup

Default `taxido.dispatch.automatic.enabled=false`; I16/I17/I18, customer, booking expiry/reconciliation a Pricing majú nezávislé pôvodné konfigurácie. Zapnutie vyžaduje restricted serverový Matrix key a schválené Google kvóty/traffic politiku. Bez kľúča enabled GOOGLE zlyhá pri štarte; disabled/unavailable/no-route/stale/quota/no-driver sa rozlišujú interne. Zatiaľ neexistuje scheduler, takže zapnutie samo nespustí background vyhľadávanie. Odstavovanie vypne vytváranie, explicitný DRIVER accept/ride lifecycle zostáva pôvodný.

Process budgety sa nepovažujú za distribuované Google Cloud kvóty. Registry count/round je bounded a fail closed; restart/viac inštancií potrebuje AD03 persistentnú koordináciu a projektové quota caps. Žiadny GPS alebo ETA cache, fallback, nové PII DTO či Prometheus label s ID.

Zastaviť iba presne vlastné `taxido-ad02-*` fixture runners a overiť odstránenie ich PostgreSQL/Mailpit kontajnerov podľa ignored ready manifestov. Bez global prune/down alebo zásahov do cudzích services. Po browseroch odstrániť iba stale ignored ready manifest vlastného ukončeného runnera; historické evidence generované browser sadami obnoviť z preukázaného čistého východiska, nie cudzí zdrojový kód. Flyway V1–V24 a historické záznamy sa neprepisujú.

## Diagnostické behy

Prvé test-compile odhalilo starý priamy konštruktor DispatchService v disabled-policy teste; doplnené nové dependencies bez zmeny assertion. Jackson 3 používa tokenStreamFactory, nie getFactory; názov overený v nainštalovanej knižnici. Prvé concurrency behy mali 1 ERROR v testovej koordinácii retention locku; fixture nahradená skutočným cleanup writerom pred commitom. Nasledujúci focused gate prešiel 101/101. Ďalší rozšírený fixture opakovane loginoval a narazil na existujúci Identity rate limit (86 PASS / 21 FAIL / 0 ERROR / 0 SKIP); opravený na reálny refresh pri potrebnom posune času. Dotknutý prvý full verify bol prerušený, nepovažuje sa za PASS. Pred záverečným gate vlastný review presunul shared Google limiter do Pricing application boundary a geo SQL do Dispatch repository podľa pôvodných architektonických pravidiel; predchádzajúci rozbehnutý verify sa nepovažuje za finálny gate. Po tejto oprave focused s ModuleBoundaryTest prešiel 130/130 a celý finálny verify 1862/1862. Prvý web unit beh pod nesprávnym Node 22 mal 23 environment ERROR a nespustil testy; Node 24 následne prešiel 553/553. Finálne presné výsledky sú v gate-results.json; otvorené implementačné blokery AD02: žiadne.
