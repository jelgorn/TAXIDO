# Stav a overenie TAXIDO

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Maintainer repozitára; výsledky potvrdzuje vlastník príslušného gate |
| scope | Baseline, rozpracovaná práca, register overení a readiness hranice |
| sources | [Backend CI](../.github/workflows/backend-ci.yml), [Frontend CI](../.github/workflows/frontend-ci.yml), [runtime config](../backend/src/main/resources/application.yaml), [governance](GOVERNANCE.md) |
| checked_at | 2026-11-07 |
| checked_ref | 70472235a79f697e645e1405962f8e64b75b093f + WIP EARN-01/EARN-02/DEMO-01; digest a rozsah nižšie |

Toto je datovaný stav kontroly, nie živý monitoring. Funkčný rozsah a zdrojové cesty vlastní
[FEATURE_MATRIX](FEATURE_MATRIX.md), autoritu tém [index](README.md).
**Neexistuje tu globálny PASS pre aktuálny pracovný strom ani schválenie release.**

## Baseline a WIP

CI-VERIFY-01 (5. 11. 2026): publikovaný aplikačný baseline a remote `dev` pri overení boli
`f896fef6085d1afdb6aeedf115e0221d3ed7d529`. Hosted výsledky patria merge checkoutu uvedenému nižšie,
nie dirty stromu ani neskoršiemu dokumentačnému commitu. Pri uzavretí bol checkout na `dev`,
index prázdny a mimo rozsahu zostalo 28 upravených, 20 odstránených a 57 untracked súborov.

Historický checkpoint DOC-02:

- Vetva pri kontrole: `dev`; HEAD `b35ab45f49d15affd274d8e4844e3531e16598c2` (3. 11. 2026).
- Lokálny `origin/dev` zodpovedal HEAD; remote refs neboli aktualizované cez fetch. `main` je predvolená GitHub vetva, `dev` pracovná podľa [workflow](development/workflow.md).
- Pred DOC-02: 29 upravených, 20 odstránených tracked súborov a 57 jednotlivých untracked súborov; staging bol prázdny. Tieto počty neobsahujú novú dokumentáciu DOC-02.
- Rozpracovaná prestavba Driver Androidu zahŕňa zdroje, testy, assets a runnery. Untracked Driver README, QA report a pôvodný design ZIP sa nepovažujú za súčasť commitnutého baseline ani za novo overenú autoritu.
- Pred DOC-02-FIX lokálny diff root AGENTS odstraňoval Screenshot & Evidence Policy. AGENTS-01 podľa výslovného rozhodnutia používateľa obnovuje jej safeguards v stručných projektových inštrukciách a odstraňuje kopírované generické coding guidelines; Karpathy a Ponytail sú spravované samostatne. Lokálne zmeny dvoch design skriptov a generovaného webového súboru zostávajú mimo rozsahu.
- Pôvodný DOC-02 vytvoril štyri kanonické dokumenty a úzko upravil koreňový README. Neskoršie dokumentačné/CI kontroly nepreukazujú funkčnosť rozpracovaného Android stromu.

Implementáciu, aktiváciu a ich zdrojové odkazy vlastní [FEATURE_MATRIX](FEATURE_MATRIX.md).
Tento dokument eviduje výsledky, gates a blokátory; neopakuje konfiguračné defaults.
Lokálne súkromné ani nasadené env hodnoty neboli pri dokumentačnej kontrole čítané alebo menené.

<a id="overenie"></a>
## Register overení

Identifikátory nižšie používa matica. Výsledok platí iba pre uvedený rozsah a revíziu.
`CI-BE` a `CI-WEB` zostávajú historickými ID behov #56/#53; odkazy z FEATURE_MATRIX nemenia význam.
Nové hosted výsledky majú samostatné ID `CI-BE-57` a `CI-WEB-54`.

Historická provenance Backend CI #56 a Frontend CI #53 bola overená v checkout logoch:

| Rola revízie | SHA |
|---|---|
| PR #15 head | `b35ab45f49d15affd274d8e4844e3531e16598c2` |
| PR #15 base | `89a44064ffd2c27e7af51a64d517838eb71e973f` |
| Skutočne testovaný checkout (`refs/pull/15/merge`) | `e4fbdaec1083225fcf11dd4450aa7084d2c66b2e` |

Provenance Backend CI #57 a Frontend CI #54 (5. 11. 2026, event `pull_request`, attempt 1):

| Rola revízie | SHA |
|---|---|
| PR #15 head | `f896fef6085d1afdb6aeedf115e0221d3ed7d529` |
| PR #15 base | `89a44064ffd2c27e7af51a64d517838eb71e973f` |
| Skutočne testovaný checkout (`refs/pull/15/merge`) | `c32c1da0a78bd2a347291620de3190d71e7c9e45` |

