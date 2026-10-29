# DS-01-A — skutočná evidencia komponentového pilotu

29. 10. 2026 · **DS01_A_TECHNICAL_PASS**, nie schválenie nových obrazoviek.
[Strojové výsledky a 84 screenshot hashes](gate-results.json),
[kontrast](contrast-results.json), [font provenance/licencia](font-provenance.json),
[fyzická prítomnosť fontov/licencie v APK](apk-font-checks.json).

## Git a zdroj

Práca prebehla v skutočnom TAXIDO checkoute, nie v ScandiTrack.
Čistý dev `0133c3b9f3bb9c84273c1fb446f454effc8dafdf` bol po overení originu
a fetch fast-forwardovaný na `a3ec6970baf124b52d45932a7ec56ce0c3a1a7f4`.
Importný commit: `4eff7ac13e83ccfc33594de609d68a5ea86020d3`.
Implementačný commit je samostatný nasledujúci commit; jeho SHA uvádza Git,
aby evidencia neobsahovala nepravdivý samoodkazujúci hash.
Bez novej branche/worktree/PR/Actions; workflow sú len manual a PR do main,
push dev ich nespúšťa.

Skutočný zdroj bol používateľov lokálny TAXIDO-05-Developer-Handoff-Pack.zip,
nie nenájdený názov TAXIDO-DS00-Handoff-Ready.zip. Oba originálne súbory však
majú presne požadované SHA-256; import zachoval každý byte.
[Hashy, architektúra a odchýlky](../ds01-token-architecture.md).

## Vykonané gates

| Gate | Skutočný finálny výsledok |
|---|---|
| Strict UTF-8, JSON, oba zdrojové SHA-256 | PASS |
| Generované CSS/Kotlin mapping parity | PASS |
| Token kontrast | 58 pilotných párov PASS; 7 z 8 reference line/host párov odmietnutých pre interakčný border |
| Lato glyphy | Regular/Bold, slovenské veľké/malé znaky, euro a číslice PASS |
| Fonty v artefaktoch | Oba TTF + OFL v oboch debug aj unsigned release APK; 12 hash porovnaní PASS |
| Web typecheck/lint/build | PASS, Node24.22.1 / npm10.9.0 |
| Web unit | 565 PASS, vrátane 5 nových Button testov |
| Web komponentový browser | 19 PASS; skutočný Tab/Enter/Space, busy/disabled, hover/pressed, min target, overflow, reduced motion, axe |
| Web renderovaný font | CDP potvrdzuje custom Lato-Bold; žiadne iba deklarované font-family tvrdenie |
| Web computed contrast | 36 skutočne renderovaných Button párov pre default/hover/pressed, obe témy, vrátane disabled/loading |
| Web existujúci browser | 314 PASS; auth/booking/driver/dispatch/maps fixtures |
| Customer debug/release/JVM/lint/test APK | PASS; 80 JVM, 0 failures/errors/skipped; lint 0 errors / 3 warnings |
| Driver debug/release/JVM/lint/test APK | PASS; 140 JVM, 0 failures/errors/skipped; lint 0 errors / 3 warnings |
| Customer nové komponentové device | 3 testy na360dp +3 na384dp +1 landscape/OS200% =7 PASS |
| Customer existujúce UI/security | I23 CustomerUiSuite5 + I24 RouteUiDeviceTest5 =10 PASS |
| Driver nové komponentové device | 3 testy na360dp +3 na384dp +1 landscape/OS200% =7 PASS |
| Driver existujúce UI/security | 19 PASS: Login, Driver, ActiveRide, Notification, Shift, Navigation, SecureStorage |
| Diff izolácia | Existujúce runtime/auth/API/provider/manifest/Gradle/lockfile zdroje nezmenené |
| Backend verify / real Spring / D1 Full | NOT RUN — nepoužitý izolovaný UI pilot, bez backend/business zmien |
| Fyzický TalkBack/OEM a live provideri | NOT RUN; emulator semantics/keyboard nie sú fyzický certifikačný gate |

Android JVM počty zahŕňajú všetkých pôvodných79 Customer a139 Driver testov.
Driver device19 nie je I20/I21/I22/MD01/MD02/MN01 Full ani fyzický GPS gate.
Platformový GPS permission/sample test sa v tomto UI pilote nespúšťal.
Pôvodné assertions, timeouty a fixture testy neboli menené ani oslabované.

## Kontrast a accessibility

Bežný text prah4,5:1, relevantný netextový indikátor3:1. Najnižší z58 pilotných
párov je light warning/warningBg **5,3643:1**.
Reference line/surface **1,5318 light / 2,7140 dark** nestačí ako interakčný border;
implementácia aliasuje border na reference muted a pôvodný JSON nemení.
Reference line/page dark3,041 prejde, no nedokazuje bezpečnosť na ostatných surfaces.
Nie je tu zavádzajúci globálny PASS všetkých farieb alebo budúcich obrazoviek.

Web axe nemal vo fixture žiadnu poruchu; native testy overujú button/focus/disabled/
stateDescription semantics a48dp target. Testované text scaling100/200%;
web má aj200% CSS zoom reflow test. Toto nie je samostatný manuálny test browser
toolbar zoom. Android landscape používa skutočnú OS orientáciu a font_scale2;
portrait matica používa Compose Density fontScale1/2 na skutočných360/384dp viewportoch.
Mapy, sheet/IME, celé auth/booking obrazovky ani fyzický TalkBack sa týmto nesankcionujú.

