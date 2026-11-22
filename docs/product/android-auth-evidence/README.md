# I20 — evidence a reprodukcia

Dátum: 27. 10. 2026, `dev`, základ `a3104f9e61157c9a8cc8932a52912736ea45ec73`.
Bez novej branche/worktree/PR, bez GitHub Actions alebo produkčného backendu.

## Rozlíšenie dôkazov

| Gate | Výsledok / rozsah |
|---|---|
| Wrapper validation | PASS; oficiálny wrapper JAR aj distribučný SHA-256 |
| Android debug assemble | PASS |
| Android release assemble | PASS; `app-release-unsigned.apk`, bez signing key |
| Android lintDebug | PASS, 0 errors; 2 nezamlčané warnings (novší Gradle, square launcher icon z existujúceho kitu) |
| Android JVM | PASS, 33 testov; 18 repository, 5 crypto/storage, 10 HTTP/parser |
| MockWebServer | PASS; lokálny kontrakt, status/MIME/body/DTO, credential separation, reset/lost response a timeout bez retry |
| Skutočný backend HTTP | PASS; `AndroidAuthenticationHttpIntegrationTest`, 1 komplexný test, Spring + PostgreSQL 17.11 + Mailpit 1.32.0 |
| Emulator instrumentation | PASS, 6/6 bez skips; Android 17/API 37 x86_64, `ScandiTrack_API_37` |
| AndroidKeyStore na emulátore | PASS; skutočný provider, neexportovateľný kľúč, round trip, marker, corruption a missing-key recovery |
| Host process-death | PASS; force-stop/relaunch, serverový refresh + `/me`, ciphertext sa zmenil, chránené UI po recovery |
| Uncertain rotation / pending logout recovery na emulátore | PASS; test APK uloží konkrétny marker, host ukončí proces a kontroluje nový proces/UI |
| Logout retry po reštarte | PASS; viditeľné tlačidlo vykonalo refresh-only revokáciu a UI zobrazilo potvrdenie |
| Secret-free log scan | PASS; celé finálne device logcat bez syntetického password alebo JSON token response fields |
| Release sieť/backup audit | PASS; analyzovaný manifest a skompilované XML v skutočnom unsigned APK |
| Backend regresia | PASS, finálny `sh mvnw -B -ntp verify`: **1 894/1 894**, 0 failures/errors/skips; vrátane nového reálneho MOBILE HTTP testu |
| Web typecheck/lint/build | PASS, Node 24.22.1 / npm 10.9.0 |
| Web unit | PASS, 560/560 |
| Web browser | PASS, 314/314, existujúce mock browser kontrakty |
| Fyzický Android / hardware-backed Keystore / StrongBox | **NEOVERENÉ**; žiadne fyzické zariadenie nebolo pripojené |
| Fyzický TalkBack/keyboard, OEM cloud backup/transfer restore | **NEOVERENÉ**; Compose focus/keyboard semantics a XML/manifest audit tieto fyzické gates nenahrádzajú |

Počty/gate metadáta sú v [gate-results.json](gate-results.json). Nie je to dôkaz CI ani povolenie produkčného pilotu.
Unit MockWebServer sa nevydáva za Spring E2E. Device „uncertain rotation“ cielene injektuje durable
recovery stav pred ukončením procesu; nejde o fyzické odpojenie siete presne po Spring commite.
Reálne serverové rotation/replay/revocation správanie overuje samostatný backend HTTP test;
response loss počas HTTP overujú JVM tests. Normálny device restart používa skutočný refresh a `/me`.

## Čo sa testuje

`AuthRepositoryTest`: server-confirmed login, chyby loginu, iba refresh persistence, bootstrap,
dve súbežné 401/single-flight, marker pred HTTP, failure atomic replacement, response loss,
revoked refresh, stable GET replay, žiadny replay POST/PUT/PATCH/DELETE, logout network/retry,
pending logout po reštarte, 401 vs local-only logout, stale `/me`, rapid login, epoch pri zmene rolí,
stará 401 iného účtu, 403 bez refreshu, druhá 401 bez slučky, zlyhaný logout marker a zlyhané `/me`
po uložení nového credentialu.

`EncryptedSessionStoreTest`: JCA round trip, unikátny IV, neprítomný plaintext/access, atomic
marker/replacement, tampered ciphertext, wrong/missing/invalidated key a invalidácia počas zápisu.
Tieto JVM kľúče sú výslovné test doubles; AndroidKeyStore je testovaný oddelene na emulátore.

`MobileHttpApiTest`: skutočné request headers/body cez MockWebServer, no cookies/CSRF,
malformed UUID/role/type/timestamp/tokenType, nesprávne success status/MIME/DTO, 64 KiB limit,
400/401/403/409/429/503, reset a 15 s read timeout, HTTPS a API-origin scope. Osobitne overuje
`503 Retry-After: 0`: ani refresh, ani žiadny business POST/PUT/PATCH/DELETE sa neprehrá.

`AndroidAuthenticationHttpIntegrationTest`: registrácia a doručený SMTP verification code,
MOBILE password login, bearer `/me`, rotácia oboch credentials, starý access 401, nový `/me`,
replay zneplatní successor family, refresh-only aj bearer-only logout, mixed credentials 400,
serverové role revalidation a deaktivácia účtu. Žiadny auth endpoint/migrácia nepribudli.
Reuse existujúceho `FullRideTestEnvironment` znamená čerstvú disposable I19 infraštruktúru;
iba administratívna fixture zmena identity rolí/state používa SQL. Mobilný klient nemá DB prístup.

