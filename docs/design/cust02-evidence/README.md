# CUST-02 — nové gates, rendery a hranice

Dátum: 29. 10. 2026. Baseline `dev` / `f3367eddff15f20c36f4f509898b0eb66656330e`.
**TECHNICAL_PASS · FUNCTIONAL_REGRESSION_PASS · ACCESSIBILITY_AUTOMATED_PASS · VISUAL_REFERENCE_REVIEWED**

**VISUAL_APPROVAL_PENDING · LIVE_GOOGLE_BLOCKED.**

Samostatná evidencia tejto zmeny; staré DS-01/CUST-01/I24 súbory ostali nezmenené.
[Architektúra](../cust02-route-experience.md), [komponenty](../cust02-component-map.md),
[skutočné referenčné porovnanie](../cust02-reference-comparison.md).

## Výsledky

Finálne strojové výsledky sú v [gate-results.json](gate-results.json), device metódy a hash každého PNG v
[device-results.json](device-results.json). Spolu 45 matrix vykonaní + 6 dodatočných finálnych capture kontrol (3 IME/font200 a 3 route/quote matrix), 4 reálne E2E fázy. Nezamieňať automatizovaný a fyzický accessibility audit.

| Gate | Overovaný rozsah |
|---|---|
| Wrapper | Lokálny wrapper JAR SHA-256 proti oficiálnemu Gradle 9.6.1 checksum |
| DS-01 | Generator --check, nezmenené reference/fonty, 58 kontrastných párov |
| Build | Customer assembleDebug + assembleRelease (unsigned), assembleDebugAndroidTest |
| JVM | PASS: 97 = pôvodných 88 + 9 RoutePresentation testov; bez skips |
| Lint | 0 errors; 3 pôvodné warnings (Gradle/AGP verzia, launcher icon) |
| CUST-02 API 37 | 4 metódy × 3 konfigurácie: route/quote, expiry/loss/unavailable, skutočná IME/Back/focus, denied location/8 VIA/long text |
| CUST-01 regresia | 5 metód × 3 konfigurácie; shell, panel, gesture, recovery, reálne IME/Back |
| DS-01 device regresia | 3 metódy × 2 šírky + 1 skutočný systémový landscape/font200 |
| I23 UI/Keystore | Všetkých 5 pôvodných testov, bezpečnostné assertions zachované |
| I24 route/quote UI | Všetkých 5 pôvodných testov, business assertions zachované |
| Google Places offline adapter | 1 izolovaný test reálneho produkčného adaptéra: native session, NOT_CONFIGURED predictions/details, bez Google init/clienta |
| I23 reálne E2E | [Device výsledok](i23-e2e-results.json), [serverové invariants](i23-server-results.json) |
| I24 reálne E2E | [Device výsledok](i24-e2e-results.json), [server counts](i24-server-results.json): 6 explicitných quote POST, 3 rows, **0 booking POST**, 0 live calls |
| Driver/backend/web celé regresie | NOT RUN: nulový produkčný zdrojový dopad; Driver UID/stores izolácia patrí k čerstvému I23 gate |
| Google live / D2B / D2-LIVE | BLOCKED; žiadne živé platené volanie |
| Vizuálny sign-off | VISUAL_APPROVAL_PENDING; prečítané a otvorené referencie samostatne evidované |

## Screenshot matrix

54 skutočných PNG; 18 na každé okno 360×800, 384×800 a 800×384 dp. Posledné je skutočný
systémový landscape, nie iba preškálovaná portrait kompozícia. Svetlý/tmavý režim a font100/200
majú osobitné empty/quote rendery. Zachytené sú pickup, dropoff, VIA, kategória, platný/expired/
unavailable/unknown quote, Google NOT_CONFIGURED, dlhá adresa a AddressPicker so skutočnou klávesnicou.

- [Kategória 384 dp](cust02-384x800-category-selected.png)
- [Quote light](cust02-360x800-quote-light-font100.png)
- [Quote dark/font200](cust02-384x800-quote-dark-font200.png)
- [Expired](cust02-360x800-quote-expired.png)
- [Unavailable](cust02-360x800-quote-unavailable.png)
- [Response loss](cust02-360x800-quote-response-loss.png)
- [IME](cust02-360x800-address-search-ime.png)
- [Landscape/font200](cust02-800x384-empty-light-font200.png)

Capture host používa skutočné RouteScreen/CustomerRouteLayout/DS-01. Dáta, adresy a ceny v tejto
screenshot sade sú výslovne syntetické test adaptéry zo `src/androidTest`, nie produkčný fallback.
Skutočný Spring quote overuje samostatný E2E. Normálne PNG zachytávajú Compose root; IME PNG celý
display cez UiAutomation. Produkčný MainActivity FLAG_SECURE zostáva nezmenený.

## Reprodukcia

JDK21, SDK37, Docker Linux/PostgreSQL17/Mailpit, oddelený AVD `taxido_cust02_api37`.
Iba vlastný emulátor, nikdy osobný AVD. Ignorované Customer local.properties používajú loopback
`http://127.0.0.1:18140`, prázdne Google keys a disabled Google opt-in; release je bez provider konfigurácie.
Na Windows použiť overený ASCII subst alias tohto checkoutu (tu R:) a existujúci JDK socket workaround.

