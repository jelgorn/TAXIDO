# CUST-AP01 — technická a vizuálna evidencia

29. 10. 2026. Baseline aj čerstvo fetchované origin/dev: `b7a45fc62d9aed0cf23981804dae139cca85cca2`.
Práca priamo na `dev`, bez branche/worktree/PR/Actions/reset/force push.
Konečný verdikt uvádza [gate-results.json](gate-results.json). **VISUAL_APPROVAL_PENDING** a fyzická accessibility OPEN
ostávajú nezávislé od technického výsledku. Historické I23/I24/DS-01/CUST-01/CUST-02 dôkazy sa nemenia.

## Čo bolo nahradené

Login, Register, Verify Email, Reset Request, Reset Confirm, Profile Onboarding, Detail a Edit sú nové kompozície.
Shell ich renderuje priamo v C2/Lato; LegacyPresentation ani CustomerTheme už nemajú produkčný ani testový konzument
a boli odstránené. Home/Route/Quote a ich vlastníci zostali zachovaní. Detaily:
[Account](../cust-ap01-account-experience.md), [Profile](../cust-ap01-profile-experience.md),
[bezpečnosť/navigácia](../cust-ap01-security-navigation.md), [referenčné porovnanie](../cust-ap01-reference-comparison.md).

## Overenia

| Gate | Evidencia / výsledok |
|---|---|
| Gradle wrapper JAR a pripnutý distribučný ZIP, oba projekty | [wrapper-results.json](wrapper-results.json), PASS |
| DS-01 generator --check, originály, fonty/glyphy, 58 contrast pairs | PASS; bez prepisu starej evidencie |
| Customer debug + unsigned release + test APK | PASS |
| Customer lint | 0 errors / 3 pôvodné version/icon warnings |
| Customer JVM | [jvm-results.json](jvm-results.json), 117 / 0 failures / 0 errors / 0 skips; pôvodných97 + nových20 |
| API37 screenshot/regresná matica | [device-results.json](device-results.json), jednotlivé skutočné počty a SHA-256 PNG |
| Dodatočné Profile Back/busy, IME Next/Back, TextField readOnly/disabled/error | [supplemental-device-results.json](supplemental-device-results.json) |
| Skutočný I23 Android/Spring/PostgreSQL/Mailpit | [device](i23-e2e-results.json), [server](i23-server-results.json) |
| Skutočný I24 Android/Spring/PostgreSQL Pricing | [device](i24-e2e-results.json), [server](i24-server-results.json) |
| Úzky existujúci backend bearer kontrakt | AndroidAuthenticationHttpIntegrationTest: 1 / 0 failures / 0 errors / 0 skips |
| Auth/Keystore/transport/repository/route source integrity, Lato v APK | [scope-results.json](scope-results.json), PASS |
| Driver UID/private storage izolácia | PASS na izolovanom emulátore; nový Driver test install, žiadny osobný AVD |
| Plné backend/Driver/web regresie | **NOT RUN**, bez produkčného dopadu |
| Fyzický TalkBack/OEM/Switch Access/autofill | **OPEN / NOT RUN**; emulator semantics nie je náhrada |
| Live Google/D2B/D2-LIVE | **BLOCKED** |
| I25/CUST-03, KMP/iOS | **NOT IMPLEMENTED / ON HOLD** |

JVM testy dopĺňajú čisto odvodené presentation meanings, skutočný ViewModel submit/resend/reset,
field errors, celý paste kódu, generic202, busy/429, Back a vyčistenie credential vstupov,
presný onboarding404, load/edit/cancel/unchanged save, changed-only PATCH, loss/GET reconciliation a epoch fencing.
Pôvodné assertions auth/role/logout/account switch/route/quote/crypto zostali zachované.
Device tests overujú password visibility cez native password semantics, bez zachytenia vyplneného hesla.

## Skutočné E2E

Pôvodné dve I23 metódy prešli cez nový Account/Profile UI: registrácia syntetického účtu, skutočne doručený
Mailpit kód, verify, login, serverové `/me` CUSTOMER, presný absent-profile onboarding, POST/PATCH, recreate,
landscape/portrait, foreground revalidation, host force-stop s novým PID a rotovaným ciphertextom,
serverový reload profilu, logout/revokované refresh families a switch bez pôvodného PII.

Nový recovery scenár vykonáva wrong-password login, PATCH response loss po skutočnom commite, GET-only reconciliation,
cancel bez PATCH, potvrdenú zmenu jazyka, logout response loss + explicitný serverom potvrdený retry,
POST response loss pre druhý účet, invalid reset token a skutočný doručený reset token, nové heslo/login,
invalid verification a štyri explicitné resend pokusy s reálnou Spring429. Po ďalšom skutočnom process death
sa kontroluje serverový telefón/jazyk. Nakoniec relay drží odpoveď úspešného refreshu po commite,
host zabije proces a nový klient musí odmietnuť ROTATING credential bez druhého refresh POST.
Receipt obsahuje iba booleany/počty/PID. Token/kód pochádza len z autorizovanej izolovanej Mailpit fixture.

