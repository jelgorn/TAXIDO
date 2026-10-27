# I21 — evidencia a reprodukcia

27. 10. 2026. Existujúci `dev`, základ `c102ab8c2a35ce86f43ae2abc4a6229747f73dfd`.
Bez novej vetvy/worktree/PR/GitHub Actions. I03–I20 a AD01–AD03 evidence ostávajú zachované.
[Operations a GPS](../android-driver-operations.md), [offers a recovery](../android-driver-offers.md).
Strojové výsledky: [gate-results.json](gate-results.json); [zmenené súbory](changed-files.txt).

Finálne výsledky: **PASS** wrapper, debug/release assemble, **67/67 JVM**, **14/14 instrumentation**,
host process-death, real Android/Spring a samostatný MOBILE HTTP test. Backend `sh mvnw -B -ntp verify`:
**1 895/1 895**, 0 failures/errors/skips. Web typecheck/lint/build PASS, **560/560 unit** a **314/314 browser**.
Android lint: 0 errors, 2 pôvodné warnings (novší Gradle, launcher silhouette). Secret/GPS log scan a
vylúčenie test-only fixture z release APK PASS. Fyzické gates nižšie zostávajú NEOVERENÉ.

## Druhy dôkazov

| Gate | Rozsah |
|---|---|
| Wrapper | Oficiálny SHA-256 wrapper JAR aj lokálnej Gradle 9.6.1 distribúcie |
| Android JVM | I20 regresia + strict feature DTO, query, commands, encrypted pending, GPS policy/owner, polling/ViewModel races |
| MockWebServer | Skutočný OkHttp request/response kontrakt; nie Spring ani device E2E |
| Android debug/release/lint | Zamknutý I20 toolchain; unsigned release, 0 lint errors a pôvodné 2 warnings |
| API 37 instrumentation | Kompletný I21DeviceSuite: permission matrix, UI, I20 auth/Keystore, reálny DRIVER tok |
| Host process death | Test APK uloží konkrétny pending presence intent; normálny proces sa force-stop/relaunch nahradí, serverové reads nemenia intent ani nevykonajú mutáciu |
| Skutočný MOBILE HTTP | AndroidDriverHttpIntegrationTest; Spring + disposable PostgreSQL 17.11 + Mailpit + Matrix/Pricing stub |
| Reálny Android/Spring | Produkčný APK/LocationManager + emulator measurement + server scheduler + SQL, vrátane skutočnej post-commit response loss |
| Backend/web regresie | Celý Maven verify, typecheck/lint/unit/build/browser; presné počty a výsledky v JSON |
| Fyzický GPS/hardware-backed Keystore/StrongBox | **NEOVERENÉ** — pripojený bol iba emulátor |
| Fyzický TalkBack, OEM power/backup/transfer, produkčný HTTPS/Google | **NEOVERENÉ**, nie náhrada za pilot |

## Čo testy dokazujú

JVM testy odlišujú absent 404 od malformed success. Pokrývajú UUID/kalendárne timestamps/nullable polia,
booleany/numbers/enums, assignment a vehicle kategórie, approximate route, OfferPage a AcceptanceView
viazaný na pôvodné identifikátory. Overujú stratu accept/decline/presence odpovede, inú/absent aktívnu
jazdu, read-only restore, explicitný pôvodný retry, failed preflight storage, double tap/opposite decision,
cancellation, cudzí účet a epoch. Korupcia pending ciphertext nezmaže neistý intent a nepoškodí refresh.

Location testy pokrývajú finite/range/accuracy, monotónny vek, clock drift, poradie, duplikát a 5s throttle,
súhlas/readiness/foreground, permission revoke počas uploadu, odpojenie zdroja a receipt expiry.
ViewModel testy overujú skutočné stránkovanie, 5s polling, bounded backoff/reset, cancellation/starý výsledok,
čerstvý detail pred potvrdením a expiráciu počas confirmation bez POST.

MockWebServer kontroluje presnú `/offers?page=0&size=20`, numeric PUT location s pôvodným observedAt,
boolean PATCH, prázdne POST accept/decline, bearer/no-store a absenciu Cookie/CSRF/Idempotency-Key.
I20 testy aj naďalej overujú 401 single-flight refresh a zákaz unsafe replay; nový GET query replay
zachová page/size. `503 Retry-After: 0` nesmie zopakovať mutáciu. Error bodies sa nezobrazujú ani nelogujú.

