# MD01 — evidencia a reprodukcia

Východiskový čistý `dev` sa bezpečne fast-forwardol na `c3fd7ece21c2ac317f0e74dbc85696b3e27fa9eb`.
Žiadna nová branch, worktree, PR, GitHub Actions ani platený/live provider neboli súčasťou gate.
Historické V1–V25, I20–I22 a AD01–AD03 evidence sa neprepisujú. Aktuálny výsledok je v
[gate-results.json](gate-results.json); raw test logs a privátne manifests zostávajú ignorované.

Kontrakty: [delivery/outbox](../mobile-push-delivery.md), [registrácia/V26](../mobile-device-registration.md),
[operácie, rollout a live opt-in](../mobile-push-operations.md).

## Finálne dostupné výsledky — 2026-10-27

| Gate | Výsledok |
| --- | --- |
| Úplný backend `verify` | PASS — 1 909 testov, 0 failures/errors/skips |
| Doplnkové finálne backend authorization assertions | PASS — 9 testov, 0 failures/errors/skips |
| Android debug/release/test APK | PASS |
| Android JVM | PASS — 101 testov, 0 failures/errors/skips |
| Android lint | PASS — 0 errors, 2 existujúce warnings |
| Wrapper JAR/distribution integrity | PASS — aj skutočný cached distribution ZIP |
| MD01 fresh Full device gate | PASS — main 1, dark/200 % UI 1, host process death a recovery 1, privacy logs |
| I21 fresh Full device gate | PASS — 14 testov, host process death, privacy logs |
| I22 fresh Full device gate | PASS — 7 testov, permission revoke/process death, recovery 1, privacy logs |
| Web typecheck/lint/build | PASS — Node 24.22.1 |
| Web unit/browser | PASS — 560 / 314 testov, 0 failures/errors/skips |
| Release APK / backend JAR fixture exclusion | PASS — žiadne test-only fixtures |
| Credential signature scan / historické migrácie a evidence | PASS — 0 signatures, pôvodné súbory zachované |
| Live Firebase delivery | **NEOVERENÉ — Firebase project/app/credentials not configured** |

Finálne dostupné gates nemajú FAIL/ERROR/SKIP. Skoršie vývojové neúspechy a ich opravy sú oddelene
uvedené v `earlierDevelopmentAttempts` v JSON evidencii. Po finálnom backend verify pribudli iba
testové authorization assertions a fixture pre post-commit DELETE response loss; doplnkový backend beh
a nový Full MD01 gate overili aj tento stav. Vlastné fixtures, privátne manifests a spustený emulátor boli uzatvorené.
Publikačný SHA a overený stav `origin/dev` sú v Git histórii a záverečnom reporte.

## Izolovaný backend a fault gates

`MobilePushIntegrationTest` používa disposable PostgreSQL **17.11**, Flyway **V1–V26**, runtime **taxido_app**,
syntetické CUSTOMER/DRIVER účty, Mailpit a lokálne Routes/Matrix/FCM HTTP stubs. Hlavný ponukový tok tvorí
skutočný AD03 scheduler (20-sekundové response window), nie ADMIN offer ani priame evaluate(). SQL robí
assertions a explicitné fault injection do queue/lease/retention metadata a samostatne do Identity account/role eligibility;
normálny business setup/accept/lifecycle
ide existujúcim HTTP. Testovaný rollback vyvolá test-only spy po skutočných business/outbox INSERTs pred commitom.

`Md01PeerProcess` spustí druhú skutočnú Spring JVM nad tou istou DB. Test overuje neprevzateľný živý claim,
takeover po expiry, fencing pôvodného vlastníka a skutočné `Runtime.halt(72)` po provider acceptance pred DB
confirmation. Nasledujúci worker zopakuje send, ale zostane jeden event, jeden offer a žiadna rezervácia
pred explicitným ACCEPT. Peer config obsahujúci syntetické secrets ide iba cez privátne ignored súbory,
nie CLI argumenty. Procesy/fixtures sa uzatvárajú iba vo vlastnom scope.

