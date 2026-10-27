# I22 — evidencia a reprodukcia

Etapa z 27. 10. 2026 vychádza z I21 `1becc07e5801329166c4aa88338b905693f106b8` na existujúcom
`dev`. [Implementácia](../android-driver-active-ride.md), [súbory](changed-files.md),
[sanitizované výsledky](gate-results.json). Historické I03–I21 a AD01–AD03 dôkazy ostali nedotknuté.

## Izolovaný reálny fixture

`AndroidActiveRideDeviceFixture` vytvára disposable PostgreSQL **17.11**, Flyway **V1–V25**,
skutočný runtime **taxido_app** (overený datasource username), Mailpit, lokálny Matrix/Pricing stub
a Spring Boot. Onboarding, approval, vehicle assignment, online, booking, offers a lifecycle idú
cez existujúce HTTP. SQL pripraví iba existujúci prvý ADMIN bootstrap a číta invarianty.
Žiadny ADMIN offer ani priame `evaluate()`; ponuky vytvára zapnutý AD03 scheduler ako SYSTEM OFFERED.
Vodič B je schválený a offline. Účty/jazdy sú syntetické, credentials a control bearer náhodné.

API gateway počúva len na loopback 18130, control na 18131 s bearer ochranou. Pri fault injection
najprv prečíta skutočný úspešný Spring response po transakcii, potom zavrie Android spojenie.
START loss dočasne blokuje feature reads (503), aby bolo možné overiť pending pred reconciliation.
COMPLETE loss reads neblokuje: Android skutočne zistí active 404 a ponechá A. Samostatná oprávnená
driver cookie session prijme automatickú B počas pending A; tým sa nový Android command lock neobchádza.
Explicitný Android replay následne pošle pôvodnú A a B sa dokončí vlastnými Android príkazmi.

Assertion helpery completion vykonávajú iba reads/SQL, nevyrábajú skrytý COMPLETE replay.
SQL overuje jednu rezerváciu, RELEASED, jediný release audit a completion audit aj po replay,
uvoľnenú kapacitu a nedotknutý stav/rezerváciu B. CUSTOMER REST detail aj história potvrdia COMPLETED.
Ownership gate používa vlastného/cudzieho DRIVER, ADMIN-only, CUSTOMER-only a suspendovaného vodiča.

## Reprodukcia na Windows

Predpoklady: Docker, Temurin 21, Android SDK/API 37 emulátor, adb v PATH. Zachovaný toolchain I20,
žiadny AGP/Kotlin upgrade. `T:` je iba ASCII subst alias tohto istého checkoutu, nie nový worktree.
Nastavte ignorované `mobile/android/local.properties` na presný
`taxido.debug.baseUrl=http://127.0.0.1:18130`; nikdy sem nedávajte produkčné secrets.

```powershell
# Z koreňa checkoutu, iba ak T: ešte nie je obsadené:
subst T: (Get-Location).Path
$env:GRADLE_USER_HOME='C:\Android\Gradle\user-home'
$env:ANDROID_HOME='C:\Android\Sdk'
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Android'
T:\mobile\android\gradlew.bat -p T:\mobile\android :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug
```