Device permission test beží prvý po pm clear: skutočný denied source, COARSE-only grant, vypnuté
systémové location služby, spoločná dostupnosť FINE/COARSE a skutočný platformový GPS callback.
Emulátor nemusí mať NETWORK provider; unavailable je predvídateľný výsledok approximate-only režimu.
Compose testy osobitne overujú denied/approximate/stale/receipt UI, role guards vrátane mixed rolí,
explicitné menované potvrdenia, empty/error/pending stav, dark mode a 200 % font.

## Reálny Android + Spring gate

`AndroidDriverDeviceFixture` je iba v backend test sources. Používa PostgreSQL **17.11**, Flyway
**V1–V25**, skutočný runtime `taxido_app`, Mailpit 1.32.0 a izolované Matrix/Pricing stubs.
Prvý ADMIN je jediná privilegovaná identity-bootstrap výnimka existujúcej FullRide fixture.
CUSTOMER/DRIVER registrácia, SMTP verification, onboarding/approval/vehicle assignment, presence,
GPS, quote/booking a rozhodnutia používajú existujúce HTTP. Žiadny produkčný endpoint alebo migrácia nepribudli.

AD03 worker je explicitne zapnutý v tejto disposable konfigurácii s **20s response window**.
Test nevolá evaluate(), orchestrator.process() ani interný offer-create. Automatický Spring scheduler
sám vytvára SYSTEM ponuky. SQL potvrdzuje SYSTEM creation audit, neprítomnosť ADMIN offer auditu,
jednu ACTIVE rezerváciu po ACCEPT a najviac jednu OFFERED pri pokračovaní po DECLINE.

Scenár A: MOBILE login → skutočný profil/vozidlo → explicitný ONLINE → explicitný GPS súhlas →
emulátorový platformový fix → reálny PUT/receipt → jediný current-location record a matchable read.
Activity CREATED/RESUMED overuje zastavenie uploadov a pokračovanie až po fresh reads. Po výslovnom
vypnutí zdieľania a uplynutí 30s freshness je stále ONLINE vodič vylúčený zo skutočnej matchable projekcie.
Nový súhlas obnoví nové merania. OFFLINE a logout ukončia zber; OFFLINE nemení prijatú rezerváciu.

Scenár C potom B: iba A je najprv ONLINE. Scheduler mu doručí prvú ponuku do Android foreground UI.
B sa pripojí až po jej vytvorení. Android explicitne odmietne A, scheduler vytvorí ďalšiu SYSTEM ponuku
pre B; pôvodný pár sa neobnoví a súčasne ostáva najviac jedna OFFERED. Syntetický CUSTOMER ukončí
stále SEARCHING skúšobný booking cez vlastný cancel. B ide OFFLINE. Nový CASH booking dostane A
a Android ho explicitne prijme v nezmenenom 20s okne. UI ukáže serverové ASSIGNED a minimálny active read.

Scenár D: test-only loopback gateway najprv prečíta kompletnú odpoveď skutočného Spring commandu
(transakcia je už committed), až potom zahodí odpoveď smerom do Androidu. Následné feature GET
dočasne vracajú 503, aby test pozoroval neistý UI stav a uložený **pôvodný** intent. Po uvoľnení iba
čítanie potvrdí pôvodný DECLINED, resp. ACCEPTED + zhodný active booking. Gate zachytil jeden decline
a jeden accept HTTP command, oba 200 na serveri a oba skutočne zahodené po commite. Nejde o mock response-loss DTO.

Host process-death je **samostatný** dôkaz durable presence markeru cez skutočné Android AtomicFile/Keystore,
nový PID, auth refresh/`/me`, nezmenený pending ciphertext a nulový prírastok business mutácií pri bootstrap.
Tento host marker nie je označený ako presne načasovaný pád počas serverového commitu. Stratu reálnej
accept/decline odpovede overuje predchádzajúci device scenár a samostatný HTTP/JVM dôkaz.

## Reprodukcia na Windows

Použite JDK 21, SDK 37/build tools 36.0.0, Docker Linux engine, PowerShell 7 a I20 ASCII alias
rovnakého checkoutu/cache. Bez AGP/Kotlin upgrade. [I20 toolchain a setup](../android-foundation.md).
Emulátor `ScandiTrack_API_37` je lokálny názov AVD, nie dependency aplikácie. Fyzický telefón gate nenahrádza.

```powershell
# Z koreňa; iba ak T: ešte neexistuje:
subst T: (Get-Location).Path
$env:GRADLE_USER_HOME='C:\Android\Gradle\user-home'
$env:ANDROID_HOME='C:\Android\Sdk'
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Android'
T:\mobile\android\gradlew.bat -p T:\mobile\android :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lintDebug
```

