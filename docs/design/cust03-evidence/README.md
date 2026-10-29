# CUST-03 / I25 — oddelené gates a dôkazy

Baseline `dev`: `ebd528b3b0f5f0a302ffc54916e4e02c2c81f9bc`, clean/fetch origin/dev zhodné.
Bez branch/worktree/PR/Actions/force push. Žiadny produkčný backend/Driver/web zdroj alebo migrácia v I25-A.

## I25-A

Verdikt a presné počty: [i25-a-gate-results.json](i25-a-gate-results.json).
Create/recovery gate je samostatný; **celé I25 nie je PASS**, kým neprejdú I25-B a I25-C.

| Gate | Skutočný výsledok |
|---|---|
| Customer JVM | 133 / 0 failures / 0 errors / 0 skips, pôvodných117 + nových16 |
| Debug / unsigned release / test APK | PASS |
| Lint | 0 errors / 3 pôvodné warnings |
| Relevantné Spring/PostgreSQL integračné testy | BookingCreation49 + BookingReceiptIntegrity50 =99, všetky PASS |
| Reálny API37 Android/Spring/PostgreSQL/Mailpit I25-A | 2 metódy + host force-stop; [výsledok](i25-a-e2e-results.json) |
| SQL read-only dôkaz | [i25-a-server-results.json](i25-a-server-results.json): jeden booking, jeden receipt, jeden create audit, nemenný quote |
| API37 confirmation/recovery matrix | 360/384 dp/landscape, light/dark, font100/200; 3 vykonania jednej UI metódy |
| Native storage failure gate | Nečitateľný existujúci intent a stratený samostatný test Keystore kľúč zostávajú blocker, ciphertext sa nemaže |
| Screenshoty | [21 PNG a SHA-256](i25-a-screenshots.json), iba syntetické identity/miesta/cena |
| Full backend / Driver / web regresie v A | NOT RUN; produkčný zdroj týchto produktov nezmenený |

JVM pokrýva výslovné create, write-ahead pred prvým bajtom, storage failure bez POST, tryLock/double tap,
expiry/profile/owner/route reference, epoch/late response, 401 refresh bez POST replay, strict DTO a jeden header,
prázdne listy ako UNKNOWN, GET-only restore, explicitný pôvodný replay, neskoršie odmietnutie bez vymazania neistoty,
per-account AAD, tamper/wrong key/fresh IV a zachovanie poškodeného záznamu.

Reálny relay zahodí až úspešnú Spring201 odpoveď a dočasne preruší list GET. Customer UI neposiela druhý POST,
prepne účet B bez A intentu a overí serverové404 pri pokuse B o A detail. Po návrate A a host process death
zostane pôvodný encrypted key; čítanie samo POST nespustí. Až používateľom potvrdený replay vráti idempotentné201,
potom sa načíta čerstvý detail. SQL overí stále jediný booking/receipt a identický key hash pre oba requesty.
Žiadny business údaj sa v tomto scenári nevkladá/prepisuje SQL. Identity/profily/tarifa vznikajú cez existujúce HTTP fixtures.
Runtime taxido_app, disposable PostgreSQL17.11, Flyway V1–V26, Mailpit1.32.0, lokálny Routes stub; nula live provider calls.

## I25-B

A gate bol uzavretý a pushnutý ako `d7a0121` pred začiatkom B.
[Samostatný B gate](i25-b-gate-results.json): Customer155 JVM (117 pôvodných +16 A +22 B), debug/release/test APK/lint,
Spring BookingList28 + BookingState43 + BookingFulfillment32 a samostatný concurrent cancel/accept1 =104 testov.
Tri API37 UI vykonania, [36 PNG so SHA-256](i25-b-screenshots.json), stateless status/assignment/cancel/history render.
[Reálny Android/Spring výsledok](i25-b-e2e-results.json) znovu vykonal oba A fault testy a dve B metódy:
viac ACTIVE jázd, detail podľa id, committed cancel response loss, serverové CANCELLED, HISTORY po host force-stop,
quote expirácia medzi rekapituláciou a CTA bez POST. [SQL/server dôkaz](i25-b-server-results.json) overil dve
objednávky/dva receipts, jeden SEARCHING a jeden CANCELLED, jediný CANCEL audit. Cancel/accept UI konflikt
je pokrytý JVM, serverový súbeh reálnymi HTTP integračnými testami. Android↔Android súbeh patrí do C.

B UI používa jednu viditeľnú foreground GET slučku5s, backoff10/20/30s, generation a epoch guard.
Testy overili stale odpoveď, terminálne zastavenie, logout/dispose bez obnovenia cudzej selection,
401 bez cancel replay, opaque cursor/dedup a neznámy budúci status bez akcií. Keystore create owner ostáva jediný.

