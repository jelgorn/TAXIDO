# I26-INT01 — live HTTP integrácia a kontinuita session

Nadväzujúci [DRV-I26-02](drv-i26-02-active-ride-activation.md) dopĺňa debug/UAT opt-in,
vedomý Activity START a spoločný Android/Next.js gate. Release zostáva OFF; výsledky nižšie
opisujú pôvodný I26-INT01 checkpoint.

31. 10. 2026, baseline `dev` / `cc6f385c3ee5bddec06b490c28b9630185041e0f`.
Produkčný tracking ostáva **default OFF**. Žiadna zmena Android/Customer UI, navigácie,
Booking lifecycle, backend authorization alebo API. DRV-QA-01 zostáva samostatný a necommitnutý.
Screenshoty ani galérie nevznikajú. Toto je lokálny integračný gate, nie staging/produkčný pilot.

## Audit a potvrdená chyba

Prečítané [backend API](i26-backend-contract.md), [architektúra](i26-live-tracking-architecture.md),
[driver core](i26-driver-tracking-core.md), DriverShift, RideTracking, DriverLocation,
DriverRepository, AuthRepository, I22/MN01 device fixtures, FullRideTestEnvironment,
RideLocationIntegrationTest, SqlCounter, RefreshSessionService a V27 repository/read authorization.

DRV01A pri REFRESHING alebo zmene credential revision definitívne rušil ride aj existujúcu FGS.
Rýchly refresh navyše môže preskočiť pozorovateľný REFRESHING v conflated StateFlow. Refresh vyvolaný
PUT beží v coroutine uploadu: jej zrušenie mohlo prerušiť rotáciu jednorazového refresh credentialu.

Server pri refreshi revokuje pôvodný access session a vytvorí nový session ID. Uložený bod má
konkrétne `source_session_id`; po revokácii/expiry starej session owner GET správne vráti 204.
Identický PUT neprepíše source session ani nepredĺži expiry. Pokračovanie preto potrebuje **novú
vzorku a nový autorizovaný PUT**, nie obnovenie starej lokálnej receipt. Backend sa nemení.

## Úzka oprava

- DriverShift zachová už povolenú a spustenú FGS, ale počas refreshu pozastaví spoločnú GPS/upload
  pipeline a odstráni receipt. Pozastavenie nie je nové consent rozhodnutie.
- Po AUTHENTICATED overí stabilný account/epoch/identity/revision, approved pôvodný driver a
  pôvodný serverový Active Ride. Ide o dva bounded safe reads, nie nový polling loop.
- Iba pri rovnakom kontexte a stále existujúcej FGS pokračuje nová generation pipeline, s novou
  GPS vzorkou. Main-thread handoff zachová aplikačný mutex, jediný source owner a jeden upload flight.
- Refresh dokončí atomickú klientsku rotáciu v NonCancellable auth kritickej sekcii aj po zrušení
  caller uploadu. Logout/account epoch stále invaliduje transport aj commit. Existujúce HTTP timeouty
  ostávajú; zrušený caller po refreshi nesmie replayovať ani safe GET.
- Kontrola revision v error/callback ceste pokrýva aj rýchly refresh bez doručeného REFRESHING.
  Stará 200 odpoveď sa nemôže publikovať do novej generation.
- STOP, permission/provider loss, neúspešný refresh, iný účet/rola/epoch/driver/booking, terminal
  stav alebo neúspešné overenie znamenajú fail-closed STOP. Nevzniká nový FGS štart z backgroundu,
  bootu, FCM alebo process restore. Dispatch MD02 refresh pravidlá zostávajú pôvodné.

Pri normálnom STOP/process death môže posledný prijatý bod zostať dostupný do pôvodnej expiry,
default najviac 45 s. COMPLETE/ABORT uzavrie nový read okamžite nezávisle od expiry. Logout
revokuje zdrojovú session a už uložený bod prestane byť publikovateľný bez zmeny bookingu.

## Reálny Android → Spring → CUSTOMER tok