Device testy: reálny Keystore/AtomicFile, backup manifest/XML, Compose email/password validácia,
focus a zmazanie password po submit, light/dark a 200 % font; reálny login, refresh/me/logout,
dva rôzne synthetic accounts a epoch boundary. Chránené UI sa neautorizuje z lokálnej identity.

## Reprodukcia

1. JDK kompatibilný s AGP, SDK 37, build tools 36.0.0, Docker Linux engine, PowerShell 7,
   Maven wrapper a internet k uzamknutým dependencies. Android setup vrátane Windows ASCII aliasu:
   [foundation](../android-foundation.md).
2. Spustite existujúci API 37 emulátor. Ak chýba, vytvorte vlastný disposable AVD z oficiálneho
   API 37 x86_64 system image; meno AVD nie je aplikačná dependency. `adb devices -l` musí ukázať device.
3. V `mobile/android/local.properties` nastavte presne `taxido.debug.baseUrl=http://127.0.0.1:18130`.
4. Z `backend/` spustite cielený HTTP test a zostavte test fixture classpath:

```powershell
.\mvnw.cmd -B -ntp '-Dtest=AndroidAuthenticationHttpIntegrationTest' test dependency:build-classpath '-Dmdep.outputFile=target/i20-device-classpath.txt'
$env:TAXIDO_I20_DEVICE_FIXTURE='yes'
$cp='target/test-classes;target/classes;'+(Get-Content target/i20-device-classpath.txt -Raw).Trim()
java -cp $cp eu.taxido.backend.AndroidAuthenticationDeviceFixture
```

Na tomto Windows profile použite pri `java -cp` ASCII 8.3 alias pre používateľský adresár v classpath
(`C:\Users\SEBAST~1`, overiť vlastný alias), nie UTF-8 Java launcher argfile obsahujúci diakritiku.
JVM NIO workaround z backend README platí aj pre fixture. Fixture vytvorí nové DB/mail kontajnery,
aplikuje V1–V25, zaregistruje/overí dva `@example.test` účty a vygeneruje ignorovaný manifest
`.cache/i20/device-fixture.json`. Vypíše iba `ISOLATED_I20_DEVICE_FIXTURE_READY`, žiadne credentials.
Serverový TCP hop je na 18130; používa sa iba loopback a ADB reverse. Fixture má limit 45 minút.

5. V druhom termináli z koreňa checkoutu:

```powershell
T:\mobile\android\scripts\Run-DeviceGate.ps1 -FixtureFile T:\.cache\i20\device-fixture.json -Serial emulator-5554
```

Skript používa ASCII alias existujúceho checkoutu. Zostaví APK/test APK, vymaže iba dáta
`eu.taxido.mobile.debug`, privátne cez stdin prenesie synthetic fixture, spustí
`:app:connectedDebugAndroidTest`, ponechá APK na process-death gate, force-stop/relaunch,
recovery markery a UI logout retry. Secret nie je v Gradle runner arguments ani ADB command line:
`adbd` také arguments loguje. Privátny test súbor je v no-backup adresári a na konci sa zmaže;
produkčný APK neobsahuje `DeviceFixture`. Synthetic heslo v tomto výslovnom testovacom súbore
nie je súčasťou produkčného SessionStore; refresh je vždy iba ciphertext.

Pri opakovaní vytvorte novú disposable fixture: existujúci backendový login limit 5/email/15 min
sa nevypína ani neoslabuje pre test. Samostatný `connectedDebugAndroidTest` bez privátnej fixture
pravdivo preskočí live test a bez `prepareDeath=yes` aj host preparation; nie je plný device gate.

6. Backend regresia `sh mvnw -B -ntp verify` z `backend/`; web gates z koreňového README na Node 24.
7. Ukončite fixture cez Ctrl+C a overte cleanup jej kontajnerov. Pri násilnom ukončení odstraňujte
   výhradne konkrétne container IDs zaznamenané v jej lokálnom logu, nikdy nesúvisiace pracovné DB.
   Zmažte lokálny credential manifest, `adb shell pm clear eu.taxido.mobile.debug`,
   `adb reverse --remove tcp:18130`. Zahoďte emulátorové test logs po ich lokálnej kontrole.

## Lokálne výsledky a obmedzenia

Surové logy a build výsledky ostávajú ignorované v `.cache/i20` a `mobile/android/app/build`.
Do Git sa ukladajú iba zhrnuté metadáta bez credentials/identity. Historické screenshoty prepísané
existujúcimi web tests boli obnovené, nepatria do I20 diffu. `FLAG_SECURE` zámerne nedovoľuje
získať zmysluplný screenshot auth UI; device dôkaz používa Compose semantics a UIAutomator tree.

Počas opráv boli zaznamenané ERROR/FAIL pokusy: Unicode Gradle worker classpath, Node 22 ESM,
staré transitívne Espresso, chybný UI selector a vyčerpaný synthetic login limit. Všetky sa riešili
toolchain/test harness opravou, bez oslabenia backendových business/security assertions.
Prvý adbd secret-log pokus bol FAIL; finálny stdin prenos prešiel rovnakou log kontrolou.
Lint warnings nie sú maskované a neznamenajú fyzický/pilotný release gate.

Fyzické zariadenie, jeho hardware-backed Keystore, TalkBack, OEM backup/transfer a skutočný
production HTTPS origin zostávajú **NEOVERENÉ**. Background GPS, push/offer delivery pri zhasnutej
obrazovke a Foreground Service policy patria samostatnému schválenému kontraktu. I21/I22 musia
zachovať epoch/single-flight/request boundary; žiadna nová lokálna business state machine.