`FcmHttpProviderTest` skúša presný `message.fid` HTTP v1 payload, HIGH/package/TTL, typed UNREGISTERED,
400 bez automatickej revokácie, 401/403, 429/503 Retry-After a timeout bez interného retry.
AD02 permanent pair replay má navyše event-count a immutable receipt assertions. Pôvodné assertions sa neoslabili;
aktuálne Flyway počty/verzia sa zvýšili na V26. Least-privilege gate explicitne povoľuje iba nový bezparametrový,
bounded cleanup definer s fixným search_path; kontrola ostatných role-writer funkcií zostáva zachovaná.

Z `backend/` (Java 21, Docker; Windows workaround podľa existujúceho backend README):

```powershell
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Android'
& 'C:\Program Files\Git\bin\sh.exe' mvnw -B -ntp '-Dtest=MobilePushIntegrationTest,FcmHttpProviderTest,ModuleBoundaryTest,RuntimeLeastPrivilegeIntegrationTest,AutomaticDispatchAd02IntegrationTest' test
& 'C:\Program Files\Git\bin\sh.exe' mvnw -B -ntp verify
```

## Android JVM, build a lint

Pôvodný toolchain/Gradle wrapper ostávajú uzamknuté; wrapper JAR a distribution SHA-256 sa porovnávajú s
oficiálnymi Gradle checksums. Firebase Messaging 26.0.1 používa aktuálnu FID cestu. Starý lint check vyžadujúci
deprecated onNewToken je úzko potlačený iba na service s komentárom; používa sa onRegistered podľa overeného SDK,
nie globálny lint/test skip. Release neobsahuje test stubs/fixtures.

```powershell
# T: je existujúci ASCII subst alias toho istého checkoutu, nie worktree.
$env:GRADLE_USER_HOME='C:\Android\Gradle\user-home'
$env:ANDROID_HOME='C:\Android\Sdk'
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Android'
T:\mobile\android\gradlew.bat -p T:\mobile\android :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug
```

`PushTest` pridáva MockWebServer bearer PUT/DELETE DTO, 401/403/429/503 bez PUT replay, epoch race,
FID rotáciu, A→B context isolation, strict payload parsing, expiry, Keystore-compatible AES-GCM roundtrip,
tampering a bounded durable dedup. Auth test kontroluje LOGOUT_PENDING pred device DELETE aj refresh logout.
Pôvodné I20/I21/I22 pending command testy ostávajú súčasťou celej JVM sady.

## MD01 Android/Spring device gate

Použiť **čerstvú fixture pre každý Full beh**. Syntetický FID je zámerne stabilný v rámci jedného scenára;
vyčistenie APK pri zachovaní starej aktívnej DB registrácie správne narazí na routing uniqueness. Nie je to
dôvod oslabiť unikátnosť. API 37 emulátor nemusí mať schválený Firebase projekt: test APK priamo zavolá ten istý
in-process handler s payloadom skutočne odoslaným lokálnemu HTTP stubu. Produkcia nemá fake mode, exported
test receiver ani HTTP push-injection endpoint. UI pravdivo ostáva „Firebase nie je nakonfigurovaný“.

V `mobile/android/local.properties` musí byť presne `taxido.debug.baseUrl=http://127.0.0.1:18130`.
Skutočné Firebase client fields pre tento contract gate nevyplňovať. Z `backend/`:

```powershell
& 'C:\Program Files\Git\bin\sh.exe' mvnw -B -ntp test-compile dependency:build-classpath '-Dmdep.includeScope=test' '-Dmdep.outputFile=target/md01-device-classpath.txt'
$env:TAXIDO_MD01_DEVICE_FIXTURE='yes'
$fixtureClasspath='T:\backend\target\test-classes;T:\backend\target\classes;'+(Get-Content target/md01-device-classpath.txt -Raw).Trim()
java -Xmx512m -cp $fixtureClasspath eu.taxido.backend.AndroidPushDeviceFixture
```