Test-only `AndroidRideTrackingFixture` rozširuje I22 infraštruktúru: Spring Boot, PostgreSQL 17.11,
Flyway V1–V27 a runtime `taxido_app`. CUSTOMER registrácia/profil/quote/booking, DRIVER provisioning,
approval/vozidlo/fleet, offer/ACCEPT a ARRIVE/START/COMPLETE/ABORT používajú produkčné REST endpointy.
Nie sú SQL INSERTy business stavu. Prvý ADMIN používa existujúci izolovaný D1 bootstrap.

`LiveRideTrackingDeviceTest` na API 37 používa skutočný MobileHttpApi/AuthRepository/DriverRepository
a existujúci DriverLocationService. Iba GPS flow, in-memory test store a explicitná consent akcia
sú constructor-injected v test APK. Produkčná APK nedostala test auth bypass ani aktivačný prepínač.

PASS: CUSTOMER vytvoril booking, Android DRIVER prijal ponuku, server potvrdil rezerváciu, test
vedome aktivoval FGS, Android poslal PUT, PostgreSQL uložil bod a autentifikovaný CUSTOMER owner
GET vrátil rovnaké súradnice s čerstvou expiry. Kontrola overila aj skutočné source session binding.

PASS: serverová test-only expiry aktuálneho access session vyvolala Android PUT 401. Počas
zadržanej skutočnej refresh odpovede bola pipeline bez listenera/receipt a owner GET vracal 204.
Po uvoľnení refreshu sa overil driver a booking, pôvodná FGS zostala povýšená bez nového štartu
(rovnaký notification postTime), starý sample sa zahodil a nový PUT publikoval nový source session.
SQL zásah urýchľuje iba expiry disposable session; nevytvára business stav ani neobchádza oprávnenia.

PASS: cudzí CUSTOMER GET 404, cudzí DRIVER PUT 404, ARRIVE/START zachovali tú istú jazdu,
COMPLETE/ABORT GET 409, nový Booking B pred novým sample GET 204, logout/source revocation
GET 204 a starý bearer 401. Pri novom účte nevznikol GPS štart ani replay.

PASS: identický PUT zachoval xmin/ctid, out-of-order PUT dostal 409, príliš skorý PUT 429.
Gateway zahodil odpoveď až po skutočnom committed PUT; CUSTOMER bod videl, Android netvrdil receipt,
neopakoval PUT a po backoffe/revalidácii poslal až ďalšiu novú vzorku. Business POST počty sa rovnali
presne piatim explicitným akciám (2× ACCEPT, ARRIVE, START, COMPLETE).

## Merania a rozpočet

SQL counter je iba v test classpath. Počíta JDBC execute pred security vrátane autentifikácie;
nepočíta connection setup/BEGIN/COMMIT ani background worker SQL. Ukladá iba templated endpoint,
HTTP status, počet requestov a SQL count, bez bindov/GPS/PII. AuthRepository counter zahŕňa zdieľané
feature/auth volania počas meranej aktivity, nie kontrolný server, CUSTOMER klienta či provider SDK.

Reálny Android scenár: **10 GPS vzoriek, 6 odoslaných PUT, 5 serverom prijatých bodov, 4 klientské
receipts, 1 PUT 401, 1 stratená odpoveď, 1 network failure/backoff, 1 refresh, 24 AuthRepository HTTP
volaní v meranom tracking intervale, 3 source aktivácie/deaktivácie, max 1 listener/flight**.
Tieto počty obsahujú obe vedomé aktivácie A/B; tri activations sú A, resume po refreshi a B.

| Reálne meraná operácia | SQL / request |
|---|---:|
| Nový PUT 200 | 22 |
| Identický PUT 200 | 20 |
| Out-of-order/rate-limited PUT | 20 |
| Expired bearer PUT 401 | 1 |
| Foreign DRIVER PUT 404 | 7 |
| Čerstvý owner GET 200 | 13 |
| Foreign CUSTOMER GET 404 | 5 |
| Terminal owner GET 409 | 5 |
| Refresh POST 200 | 9 |
| Úspešný `/me` | 2 |
| Overenie driver profilu | 4 |
| Active Ride GET | 11 |