Zachovajte vlastné potrebné JAVA_TOOL_OPTIONS pri doplnení NIO workaroundu. V ignorovanom
mobile/android/local.properties musí byť `taxido.debug.baseUrl=http://127.0.0.1:18130`.
Nepridávajte produkčný origin/credentials. Spustite API 37 AVD a overte `adb devices -l`.

V backend/:

```powershell
.\mvnw.cmd -B -ntp test-compile dependency:build-classpath '-Dmdep.outputFile=target/i21-device-classpath.txt'
$env:TAXIDO_I21_DEVICE_FIXTURE='yes'
$cp='T:\backend\target\test-classes;T:\backend\target\classes;'+(Get-Content target/i21-device-classpath.txt -Raw).Trim()
# Na tomto profile má Java classpath použiť overený ASCII 8.3 alias používateľského adresára:
$cp=$cp.Replace('C:\Users\Sebastián Šatan','C:\Users\SEBAST~1')
java -cp $cp eu.taxido.backend.AndroidDriverDeviceFixture
```

Fixture vypíše iba `ISOLATED_I21_DEVICE_FIXTURE_READY` a vytvorí ignorovaný .cache/i21/device-fixture.json.
Obsahuje náhodné výhradne syntetické secrets, nečítajte ho do logov a necommitujte ho. Gateway 18130
a riadiaci test server 18131 sú na loopback; ovládanie vyžaduje náhodný fixture bearer. Nie sú v produkčnom JAR/APK.

V druhom termináli z koreňa:

```powershell
T:\mobile\android\scripts\Run-DriverDeviceGate.ps1 -FixtureFile T:\.cache\i21\device-fixture.json -Serial emulator-5554
```

Skript prenesie secrets do app-private no-backup súboru cez stdin, nikdy cez ADB/Gradle argumenty.
`I21DeviceSuite` zahŕňa všetky test classes a zabezpečí poradie permission matrix; jedna suite argument
obchádza lokálne skracovanie comma class listu cez Windows/Gradle. Nastavenia prepareDeath/i21Death
aktivujú skutočné testy, nie skip flags. Syntetické GPS dodáva emulator geo fix cez platformový provider.
Následne beží host process-death a logcat secret scan. Parameter TestClass je iba na cielenú diagnostiku;
samotný cielený beh sa nevydáva za celý gate. Pre nový plný beh vytvorte **novú fixture**: accepted
rezervácia a identity rate limit sa neobchádzajú SQL resetom alebo oslabením validácií.

Samostatný HTTP gate a regresia:

```powershell
# backend/
.\mvnw.cmd -B -ntp '-Dtest=AndroidDriverHttpIntegrationTest' test
& 'C:\Program Files\Git\bin\sh.exe' mvnw -B -ntp verify
# web/ s Node 24.22.1 / npm 10.9.0
npm run typecheck
npm run lint
npm run test
npm run build
npm run test:browser
```

Po gate ukončite fixture Ctrl+C alebo jej autorizovaným test-only shutdown controlom, overte zánik
konkrétnych disposable kontajnerov a manifestu. `adb shell pm clear eu.taxido.mobile.debug`, odstráňte
iba testovacie reverse 18130/18131 a lokálne surové credential/log súbory. Žiadny Docker prune alebo
odstraňovanie nesúvisiacich DB. Release je unsigned a bez schváleného HTTPS originu ostáva setup UI.

## Pravdivé limity a zaznamenané neúspešné pokusy

Počas práce boli FAIL/ERROR pokusy: prvá Kotlin nullability kompilácia, neplatná testovacia AD03
timeout kombinácia, očakávanie výnimky namiesto chýbajúcej HTTP status line v JVM fixture, default
Content-Type HttpURLConnection 415, oneskorený read po logout, rozlíšenie disabled/unavailable,
shell synchronizácia location toggle, background-only permission test bez viditeľnej Activity,
Windows comma filter, expirované ponuky počas skorších device pokusov a host PID po ukončení
instrumentation. Opravy zachovali 20s window, serverové rate/security/business kontroly a one-shot transport.
Finálny gate používa nové fixture účty a čaká na enabled používateľské ovládanie.

Surové logy/APK/manifesty ostávajú ignorované. Verzionujú sa iba sanitizované počty/outcomes bez
credentials, identít a GPS. Screenshot GPS evidence sa nevytvára. Emulator measurement nie je
hardware GPS SLA. OEM permission/revoke/process policies, TalkBack, hardware backing a živé Google
kvóty/coverage sú **NEOVERENÉ**. Background/push a I22 lifecycle sa touto etapou nesľubujú.