Spring beží nad disposable PostgreSQL17.11, Flyway V1–V26 a runtime taxido_app, Mailpit1.32.0.
SQL kontroluje iba výsledky profilu/roles; žiadny profil alebo credential nevzniká tokenovým SQL bypassom.
Test-only relay/control nie je produkčný endpoint ani súčasť release APK/JAR. Odmietnuté credentials,
potvrdený logout, local-only a neznámy logout ostávajú odlíšené. Žiadny business POST sa automaticky neopakuje.
I24 používa pôvodné cenové/TTL/loss/recovery assertions, šesť explicitných quote POST a nulový booking POST.

## Screenshot matrix a review

168 nových PNG má samostatný manifest. Osem screenov × light/dark × font100/font200 × 360/384 dp/landscape,
pri font200 navyše dostupné spodné akcie. Doplnky: input validation, loading, dlhý e-mail/meno/chyba,
verify429, save-unconfirmed, logout-unconfirmed a skutočná softvérová IME. Obsah je iba syntetický;
žiadny password alebo reset token. Produkčný FLAG_SECURE nebol vypnutý.

Otvorené boli najmä [Login light384](cust-ap01-384x800-login-light-font100.png),
[Profile detail dark200](cust-ap01-384x800-detail-dark-font200.png),
[Profile edit](cust-ap01-384x800-edit-light-font100.png),
[landscape Register actions](cust-ap01-800x384-register-light-font200-actions.png)
a [register IME](cust-ap01-384x800-register-ime-font200.png).
Kompozície používajú pôvodné tokeny a 04C hierarchy, nie vymyslený pixel-perfect Account návrh.
[Hash pôvodných podkladov](reference-provenance.json). Dizajnérsky sign-off, fyzické accessibility a live provider gates sú otvorené.

## Reprodukcia

JDK21, SDK37, Docker Linux, oddelený AVD `taxido_cust02_api37` a ASCII alias checkoutu R:.
`GRADLE_USER_HOME=C:\Android\Gradle\user-home`, `JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=C:\Android`.
Ignorované Customer local.properties: presný loopback `http://127.0.0.1:18140`, Google vypnuté, release bez keys.

```powershell
python -B docs/design/generate_ds01.py --check
python -B docs/design/audit_ds01.py
cd mobile/customer-android
.\gradlew.bat :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lint :app:assembleDebugAndroidTest
cd ../..
python -B mobile/customer-android/scripts/run_cust_ap01_device.py --serial emulator-5578
```

Offline runner beží sériovo, kontroluje AVD/API, nastaví viewport/font/orientáciu/IME a vypne externú sieť.
Následne obnoví dočasné nastavenia. Úplná aktuálna AccountProfileDeviceTest obsahuje aj doplnený profilový Back test;
manifest uvádza počty skutočne vykonaných behov, nie očakávaný nový súčet pre budúce spustenie.

Pre I23 zostáva [existujúci fixture runbook](../../product/android-customer-foundation.md#reálne-e2e),
`AndroidCustomerDeviceFixture` + nová `Run-AccountProfileDeviceGate.ps1 -FixtureFile ... -Serial emulator-5578`.
Po autorizovanom shutdown a uvoľnení portov spustiť pôvodnú `Run-RouteDeviceGate.ps1 -Serial emulator-5578`.
Device gates jednej inštalácie bežia výlučne sériovo. Privátna fixture ide stdin do no_backup, nikdy argv/log.
Každý E2E potrebuje fresh disposable fixture; neprítomná fixture alebo neúplný beh nie je PASS.

## Vývojové zlyhania a opravy

- Prvá device séria: disabled TextField nemá SetText action; nový regresný selector opravený na native disabled/error node.
- Prvá IME/Back kontrola: duplicitná Compose isImeVisible podmienka mohla spotrebovať ďalší Back po native IME.
  Zostalo natívne IME-first správanie a samostatná screen Back politika; finálna kontrola prešla.
- Prvý recovery test očakával odmietnutie retry logout. Audit potvrdil existujúci idempotentný refresh-only logout204;
  opravené bolo nové testové očakávanie, produkčný server/session sa nemenil. Fresh úplný recovery beh prešiel.
- Prvý I24 beh čakal na odstránený text „dočasné rozhranie“. Zmenil sa iba selector na nový onboarding;
  pôvodné price/TTL/loss/epoch/POST-count assertions sa nemenili.

## Rollback a ďalšie kroky

Koordinovaný revert implementačného commitu obnoví pôvodnú prezentáciu, bez DB/credential resetu alebo force push.
I25 zostáva samostatný krok: fresh quote + explicitné CASH potvrdenie, durable account-bound idempotency intent,
bezpečný unknown-submission recovery, ACTIVE/HISTORY/CANCEL a Customer↔Driver full ride E2E.
Žiadna z týchto funkcií nevznikla v CUST-AP01. Žiadne KMP/iOS moduly ani nové backend migrácie/controllery.