Head ani dnešný dirty pracovný strom sa nesmú zameniť za testovaný merge checkout.

| ID | Výsledok a presná revízia | Prostredie / scope / dôkaz | Hranice |
|---|---|---|---|
| S | Statická kontrola zdrojov 5. 11. 2026 pri `b35ab45f49d15affd274d8e4844e3531e16598c2` | Versionované zdroje, konfigurácie a testové definície; dirty súbory osobitne označené | Nie vykonaný aplikačný test; existencia testu nie je jeho PASS |
| CI-BE | **FAIL**, testovaný merge SHA `e4fbdaec1083225fcf11dd4450aa7084d2c66b2e` | [Backend CI #56](https://github.com/jelgorn/TAXIDO/actions/runs/41665445392), job 126019389471; Ubuntu 24.04, Java 21, Docker/Testcontainers, Maven verify; 2 080 testov, 1 failure, 0 errors/skipped | `FcmHttpProviderTest.errorsNeverInferInvalidRoutingFromInvalidArgument:26`: očakávané QUOTA, skutočné UNAVAILABLE. Sanitizácia/upload reportov PASS. Oprava adaptéra nie je súčasťou DOC-02-FIX/CI-01. |
| CI-WEB | **PASS**, testovaný merge SHA `e4fbdaec1083225fcf11dd4450aa7084d2c66b2e` | [Frontend CI #53](https://github.com/jelgorn/TAXIDO/actions/runs/41665445400), job 126019390746; Ubuntu 24.04, Node 24, npm ci, typecheck, lint, unit testy, backend-enabled build | Workflow nespúšťa Playwright, Android, live Spring journey ani provider/device gates |
| CI-BE-57 | **PASS** (GitHub conclusion SUCCESS), testovaný merge SHA `c32c1da0a78bd2a347291620de3190d71e7c9e45` | [Backend CI #57](https://github.com/jelgorn/TAXIDO/actions/runs/41960719401), job 127026176326; Ubuntu 24.04, Java 21, Docker/Testcontainers, Maven verify BUILD SUCCESS; 2 098 testov, 0 failures, 0 errors, 0 skipped; navyše 3 testy sanitizácie reportov PASS | Obsahuje 18 vykonaní FcmAdmissionTest a 3 FcmHttpProviderTest; žiadny failed step. Syntetické provider fixtures nepreukazujú reálny Firebase ani fyzické zariadenie |
| CI-WEB-54 | **PASS** (GitHub conclusion SUCCESS), testovaný merge SHA `c32c1da0a78bd2a347291620de3190d71e7c9e45` | [Frontend CI #54](https://github.com/jelgorn/TAXIDO/actions/runs/41960719424), job 127026176201; Ubuntu 24.04, Node 24, npm ci, typecheck, lint a backend-enabled production build PASS; 200 testov, 0 failures, 0 cancelled/skipped | Žiadny failed step. Bez Playwright, Android, live Spring journey a provider/device gates. npm audit upozornenia sú samostatná review položka nižšie |
| H-05C | Historicky reportovaný **PASS**; dokument deklaruje baseline/tested production source `9838d4b70d77cabcf4535016c7c9d404cdf7309c`; delivery dokument je v `b35ab45f49d15affd274d8e4844e3531e16598c2` | [WEB-NEXT-05C](architecture/web-customer-full-ride-e2e.md): 3. 11. 2026, nginx/Next/Spring/PostgreSQL 17.11; dva CASH/CARD automatické toky; syntetické routing/Matrix vstupy a Driver HTTP klient | Report zahŕňa scoped fixture/UI zmeny delivery. Presný finálny testovaný strom sme nezávisle neprepojili; nie nový PASS celého HEAD. Žiadny fyzický Android ani live Google. |
| N | **NOT_RUN v DOC-02**; testovaná revízia neexistuje, keďže sa beh nevykonal | Aktuálny dirty strom: nové buildy, backend/web/browser/Android testy, device a live provider gates | CI ani historické reporty nemožno preniesť na tento strom |

Pri DOC-02 boli CI výsledky a kroky 5. 11. znovu prečítané cez GitHub; workflowy neboli spustené ani opakované.
Dostupný commit lookup vracia PR behy; tento register netvrdí, že vyčerpáva všetky manuálne behy,
required checks alebo branch protection. Lokálne build reporty môžu miešať viac revízií; nie sú novým overením.

CI-VERIFY-01 push štyroch commitov na `dev` automaticky spustil #57/#54 cez otvorený PR #15;
dispatch ani rerun nebol potrebný. Pri uzavretí boli prečítané existujúce dokončené behy a logy.
Krok provenance v oboch joboch úspešne zapísal event, PR head/base a `git rev-parse HEAD`
rovnakým výstupom cez `tee` do logu aj job summary; hodnoty zodpovedajú tabuľke vyššie.
**Overenie CI-VERIFY-01 je uzavreté v uvedenom hosted rozsahu.** Implementáciu a aktiváciu naďalej vlastní FEATURE_MATRIX;
tieto výsledky neuzatvárajú Android overenie, živých providerov, fyzické zariadenia, vizuálny súhlas ani release gate.

Staršie Android [cross-app](product/android-cross-app-e2e.md), [I25 evidencia](design/cust03-evidence/README.md),
[push evidencia](product/mobile-push-evidence/README.md) a [navigation evidencia](product/android-navigation-evidence/README.md)
zostávajú pôvodnými checkpointmi. Ich baseline/delivery provenance sa tu neprepisuje ani nevyhlasuje
za aktuálny WIP PASS. Podrobnosti a testy sú dohľadateľné cez maticu.

<a id="earn01"></a>
### TAXIDO-EARN-01 — lokálne overenie 6. 11. 2026

Vetva `dev`, checkout `70472235a79f697e645e1405962f8e64b75b093f` s necommitnutými EARN-01 zmenami.
SHA-256 manifestu testovaného backendu `121ee4f57664a4bf875bbdf93fb1dfcc7b484e0cac5e941a21f04b5009a0a1b3`.
Manifest obsahuje zoradené cesty a SHA-256 jednotlivých súborov v `backend/src`, `backend/docker/postgres` a `backend/pom.xml`.
Java 21.0.10, PostgreSQL 17.11 v Testcontainers, syntetické routing/SMTP fixtures a serverový DEMO adaptér.

Lokálny `mvnw.cmd --batch-mode --no-transfer-progress verify` skončil 6. 11. 2026 o 22:25 CET.
**PASS: 2 121 testov, 0 zlyhaní, 0 chýb, 0 preskočení.** Spring Boot vytvoril spustiteľný JAR.
V tomto počte sú 3 unit testy provízie, 8 PostgreSQL/HTTP testov Earnings, 15 kontrol hraníc modulov a 86 testov runtime oprávnení.
Flyway aplikoval V1–V31 na prázdnu DB aj V31 v upgrade scenároch. Validácia a opakovaný migrate bez nových migrácií prešli.
Earnings testy overili CASH/CARD od vytvorenia Bookingu po owner GET, súbeh, rollback, reštart, zmenu policy a replay potvrdenia.
`taxido_app` nemôže meniť, mazať ani truncate earnings tabuľky. Pokus o potvrdenie bez úspešného PaymentEvent DB odmietla.
Prešli aj 3 testy sanitizácie CI reportov a `git diff --check`.

Prvý úplný beh bol zastavený po zistení očakávania V30 v dvoch HTTP fixtures. Výsledok vyššie patrí novému úplnému behu po oprave.
Hostované CI, živé nasadenie, reálne platby, fyzické zariadenia a Android EARN-02 sú mimo rozsahu tohto overenia.

<a id="earn02"></a>
### TAXIDO-EARN-02 — Driver Android a izolovaný backend 6. 11. 2026

Vetva `dev` a checkout `70472235a79f697e645e1405962f8e64b75b093f` s lokálnym EARN-01 a EARN-02.
SHA-256 manifestu testovaných zdrojov `365176c7abb91f1ce3a841186c31d12af0a098257be694c87e408fc1d2917bfa`.
Manifest pokrýva Driver `app/src`, Gradle konfiguráciu a skripty, backend `src` a Maven konfiguráciu.

- **PASS:** 282 Driver JVM testov bez zlyhaní, chýb alebo preskočení. `lintDebug`, `assembleDebug` a `assembleDebugAndroidTest` prešli.
- **PASS:** 33 host testov runnera a screenshot politiky. `git diff --check` prešiel.
- **PASS:** 15 testov cez `run_integration_gate.py --gate earn02 --serial emulator-5554` na izolovanom API 37. Runner overil konfiguráciu snapshotu aj hashe nainštalovaných APK. Capture OFF. Fixture exit 0 a cleanup bez chýb.
- **PASS:** skutočný APK načítal CASH sumu z PostgreSQL 17.11 po serverovom COMPLETE cez existujúce API. Po explicitnom ADMIN zúčtovaní a obnove zobrazil DEMO potvrdenie. DB mala jeden zárobok a jedno potvrdenie. Nový proces načítal údaje znova z backendu. Odhlásenie odstránilo Earnings z UI a druhý vodič videl prázdnu históriu.

CARD je pokrytá riadenými JVM a Compose testami. E2E overenie použilo CASH a lokálne DEMO. Živé Google/Firebase, fyzické zariadenie, produkčné nasadenie a plné historické I21/MD01/I22 brány neboli spustené. Vizuálne schválenie ostáva PENDING.

<a id="demo01"></a>
### TAXIDO-DEMO-01 — spoločný Customer Web a Driver APK, 6.–7. 11. 2026

**ACCEPT / TAXIDO_LOCAL_FULL_DEMO_READY v uvedenom lokálnom scope.** Vetva `dev`, skutočný checkout
`70472235a79f697e645e1405962f8e64b75b093f` + zachovaný necommitnutý EARN-01/EARN-02 + DEMO-01.
SHA-256 manifestu testovaných zdrojov: `dc7111a765b6c3218126fb42a6670afad094e8c1d2818c7e71d2af943cc78c97` (798 súborov).
Manifest tvorí zoradený UTF-8 zoznam `sha256  cesta\n`: backend `src`, `docker/postgres`, `pom.xml`,
Driver `app/src`, `gradle`, `scripts`, projektové/app Gradle konfigurácie a properties, `web` a `ops/staging`;
iba existujúce versionované/neignorované zdroje, bez `.env`. Dokumentačné zmeny tento digest nemenia.
PR head/base sa nemenili ani neoverovali; uvedený dirty checkout nie je hosted merge revízia.

Automatický beh `gate-1794003872655387300`, súkromný adresár `C:/Temp/taxido-demo01-shared-5`:

- **PASS: 2 Playwright testy** CASH/CARD cez skutočný Next production browser a **2 Android instrumentačné metódy** cez skutočný Compose APK (API 37). Druhá metóda overila obnovenú session/ledger po zabití procesu a nový PID `3091 → 3158`, logout a prázdne zárobky druhého vodiča.
- Spoločná topológia: browser → nginx `https://127.0.0.1:8443` → Next `127.0.0.1:3002` → Spring `127.0.0.1:18160`, PID `15952`. APK debug loopback 18130 cez `adb reverse` do toho istého Springu. PostgreSQL `17.11`, Flyway **V31**, DB `taxido_next_auth_48a26d43`, container `ba2a9a77e2f9cfecdee594172a020a2fb952ea3e8d4f46bad352f0c9bdd480e3`; obe korelačné evidencie sa zhodujú.
- Nainštalovaný balík `eu.taxido.mobile.debug`, test `eu.taxido.mobile.debug.test`, runner `androidx.test.runner.AndroidJUnitRunner`. APK SHA-256 `5745fa8e81a6def0ff6526b117d4af3adb07488ecb93b586db6b3ba12e1087ad`; test APK `3fc6dba67f41d7a660f027d4ea86781316938770dcf7566995fecbd34a0f9b24`. Snapshot/config preflight aj porovnanie hashov vytvorených a nainštalovaných APK **PASS**.
- Customer cez UI prihlásil profil, zvolil trasu/kategóriu, získal a výslovne potvrdil quote a vytvoril CASH alebo autorizovaný CARD PaymentIntent/Booking. APK cez UI vykonal ONLINE, súhlas so syntetickou GPS, ACCEPT, ARRIVE, START, COMPLETE a Earnings refresh. Web prečítal jednotlivé stavy, výslednú platbu a COMPLETED históriu.
- Každá jazda mala **jednu SYSTEM ponuku AD03, nula ADMIN ponúk**, jednu COMPLETE transakciu, jedno uvoľnenie rezervácie a jeden zárobok. Overená zhoda ownera, vodiča/vozidla, quote/tarify, meny a nemenného snapshotu s PostgreSQL.

| Tok | Booking UUID | Offer UUID | Earning UUID |
|---|---|---|---|
| CASH | `04f60fe9-1bc0-434e-9f5e-8edfc1651036` | `8791512a-37d1-4844-ac81-7200646ec458` | `0509c4aa-64fa-438c-9159-588d53cd3d79` |
| CARD | `35d40801-9d4c-4263-a6e9-34cb55a53b4b` | `9b9aa059-7433-49b3-a4e5-acacf6e5ff9d` | `1fef0e15-4144-424e-a62e-44f4d3c63fd8` |

Obe jazdy: **18,45 EUR = 2,28 EUR provízia + 16,17 EUR vodič**, explicitná syntetická policy
`DEMO01_SYNTHETIC`, sadzba `0.12345678`, `HALF_UP`. Browser používa celočíselné centy/BigInt,
Android BigDecimal a DB decimal text; bez Float/Double výpočtov peňazí. COMPLETE zobrazil iba evidovaný
zárobok. Až explicitný ADMIN settle/reconcile potvrdil `PAYMENT_CONFIRMED_DEMO` a `DEMO_SUCCEEDED`.
Finálne má každá jazda dva Earnings eventy a jedno úspešné potvrdenie platby. CASH má dva PaymentEventy;
CARD štyri (CREATE, AUTHORIZE, UNKNOWN, RECONCILE), autorizovaný intent `e98fc5fc-b16f-4106-bc95-4455d76c9041`.
Settlement event/reference: CASH `75631286-15cc-40ee-8ff4-e5d64b85b5fe` / `4a6f3e27-427d-40d1-9ed6-cef208410fea`;
CARD `6b91819d-3e6b-44f0-a670-9d9fac26ea53` / `09cadffc-c99b-427d-84ce-0ea26b0d5315`.

Negatívne/recovery kontroly **PASS**: cudzí Customer dostal 404, druhý Driver prázdne earnings,
Driver ADMIN settlement 403, OFFLINE bez novej/actionable ponuky, opakovaný COMPLETE aj rovnaký
settlement kľúč bez duplikácie. CARD UNKNOWN ostal nepotvrdený aj po APK refreshi. Jednorazový
503 pred COMPLETE handlerom ponechal server IN_PROGRESS a nula earnings; šifrovaný pending príkaz
ostal zachovaný a obnovil sa až po výslovnom overení a zopakovaní v existujúcom recovery UI.
Finančné dôkazy pochádzajú zo SELECT nad PostgreSQL; pamäťové phase značky iba synchronizujú klientov.

Čerstvé relevantné regresie: **115 backend testov PASS** (24 AD02, 15 AD03, 68 booking/payment,
8 earnings), Maven `verify`/repackaged JAR PASS; **34 host testov PASS**; Next production build/typecheck
a oba Android APK buildy PASS; `git diff --check` PASS. Plných 2 121 backend a 282 Driver JVM testov,
lint a 15 EARN-02 device testov sa znovu nespúšťalo; patria vyššie uvedeným historickým checkpointom.
Staršie neúspešné DEMO-01 pokusy odhalili chyby testového harnessu (TS status accessor, presná allowlist
syntetických účtov, historická ponuka v offline zozname, návrat z recovery); po oprave boli oba E2E zopakované.

Lokálne podklady: `.cache/demo01/gate-1794003872655387300/results.json` a instrumentačné logy,
chránený `demo01-browser.log`/`demo01-evidence.json` pod súkromným adresárom a `backend/target/demo01-verify.log`.
Browser exit **0**, Android oba `OK (1 test)`, runner PASS a cleanupErrors prázdne. Spring log potvrdzuje
graceful shutdown, jeho PID skončil a PostgreSQL kontajner bol odstránený. Vlastníkom Spring teardownu
je HTTPS launcher; `fixtureExitCode:null` vnoreného Android runnera neznamená vlastnú spustenú fixture.

[Interaktívny runbook](demo/README.md#demo-01-customer-web-a-driver-apk-v-jednom-prostredí) vlastní presný štart,
lokálny certifikát, účty, manuálnu jazdu, ADMIN settlement a `stop-demo`. Produkčné runtime defaults ostávajú OFF;
aktivácia je iba výslovný izolovaný opt-in, bez trvalého DB volume. Routing/Matrix/GPS sú syntetické,
platby DEMO bez PSP/payoutu. Screenshoty OFF, vizuálne schválenie PENDING. Fyzické zariadenie,
živí provideri, reálne finančné prevody, staging/deployment/release ostávajú NOT_RUN.

Interaktívny startup/stop smoke **PASS 7. 11. 2026, 00:02 CET**, nový beh `gate-1794005999867432700`
v `C:/Temp/taxido-demo01-interactive-1`: viditeľný emulátor otvoril prihlasovací Driver UI, oba APK buildy
a installed/config hash checks PASS. HTTPS GET s `curl --cacert cert.pem` vrátil **200** bez vypnutia TLS
validácie. Identity potvrdila nový Spring PID `28860`, DB `taxido_next_auth_3ff454f1`, PostgreSQL 17.11/V31.
Vytvorenie zdokumentovaného `stop-demo` ukončilo runner aj launcher s exit **0** a markerom
`DEMO01_SHARED_STACK_STOPPED`: Spring exit 0, kontajner odstránený, loopback porty zatvorené,
cleanupErrors prázdne. Toto je smoke manuálneho režimu; celý lifecycle bol automaticky vykonaný vyššie.

<a id="local-demo-db-01"></a>
### TAXIDO-LOCAL-DEMO-DB-01 — perzistentné lokálne demo, 7. 11. 2026

Lokálny checkout `b556706804b5f051df3d169260288ef7f8383267` + WIP LOCAL-DEMO-DB-01.
[Runbook](demo/README.md#perzistentné-lokálne-demo) vlastní príkazy a lokálne predpoklady.

- Prvý štart aplikoval a validoval Flyway V1–V31 v PostgreSQL 17.11. Existujúce Auth API,
  lokálny Mailpit, `LocalAdminBootstrap` a autorizované ADMIN use cases pripravili účty a demo konfiguráciu.
  Hlavný Driver a vozidlo `AUTO05C` sú APPROVED s aktívnym fleetom a priradením.
- Perzistentný beh `gate-1794010609943491500` overil dva browser testy a dve Android instrumentačné
  metódy. CASH `93622892-4b2d-4554-960a-12f9a4471ea9` a CARD `bb33f4ba-8240-464b-b632-6fad66b19d9f`
  skončili COMPLETED / DEMO_SUCCEEDED. Na rovnakom Spring procese a v DB `taxido_demo_local` vznikli
  dva zárobky a štyri Earnings eventy. Každá jazda mala gross 18,45 EUR a Driver podiel 16,17 EUR.
- Reštart odhalil nadbytočné bootstrap loginy v existujúcom rate limit okne. Finálna verzia vytvára
  ADMIN session až pred chýbajúcim zápisom. Pri opakovanom štarte Flyway hlásil aktuálnu V31.
  Porovnanie počtov a SHA-256 obsahu 15 tabuliek pred STOP a po pripravenom Spring štarte prešlo bez zmeny.
  Zahrnuté sú účty, credentials, konfigurácia, Bookings, platby a ledger. Docker mal nový `StartedAt`
  a rovnaké volume `taxido-persistent-demo-data`. Aplikačný Spring PID sa zmenil z `10332` na `40056`.
- Finálny interaktívny smoke `gate-1794011003350970100` overil buildy, APK preflight a nainštalované
  hashe, štart prihlasovacej obrazovky Driver APK a HTTPS 200 s lokálnym certifikátom.
  Automatizované fault controls boli v manuálnom režime nedostupné. STOP skončil s exit 0 a zachoval
  volume. RESET bez potvrdenia bol odmietnutý. Destruktívny RESET sa nevykonal.
- Host testy 34/34 PASS. GPS, routing, Matrix aj platobný výsledok sú lokálne syntetické.
  Screenshoty ostali OFF a živé provider/device/release gates sú mimo tohto overenia.
- Samostatná regresia disposable DEMO-01 `gate-1794011190288642100` prešla s dvoma browser testami,
  dvoma Android metódami a markerom `DEMO01_SHARED_STACK_STOPPED`. Po odstránení jej dočasnej DB
  perzistentný volume znovu poskytol rovnaké odtlačky všetkých 15 tabuliek. Runtime `psql` overil
  predvolené read-only transakcie a bootstrap rola bola NOLOGIN. Oba stacky sú zastavené.

<a id="taxido-avd-01"></a>
### TAXIDO-AVD-01 — samostatný Android emulátor, 7. 11. 2026

Lokálny checkout `b556706804b5f051df3d169260288ef7f8383267` + WIP LOCAL-DEMO-DB-01 a AVD-01.
`TAXIDO_API_37` vznikol cez `avdmanager` s profilom Pixel 10 a existujúcim image API 37 `default/x86_64`.
Pri štarte runner použije čistý pracovný dátový adresár a overí ADB názov, API aj vlastníctvo procesu.
Interaktívny beh `gate-1794012132132793300` overil `emulator-5554`, nainštalovaný APK hash, štart
Driver UI a prihlásenie existujúceho vodiča cez reverse `tcp:18130 → tcp:18160`. Lokálne HTTPS vrátilo 200.
Opakovaný štart bez nastavenia AVD v prostredí (`gate-1794012588597166600`) vybral ten istý AVD
a overil prihlásenie druhého existujúceho vodiča cez rovnaký reverse. Odtlačky a počty riadkov
15 sledovaných tabuliek vrátane účtov, jázd a účtovnej knihy sa pred a po behoch zhodovali.
STOP zachoval definíciu AVD aj perzistentný volume. Pôvodný formát ADB konzoly na Windows obsahoval
dvojité CR. Po normalizácii bielych znakov identitná kontrola prešla s povinným presným názvom a API.

Disposable DEMO-01 `gate-1794012335478731200` prešiel s `TAXIDO_API_37`, dvoma browser testami,
dvoma Android metódami a štandardným cleanupom. Host testy 35/35 vrátane odmietnutia nesprávneho AVD
pred inštaláciou. Screenshoty OFF. Aktuálne príkazy sú v [runbooku](demo/README.md#perzistentné-lokálne-demo).

<a id="taxido-local-env-fix-01"></a>
### TAXIDO-LOCAL-ENV-FIX-01 — opravy lokálneho dema, 7. 11. 2026

Checkout `b556706804b5f051df3d169260288ef7f8383267` + lokálny demo WIP a FIX-01.
Testcontainers overil dokončenie rozpracovaného vozidla, flotily a tarify cez ADMIN API,
opakovaný provisioning bez duplikátov a odmietnutie konfliktnej tarify. PowerShell kontroly
overili odmietnutie cudzieho AVD, chybného API, nebezpečných ACL, Docker kontextu a štítkov
volume aj zlyhanie podmienok STOP. Host testy 35/35.

Interaktívny beh `gate-1794013979938881400` obnovil reláciu Driver bez hesla na rovnakom Android ID.
Overené boli `TAXIDO_API_37`, ADB reverse, HTTPS 200 a úspešný STOP s ponechaním userdata.
Disposable beh `gate-1794014215756670400` prešiel s čistým userdata, dvoma webovými a dvoma
Android testami. Dočasná DB bola odstránená štandardným cleanupom.
Po všetkých behoch sa zhodovalo 14 z 15 odtlačkov tabuliek vrátane účtov, jázd, platieb a zárobkov.
Rozdiel v `driver_profile` sprevádzal jeden auditovaný prechod vodiča z OFFLINE na ONLINE počas
interaktívneho testu. Po reštarte a disposable behu sa odtlačky už nezmenili. Perzistentný volume ostal zachovaný.

<a id="taxido-local-env-fix-02"></a>
### TAXIDO-LOCAL-ENV-FIX-02 — obnova a kontroly lokálneho dema

Checkout `b556706804b5f051df3d169260288ef7f8383267` s lokálnym demo WIP a FIX-02.
Dva cielené Testcontainers testy prešli vrátane uzamknutia bootstrap roly a obnovy účtu
po expirácii kódu a reštarte Springu. PowerShell regresie pokryli výmenu ADB transportu,
pripnutie Docker kontextu, priamy HTTPS vstup s nebezpečným ACL a zlyhanie zisťovania portu.
Host testy prešli 36/36 vrátane zlyhania kontroly portu pri cleanupe emulátora.

Perzistentný START/STOP `gate-1794015452861638100` obnovil Driver reláciu na pôvodnom userdata.
Disposable `gate-1794015729796036900` prešiel s CASH/CARD, dvoma Android metódami a čistým
cleanupom. Všetkých 15 odtlačkov na pôvodnom volume sa zhodovalo pred a po FIX-02 vrátane
`driver_profile`. Starší manuálny prechod vodiča zostal zachovaný. Rola
`taxido_demo_provisioner` má po overení `NOLOGIN`.

## Nezávislé readiness gates

| Gate | Stav a overený rozsah | Podmienka uzavretia / zodpovednosť |
|---|---|---|
| Automatická verifikácia commitnutého backendu | PASS: CI-BE-57, iba checkout `c32c1da0a78bd2a347291620de3190d71e7c9e45` | BE-FCM-01 opravené v head `f896fef6085d1afdb6aeedf115e0221d3ed7d529` a overené hosted behom; historický CI-BE FAIL zostáva zachovaný. Žiadny PASS dirty WIP ani live integrácií |
| Automatická verifikácia commitnutého webu | PASS iba v scope CI-WEB-54, checkout `c32c1da0a78bd2a347291620de3190d71e7c9e45` | Browser/live integrácie majú vlastné výsledky; tento PASS ich nepokrýva |
| Rozpracovaný Driver strom | EARN-02/DEMO-01 PASS iba v uvedených scope; ostatný WIP NEEDS_REVIEW | Úzke lokálne earnings/full-demo overenie nenahrádza úplné historické I21/MD01/I22, fyzické ani release gates |
| Live Google Routes/Matrix/Maps/Navigation, OIDC a Firebase/SMTP | Aktuálne overenie NOT_RUN; historický D2B/D2-LIVE BLOCKED | [D2 podmienky](product/d2-live-validation.md), [config/IAM](product/d2-provider-configuration.md), [nákladové hranice](product/d2-cost-controls.md); prevádzkový vlastník potvrdí aktuálne oprávnenia a obmedzený live scope |
| Fyzické Android zariadenia | NOT_RUN pre tento stav | Obaja Android maintainers: GPS, screen-off/OEM, notifikácie, TalkBack a release varianty; emulátor ani Driver HTTP nie sú náhradou |
| Vizuálne schválenie | PENDING; nový súhlas v DOC-02 nebol poskytnutý | Výslovný súhlas vlastníka pre konkrétny UI stav; [design hranice](design/README.md) |
| Release readiness | NEEDS_REVIEW, žiadne GO | Technické/live/device/visual gates, signing/distribúcia, operácie a právne/payment schválenia; [pilot gates](product/d1-pilot-gates.md) |
| KMP/iOS | ON HOLD podľa [produktového rozhodnutia](product/mobile-product-architecture.md) | Nové produktové rozhodnutie po Android gates; nejde o implementované platformy |

Chýbajúce schválenie nemožno odvodiť iba z repozitára. BLOCKED v historickom runbooku je jeho datovaný
stav; DOC-02 neoveroval dnešné cloud účty, billing, súkromné credentials ani produkčné prostredie.

<a id="dlh"></a>
## Nevyriešené konflikty a ďalšie etapy

| Položka | Konkrétny dôkaz / ďalší krok | Vlastník a etapa |
|---|---|---|
| Chýba current architektonický overview/C4/ERD a formálny ADR register | [Target architecture](migration/target-architecture.md) je historický návrh. Vytvoriť malé referencie z kódu, bez kópie DDL/API. | Architekt, DOC-03 |
| Zmiešané webové generácie | [Web README](../web/README.md) obsahuje pending booking/quote tvrdenia aj novšie implementované toky a pôvodné web1 formulácie. Konsolidovať aktuálnu referenciu, zachovať históriu. | Web maintainer, DOC-03 |
| Staršie produktové/design tvrdenia | AD03 [CASH-only opis](product/automatic-dispatch-orchestration.md), design Git režim a V26 predpoklady v D2 nezodpovedajú celému checked_ref. | Vlastníci domén, DOC-03 |
| D1 reprodukcia | [Run-D1](../backend/demo/Run-D1.ps1) odkazuje na chýbajúcu web Playwright D1 konfiguráciu. Runbook NEEDS_REVIEW; žiadny nový D1 PASS. | Web/Android maintainer; DOC-03 označí rozsah, oprava runnera samostatne |
| DS-01 webový drift | [Audit](design/audit_ds01.py) číta už odstránenú webovú tokenovú cestu. Generator ani screenshot runnery neboli spustené. | Design/Web maintainer; DOC-03 určí autoritu, oprava nástroja samostatne |
| Neprenosné/poškodené staré odkazy | [Brand integration](branding/INTEGRATION.md) má chýbajúci Inter NOTICE cieľ; [legacy referencie](migration/legacy-references.md) smerujú mimo checkoutu. Zachovať pôvod a jasne označiť externé podklady. | Vlastníci dokumentov, DOC-03 |
| Automatické docs kontroly a OpenAPI | Existujúce CI nemá docs link/metadata/drift gate a v baseline nebol nájdený OpenAPI producent. Najprv stanoviť rozsah a kompatibilitu, potom kontrolu. | Repo/Backend maintainer, DOC-04 |
| Backend CI a Android WIP | FCM blokátor uzavretý: [adaptér](../backend/src/main/java/eu/taxido/backend/notifications/infrastructure/FcmHttpProvider.java) opravený v BE-FCM-01, commit `f896fef6085d1afdb6aeedf115e0221d3ed7d529`, hosted regresia CI-BE-57 PASS. Historická diagnóza: SynchronousQueue mohla odmietnuť send po dokončení Future pred dostupnosťou workera; lokálny loopback probe potvrdil UNAVAILABLE bez HTTP requestu. Driver overenie EARN-02/DEMO-01 má vlastné revízie a obmedzený scope vyššie. | Backend gate uzavretý v CI-VERIFY-01; Driver maintainer rieši ostatný WIP samostatne |
| npm dependency audit | Frontend CI #54 pri npm ci hlási 9 vulnerabilities: 1 low, 8 moderate. Ide o samostatný dependency/security review, nie test failure; 200 testov aj build prešli. V CI-VERIFY-01 sa závislosti nemenili. | Web maintainer; triage a prípadné opravy s relevantným overením v samostatnej úlohe |

STATUS aktualizovať pri novom relevantnom behu, zmene blokátora alebo schválení gate.
Zachovať scope a testovaný SHA; historický výsledok nenahrádza novší zlyhaný beh.
DOC-03 ani DOC-04 sa týmto dokumentom automaticky nespúšťajú.