Počas vývoja zlyhal prvý Maven beh na Windows NIO loopback bez ASCII temporary-directory workaround;
overovaný beh s rovnakým nastavením ako A prešiel. Prvý B UI E2E očakával cenu trasy s VIA pri trase bez VIA;
opravený scenár používa potvrdené pickup/VIA/dropoff. Nevznikol žiadny business SQL workaround.

## I25-C

V tomto checkpointe **NOT STARTED / NOT RUN**. Celé I25 zostáva PENDING, kým neprejde skutočný
Customer Android↔Driver Android scenár s AD03 workerom a SQL invariantmi. Historický D1 nie je nový I25-C dôkaz.

## Reprodukcia A

JDK21, SDK37, Docker Linux a vlastný headless AVD `taxido_cust02_api37`, nie osobný AVD.
ASCII alias R: je lokálny toolchain workaround. GRADLE_USER_HOME=C:\Android\Gradle\user-home,
JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=C:\Android. Customer debug loopback18140, Google default-off.

```powershell
cd mobile/customer-android
.\gradlew.bat :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lint :app:assembleDebugAndroidTest
cd ../../backend
& 'C:\Program Files\Git\bin\sh.exe' mvnw -B -ntp '-Dtest=BookingCreationIntegrationTest,BookingReceiptIntegrityIntegrationTest' test
& 'C:\Program Files\Git\bin\sh.exe' mvnw -B -ntp test-compile dependency:build-classpath '-Dmdep.includeScope=test' '-Dmdep.outputFile=target/i25-classpath.txt'
```

V čistom shelli s TAXIDO_D1_TECH=yes a TAXIDO_I25_A_FIXTURE=yes spustiť test-only AndroidCustomerBookingFixture
cez target/test-classes;target/classes a vygenerovaný test classpath. Po ISOLATED_I25_A_READY z koreňa:

```powershell
python -B mobile/customer-android/scripts/run_cust03_a_device.py --serial emulator-5578
```

Secrets idú iba cez stdin do dočasnej no_backup fixture, nikdy adb argumentmi/logmi. Driver APK sa v A nemení.
Device metódy bežia sériovo. Na konci autorizovaný fixture shutdown zruší iba vlastné kontajnery; žiadny Docker prune.
Nový runner neprepisuje historické evidence. Surové logy, APK a privátne fixture sú v ignorovanom .cache/cust03.

## Vizuálna kontrola a otvorené hranice

[Referencie a hash](reference-provenance.json), [porovnanie](../cust03-reference-comparison.md),
[UX](../cust03-booking-experience.md), [API](../../product/android-customer-booking.md),
[recovery/retencia](../../product/android-customer-booking-recovery.md).
Otvorený bol najmä384dp light confirmation a800×384 dark/font200 CTA. C2/Lato sa nemení; chýbajúce confirmation PNG
sa nevydávajú za pixel-perfect návrh. Capture je androidTest synthetic host, produkčné FLAG_SECURE ostáva.
**VISUAL_APPROVAL_PENDING**. Fyzický TalkBack/OEM/Switch Access/autofill je OPEN/NOT RUN.
D2B/D2-LIVE/živé Google/FCM ostávajú BLOCKED, KMP/iOS ON HOLD.

## Vývojové opravy a rollback

Lint odhalil StateFlow.value v syntetickom screenshot hoste; test teraz dostáva explicitný immutable profile snapshot.
Audit storage doplnil rozlíšenie EACCES/unfinished file od absencie; existujúci refresh store sa nemenil.
Natívny permission/key-loss gate prešiel bez vypnutia bezpečnostných pravidiel.
Rollback je koordinovaný revert checkpointu, bez destructive resetu/DB migrácie. Vymazanie app dát/intentu nezruší booking.

## Reprodukcia B

Po rovnakom štarte izolovaného fixture ako A spustiť `mobile/customer-android/scripts/run_cust03_b_device.py --serial emulator-5578`.
Runner vykoná A regresiu aj B, ukladá nové B dôkazy a nemení A checkpoint. Backend testy:
`-Dtest=BookingListIntegrationTest,BookingStateIntegrationTest,BookingFulfillmentIntegrationTest` a
`-Dtest=DispatchAcceptanceIntegrationTest#cancellationRacingAcceptanceHasOneFinalBookingTransition`.
Device presentation: RidePresentationDeviceTest pri720×1600/768×1600/1600×768, density320.
Nové statusy a zoznamy: [produktový kontrakt](../../product/android-customer-ride-status.md).
