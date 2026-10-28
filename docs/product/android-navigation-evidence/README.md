# MN01 — evidencia integrovaného navigačného adaptéra

Základ: čistý `dev`, fetch + bezpečný fast-forward na
`a35b03364381c82ddcf7775913a482ce156a3cc8`. Bez novej vetvy/worktree/PR/Actions, force push/reset.
Migrácie V1–V26 a historické evidence sa nemenia. Browser testy regenerovali historické obrázky;
iba zmeny vytvorené týmto behom boli obnovené. Windows/JDK21/Node24/API37, 28. 10. 2026.

[Implementácia](../android-driver-navigation.md), [Google setup a právne/billing hranice](../google-navigation-integration.md),
[provider rozhranie](../navigation-provider-boundary.md). Surové logy, APK a fixture manifests sú ignorované
v `.cache/mn01`, `.cache/i21`, `.cache/i22`, `.cache/md01`, `.cache/md02`; žiadne credentials/PII v evidencii.
Finálne sanitizované počty a metriky sú v [gate-results.json](gate-results.json), rozsah v
[changed-files.txt](changed-files.txt). Publikačný SHA a push sú v Git histórii a záverečnom reporte.

## Päť odlišných dôkazov

| Úroveň | Čo skutočne dokazuje |
|---|---|
| Kotlin fake navigation | Náš plán/state machine, token/session/lease, waypoint a request ochrany |
| Android navigation UI + Spring | Skutočný Android UI/I22/MD02/AD03 tok s explicitne injektovaným fake providerom |
| Google SDK v APK | AAR resolution, build a release DEX obsahujú reálny Google Navigator aj náš adaptér |
| Google initialized + route calculated | NEOVERENÉ — žiadny schválený Navigation key/projekt/billing smoke |
| Google live turn-by-turn | NEOVERENÉ — fake ani build túto úroveň nenahrádzajú |

Google API keys v debug/release zostali prázdne. Reálne Google route calls/destinations = **0 / 0**.
Nešlo o obídenie Google Terms alebo Firebase konfigurácie.

## Finálne výsledky

| Gate | Výsledok |
|---|---|
| Wrapper JAR, cached Gradle ZIP a distribution pin SHA256 | PASS |
| Android assembleDebug / assembleRelease / test APK | PASS; release unsigned |
| Android JVM | PASS — 139, 0 failures/errors/skips |
| Android lintDebug | PASS — 0 errors, 2 pôvodné warnings |
| API37 UI/security suite | PASS — 20, 0 failures/errors/skips; dark/200 %, permission matrix a licencie |
| MN01 Android/Spring | PASS — 1 finálny E2E, fake provider; orientation/recreate/account switch |
| I21 Full po auth oprave | PASS — pôvodná celá sada + pending process death |
| I22 Full po auth oprave | PASS — 7 prepare + 1 recovery, ciphertext a GET-only bootstrap |
| MD01 Full po auth oprave | PASS — main + UI + recovery; lokálny FCM contract |
| MD02 finálny cold API37 Full | PASS — main + 5 recovery, lock/GPS/AD03/expiry, force-stop/Task Manager/kill/reboot/revoke/privacy |
| Celý backend verify | PASS — 1 909, 0 failures/errors/skips |
| Web typecheck / lint / build | PASS — Node 24.15.0 |
| Web unit / browser | PASS — 560 / 314, 0 failures/errors/skips |
| Release DEX / manifest / test fixture exclusion | PASS — Google Navigator/adaptér prítomné; fake neprítomný; bez background-location/storage permission |
| V1–V26 / 255 historických evidence súborov / backend business kód | PASS — nezmenené |
| Credential signature scan | PASS — 0 nálezov v menených súboroch vrátane upstream licencií |
| Google live init/route/guidance, live Firebase, fyzický/OEM/Play pilot | NEOVERENÉ |

