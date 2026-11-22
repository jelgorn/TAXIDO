# CUST-01 — Customer shell/Home evidencia

Baseline: `dev` / `cc3b414fca3ae23ff75e60953109b44422ca8b2f`, 29. 10. 2026.
**Technický gate PASS; VISUAL_APPROVAL_PENDING.** Celá Customer aplikácia nemá finálne UI.
Pôvodné DS-01 výsledky sa nemenia. [Implementácia](../cust01-customer-shell.md),
[navigačný kontrakt](../cust01-navigation-contract.md), [strojové gates](gate-results.json).

## Finálne gates

| Gate | Výsledok |
|---|---|
| Wrapper | PASS, SHA-256 porovnané s oficiálnym Gradle 9.6.1 wrapper checksum |
| DS-01 generator --check a nemenné reference SHA | PASS |
| Customer assembleDebug / assembleRelease | PASS; release unsigned a bez provider konfigurácie |
| Customer lint | PASS, 0 errors / 3 pôvodné warnings (verzie Gradle/AGP a launcher icon) |
| Customer JVM | 88 PASS = všetkých pôvodných 80 + 8 navigačných; 0 failures/errors/skipped |
| CUST-01 API 37 | 5 metód × 3 konfigurácie = 15 úspešných vykonaní |
| DS-01 API 37 regresia | 3 komponentové metódy × 2 šírky + 1 systémová landscape/font200 = 7 PASS |
| I23 UI/Keystore | 5 PASS, assertions zachované |
| I24 route/quote UI | 5 PASS, assertions zachované |
| Skutočný I23 Android/Spring/PostgreSQL/Mailpit | 2 fázy PASS, recreate/rotation/resume, serverový profil, skutočný process death, rotácia refresh credential, logout/account switch |
| Skutočný I24 Android/Spring/PostgreSQL | 2 fázy PASS, autoritatívne ceny ECONOMY/BUSINESS, TTL/invalidácia/error/loss/no-retry, nový PID a prázdny citlivý draft |
| Home → Profile → Route → quote → Home | PASS v reálnom I24, rovnaké quote ID po Home/sheet/Profile návrate, bez prídavného POST |
| Booking POST | **0** podľa kontrolného servera; žiadna booking implementácia |
| Driver | Produkčný zdroj nezmenený; rozdielne UID, odmietnutý prístup Customer do Driver stores, pred/po hashes stores identické |
| Plná Driver/backend/web regresia | NOT RUN: bez preukázaného zdrojového dopadu; backend test fixture kompilovaná/spustená |
| Google Maps/Places live, D2B/D2-LIVE | BLOCKED / NEOVERENÉ; žiadny live provider PASS |
| Fyzický TalkBack/OEM/predictive back animation | NEOVERENÉ; automatizované semantické/klávesnicové/IME/Back kontroly PASS |

Podrobné výsledky: [device](device-results.json), [I23 E2E](i23-e2e-results.json),
[I24 E2E](i24-e2e-results.json). API 37: spolu 32 UI/regresných vykonaní + 4 reálne E2E fázy.
I24 potvrdených 6 quote POST patrí k pôvodným explicitným error/TTL/response-loss scenárom;
Home a panel tento počet nezvyšujú. Google map gate sa overil aj s configured test vstupom,
ale bez aktivácie SDK; to nedokazuje tiles, bounds ani live attribution.

## Screenshot matrix

69 PNG z izolovaného `createComposeRule` hostu; žiadna zmena produkčného FLAG_SECURE.
Iba syntetické dáta. Host skladá skutočný CustomerAppShell, Home, sheet a mapový fallback.
Profile/Route capture používajú syntetické obsahové sloty na dôkaz wrappera/navigácie/IME;
skutočné legacy formuláre a serverové dáta overujú samostatné pôvodné UI a reálne E2E testy.

| Okno emulátora (dp; safe insets sa odpočítajú v layoute) | Home | Ostatné |
|---|---|---|
| 360 × 800 portrait | light/dark × font100/200 × collapsed/expanded | keyboard focus, Profile, Route IME, 7 session states, default-off, dark200 recovery a backend NOT_CONFIGURED |
| 384 × 800 portrait | light/dark × font100/200 × collapsed/expanded | rovnaké stavy |
| 800 × 384 landscape | light/dark × font100/200 × collapsed/expanded | rovnaké stavy; OS font_scale=2; samostatná DS-01 kontrola reálneho systémového fontu |

