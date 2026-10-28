# I23 — presun Driver Android projektu

28. 10. 2026, `dev`, baseline `d263bf5583dec8adbdd6bc4e006d05467171fb19`.
Čistý checkout bol po fetch bezpečne fast-forwardovaný. Bez novej vetvy, worktree, PR alebo Actions.

## Mapa ciest

| Pôvodná cesta | Aktuálna cesta |
|---|---|
| `mobile/android/` | `mobile/driver-android/` |
| `mobile/android/gradlew[.bat]` | `mobile/driver-android/gradlew[.bat]` |
| `mobile/android/scripts/Run-*.ps1` | `mobile/driver-android/scripts/Run-*.ps1` |
| `mobile/android/app/build/outputs/` | `mobile/driver-android/app/build/outputs/` |
| `mobile/android/local.properties` | `mobile/driver-android/local.properties` (ignorovaný) |

Všetkých 110 tracked súborov bolo presunutých cez `git mv`. Driver zdrojové súbory,
manifesty, wrapper, dependency lockfiles a Gradle konfigurácia zostávajú byte-for-byte rovnaké.
Ignorovaný lokálny config bol zachovaný a jeho integrita overená bez vypísania hodnôt.
Git ignore pravidlá už pokrývajú oba Android projekty. `.gitattributes` používa novú cestu
pre byte-for-byte Navigation LICENSE/NOTICE. Repo root je z oboch projektov stále o dve úrovne vyššie.
Run skripty odvodené z `$PSScriptRoot` nepotrebujú zmenu výpočtu repo rootu.

Historické `*-evidence/`, migration audity a legacy inventory zostávajú nezmenené.
Ich staré `mobile/android` cesty označujú pôvodné behy; pri reprodukcii použite túto mapu.
Starý `T:` alebo `U:` alias z historickej evidencie nie je garantovaný alias aktuálneho checkoutu.
Overte jeho cieľ; neprepíšte cudzí alias.

## Build a identita

Predtým: `cd mobile/android`. Teraz: `cd mobile/driver-android`.

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lint :app:assembleDebugAndroidTest
.\gradlew.bat :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=eu.taxido.mobile.MN01UiDeviceSuite'
```

Android Studio otvára samostatný adresár `mobile/driver-android`.
Driver release `eu.taxido.mobile`, debug `eu.taxido.mobile.debug`, Kotlin namespace,
komponenty, Keystore aliasy, šifrované no-backup command stores, Firebase a Navigation identita sa nemenia.
Release je stále unsigned; produkčné signing/Play nie je lokálny build gate.
D1 launcher `backend/demo/Run-D1.ps1` používa nový wrapper, properties a device launcher.
Staging príklad smeruje iba do Driver properties. D2B / D2-LIVE zostáva **BLOCKED**.

## Migračný gate

Customer implementácia smie začať až po overení Driver presunu: debug/release, pôvodné JVM,
lint, wrapper integrity, dostupná API37 instrumentation, skriptové cesty a D1/D2 smoke.
Nové výsledky a každý neúspešný pokus patria do samostatnej I23 evidencie; historický PASS
sa nesmie použiť ako nový výsledok. Aktuálny stav je v [I23 evidencii](android-customer-evidence/README.md).

Nový migračný gate PASS: forced debug/release/test APK/lint, 139 JVM (0/0/0),
20 API37 UI/security (0/0/0), APK manifest/DEX/signing audit, D2 21 tests a fresh
D1 React + Driver Android + Spring/PostgreSQL E2E. Prvý prekrytý device pokus bol FAIL;
finálne sériové UI a D1 behy prešli. Live provider/fyzické gates zostávajú neoverené.

Po migračnom commite I23 doplnilo MD02 host test launcher: post-reboot non-secure
keyguard dismissal, bounded authenticated-UI readiness a priamy no-auto-FGS check pred
instrumentation. I20 launcher má explicitný suite pôvodných šiestich auth/UI/Keystore testov,
aby nespúšťal neskoršie live feature tests bez ich fixtures. Driver runtime, manifesty, identity, test assertions a build/lockfiles sa nemenia.
Presný vývojový FAIL a nový same-fixture recovery aj následný fresh neprerušený Full PASS sú v I23 evidencii.