Wrapper JAR a lokálna distribúcia Gradle 9.6.1 boli SHA-256 porovnané s oficiálnymi
[wrapper checksum](https://services.gradle.org/distributions/gradle-9.6.1-wrapper.jar.sha256) a
[distribution checksum](https://services.gradle.org/distributions/gradle-9.6.1-bin.zip.sha256).
Presné hodnoty sú v JSON; lokálne sa dajú zopakovať cez `Get-FileHash -Algorithm SHA256`.

V `backend/` pripravte fixture classpath a spustite ho v samostatnom termináli:

```powershell
& 'C:\Program Files\Git\bin\sh.exe' mvnw -B -ntp test-compile dependency:build-classpath '-Dmdep.includeScope=test' '-Dmdep.outputFile=target/i22-device-classpath.txt'
$env:TAXIDO_I22_DEVICE_FIXTURE='yes'
$cp='T:\backend\target\test-classes;T:\backend\target\classes;'+(Get-Content target/i22-device-classpath.txt -Raw).Trim()
# Ak Maven classpath obsahuje ne-ASCII user cache, použite jej overený Windows short-path alias.
java -cp $cp eu.taxido.backend.AndroidActiveRideDeviceFixture
```

Po `ISOLATED_I22_DEVICE_FIXTURE_READY` z koreňa:

```powershell
T:\mobile\android\scripts\Run-ActiveRideDeviceGate.ps1 -FixtureFile T:\.cache\i22\device-fixture.json
```

Default Full je povinný gate; Prepare/Recover sú iba diagnostické režimy. Harness prenáša credentials
stdin do privátneho no_backup súboru; žiadne password/token/PII v instrumentation ani adb argumentoch.
Fixture manifest neobsahuje kontaktné meno/telefón ani presné stops. Body a kontakt si APK načíta
priamo zo Springu. Logy/screenshoty zákazníka sa neukladajú. JUnit `RidePrivacyRule` nahradí prípadnú
chybu sanitizovaným stage označením bez Compose stromu/cause; detailné PII failure dumpy sú neprípustné.

1. Gradle `connectedDebugAndroidTest` spustí `I22DeviceSuite`: permission matrix, 5 Compose scenárov,
   live automatický lifecycle a response-loss prípravu (spolu **7**).
2. Normálny app bootstrap po ukončení instrumentation zobrazí pending COMPLETE. Skutočné
   `pm revoke` fine/coarse ukončí proces; ďalší force-stop/relaunch zmení PID znovu.
   Hash reálneho Keystore ciphertextu a gateway mutation count sa nesmú zmeniť. Nie je to simulácia
   novým ViewModelom ani JVM fake Keystore. Aktuálny súhlas GPS sa po smrti neobnoví.
3. Druhá raw instrumentation fáza `LiveActiveRideRecoveryDeviceTest` (**1**) replayuje pôvodnú A,
   dokončí B a overí kontakt/suspension/oneskorenú odpoveď/account switch/ADMIN abort/logout.
4. Logcat a všetky test logs sa skontrolujú na skutočné fixture passwords/control bearer,
   token fields, bearer vzor, customer mená/telefóny a presné syntetické GPS vstupy.
   Výstupy sú iba počty a PASS/FAIL metadata.

I21 regresiu spustite na samostatnej čerstvej `AndroidDriverDeviceFixture` s opt-in
`TAXIDO_I21_DEVICE_FIXTURE=yes` cez pôvodný `Run-DriverDeviceGate.ps1`; rovnaké porty nesmú používať
dva fixtures súčasne. Ide o existujúci I21 suite a jeho vlastnú skutočnú process-death presence skúšku.
I20/I21 unit testy ostávajú súčasťou 92 JVM testov. Opt-in device test bez fixture nie je real E2E dôkaz.
Pri bežnom connected behu bez privátneho I22 manifestu sa nové live testy explicitne preskočia;
dedikovaný Full harness vyžaduje všetkých 7 + 1 testov bez SKIP. Finálny Activity auth hook je
ON_RESUME, takže /me sa revaliduje aj po samotnom PAUSE, nie iba po novom START.

Backend a web regression príkazy:

```powershell
# backend/
& 'C:\Program Files\Git\bin\sh.exe' mvnw -B -ntp verify
# web/ (Node 24 + npm 10)
npm.cmd run typecheck
npm.cmd run lint
npm.cmd run test
npm.cmd run build
npm.cmd run test:browser
```

`AndroidActiveRideHttpIntegrationTest` sa spúšťa aj v úplnom verify a nezávisle overuje skutočný
MOBILE bearer scheduler/lifecycle/START loss/COMPLETE loss/404/B/replay/history cez gateway.
Historické browser screenshot súbory generované regresiou sa po teste obnovia na ich pôvodné bytes.

## Výsledky a interpretácia

Finálne počty a stavy sú v [gate-results.json](gate-results.json). Povinné funkčné dôkazy:

| Gate | Finálny výsledok |
|---|---|
| Gradle wrapper/distribution integrity, debug/release build | PASS |
| Android JVM | 92 PASS; 0 FAIL/ERROR/SKIP |
| Android lint | 0 errors, 2 existujúce warnings |
| I21 device regresia | 14 testov + skutočný process-death gate |
| I22 reálny device/Spring | 7 testov + host process-death gate + 1 recovery test |
| Dodatočný touch/Back UI gate | 5 PASS; 0 FAIL/ERROR/SKIP |
| Maven verify | 1 896 PASS; 0 FAIL/ERROR/SKIP; BUILD SUCCESS |
| Web typecheck/lint/build | PASS |
| Web unit/browser | 560 / 314 PASS; 0 FAIL/ERROR/SKIP |
| Customer/token/GPS log scan, release fixture exclusion | PASS |

| Otázka | Dôkaz |
|---|---|
| CUSTOMER → AD03 → Android ACCEPT/ARRIVE/START/COMPLETE → história bez ADMIN offer | Live prvá jazda + customer REST a SQL |
| Skutočný post-commit COMPLETE response loss | Gateway prijme 200 od Springu a zahodí ho; Android pending + active 404 |
| Process death bez auto POST | Reálne permission revoke + force-stop, nový PID, rovnaký ciphertext a mutation count |
| Replay A nemení B | Android explicitný pôvodný replay, receipt A, B stále ASSIGNED, následne vlastný Android lifecycle B |
| Reálne odstránenie kontaktu | Logout/relogin, PAUSE/RESUME, completion, suspension, account switch, oneskorený response a abort |

Oneskorený kontakt sa testuje držaním skutočného Spring contact response C. Pôvodný UI owner sa
zruší, C sa dokončí oprávneným HTTP, scheduler priradí D pre druhého zákazníka, Android zobrazí D.
Až potom sa uvoľní response C; nesmie sa zobraziť pri D. JVM test navyše vracia response aj z
necancellable transportu, aby overil generation guard nezávisle od sieťového zrušenia.

Počas vývoja jeden nový JVM assertion našiel chýbajúce synchronné odstránenie kontaktu pri refresh;
opravené v startPolling a finálne testy ho pokrývajú. Prvý úplný I22 device beh prešiel, potom sa
sprísnila freshness pri contact chybe a znovu sa vykonal finálny gate. Evidencia neoznačuje vývojové
neúspešné pokusy za úspešné. Dodatočný UI test pri Espresso Back narazil na
`RootViewWithoutFocusException` pri novom dialógu. Finálny test posiela Back key event priamo
do Compose dialógu a potvrdenie vykoná dotykovým doubleClick; celá päťčlenná UI sada potom
znovu prešla. Počty 7 + host process-death + 1 a dodatočných 5 sú vykázané oddelene.
PII-safe failure diagnostika obsahuje iba stage a názov triedy chyby, nikdy message/cause/strom.
Pôvodné testy neboli oslabené.

Prvý úplný Maven verify vykonal 1 896 testov: 0 assertion failures, 1 error, 0 skip.
Historický `DriverOnboardingIntegrationTest.assignmentApiPreservesBothUniqueConstraintsAndHistoricalAudit`
nedokázal otvoriť JDBC spojenie (`java.net.BindException: Address already in use: getsockopt`).
Celý verify sa preto opakoval samostatne po vypnutí device fixtures a emulátora, bez úpravy
backend kódu, bez rerun-failing-tests prepínača a bez potlačenia chyby. Finálny výsledok je v JSON;
prvý ERROR zostáva vykázaný oddelene.

Prvý I21 suite po presune auth hooku na RESUME skončil timeoutom pri čakaní na neistý
DECLINE. Gateway evidovala nula offer POSTov a žiadny zahodený response. Celá pôvodná sada
sa opakovala na čerstvej fixture bez zmeny assertionov, 20-sekundového offer okna alebo backendu;
tento neúspešný pokus zostáva priznaný v metadata.
Druhý čerstvý I21 beh zopakoval rovnaký pre-POST timeout. Ani pokus s dočasne vypnutými emulator
window/transition/animator animáciami ho nevyriešil. Pôvodné hodnoty 1.0/1.0/unset boli obnovené
pred finálnymi device behmi; offer okno a assertiony ostali nezmenené. Dočasná diagnostika ukázala vykonaný confirmation
callback, stále OFFERED/actionable=true, nezmenený lifecycle a NETWORK počas povinného GET
preflightu pred uložením intentu/POST. Samotné čakanie na dokončenie rušeného pollingu tiež
nepomohlo a tento experiment bol odstránený. Finálny repository povoľuje jeden GET retry iba pri
NETWORK a stabilnej session; mutation retry zostáva zakázaný. Nový JVM test overuje oba smery
aj logout medzi GET pokusmi. Dočasné diagnostické logy/fixture/test úpravy nie sú vo finálnom diff-e.
S touto GET-only opravou prešla pôvodná celá I21 sada vrátane host process-death skúšky.

## Cleanup a hranice

Po behu zavolajte autorizovaný control `/shutdown` pomocou manifestu načítaného iba do pamäte.
Z koreňa checkoutu, bez vypísania manifestu alebo hlavičky:

```powershell
$fixtureConfig=Get-Content .cache/i22/device-fixture.json -Raw | ConvertFrom-Json
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:18131/shutdown' -Headers @{Authorization="Bearer $($fixtureConfig.controlKey)"} | Out-Null
```

Fixture uloží sanitizované server-results, zmaže manifest a zavrie vlastné disposable kontajnery;
žiadny globálny docker prune. Harness odstráni private fixture súbor a oba adb reverse porty.
Nakoniec `adb shell pm clear eu.taxido.mobile.debug`, odstráňte vlastný uiautomator recovery XML
a ukončite iba emulátor spustený týmto gate. `.cache/i22`, APK, logcat a lokálne konfigurácie sa necommitujú.
Sanitizovaná evidencia neobsahuje účty, booking/vehicle UUID, mená, telefóny, koordináty ani secrets.

**NEOVERENÉ:** fyzický GPS a OEM lifecycle; hardware-backed Keystore attestation; produkčný TLS,
Maps/Matrix kvóty, reálny cestný ETA, produkčný SMTP, podpísaný release a distribúcia. Emulátor používa
skutočný Android Keystore API/AtomicFile, ale nedokazuje hardvérovú ochranu. Background GPS/push,
foreground service, navigácia a Android customer UI nie sú rozsah I22. Existujúce lint upozornenia
na dependency update a launcher nie sú nové chyby I22.
