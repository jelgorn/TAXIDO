# I23 — evidencia oddelených Android aplikácií

28. 10. 2026, `dev`, baseline `d263bf5583dec8adbdd6bc4e006d05467171fb19`.
Čistý checkout bol po fetch fast-forwardovaný z `62e1a81`. Bez novej vetvy/worktree/PR/Actions,
force push alebo reset. Migračný commit: `d507384`. **I23 technický gate: PASS.** Finálny samostatný MD02 Full aj jediný úplný backend verify prešli.
Surové logy/APK/config/manifests sú ignorované v `.cache/i23` a build adresároch.
[Strojové výsledky](gate-results.json), [presun](../android-app-directory-migration.md),
[build/E2E](../android-customer-foundation.md), [auth](../android-customer-authentication.md),
[profil](../android-customer-profile.md).

## Nové výsledky — iba skutočne vykonané behy

| Gate | Výsledok |
|---|---|
| Driver baseline debug/release/test APK/lint | PASS, forced `--rerun-tasks`, 134 vykonaných úloh |
| Driver po presune debug/release/test APK/lint | PASS, forced 134 úloh; lint 0 errors / 2 warnings |
| Driver JVM pred aj po presune | PASS, 139 / 0 failures / 0 errors / 0 skips |
| Gradle wrapper JAR a distribučný ZIP/pin | PASS, oba projekty; oficiálne Gradle SHA256 |
| `git mv`, 110 tracked blobs pri presune | PASS, byte-for-byte; ignorovaný Driver local.properties zachovaný bez logovania hodnôt |
| Driver runtime/build/manifest/Keystore identity | PASS, bez zmeny; neskôr upravený I20/MD02 test launchery, nie runtime ani assertions |
| Driver API37 samostatná UI/security suite | PASS, 20 / 0 failures / 0 errors / 0 skips |
| Driver I20 auth/Keystore/process death/logout | PASS, explicitný pôvodný suite6 / 0 failures / 0 errors / 0 skips + host markers/restart/logout retry |
| Driver I21 Full | PASS, pôvodný connected suite aj pending process-death / GET-only bootstrap |
| Driver I22 Full | PASS, prepare a recovery nad MD02-compatible reálnou fixture |
| Driver MD01 Full | PASS, main/UI/recovery a lokálny FCM kontrakt; nie live Firebase |
| Driver MD02 Full | PASS, finálny fresh neprerušený Full: main1 + force-stop / Task Manager / abrupt kill / reboot / permission revoke5 |
| Driver MN01 Android/Spring | PASS, pôvodný fake Navigation adapter gate; žiadny Google live route |
| D1 cross-client po presune | PASS, 1 React + Driver Android + Spring/PostgreSQL; lokálni provideri |
| D2 preflight Python | PASS, 21 pred a 21 po presune |
| D2 prázdne staging príklady | Očakávaný BLOCKED / exit2 |
| D2 lokálny PostgreSQL TLS/grants | PASS, disposable DB, V1–V26, read-only runtime check |
| Customer debug/release/test APK/lint | PASS; lint 0 errors / 3 version/icon warnings; release unsigned |
| Customer JVM | PASS, 50 / 0 failures / 0 errors / 0 skips |
| Customer API37 UI/Keystore na384dp | PASS, 5 / 0 failures / 0 errors / 0 skips; dark / 200 % Compose font |
| Customer Android/Spring/PostgreSQL/Mailpit | PASS, 2 instrumentation metódy + skutočný host process-death / rotácia ciphertextu |
| Customer UID/private-storage izolácia | PASS, rozdielne UID, Customer nemôže čítať Driver no_backup, Driver súbory ostali nezmenené |
| Customer device PII/credential log scan | PASS; syntetické identity, password, control key, mená, telefón a JSON/bearer token signatures neprítomné |
| Oba APK manifest/DEX/signing audit | PASS, rozdielne app IDs, správne komponenty, debug podpisy / unsigned release |
| Customer release dependency audit | PASS, bez Firebase/Navigation/Driver classes, bez GPS/FGS/notification permissions a bez test fixtures |
| Backend `sh mvnw -B -ntp verify` | PASS, jeden úplný fresh beh: 1 913 / 0 failures / 0 errors / 0 skips; JAR/repackage PASS |
| Web typecheck/lint/build | PASS, Node24.22.1 |
| Web unit/browser | PASS, 560 / 314; štandardné browser kontrakty, reálny cross-client dôkaz je samostatný D1 |
| Historické evidence / V1–V26 / backend a web production kód | PASS, nezmenené; 36 browser-generovaných historických súborov obnovených |
| KMP/shared/iOS moduly | Nevytvorené |
| D2B / D2-LIVE | BLOCKED |

Customer JVM: AccountHttp6, AuthRepository21, role guard2, crypto5, MobileHttp10, profile6 =50.
Pokryté sú202/204/200/201, 401/403/404/409/429/503, invalid token/DTO, rotation/single-flight,
process-death bootstrap, pending logout/response loss, account switch, role revocation pri RESUME,
profile ownership, PATCH omission, stale profile a read-only reconciliation bez mutation replay.
Transport epoch floor odmieta aj oneskorený enqueue po zrušení účtu; po logout sa nový anonymous epoch dá použiť.
ViewModel a render rovnako kontrolujú epoch profilu, nielen úspešný HTTP výsledok.

## Čo skutočne urobil Customer E2E