Debug APK: **70 969 971 B**, predošlý lokálny debug APK pred integráciou **14 419 958 B**,
pozorovaný rozdiel **56 550 013 B**. Unsigned release APK **64 982 402 B**. Sú to universal APK bez
minifikácie, vrátane upstream licencií a native knižníc; nejde o ABI-split download size ani provider RAM/SLA.
Finálny fake E2E odoslal **2 route requests / 3 destinations**. Google spotreba zostala **0 / 0**.
LICENSE/NOTICE v release APK majú zhodný obsah s 8.0.0 AAR; `.gitattributes` ich uchováva byte-for-byte.

## Reprodukcia

U: je lokálny ASCII `subst` alias **tohto** checkoutu, nie worktree. Overiť cieľ pred použitím;
T: v tomto prostredí patrí inému checkoutu. Požadované JDK21, Docker Linux engine, SDK/API37 a Node24.
Ignorované `mobile/android/local.properties` používa `sdk.dir=C\:/Android/Sdk` a izolované
`taxido.debug.baseUrl=http://127.0.0.1:18130`; Firebase a Navigation kľúče sú prázdne.

```powershell
$env:ANDROID_HOME='C:\Android\Sdk'
$env:GRADLE_USER_HOME='C:\Android\Gradle\user-home'
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Android'
U:\mobile\android\gradlew.bat -p U:\mobile\android :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest
U:\mobile\android\gradlew.bat -p U:\mobile\android :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=eu.taxido.mobile.MN01UiDeviceSuite'
```

Wrapper JAR a cached Gradle ZIP sa hashujú proti oficiálnym Gradle SHA256; distribution hash zostáva
`9c0f7faeeb306cb14e4279a3e084ca6b596894089a0638e68a07c945a32c9e14`.
Dependencies sú uzamknuté; bežné gates nepoužívajú --write-locks.

Z backend/, nekompilovať rovnaký target počas Maven verify:

```powershell
& 'C:\Program Files\Git\bin\sh.exe' mvnw -B -ntp test-compile dependency:build-classpath '-Dmdep.includeScope=test' '-Dmdep.outputFile=target/mn01-device-classpath.txt'
$env:TAXIDO_MN01_DEVICE_FIXTURE='yes'
$fixtureClasspath='U:\backend\target\test-classes;U:\backend\target\classes;'+(Get-Content target/mn01-device-classpath.txt -Raw).Trim()
java -Xmx512m -cp $fixtureClasspath eu.taxido.backend.AndroidNavigationDeviceFixture
```

Po `ISOLATED_MN01_DEVICE_FIXTURE_READY` v druhom termináli:

```powershell
U:\mobile\android\scripts\Run-NavigationDeviceGate.ps1 -FixtureFile U:\.cache\mn01\device-fixture.json
```

Harness vyžaduje fresh syntetickú fixture, API37 a presný loopback backend. Manifest prenáša privátnym stdin,
bez credentials v CLI. GPS job cez adb emu geo fix dodáva platformovému LocationManager syntetický vstup.
Fixture používa skutočný Spring/PostgreSQL/runtime taxido_app/Flyway V1–V26, pôvodný I22/MD02 flow
a AD03 scheduler. Backend Routing/Matrix sú lokálne HTTP stubs. Žiadny ADMIN offer ani priamy evaluate().

Scenár: login → ONLINE → reálna MD02 FGS a HTTP GPS receipt → customer CASH booking → SYSTEM offer
→ Android explicitný ACCEPT → exact server stops → reálne NOT_CONFIGURED UI → explicitne injektovaný
fake engine a testový viewport → PICKUP → arrival bez ARRIVE → pôvodné potvrdenie ARRIVE → zastavenie
pickup → pôvodné potvrdenie START → VIA/DROPOFF → explicitné VIA continue → dropoff bez COMPLETE
→ recreate/orientation bez nového requestu → explicitné COMPLETE → customer REST history a SQL jediná
rezervácia/release → logout/late callback/account switch. V navigácii nevznikne nový GPS PUT.
Fake testový viewport nie je vykreslená Google mapa a výsledok sa tak neprezentuje.