## Screenshoty a vizuálna kontrola

- [Web1440 light100%](web/1440-light-100.png), [web390 dark200%](web/390-dark-200.png).
- [Customer384dp dark200% focus](customer-android/ds01-dark-384-200-focus.png).
- [Driver360dp light disabled](driver-android/ds01-light-360-100-disabled.png).
- [Driver landscape/OS200% dark](driver-android/ds01-landscape-200-dark.png).

Web:4 šírky ×2 témy ×2 text scales =16 full-page snímok; každá obsahuje
default, reálny keyboard focus, loading, disabled a všetky varianty.
Každá APK:2 šírky ×2 témy ×2 font scales ×4 stavy =32 portrait snímok
+2 landscape light/dark =34. Spolu84.
Kontrolované reprezentatívne light/dark/200%/landscape snímky nemajú orezané
ovládanie; dlhý text rastie alebo je dostupný scrollom.
Ide o syntetické komponentové test hosty, nie produkčné FLAG_SECURE okná.

**VISUAL_REFERENCE_MISSING:** 03M/03N/03O/04A–04C HTML/PNG.
Nedeklaruje sa pixelová zhoda celých obrazoviek ani ich vizuálne schválenie.

## Reprodukcia

Bez nových dependencies. JDK21, Android SDK37, existujúci Gradle wrapper/lockfiles.
Na Windows bol pre Unicode checkout použitý voľný ASCII subst aliasT: na tento
checkout, `GRADLE_USER_HOME=C:\Android\Gradle\user-home`,
`ANDROID_HOME=C:\Android\Sdk` a
`JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=C:\Android`.
Neobsadiť cudzí alias. Použiť Node24 zodpovedajúci package.json, nie systémový Node22.

Z koreňa:

```powershell
python -B docs/design/generate_ds01.py --check
python -B docs/design/audit_ds01.py
```

Z web:

```powershell
npm run typecheck
npm run lint
npm run test
npm run build
npm run test:components
npm run test:browser
```

Komponentová fixture je len dev entry `/fixtures/design-system.html`.
`playwright.components.config.ts` spúšťa vlastný loopback Vite4175; štandardný
browser gate používa production preview4173. Fixture odmieta externé aj API requesty.
Existujúce browser testy regenerujú historické evidence; tie boli po behu obnovené
byte-for-byte, do DS-01 patria iba nové screenshoty.

V každom mobile projekte:

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lint :app:assembleDebugAndroidTest --console=plain
```

Device host používa vlastný emulator `taxido_ds01_api37` na5576 zo
`system-images;android-37.0;default;x86_64`, súbory iba v ignorovanom
`.cache/ds01`. Vytvoriť cez avdmanager s vlastným ANDROID_AVD_HOME a path,
spustiť headless/no-snapshot; neovládať používateľov ScandiTrack AVD.
Wi-Fi aj mobile data sú vypnuté. API37 emulátorový profil neobsahuje live credentials.
Customer má prázdny API base. Pre pôvodný Driver NotificationUi test je potrebný
iba ignorovaný `taxido.debug.baseUrl=http://127.0.0.1:18130`; Firebase/Google keys
ostávajú prázdne. Žiadny backend netreba spustiť. SDK cestu poskytuje ANDROID_HOME.
Bez existujúceho local.properties vytvoriť len tento testový vstup a po behu ho
odstrániť; nikdy neprepisovať cudziu konfiguráciu.

Z koreňa, device gates sériovo:

```powershell
python -B docs/design/run_ds01_device.py --serial emulator-5576 --product customer
python -B docs/design/run_ds01_device.py --serial emulator-5576 --product driver
```

Host kontroluje meno vlastného AVD, kladný OK(n tests), prenáša iba ds01 PNG
a zapisuje sanitizované výsledky. Raw syntetické instrumentation logy sú iba v
ignorovanom .cache/ds01; nejde o credentials ani provider response traces.

## Vývojové neúspechy

V gate-results.json sú priznané prvé FAIL/ERROR: whitespace loading mena,
nesprávna focus modality v testoch, starší test APK bez novej triedy, Driver
NotificationUi bez požadovaného loopback configu, PropertyEscape dočasného SDK
property a stale lint report, shadowed document názov vo font-proof teste.
Finálne behy vyššie sú úspešné. Lint analysis/report sa po oprave lokálneho
configu vykonali znovu; žiadny lint baseline/suppress alebo test skip nevznikol.

## Rollback a ďalší rez

Vrátiť iba implementačný commit; referenčný import môže ostať. Žiadna migrácia
DB, session/Keystore/pending formátu ani provider konfigurácie v runtime zdrojoch.
[Komponentové kontrakty](../ds01-component-contracts.md).

Nasleduje **CUST-01: kompletný nový Customer navigačný shell a map-first Home**.
Staré generické obrazovky ešte neboli prestavané. CUST-01 musí zachovať existujúce
ViewModel/repository/security hranice a dostať vlastné screen screenshot/a11y schválenie.
I25 TODO, D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD. Žiadne Google/Firebase live volanie.