Ukážky: [360 light](cust01-360x800-home-light-font100-collapsed-not-configured.png),
[384 dark](cust01-384x800-home-dark-font100-collapsed-not-configured.png),
[expanded dark200](cust01-360x800-home-dark-font200-expanded-not-configured.png),
[landscape200](cust01-800x384-home-light-font200-collapsed-not-configured.png),
[logout recovery](cust01-800x384-recovery-logout_unconfirmed-dark-font200.png).

Každý PNG má v [device-results.json](device-results.json) samostatný SHA-256 a verdict:
FUNCTIONAL_PASS (testovaný UI rozsah), accessibility NEOVERENÉ pre fyzický TalkBack
(automatizované checks PASS), visualReferenceMatch PENDING a liveProvider BLOCKED.
Žiadny screenshot sa nevydáva za live Google mapu či finálnu kompletnú Profile/Route obrazovku.
Automatizované kontroly zahŕňajú native click/heading/pane/state semantics, 48 dp,
Tab focus a viditeľný focus cez DS-01, drag iba úchytu, scroll, Back a skutočne viditeľnú IME.
Prvý Back zavrie IME a ponechá Route; ďalšiu navigáciu overuje samostatný krok.

## Reprodukcia

JDK21, SDK37, Gradle wrapper a Docker Linux; existujúci ASCII alias checkoutu overiť pred použitím.
Nič nemeniť na osobnom AVD. Vlastný AVD `taxido_cust01_api37`, runner jeho meno aj API kontroluje.
Ignorované properties obsahujú iba `taxido.debug.baseUrl=http://127.0.0.1:18140`,
Google keys prázdne a enabled default false. Release bez API/provider konfigurácie.

Z Customer Gradle koreňa, s GRADLE_USER_HOME=C:\Android\Gradle\user-home,
ANDROID_HOME=C:\Android\Sdk a JDK socket workaround podľa foundation:

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lint :app:assembleDebugAndroidTest
```

Z koreňa repo:

```powershell
python -B docs/design/generate_ds01.py --check
python -B mobile/customer-android/scripts/run_cust01_device.py --serial emulator-5576
```

Runner vypne sieť emulátora, nainštaluje iba lokálne APK, nastaví 360/384 dp, použije systémový
landscape a font200, obnoví orientáciu/font a exportuje iba `cust01-*.png`. Počas landscape
používa fixed-to-user-rotation, pretože launcher inak resetoval uzamknutie. Test overuje reálnu
Configuration.ORIENTATION_LANDSCAPE. Interakčné fixture jednej inštalácie spúšťať sériovo.

I23 podľa [foundation runbooku](../../product/android-customer-foundation.md#reálne-e2e):
spustiť nový AndroidCustomerDeviceFixture, potom Run-CustomerDeviceGate.ps1.
Na čerstvom vlastnom emulátore po inštalácii Driver APK vytvoriť jeho prázdny no_backup adresár
cez run-as, aby pôvodné porovnanie stores mohlo bežať; existujúce súbory sa nemažú.
Po I23 použiť autorizovaný /shutdown a počkať na uvoľnenie portov. Potom
Run-RouteDeviceGate.ps1 spustí vlastnú I24 fixture a sám ju ukončí.
Credentials ostávajú iba v ignorovanom cache/no_backup, prenášajú sa stdin a nikdy nie argv.
Oba gates kontrolujú PII/token logy a odstraňujú privátne fixture aj adb reverse.

## Vizuálne a live approval

03M/04B2/04C boli dodatočne nájdené v Downloads archíve; presné zdroje sú v
[reference-provenance.json](reference-provenance.json). Samostatný 04A chýba v tomto archíve.
Reference obsahujú modelové post-route stavy; nezakladajú pixel-level schválenie tejto Home.
Odchýlky: pravdivý neutrálny NOT_CONFIGURED namiesto ilustračnej mapy; textové ovládanie
úchytu; obsahovo meraný panel; dočasné Account/Profile/Route UI. Vizuálna kontrola snímok
nevytvára dizajnérsky sign-off. Stav zostáva **VISUAL_APPROVAL_PENDING**.

I25/CUST-03 booking TODO, D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD.
Ďalší rez: **CUST-02**, plný route/category/quote presentation rebuild nad existujúcim I24.