Harness kontroluje výsledok a privacy logcat, odstráni iba vlastný privátny fixture vstup/GPS job/adb reverse
a autorizovaným `/shutdown` ukončí vlastnú fixture. Žiadny Docker prune. Po práci vymazať iba dáta test APK
a ukončiť emulátor spustený týmto behom. Podpísaný release a Play schválenie sa tým nevytvárajú.

Backend regression: `sh mvnw -B -ntp verify`. Web s Node24: typecheck/lint/test/build/test:browser.
I21/I22/MD01/MD02 pôvodné Full harnessy sa spúšťajú každý nad svojou fresh fixture podľa historických runbookov;
pri I22 sa používa existujúca MD02-compatible `AndroidShiftRideRecoveryFixture`. Historické assertions sa nemenia.

## Vývojové chyby a limity

Prvý AAR build vyžadoval zapnúť desugaring a zvýšiť nio desugar z príkladu 2.0.3 na 2.1.5.
AGP built-in Kotlin vyžaduje pridať spoločný fake source do `AndroidSourceSet.kotlin`, nie `.java`.
Lint našiel permission check na followMyLocation; doplnený explicitný FINE check a SecurityException guard.
Lint/Kotlin narazili aj na privátny data-class constructor; immutable plán používa obyčajnú triedu s validovanou
factory bez verejného copy bypassu. Nejde o potlačenie lint detektora alebo globálny skip flag.
Prvý backend verify zlyhal na Windows JDK UnixDomainSockets temp ceste; finálny beh používa pôvodný
zdokumentovaný procesný `-Djdk.net.unixdomain.tmpdir=C:\Android` workaround, bez zmeny backend business kódu.

Skoršie MD02 pokusy mali timeout pri foreground návrate a jeden pri reboot recovery. Rozšírená testová
diagnostika exportuje iba enum session/failure/stage a booleans. Potvrdila SESSION_EXPIRED/NETWORK;
opravený je jeden bounded retry foreground `/me` GET pri nezmenenom epochu/revision. JVM testy overujú
aj logout/account switch medzi pokusmi, druhý výpadok a zákaz retry iných chýb/refresh/mutácií.
I21/I22/MD01 sa po tejto zmene celé zopakovali a prešli. Neskorší beh už prešiel cez profil, ale čakal
na nový emulátorový GPS callback; rovnaký nedostatok fixu zablokoval aj jeden MN01 pokus. Aplikácia
čerstvosť neobišla. Po studenom reštarte nami spusteného API37 emulátora prešiel celý pôvodný MD02
Full vrátane rebootu/revoke a následne nový MN01 E2E. GPS feeder má doplnenú iba diagnostiku konzolového
acceptance/exit-code/counter, vstup ani assertions sa neoslabili. Finálny MD02 feeder zaznamenal 59
prijatých vstupov; to sa nezamieňa za 59 backend uploadov alebo fyzické GPS fixy.
Vývojové FAIL/ERROR pokusy zostávajú priznané, finálne PASS sa vzťahuje na uvedené úspešné behy.

Otvorené: schválený staging Navigation projekt/key/SHA-1/billing/quota/alerts; skutočné Google Terms/init/
route/guidance/simulator; live Firebase; fyzické GPS/OEM/Doze/low-memory/tunnel a dlhá battery/thermal jazda;
map render/FPS/CPU/RAM/ANR/reroute/cold-warm init merania; locked-screen audio; TalkBack speech; API26–36
runtime parita; privacy policy/Play Location Purpose/FGS deklarácia; podpísaná distribúcia a produkčné TLS.
Fake latencie a krátky emulátorový scenár nie sú SLA ani Google quality pilot. Issue #14 zostáva otvorené
pre produkčné Google vs Mapbox v3 TCO a quality rozhodnutie.