Normálny refresh pridá refresh POST + nový `/me` + profile GET + Active Ride GET = **4 HTTP / 26 SQL**,
plus pôvodný odmietnutý request (v tomto behu PUT 401: 1 HTTP / 1 SQL). Zdravý tracking nepridal
žiadny pravidelný `/me` ani Active Ride polling. Sieťová recovery pridá jeden Active Ride GET a čaká
na ďalší sample. Meraný celý kontrolný scenár po reset-budget mal 69 Spring HTTP / 853 SQL vrátane
authorization probes, CSRF, explicitných business akcií a vytvorenia B; nie je to tracking-only budget.

Bounded záťaž: **20 súbežných prijatých jázd, 20 PUT + 20 GET, 700 SQL (440 + 260), 222 ms**
pre celý lokálny meraný HTTP burst. Všetkých 40 odpovedí bolo 200. Hikari pool 2, lokálny Windows
JDK 21/Docker Desktop/PostgreSQL 17.11; nejde o produkčné p95/p99 alebo dlhý soak test. Provisioning
prebieha sériovo cez HTTP; iba izolované identity rate-limit počítadlá sa resetujú medzi provisioning
fázami, aby nešlo o test registration/login quota. Booking/dispatch authorization sa neoslabuje.

30-min model pri defaults, bez retry a bez otvoreného customer renderera: moving 15 s ≈120 PUT,
stationary 30 s ≈60 PUT, pol na pol ≈90 PUT + 3 úvodné GET. Jedna bežná rotácia pridá 4 HTTP
a prípadný pôvodný 401; CUSTOMER sledovanie po 15 s by pridalo ≈120 GET, renderer tu nevzniká.
Pri meraných query rozpočtoch je mixed model bez refreshu približne 1980 SQL za 90 PUT, plus
preflight/zdieľané reads; s customer 15 s poll približne 3540 SQL plus tieto režijné requesty.
Existujúci deterministický JVM 30-min scenár naďalej meria 360 callbackov / 90 PUT / 270 skips,
0 failures, približne 3 requests/min a jeden listener/flight. Model nie je 30-min live soak.

**0 Google Maps/Routes/Matrix/Navigation calls na tracking path.** Quote provisioning používa iba
lokálny routing stub mimo GPS merania; Navigation SDK sa nemení ani neinicializuje harnessom.
Bez Redis/Kafka/WebSocket alebo novej infraštruktúry.

## Testy, zmenené súbory a reprodukcia

- Kompletné driver JVM: 195 PASS vrátane 4 nových continuity testov s viacerými identity/lifecycle
  hranicami, rýchleho refreshu, late 200, STOP/permission počas rotácie a default-off.
- Spring/PostgreSQL focused: 72 PASS, 0 fail/error/skip; RideLocationIntegrationTest,
  RideLocationPolicyTest, ModuleBoundaryTest a RideTrackingLiveIntegrationTest.
- Live API 37 Android integrácia: PASS, jeden plný reálny scenár (46.649 s).
- Live FGS SIGKILL + nový proces: PASS; žiadna consent ticket/FGS notification, žiadny nový PUT.
  CUSTOMER GET ešte v pôvodnej expiry správne vrátil 200; explicitný následný ABORT vrátil 409.
  Prípravný live instrumentation bol zámerne ukončený SIGKILL; nový recovery test prešiel.
- Screenshot-free API 37 regresie: **17 PASS / 0 fail** (3 konkrétne RideTrackingDeviceTest metódy,
  DriverUiDeviceTest, NavigationUiDeviceTest, ShiftUiDeviceTest, NotificationUiDeviceTest,
  LoginUiDeviceTest, SecureStorageDeviceTest). Legacy capture triedy ani čistý MN01 UI runner sa
  nespúšťali; výsledok nezávisí od necommitnutých screenshot-opt-in helperov.
