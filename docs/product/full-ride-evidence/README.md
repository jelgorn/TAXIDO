# I19 — Evidencia a reprodukcia

<a id="offline-ride-83a"></a>
## #83-A — Offline evidencia CARD jazdy

Základ je `1226c28305834394af92bcd4d0cdef3845709d0c` (integrovaný #139), Git tree základu `5bb54292a99f04e520cc58b11ce30e70bd5882e2`.
PR #139 mal head `8e89ab7f72f80a739743c79f6a8e55c7f9a38487`, base `777a0abde43874416bb7e4e2107bd3a2505ea517` a Customer CI checkout
`b5d7ca646974e196ea8fe38ee2634c4842cc4680` s rovnakým stromom ako squash. [CI beh #139](https://github.com/jelgorn/TAXIDO/actions/runs/49159235374).
Lokálny Maven beh použil štyri rozpracované backend test súbory na uvedenom základe. Koreňový strom tejto projekcie je
`cfc871e225f0347ad49a231f34357bfb53c8772c` a záznam `backend/` v ňom je `2ad8500a6ba5999b64635c95246e0c17866002b5`.
Lokálny checkpoint `9e8cf924d9d6e3b101829069afb4592a34dcfc9f` ostáva vo vetve `codex/google-demo-live-02`.

### Východisková matica

| Zdroj | Presný dôkaz na vstupe | Medzera a zvolená zmena |
| --- | --- | --- |
| #133 | `GoogleRoutingDemoIntegrationTest.sharedPresetRoutesConfirmedStopsThroughV63AndScheduledMatrixDispatch` a `matrixPostsEachObserveTheirCommittedReservation`; `GoogleRoutingDemoConfigurationTest` | Spoločný startup, skutočné Google HTTP adaptéry, V2, provider provenance, limit a retries. Prvý scenár používal mock GoPay a jednu ponuku. Pribudol spoločný HTTP CAPTURE a decline/reassignment. |
| Dispatch | `AutomaticDispatchAd02IntegrationTest.roadEtaSelectsFartherDriverCreatesSystemOfferThenRealDriverAccepts`; `AutomaticOrchestrationIntegrationTest.sequentialDeclineThenAcceptStopsWorkflowAndPreservesPairs` a `realWorkerAdvancesAfterTimeoutAndDecline` | Samostatné shortlist, eligibility, capacity a decline regresie. Nový test overuje obe ponuky naplánované pre rovnaký CARD booking a odčíta Matrix 2 + 1 element. |
| Platby a realtime | `BackendDemoIntegrationTest.cleanDatabaseRegistrationToCompleteCapacityReuseAndSuspendedDriverAbort`, `GoPayLifecycleIntegrationTest`, `RealtimeDeliveryIntegrationTest` | Kontrolované lifecycle replaye, HTTP recovery a izolované SSE/grant regresie. Nový test v jednej jazde spojí worker, povolenie polohy, SSE finančnú invalidáciu a zákaz duplicitného účinku. |
| Existujúce klientské fixture | `FullAppE2eFixture`, `FullAppE2eFixtureProvenanceTest`, `AndroidDriverDeviceFixture`, `web/tests/full-app-live/full-app.spec.ts`; historické `CustomerFullRideBrowserFixture` a odlišný paired Android `AndroidCrossAppFixture` | Provenance overuje identitu a Flyway históriu. Starší Web + Driver gate je viazaný na Local OSRM a mock `CONTROLLED_AUTHORIZED_ONLY_CAPTURE_QUEUED_NOT_EXECUTED`. Historický Customer browser fixture číta výsledok starého systému. Paired Android fixture zapína syntetický FCM adaptér. Spoločný CAPTURE klientov má otvorenú bránu. |
| Draft #125 | `GoogleMatrixDemoIntegrationTest.scheduledMatrixOfferCompletesTheCardRideAndCapturesExactlyOnce` a `expiredMatrixOfferCannotSendAgainAndFurtherSpendIsRejected` | #133 priniesol spoločný startup, HTTP/1.1, rezervácie a retry Matrix, V2/TTL a Web/Customer Routes atribúciu. #83-A doplnil skutočný GoPay HTTP CAPTURE a earnings. Expiráciu, trvalosť páru a obmedzenie spendu pokrývajú `AutomaticDispatchAd02IntegrationTest.terminalSystemPairCannotBecomeANewOffer` a samostatný budget test #133. Matrix-only startup a minimum dvoch elementov z #125 patria k starému presetu. |

### Spustenie a výsledok backendového scenára

Z adresára `backend` spusti `.\mvnw.cmd --batch-mode --no-transfer-progress -Dtest=OfflineRideLifecycleIntegrationTest test` s Java 21 a Docker Linux.
Test používa rovnaký test-only fixture stack ako predvolený Maven verify. Zdroj konfigurácie je [integračný kontrakt](../full-ride-integration.md#offline-ride-83a).

| Krok | Výsledok cieleného behu |
| --- | --- |
| Startup a vstupy | **PASS** · Flyway aplikoval presne V1–V64. Account a sessions vznikli cez HTTP. Vlastnený V2 quote pre Economy použil potvrdené MAP pickup, MANUAL via a GPS dropoff. Cena `2,46 EUR`. |
| Admit a booking | **PASS** · Reálny GoPay adaptér odoslal CREATE, STATUS overil AUTHORIZED a worker vytvoril CARD booking toho istého intentu. |
| Dispatch a kapacita | **PASS** · Dvaja oprávnení vodiči v prvom PostGIS shortliste. Skutočná SSE ponuka pre prvého a jeho REST DECLINE. Po druhej Matrix požiadavke druhá SYSTEM ponuka a ACCEPT pred koncom nezmeneného 15 s TTL. Jedna aktívna kapacitná rezervácia. |
| ARRIVE, START, tracking, COMPLETE | **PASS** · ARRIVED → IN_PROGRESS, grant prepare/confirm/revoke a nový grant. GPS PUT korelovaný s rezerváciou, Customer owner GET zobrazil bod. COMPLETE replikoval pôvodný receipt, uvoľnil jedinú rezerváciu a odstránil tracking bod. |
| Settlement | **PASS** · Pred vrátením CAPTURE odpovede bol výsledok stále AUTHORIZED. Následný STATUS preukázal PAID, Customer a Driver dostali SSE `payment.changed` pre ten istý booking a REST vrátil CAPTURED. Presne jeden CAPTURE `payment_event` s operation ID, korelovaný s overeným pozorovaním, payment recordom, intentom, provider payment ID a immutable V2 cenou. |
| Receipt a zárobok | **PASS** · COMPLETED a CAPTURED v Customer detaile, receipt a história. Driver history a sandbox earning `CONFIRMED`, verzia 2, `2,46 EUR` gross, `0,12 EUR` provízia a `2,34 EUR` earning. Jediný sandbox záznam viazaný na platbu, vodiča a rezerváciu. Nula záznamov v produkčnom earning ledgeri. Čítania nepridali routing request. |
| HTTP počty a rezervácie | **PASS** · Google Routes `1` HTTP request a `1` rezervovaný pokus. Google Matrix `2` HTTP POST a `3` rezervované elementy. Limity aj rezervácie sa merali denne a mesačne. GoPay CREATE/CAPTURE/STATUS `1/1/3`, VOID/REFUND `0/0`. |

Routes meria počet prijatí v HTTP handleri `GoogleRoutesMock` po čítaniach receipt/history. Matrix meria dve prijaté request lines
`POST HTTP/1.1` v `MatrixHttpStub` a počet zdrojov `2 + 1` v telách požiadaviek pre jeden cieľ. Denné a mesačné DB počítadlá
potvrdzujú tri Matrix elementy a jednu Routes jednotku. GoPay fixture počíta CREATE na `POST /api/payments/payment`, CAPTURE na
finančnej podceste `/capture` a STATUS na GET platby. Počet dvoch finančných mutácií vylučuje VOID a REFUND. OAuth token exchange má vlastné počítadlo.
Produkčný `GoPayPaymentGateway` v tomto teste serializuje požiadavky a validuje odpovede. Test-only transport mení cieľ na
`127.0.0.1`. Legacy mock gateway vracia riadený výsledok na hranici adaptéra bez provider HTTP.

### Recovery a klientske dôkazy

Skratka „spoločný backend“ v matici označuje `OfflineRideLifecycleIntegrationTest.confirmedQuoteThroughDeclineReassignmentTrackingAndVerifiedCapture`.

| Scenár | Presný test a komponent | Pozorovaný výsledok a mutácie | Rozsah a otvorená podmienka |
| --- | --- | --- | --- |
| A · Stratená booking odpoveď | `BookingPaymentRecoveryHttpTest.lostCreateResponseRecoversBookingWithReadsAndNeverPostsAgain` · Customer JVM a riadené HTTP. Spoločný backend · intent/worker. | **PASS** · JVM 1 POST intentu, recovery iba GET. Backend 2 POST-y intentu s rovnakým kľúčom a 1 provider CREATE. | Strata odpovede je samostatná regresia, spoločná jazda pokrýva explicitný replay. |
| B · Stratený ACCEPT | `DriverCommandsTest.lostAcceptIsConfirmedOnlyByOriginalAcceptedOfferAndMatchingActive` · Driver JVM. `LiveDriverDeviceTest.fullAppBrowserBookingAcceptsWithResponseLoss` a `fullAppRestoredProcessCompletesBrowserRide` · legacy Driver APK + Web/Spring. | **PASS** · po 1 ACCEPT POST-e, potvrdenie pôvodnej ponuky a priradenia. | Samostatné regresie. Legacy jazda končí finančne v AUTHORIZED. |
| C · Duplicitný COMPLETE | Spoločný backend · Driver REST, rezervácia, worker a provider HTTP. | **PASS** · 2 COMPLETE POST-y vrátia rovnaký receipt, 1 CAPTURE POST a 1 finančný účinok. | Jedna spoločná backendová jazda. APK replay na nej neprebehol. |
| D · Stratený COMPLETE | `ActiveRideCommandsTest.completeLossWith404OrNewBookingNeverConfirmsCompletion` a `processDeathReadRestoreThenOriginalCompleteAReplayPreservesB` · Driver JVM. | **PASS** · 1 COMPLETE POST na prípad straty. Obnova po reštarte 0 POST-ov pred explicitným 1 POST-om pre pôvodnú jazdu. | Samostatné regresie klientskych príkazov s riadenými odpoveďami. |
| E · Duplicitný callback | `GoPayLifecycleIntegrationTest.duplicateAndForgedCallbacksOnlyScheduleVerifiedStatusReads` · Spring callback, worker, mock gateway a DB. | **PASS** · 3 callback GET-y, 0 callback POST-ov, jeden zápis notifikácie a 1 CREATE volanie mocku. | Samostatná regresia. Callback iba plánuje overený status. |
| F · STATUS/reconcile replay | `GoPayLifecycleIntegrationTest.delayedCaptureFailureAndStatusReplaysKeepOneSettlement` · worker, DB, GoPay HTTP. | **PASS** · 2 finančné POST-y (CREATE + CAPTURE), 5 ďalších STATUS GET pri opakovanom čítaní a stále jedna revízia settlementu a jedno earning. | Samostatná regresia so stratenou CAPTURE odpoveďou. |
| G · Oneskorený CAPTURE | Spoločný backend · HTTP brána CAPTURE. `GoPayLifecycleIntegrationTest.acceptedCaptureDoesNotSettleUntilStatusConfirmsPaidAndNeverRepeatsPost` · worker, mock gateway a receipt. | **PASS** · 1 CAPTURE POST v spoločnom behu, 1 CAPTURE volanie mocku v regresii. AUTHORIZED zostáva pred overením, následne CAPTURED a CONFIRMED. | Spoločná jazda zdrží odpoveď CAPTURE. Oneskorený PAID testuje samostatná regresia. |
| H · Restart pri CAPTURE | `GoPayLifecycleIntegrationTest.lostFinancialResponseRecoversAfterRestartUsingStatusWithoutRepeatingTheMutation` (CAPTURE) a `shutdownDuringScheduledCaptureRecoversFromTheDurableLease` · worker, DB a transport. | **PASS** · 1 HTTP CAPTURE pri strate odpovede, 1 volanie gateway pri shutdown. Po reštarte 0 CAPTURE opakovaní a 1 finančný účinok. | Samostatné regresie lokálneho reštartu, hosted restart/drain otvorený. |
| I · Cancel pred assignment a VOID | `GoPayLifecycleIntegrationTest.approvedCancellationDurablyVoidsOnceWithoutCapture` · REST, worker, mock gateway a DB. | **PASS** · 3 cancel POST-y (cudzí, owner, replay), jeden CANCEL audit, 1 VOID a 0 CAPTURE volaní mocku. | Samostatná regresia. Živý providerový VOID má vlastnú bránu. |
| J · Decline/reassignment | Spoločný backend · SYSTEM worker, Matrix, SSE a Driver REST. | **PASS** · 1 DECLINE + 1 ACCEPT POST, 2 Matrix POST-y, jedna rezervácia pre druhý pár. | Jedna spoločná backendová jazda. Bez koordinácie oboch vodičov cez UI. |
| K · SSE stall a bounded REST | `DriverRealtimeCoordinatorTest.silentOpenAndIdleStreamRecoverAnUnexpiredOfferAndResumeTheAppliedCursor` · Driver JVM SSE a REST. | **PASS** · REST obnoví platnú ponuku a ďalší stream nadviaže na použitý kurzor. Bez mutačného POST-u. | Samostatná regresia, bez spoločného UI behu. |
| L · Same-identity refresh | `DriverShiftTest.credentialRefreshKeepsProviderWithinLeaseButBlocksUploadsUntilFreshReads` · Driver JVM, session/shift/location. | **PASS** · rovnaký location provider v rámci lease, upload čaká na aktuálne autoritatívne čítania. Test riadi zmenu credentials, počet auth POST-ov nemeria. | Samostatná regresia koordinátora, bez fyzického zariadenia. |
| M · Revoke a terminálny tracking | Spoločný backend · bearer/grant, GPS, rezervácia. `RealtimeDeliveryIntegrationTest.protectedTrackingFencesStopRetryRollbackAndRegrantAcrossBackendNodes` · REST, DB, fencing. | **PASS** · spoločný scenár 2 prepare, 3 confirm vrátane zamietnutého a 1 revoke POST, 1 GPS PUT. COMPLETE odstráni bod a ďalší confirm dostane 409. | Spoločná backendová jazda plus samostatný viacuzlový regresný test. |
| N · Driver completion po CAPTURE | `DriverHistoryTest.completionRefreshesConfirmedCaptureAndEarningWithBoundedReads` · Driver JVM. Spoločný backend · SSE, Driver história/earning. | **PASS** · obnovené CAPTURED a CONFIRMED, JVM obnovenie číta bez finančného POST-u. | Driver APK na spoločnej jazde **NOT_RUN**. |
| O · Customer a Web receipt po invalidácii | Spoločný backend · SSE/REST. `CustomerRealtimeTest.cancelReleasesTheTrackingBindingAndAccountInvalidationStillRefreshesPayment` · JVM. `booking-create.spec.ts` · `PAYMENT UI FIXTURE CAPTURED is truthful` v Chrome. | **PASS** v uvedených vrstvách. Backend aktualizuje receipt po udalosti. Customer JVM má 1 cancel POST a následnú invalidáciu/GET s VOIDED. Chrome overí CAPTURED na riadenej odpovedi. | Prechod AUTHORIZED → CAPTURED v oboch reálnych UI na jednej jazde **NOT_RUN**. |

<a id="klientske-pokrytie"></a>
### Klientske pokrytie

| Klient | Vykonaný dôkaz | Spoločný CAPTURE v UI |
| --- | --- | --- |
| Customer Android | 301 JVM, RT-04 API 37 tracking 1/1 a account-only 2/2 v samostatnej fixture. | **BLOCKED** · párový harness používa vlastnú GoPay a FCM fixture. RT-04 má inú jazdu a scenár. |
| Driver Android | 537 JVM vrátane obnovy CAPTURED/CONFIRMED. Legacy API 37 2/2 overuje lost ACCEPT a pokračovanie po zániku procesu. | **BLOCKED** · legacy worker nechá CAPTURE v READY a runner pre tento profil vyžaduje vypnuté SSE a tracking grant. |
| Web | 311 Node, 274 Chrome kontraktov, legacy Chrome 1/1 a samostatný RT-04 Web HTTPS/SSE 1/1. | **BLOCKED** · legacy browser kontroluje AUTHORIZED a lokálny RT-04 pokrýva tracking/recovery. |

### Review draftu #125

#133 integroval spoločný preset, startup ochrany, HTTP/1.1, rezerváciu pred odoslaním a samostatný retry/budget, ako aj Web/Customer
atribúciu vrátane assetu, prehliadačových kontraktov a CI kontroly. #83-A pridáva skutočný GoPay HTTP settlement, koreláciu
a earning. Pôvodný Matrix-only preset, minimum dvoch kandidátov a nulový spend pri jedinom kandidátovi sú pravidlá starého presetu.
Nový workflow po DECLINE zámerne pripúšťa jeden oprávnený zdroj. Expiráciu a trvalosť páru overuje `terminalSystemPairCannotBecomeANewOffer`,
zamietnutie expirovaného ACCEPT overuje `DispatchAcceptanceIntegrationTest.rejectsTerminalOrEffectivelyExpiredState`. Stop ďalšej spotreby bez HTTP POST-u overuje
`GoogleRoutingDemoIntegrationTest.sharedPresetRoutesConfirmedStopsThroughV63AndScheduledMatrixDispatch`.
Pôvodný spoločný test expiry + druhého zamietnutého spendu zostáva pokrytý samostatnými regresiami. Matrix-only V62 runbook ustupuje
spoločnému Routes/Matrix presetu a existujúcim GoPay postupom. Review nenašlo požadovanú runtime ochranu ani konfiguráciu na prenos do #83-A.
Po integrácii #83-A je odporúčanie uzavrieť [draft #125](https://github.com/jelgorn/TAXIDO/pull/125) ako nahradený.

Legacy Web + Driver gate spároval zabalené a nainštalované APK SHA-256 `ec4ae51d0f3470c6df579b032ea32a13030e736ce4dea34bbb470b02e8b268cc`
a test APK `e758c6eb3d238def74be0679f637d616f56f281efad7a4a840fd7e1b7d817d1c`. Chrome mal nula externých requestov.
Samostatný RT-04 použil Customer debug APK `0a97f977ac584f0806212578c11098a8782a55eb7f465d83b2cc629e5b4851f4`
a test APK `9b24359fe21e9e83f9cb1394c27a0321136271d497b3109875e1e4e1699136e5`. Customer Android na API 37 pozoroval najviac jednu aktívnu SSE subscription.
Web v protected režime zaznamenal nula pravidelných readov pri zdravej SSE a obnovil stav pri riadenom výpadku. RT-04 jazdy používali vlastné fixture databázy.
Výsledky `full-app-browser-evidence.json`, `full-app-server-results.json`, runner `results.json` a Surefire XML sú lokálne artefakty mimo Git.
Sanitizovaný lokálny výpis `backend/target/83a-verification.json` obsahuje názvy a stavy jednotlivých testov z Maven, Android JVM, Web unit a Chrome kontraktov. Zábery, trace a video boli vypnuté.
Aktuálne počty behov a otvorené podmienky sú v [STATUS](../../STATUS.md#offline-ride-83a). Historické výsledky I19 nižšie majú vlastnú provenienciu.

## Historická evidencia I19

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