Android UI otvoril registráciu a zaregistroval nový syntetický účet. Test prečítal skutočný kód
zo správy doručenej SMTP do Mailpit a vložil ho do UI. Login použil mobile bearer, `/me` potvrdil
CUSTOMER a accountId. GET profilu404 bol onboarding. UI vytvoril a upravil profil cez HTTP,
SQL iba prečítal invarianty jednej PostgreSQL row a role. Test vykonal Activity recreate,
skutočnú landscape/portrait orientáciu, background/RESUME a opäť načítal profil.
Host nahradil skutočný proces cez force-stop/relaunch, overil odlišný PID a rotovaný encrypted
credential súbor. Druhý instrumentation proces obnovil session aj profil zo Springu, odhlásil účet,
overil serverové revoked families a prepol na druhý účet bez starého profilu.
Oba APK boli súčasne nainštalované. Customer nedostal prístup k Driver private storage a nezmenil jeho súbory.

Spring bežal nad disposable PostgreSQL17.11, Flyway V1–V26 a runtime taxido_app.
Mailpit1.32.0 nie je živé SMTP delivery. Žiadny customer business údaj nevznikol priamym SQL.
Nový test-only control server/fixture nie je v produkčnom JAR/APK. Produkčný klient nepozná Mailpit ani SQL.

## Vývojové FAIL / ERROR a opravy

- Prvý Driver build bez dokumentovaného JDK workaroundu: ERROR loopback connection.
  Finálny fresh baseline aj presun PASS s krátkym NIO temp adresárom a overeným V: aliasom.
  Existujúci U: patril inému adresáru a nebol zmenený.
- Prvý súbeh UI/D1 device behov: FAIL z interferencie pri inštalácii/instrumentation.
  Finálne samostatné sériové UI20 a D1 behy PASS. Ďalšie device gates sa vykonávali sériovo.
- Prvý Customer compile: ERROR nepodporovaný Kotlin String.strip; opravené na ekvivalent
  Java Character.isWhitespace trim. Nasledovali skutočné úspešné build/JVM/lint/device behy.
- MD02 prvý main na starom read-only AVD: FAIL locked new-GPS receipt. Fresh samostatný API37
  AVD a fresh disposable fixture prešli rovnakým main testom bez oslabenia assertions.
- MD02 dva reboot instrumentation UI timeouty a následný bounded normal-UI timeout: FAIL.
  Post-reboot keyguard zakrýval autentifikovanú Activity; pri cleanup obnovení lock nastavenia
  sa UI objavilo. Test launcher dostal explicitný non-secure emulator MENU dismissal,
  bounded authenticated-UI readiness a nový priamy zákaz automatického FGS po boote.
  Driver runtime, tests/assertions, credentials a identity zostali nezmenené.
  Pôvodný SystemStopsOnly režim najprv skontroloval PASS main invarianty na tej istej fixture,
  potom nanovo prešiel force-stop, Task Manager stop, abrupt kill, reboot aj permission revoke.
  Tento zložený medzivýsledok následne nahradil ďalší fresh **jediný neprerušený Full PASS**
  nad novou disposable fixture. Všetkých6 fáz prešlo aj finálny privacy scan.
  Žiadny historický výsledok sa nezamieňa za tieto nové behy.

- Prvý I20 launcher po rozšírení Driver codebase spustil nefiltrovaných32 prípadov:
  FAIL, 11 failures (10 chýbajúcich neskorších feature fixtures/assumptions a 1 permission-start-state
  assertion), 0 errors/skips podľa skutočného XML. Tieto prípady sa neprezentujú ako SKIP/PASS.
  Launcher teraz explicitne používa I20DeviceSuite pôvodných6 testov. Ostatné feature suites
  majú vyššie vlastné nové výsledky, nezávislé fixtures a nezmenené assertions/rate limits.

## UI vizuálna kontrola a hranice

[Registrácia light384dp](registration-light-384dp.png),
[profil dark200 %384dp](profile-dark-200percent-384dp.png),
[scroll profilu dark200 %](profile-dark-200percent-scroll-384dp.png).
Sú to **izolované Compose formulárové test vykreslenia** s prázdnymi/syntetickými údajmi,
nie screenshoty produkčného FLAG_SECURE okna ani náhrada skutočného Spring E2E.
200 % sa overovalo cez Compose Density fontScale2, viewport1008px pri420dpi =384dp.

NEOVERENÉ: fyzický/OEM Android, hardware-backed/StrongBox, skutočný TalkBack/IME,
API26–36 runtime parita, fyzické GPS/Doze/battery, živé Google/Firebase/SMTP,
produkčný HTTPS a signing/Play. D2B / D2-LIVE zostáva BLOCKED: hosting/HTTPS,
schválené ADMIN provisioning, provideri, SMTP, fyzické zariadenia a release gates.
Žiadne platené/live provider volanie. Customer I23 nepotrebuje Google ani Firebase.
Rozpracovaný profil sa po RESUME znovu načíta zo servera; nejde o offline draft sync.
Manuálny e-mailový reset token je podporovaný; verified App Links/OAuth nie sú implementované.
I24: mapa/adresy/pickup/VIA/dropoff a server quote. I25: booking/história/cancel/recovery.

Reprodukcia: [Customer foundation](../android-customer-foundation.md),
[Driver mapa ciest](../android-app-directory-migration.md) a pôvodné I20/I21/I22/MD01/MD02/MN01 runbooky
s aktuálnou cestou mobile/driver-android. Každý live suite vyžaduje vlastnú fixture; neprítomná fixture nie je PASS.

Cleanup: test emulátory boli zastavené a I20 privátne host manifests odstránené.
Automatická tool policy odmietla rekurzívne odstránenie overeného vlastného AVD adresára
`.cache/i23/avd` (iba „blocked by policy“); dáta sú ignorované Gitom a zostávajú lokálne.
Ten istý vlastný AVD bol znovu spustený iba na finálny MD02 Full gate a potom opäť zastavený.
Fixture servers/kontajnery majú vlastný cleanup; žiadny globálny Docker prune ani zásah do cudzích DB.