- Debug/release/androidTest builds a lint: PASS, lint 0 errors / 3 pôvodné version/icon warnings.
  Kontrola DEX: TrackingHarness a LiveRideTrackingDeviceTest nie sú v debug/release aplikačnej APK.

Prvý opakovaný host-kill pokus odhalil iba fixture chybu: nastavenie expiry na `now - 1 s` mohlo
porušiť existujúci CHECK čerstvo vytvorenej session. Fixture teraz nastavuje čas tesne pred aktuálny
DB čas, pričom zachová platnú chronológiu. Následný live process-death gate prešiel. Produkčné
identity pravidlá ani constrainty sa nemenili. Neskrátený normálny live tok zostáva samostatný PASS.

Produkčné zmeny: iba AuthRepository, DriverShift, DriverLocation a RideTracking Kotlin.
Testy: rozšírený TrackingHarness, RideTrackingSessionTest, aktualizované existujúce tracking testy,
LiveRideTrackingDeviceTest, AndroidRideTrackingFixture, RideTrackingLiveIntegrationTest a SqlCounter.
Existujúca I22 fixture má iba package-visible dve metódy pre testové rozšírenie. Nový host runner je
`mobile/driver-android/scripts/Run-RideTrackingIntegrationGate.ps1`. UI/Customer/backend main sa nemenia.

Použite existujúci JDK 21 / Android SDK 37 / ASCII Gradle cache a NIO workaround podľa driver core.
Backend z `backend/`:

```powershell
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Android'
$env:TAXIDO_D1_TECH='yes'
.\mvnw.cmd -B -ntp '-Dtest=RideTrackingLiveIntegrationTest,RideLocationIntegrationTest,RideLocationPolicyTest,ModuleBoundaryTest' test
.\mvnw.cmd -B -ntp test-compile dependency:build-classpath '-Dmdep.outputFile=target/i26-int01-classpath.txt'
```

Spustite test-classpath main `eu.taxido.backend.AndroidRideTrackingFixture` s
`TAXIDO_I26_INT01=yes`, pracovným adresárom `backend/` a uvedeným runtime/test classpath.
Na tomto Windows profile používajte ASCII alias `.m2`/checkoutu v Java classpath. Main vytvorí
privátny ignored `.cache/i26-int01/device-fixture.json`; credentials nevkladajte do runner argumentov
ani logov. Fixture používa len loopback porty 18130/18131 a authenticated test control.

Z koreňa repo, po Android buildoch a štarte API 37 emulátora:

```powershell
.\mobile\driver-android\scripts\Run-RideTrackingIntegrationGate.ps1 -FixtureFile .\.cache\i26-int01\device-fixture.json -SkipBuild
.\mobile\driver-android\scripts\Run-RideTrackingIntegrationGate.ps1 -FixtureFile .\.cache\i26-int01\device-fixture.json -SkipBuild -ProcessDeath
```

Runner prenesie fixture cez stdin do test-private storage a po behu ju odstráni. ProcessDeath
variant úmyselne zabije aktívnu live FGS a vyžaduje následné no-restart/no-replay assertions;
prerušenie prípravného instrumentation behu nie je úspešne dokončený test. Behy sú sériové.
Ignored výsledky: `.cache/i26-int01/`, `backend/target/i26-int01-load.json`, Surefire a Android build
reports; nejde o screenshot manifesty. Zachované DRV-QA-01 capture guardy sa necommitujú spolu.

## Otvorené fyzické/externé gates

Fyzická batéria **NOT RUN / BATTERY_NOT_MEASURED**. Reálne GNSS/OEM/Doze/tunnel, signed release,
produkčný HTTPS/proxy/privacy logging, Play/privacy schválenie a consent/UI handoff z Figmy zostávajú
otvorené. Emulátor, syntetický GPS flow ani počet PUT nepotvrdzujú nízku spotrebu batérie.
Produkčná aktivácia zostáva vypnutá, customer tracking renderer sa nezačal a ďalšia etapa sa nespúšťa.