Po `ISOLATED_MD01_DEVICE_FIXTURE_READY`, z koreňa v druhom termináli s rovnakými Android env:

```powershell
T:\mobile\android\scripts\Run-PushDeviceGate.ps1 -FixtureFile T:\.cache\md01\device-fixture.json
```

Gate vykoná:

1. Skutočný mobile login, vysvetlený runtime permission request/denial, channel a oddelenú false/true permission registráciu cez bearer API.
2. Platformový emulator GPS → HTTP upload, ONLINE, CUSTOMER CASH booking → skutočný AD03 SYSTEM OFFERED → V26 outbox → FCM HTTP acceptance.
3. In-process background callback, dedup dvoch rovnakých payloadov, systémový immutable PendingIntent → nový `/me`/own offer GET → pôvodná explicitná ACCEPT confirmation.
4. SQL jediná rezervácia a žiadny POST iba z push; expirovaný tap po skutočnej TTL má neakčný serverový detail.
5. Skutočný post-commit DELETE response loss zobrazí nepotvrdenú device revokáciu aj po potvrdenom session logout,
   odstráni notifikácie a serverový assertion overí revokáciu. Login B/proof-bound transfer odmietne oneskorený signál A;
   Activity recreate zachová owner binding.
6. Samostatný dark/200 % font Compose gate a skutočný host force-stop/nový PID s nezmeneným push ciphertextom. Recovery instrumentation overí aktuálneho vlastníka a logout.
7. Log scan proti skutočným fixture secrets, routing ID, bearer/refresh fields, customer contact a presným GPS; výstupy obsahujú iba sanitizované metadata.

Permission revoke/process-death a neistý ACCEPT/COMPLETE command recovery sa navyše overujú pôvodnými
I21/I22 Full harnessmi na ich vlastných čerstvých fixtures:

```powershell
# V backend termináli podľa pôvodných evidence, vždy iba jeden fixture na portoch 18130/18131:
$env:TAXIDO_I21_DEVICE_FIXTURE='yes'
java -cp $fixtureClasspath eu.taxido.backend.AndroidDriverDeviceFixture
# Druhý terminál:
T:\mobile\android\scripts\Run-DriverDeviceGate.ps1 -FixtureFile T:\.cache\i21\device-fixture.json

# Po úplnom uzatvorení I21 fixture spustiť nový I22:
$env:TAXIDO_I22_DEVICE_FIXTURE='yes'
java -cp $fixtureClasspath eu.taxido.backend.AndroidActiveRideDeviceFixture
T:\mobile\android\scripts\Run-ActiveRideDeviceGate.ps1 -FixtureFile T:\.cache\i22\device-fixture.json
```

Z web/ s Node **24** podľa package engines: `npm run typecheck`, `npm run lint`, `npm run test`,
`npm run build`, `npm run test:browser`. Browser regression generuje historické screenshots; obnoviť iba tieto
vlastným behom zmenené tracked images na pôvodné bytes, žiadne nové prepisovanie historickej evidence.

## Cleanup a hranice

Po gate zavolať cez privátny manifest autorizované control `/shutdown` (bez vypísania hodnoty Authorization).
Fixture zavrie iba vlastné PostgreSQL/Mailpit/stubs a odstráni manifest. Harness odstráni svoj no_backup fixture,
GPS job a adb reverse porty. Nakoniec vyčistiť iba `eu.taxido.mobile.debug` test dáta a emulátor spustený týmto gate.
Žiadny docker prune alebo odstránenie cudzieho kontajnera.

**Live FCM: NEOVERENÉ — Firebase project/app/credentials not configured.** Contract acceptance nie je dôkaz
Android-delivered. Fyzické zariadenie, Google Play services live transport, locked-screen/Doze/OEM,
produkčné TLS/IAM/kvóty, podpis a distribúcia zostávajú samostatné pilotné gates. MD02 background GPS/service
a MN01 navigácia nie sú súčasťou MD01. Vývojové chyby a finálne výsledky sú rozlíšené v gate-results.json.