```powershell
$env:GRADLE_USER_HOME='C:\Android\Gradle\user-home'
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Android'
.\gradlew.bat :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:lint :app:assembleDebugAndroidTest
```

Z koreňa repo:

```powershell
python -B docs/design/generate_ds01.py --check
python -B docs/design/audit_ds01.py
python -B mobile/customer-android/scripts/run_cust02_device.py --serial emulator-5578
```

Runner overí AVD/API, vypne externú sieť, nastaví 360/384 dp, skutočnú landscape konfiguráciu a
font200, explicitne zapne software IME pri hardware keyboard a dočasne nastaví denied permissions
iba v test APK. Na konci obnoví font/orientáciu/permission flags. Neotvára živú Google mapu.
Exportuje výlučne cust02 PNG a novú evidenciu; historické screenshots sa neprepisujú.

Reálny I23 používa existujúci AndroidCustomerDeviceFixture + Run-CustomerDeviceGate.ps1 podľa
[foundation runbooku](../../product/android-customer-foundation.md#reálne-e2e). Fresh Driver test APK
musí mať inicializovaný prázdny no_backup adresár, aby sa dali porovnať jeho stores bez ich zmeny.
Po jeho autorizovanom shutdown a uvoľnení portov spustiť `Run-RouteDeviceGate.ps1 -Serial emulator-5578`.
Oba gates majú vlastné disposable kontajnery, runtime taxido_app a Flyway V1–V26. Credentials sa
prenášajú cez stdin do no_backup, nie argv/logy. Žiadny Docker prune ani cudzie DB zásahy.

## Vývojové zlyhania a opravy

- Prvý JVM beh z Unicode checkoutu nedokázal načítať test classes. Rovnaký checkout cez ASCII alias
  a zdokumentovaný JDK socket workaround prešiel; žiadne assertions alebo dependencies sa neoslabili.
- Nové Route scrollovanie pôvodne meralo celý rozbalený obsah aj pri zbalenom paneli. I24 click test
  odhalil CTA mimo viditeľnej plochy. Viewport je teraz reálne obmedzený na aktuálny snap a pri dostatku
  výšky má pevný header/footer. Pôvodných 5 I24 scenárov zostalo zachovaných.
- CUST-01 200 % regresia odhalila príliš neskorý prechod na kompaktný mapový fallback. Prah teraz
  zohľadňuje nadpis/explanation/padding; small viewport zachová aj explicitné Google load tlačidlo.
  Home a Route merajú skutočnú hornú hranu sheetu pre mapový viewport.
- Vizuálna kontrola prvých IME snímok odhalila vypnutú softvérovú klávesnicu pri hardware keyboard.
  Runner ju výslovne zapína a Route test vyžaduje aj skutočnú IME výšku. Finálna sada je opakovaná s týmto nastavením. Dodatočné 3 IME behy overujú aj 200 % aplikačný font, viditeľný a zachovaný focus po capture; capture už neposúva nadpis pred zamerané pole.
- Priame volanie nenakonfigurovaného GooglePlacesProvider mohlo normalizovať chybu init na všeobecné
  UNAVAILABLE. Dva skoré guardy zachovávajú pravdivé NOT_CONFIGURED; izolovaný produkčný adapter test prešiel.

Finálny route capture navyše posunie aktívny target do viditeľnej časti panela, aby VIA snímka skutočne ukázala VIA; ďalšie 3 úspešné route/quote matrix behy obnovili tieto zábery.

Žiadne globálne skips, umelé timeouty, fake production dáta alebo znížené security/business assertions.
Fyzický TalkBack/OEM/Switch Access a live Maps/Places/restrictions/billing ostávajú samostatné otvorené gates.

## Reálny Spring/PostgreSQL výsledok

I23 aj I24 majú dva čerstvé device behy; odlišné PID a serverové assertions overujú skutočný process death.
I24 prešlo Home → nový Route → pickup/dropoff/VIA → ECONOMY 2,46 EUR → BUSINESS 4,92 EUR,
invalidáciu starej ponuky, GET bez POST, TTL20 s, response loss až po commite do DB, no automatic replay,
no-route/outside-coverage/unavailable, Home/sheet/Profile návrat, logout a account switch bez starej trasy.
SQL read-only kontrola overila ownera, jednu VIA, 2 km, net+VAT=gross a snapshot kategórie.
Tarify vznikli legitímnym ADMIN HTTP; Places/Maps a Google Routes sieť nie sú živé Google služby.
Runtime taxido_app, Flyway V1–V26 a 0 booking POST potvrdzuje čerstvý server-results JSON.

Prvý CUST-02 I24 E2E pokus zlyhal pred quote na test helperi, ktorý nútil performScrollTo aj na pripnutú CTA.
Helper teraz scrolluje iba ak prvok nie je viditeľný. Pôvodné business/security assertions a timeouty
ostali zachované. Starý device-results JSON v cache sa nepoužil; finálny nový beh má overené aktuálne
časové pečiatky, nový server a counts 6/3/0. PII/credential log scan prešiel v oboch reálnych gates.
