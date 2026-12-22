# Kontrolované lokálne backend demo

| Pole | Hodnota |
|---|---|
| type | RUNBOOK |
| status | CURRENT |
| owner | Maintainer repozitára |
| scope | Perzistentné lokálne demo, disposable DEMO-01 a pôvodný samostatný API runner |
| sources | [Perzistentný launcher](../../backend/demo/Run-LocalDemo.ps1), [HTTPS launcher](../../ops/staging/Run-NextHttpsGate.ps1), [Android runner](../../mobile/driver-android/scripts/run_integration_gate.py), [overenie](../STATUS.md#local-demo-db-01) |
| checked_at | 2026-11-21 |
| checked_ref | 8a6a3cd8bcb59d34c8daef37125be57b137a530a + P6 documentation WIP; statická kontrola bez nových aplikačných/live behov. |
| checked_scope | CLEANUP-15: aktuálna CARD hranica a historické demo postupy; bez spustenia launcherov. |

## Platobná hranica po TAXIDO-GOPAY-02

Nové CASH je zakázané aplikáciou aj DB. CARD checkout zostáva vypnutý pre nepotvrdené GoPay
v3/preauthorization schopnosti a chýbajúce Sandbox overenie; bez aktivovaného checkoutu nemožno
objednať novú jazdu. Staré CASH/DEMO jazdy a finančné dáta zostávajú read-only históriou.
Syntetické `-DemoPayments`, `-AutomaticRide`, `-FullDemo`/`-VerifyFullJourney` nie sú platobný gate.
Aktuálny [payment kontrakt](../architecture/web-payment-intent-lifecycle.md), [Sandbox runbook](../operations/gopay-sandbox.md)
a [STATUS](../STATUS.md#gopay02) majú prednosť pred historickými payment/earnings checkpointmi nižšie.
Tento dokument ani migrácie neautorizujú reset perzistentných dát, public tunnel alebo live activation.

Staršie CASH/DEMO launch recipes nižšie nie sú návodom na dnešný CARD-only Full-App gate.
Aktuálny izolovaný tok opisuje [web README](../../web/README.md) a výsledky [STATUS](../STATUS.md#cleanup-15).
Ich mock AUTHORIZED/CAPTURE queued nie je live finančný gate ani oprávnenie resetovať perzistentnú DB.

## Čistá lokálna databáza a syntetický seed V2

Z priečinka `backend` spustite izolovaný smoke s Java 21 a lokálnym Dockerom:

```powershell
.\mvnw.cmd --batch-mode --no-transfer-progress '-Dtest=BookingCreationIntegrationTest#quoteFromLocalGoogleRoutesCreatesSearchingCardBookingWithAllSnapshotsAndAudit,BookingFulfillmentIntegrationTest#completedHistoryPreservesOwnedRouteAndFinancialFactsAfterThirtyNinetyAnd365Days' test
```

Testcontainers vytvorí novú databázu PostgreSQL 17/PostGIS, spustí Flyway do V63, nasadí syntetické účty
a tarify, vytvorí quote a objednávku cez Spring API a overí finančné väzby. Používa loopback GoogleRoutesMock
a kontrolované CARD odpovede. Databáza patrí testu. Existujúci lokálny projekt a jeho konfigurácia
ostávajú dostupné. Ak perzistentné demo obsahuje V0/V1, V62 preruší upgrade. Pri lokálnej databáze zo staršieho neintegrovaného draftu #124 vytvorte novú databázu s iným názvom a samostatným volume. Flyway validuje aktuálny názov a checksum V61/V62. Na nový perzistentný beh
pripravte samostatnú prázdnu lokálnu databázu podľa návodu na PostGIS a použite účty a tarify z
existujúceho demo seedu. [Backend runbook](../../backend/README.md#postgis-only)

## Perzistentné lokálne demo

Aktuálny backend zdroj vyžaduje PostgreSQL 17 s PostGIS a migrácie V1–V63. V63 a nový backend
patria do spoločného cutoveru. Po V63 sa V62 JAR môže použiť iba s obnovenou kompatibilnou V62
databázou. [Cutover a obnova](../operations/staging-database.md#cutover-v62--v63-69).
Historické demo artefakty nižšie môžu byť viazané na staršiu schému.
Pred použitím musia mať samostatne overenú kompatibilitu. Pre existujúce Alpine demo
je potrebná samostatne schválená obnova do nového volume. Postup vlastní [PostGIS runbook](../../backend/README.md#postgis-only).

TAXIDO-LOCAL-DEMO-DB-01 používa samostatný Compose projekt `taxido-persistent-demo`, PostgreSQL
17.11 na `127.0.0.1:55433`, databázu `taxido_demo_local` a volume `taxido-persistent-demo-data`.
Spring, Next, lokálny HTTPS proxy a Driver APK používajú rovnaké porty ako DEMO-01 nižšie.
Spúšťajte vždy iba jeden z týchto režimov. Predpoklady Java, Docker, Node, nginx a AVD sú spoločné.
Perzistentný režim potrebuje aj voľné loopback porty 55433, 11026 a 18026.
Pri prvom START sa v súkromnom adresári uloží Docker kontext, jeho lokálny endpoint a identita
enginu. STOP používa uložený kontext aj po zmene predvoleného kontextu. Pri zmene identity
uloženého enginu launcher skončí chybou.

Oba režimy používajú výhradne `TAXIDO_API_37`, profil Pixel 10 a image API 37 `default/x86_64`.
Ak šablóna chýba a image je nainštalovaný, vytvorte ju raz:

```powershell
'no' | & "$env:ANDROID_HOME/cmdline-tools/latest/bin/avdmanager.bat" create avd `
  -n TAXIDO_API_37 -k 'system-images;android-37.0;default;x86_64' -d pixel_10
```

Runner pred inštaláciou APK overuje názov cez ADB aj API 37. Interaktívne perzistentné Local Demo
zachováva userdata, nastavenia a Keystore v chránenom `C:/Temp/taxido-persistent-demo/android-TAXIDO_API_37`.
Prihlásenie sa obnovuje podľa bežných pravidiel platnosti relácie. Automatizované overenie aj disposable
DEMO-01 používajú čisté userdata pre každý beh. STOP zachováva perzistentné userdata aj definíciu AVD.

Prvý štart z koreňa repozitára v samostatnom PowerShell 7 termináli:

```powershell
$env:TAXIDO_GATE_AVD = 'TAXIDO_API_37'
./backend/demo/Run-LocalDemo.ps1 -Action Start -CommissionRate '0.12345678' `
  -Node '<cesta k Node 24 node.exe>' -Nginx '<cesta k nginx.exe>'
```

Príklad sadzby je výslovne syntetická politika `DEMO01_SYNTHETIC` v tejto DB. Po prvom štarte
ju launcher číta z chráneného konfiguračného súboru. Pri ďalšom štarte môžete `-CommissionRate` vynechať.
Otvorte `https://127.0.0.1:8443` a prihláste sa v zobrazenom Driver emulátore. Pre lokálnu TLS
výnimku použite `cert.pem` z vypísaného adresára behu podľa postupu DEMO-01 nižšie.

| Účet | Syntetický login |
|---|---|
| Customer | `one@next-auth.example.test` |
| Driver s vozidlom | `driver@next-auth.example.test` |
| Druhý schválený Driver bez priradeného vozidla | `driver-two@next-auth.example.test` |
| ADMIN | `pricing-admin@next-auth.example.test` |

Spoločné lokálne heslo nájdete v `C:/Temp/taxido-persistent-demo/accounts.json` v poli `password`.
Databázové credentials sú v `database.env` v rovnakom ACL chránenom adresári mimo repozitára.
Spring aplikuje a overí Flyway V1–V31. Prvý štart registruje účty cez Auth API, overí ich cez lokálny
Mailpit a použije `LocalAdminBootstrap` pre prvého ADMINa. Driver, vozidlo, fleet, priradenie a tarify
vznikajú cez existujúce autorizované use cases. Ďalší štart použije existujúce záznamy a rovnaké účty.
Jazdu a explicitné DEMO zúčtovanie vykonajte podľa postupu nižšie. Predvolené GPS, routing a Matrix sú syntetické.
Prihlásenie používa štandardné identity limity. Existujúci účet sa pri štarte znovu neprihlasuje.
Adresár behu obsahuje chránené logy a pracovnú kópiu webu. Časový limit interaktívneho runnera je 110 minút.

Z druhého terminálu počas manuálneho behu:

```powershell
./backend/demo/Run-LocalDemo.ps1 -Action Inspect
./backend/demo/Run-LocalDemo.ps1 -Action Stop
```

`Inspect` otvorí `psql` s runtime rolou a predvolenými read-only transakciami. Príklady dotazov
sú `SELECT id,status,payment_method FROM taxido.booking;` a
`SELECT booking_id,driver_earning,currency FROM taxido.driver_earning;`. Ukončite `\q`.
STOP ukončí aplikácie a zastaví Compose. Dáta ostávajú na named volume.

RESET vykonajte iba po zastavení. Odstráni celú históriu tohto lokálneho demo volume a ponechá
chránené konfiguračné súbory. Na nasledujúcom štarte vznikne prázdna DB a nové demo záznamy.

```powershell
./backend/demo/Run-LocalDemo.ps1 -Action Reset -ResetConfirmation 'DELETE taxido-persistent-demo-data'
```

`-VerifyFullJourney` je voliteľná automatizovaná kontrola pre nepoužitú perzistentnú DB.
Pôvodné CASH/CARD synthetic settlement scenáre sú zachované ako historické testy; aktuálny runner ich odmietne do doplnenia GoPay lifecycle.

### Lokálne TAXIDO DEMO s Google API a GoPay Sandbox

Použite PowerShell 7, JDK 21, lokálny Docker Desktop a Node 24. Spúšťajte z koreňa repozitára.

```powershell
./dev.ps1
./test.ps1
./test.ps1 -Suite Load
```

- `dev.ps1` spustí PostgreSQL/PostGIS, Mailpit, Flyway s migračnou rolou, Spring v profile `local` a Next na `http://127.0.0.1:3001`. Ukončenie cez Ctrl+C zastaví Spring a Next. Pre živú polohu vodiča zapne oba vypínače realtime doručovania: `TAXIDO_REALTIME_DELIVERY_ENABLED` aj `taxido.realtime_policy.enabled` v lokálnej databáze; inde zostávajú predvolene vypnuté.
- `test.ps1` spustí backend, web a obe Android JVM sady, lint a zostavenie testovacích APK.
  `-Suite Load` spustí 200 zákazníkov a 200 vodičov cez skutočný Spring a PostGIS s izolovanými
  Routes, Matrix a GoPay fixtures. Eviduje súbeh bookingov, GPS, SSE, vyhľadávanie, Matrix elementy
  a p50/p95/p99. Súčasťou je aj meranie SSE overheadu a offline lifecycle.
  Backend test JVM povoľuje loopback, Playwright blokuje externý traffic a Android test buildy
  vypínajú živé SDK kľúče. Pred webovými testami ukončite iný Next server na rovnakom porte.
- Pri Unicode ceste na Windows môže Gradle worker zlyhať. Launcher použije existujúcu `C:/Android/Temp/taxido-ime-repo`, keď odkazuje na ten istý checkout. Android výstupy uloží do samostatného ASCII adresára a jeho cestu vypíše.

Pri prvom spustení v `web/` vykonajte `npm ci`. Launcher použije `backend/.env` a `backend/.env.local`.
Serverový kľúč patrí do `backend/.env.local`. Matrix použije rovnaký Routes API kľúč, ak
`TAXIDO_DISPATCH_AUTOMATIC_APIKEY` neurčuje iný. Maps JS používa samostatný browser kľúč a Map ID
z `web/.env.google-demo.json`. Browser kľúč povoľuje používaný origin, Android SDK kľúče debug package
a SHA-1 podpisu. Kvóty pre Routes, Matrix a klientské služby nastavte v Google Cloud.
[Bezpečnosť kľúčov](https://developers.google.com/maps/api-security-best-practices) ·
[Routes API kvóty a účtovanie](https://developers.google.com/maps/documentation/routes/usage-and-billing).

Živú mapu overte v bežnom Chrome na `http://127.0.0.1:3001/jazda`. V Network skontrolujte HTTP 200 na `/map-config.json` so zapnutým providerom a potom HTTP výsledok `/maps/api/js` s referrerom `http://127.0.0.1:3001/`. Loader používa `auth_referrer_policy=origin`. Pri chýbajúcej HTTP odpovedi zaznamenajte `net::ERR_*` a prípadný dôvod blokovania. Playwright konfigurácie pre TEST majú proxy a DNS pravidlá iba pre loopback. Pri chybe autorizácie porovnajte skutočný origin s povoleniami browser kľúča v Google Cloud. Pri zdieľaní diagnostiky vynechajte URL parametre s kľúčom. [Google Maps JS loader](https://developers.google.com/maps/documentation/javascript/load-maps-js-api) · [Overenie](../STATUS.md#google-live-04)

GoPay používa existujúce DPAPI credentials pre TEST obchodníka s v3 preautorizáciou. V ignorovanej konfigurácii ponechajte `TAXIDO_GOPAY_V3_PREAUTHORIZATION_CONFIRMED=true`, `TAXIDO_GOPAY_RETURN_URL` a `TAXIDO_GOPAY_NOTIFICATION_URL`. Existujúci HTTPS ingress má obslúžiť iba návrat `/platba/navrat` a `GET /api/v1/payments/gopay/notifications`. Launcher tunel nespúšťa. GoPay Sandbox zostane bez oboch URL vypnutý. [Kontrakt GoPay Sandbox](../operations/gopay-sandbox.md)

Na lokálnom volume overte testovacie účty cez Mailpit, pripravte schváleného vodiča s vozidlom
a cez ADMIN aktivujte jednu celoštátnu sadu štyroch sadzieb. Tento postup platí aj pre existujúcu V68
s regionálnou sadou. `dev.ps1` spustí výpočet bez súboru tarifných buniek.
[Bootstrap ADMIN a lokálna DB](../../backend/README.md) ·
[Návrh a aktivácia celoštátnej sady](../architecture/pilot-pricing.md#celoštátna-sada-pre-lokálny-vývoj).

Pre fyzický Android nastavte v ignorovanom `local.properties` debug origin `http://127.0.0.1:8081` alebo zodpovedajúci port z .env. Spustite `./dev.ps1 -DeviceSerial <serial>`. Pre druhé zariadenie vykonajte `adb -s <serial> reverse tcp:8081 tcp:8081`. `./dev.ps1 -DeviceSerial <serial>` zostaví a nainštaluje obe debug aplikácie so živým Google rovnako ako web: Customer potrebuje v ignorovanom `mobile/customer-android/local.properties` `taxido.debug.google.enabled=true` a `taxido.debug.google.key` (Maps/Places), Driver `taxido.debug.navigation.apiKey` v `mobile/driver-android/local.properties`; každý kľúč je samostatný Android kľúč s package a SHA-1. Skript na začiatku vypíše, ktoré služby sú ON/OFF. Automatické testy bežia výhradne cez `./test.ps1` (`-Ptaxido.synthetic=true`, bez kľúčov); build testových taskov so živým kľúčom Gradle odmietne. Foreground SSE na lokálnej DB používa existujúci `TAXIDO_REALTIME_DELIVERY_ENABLED`, `TAXIDO_REALTIME_CURSOR_KEY` a `taxido.realtime_policy.enabled`. [Customer Android](../../mobile/customer-android/README.md) · [Driver Android](../../mobile/driver-android/README.md)

Priamy živý Places výber vyžaduje potvrdenie dátového rozsahu účtu, `TAXIDO_LOCAL_PLACES_BOOKING_APPROVED=true`,
konfiguráciu trvalých denných a mesačných Routes aj Matrix limitov podľa Google billing policy
a vypnuté zóny. Pri vypnutej bráne použite samostatný bod na mape alebo GPS. Vodič má byť online
s čerstvou GPS polohou. Po GoPay Sandbox autorizácii prijmite ponuku vybranú Matrixom z najviac piatich
kandidátov. Po ARRIVE, START a COMPLETE overte `CAPTURED`, históriu, účtenku a Sandbox zárobok.
[Rozsah dátových oprávnení](../architecture/adr-006-google-routing.md#google-places-dáta-a-náklady).

Po výbere dvoch použiteľných bodov na `/jazda` sa prihlásenému zákazníkovi automaticky zobrazí odhad. Z landing pokračuje anonymný zákazník cez **Zobraziť ceny** a prihlásenie. Automatický odhad vykoná jeden Routes výpočet a zobrazí štyri ceny; záväzná cena sa overuje v checkoute.

V Google Cloud Console otvorte **Google Maps Platform → Map Styles**, vytvorte a publikujte neutrálny štýl a priraďte ho k existujúcemu JavaScript Map ID v **Map Management**. Stlmte plochy vody a vegetácie, vypnite nepodstatné kategórie POI a ponechajte cestnú sieť a názvy ulíc čitateľné pri objednávkovom zoome. Overte priradenie pri rovnakom Map ID, ktoré už obsluhuje lokálny projekt. [Cloud styling](https://developers.google.com/maps/documentation/javascript/cloud-customization/modes-and-types)

Priamy prenos Places súradníc do tarifnej klasifikácie ostáva blokovaný pre konkrétny konflikt s Google EEA §3.3.2(c). Vyhľadané body by vstúpili do priestorovej klasifikácie voči obdĺžnikovým bunkám. V65/V67 riešia životnosť, pričom samotná krátka retencia toto použitie nepokrýva. Priamy tok potrebuje tarifný rozsah z nezávislého aplikačného vstupu, napríklad používateľom zvolený obsluhovaný región, a Routes waypoint cez Place ID bez priestorovej klasifikácie Places súradníc. [Google EEA Terms](https://cloud.google.com/terms/maps-platform/eea) · [Google EEA Service Specific Terms](https://cloud.google.com/terms/maps-platform/eea/maps-service-terms) · [Produkčné posúdenie #69](https://github.com/jelgorn/TAXIDO/issues/69)

### GOOGLE-ROUTING-02

[Spoločný DEMO preset](../../backend/config/google-routing-demo.properties) zapája Compute Routes pre
prechodný odhad a Compute Route Matrix pre existujúce automatické SYSTEM ponuky. Stačí jeden
backend a V63 PostgreSQL/PostGIS. Predvolené spustenie má Google
providery OFF. Výsledky patria [STATUS](../STATUS.md#google-routing-02).

**Reprodukcia bez živých providerov.** Z `backend/` s Java 21 a Dockerom spustite tento test.

```powershell
./mvnw.cmd --batch-mode --no-transfer-progress '-Dtest=GoogleRoutingDemoConfigurationTest,GoogleRoutingDemoIntegrationTest,GoogleRoutesQuoteIntegrationTest,GoogleRouteMatrixEtaTest,GoogleUsageBudgetIntegrationTest' test
```

Composition test načíta uvedený preset a vyhradenú V63 databázu. Profil `test`, existujúce
`isolated-test` prepínače a presné HTTP endpointy na `127.0.0.1` smerujú produkčné adaptéry na
syntetické odpovede. Fixture používa vlastné tarify, účty, lokálny Mailpit, oba denné/mesačné
limity a syntetický GoPay gateway. Nasadenie ani prístup k plateným API tento postup nevyžaduje.

**Kontrakt pre budúce schválené hosted okno.**

| Oblasť | Podmienky |
|---|---|
| Spring a ingress | Načítať preset explicitne ako dodatočný Spring config. Presne profil `staging`, bind `127.0.0.1` za HTTPS ingressom, jeden overený proces a `TAXIDO_HOSTED_GOOGLE_APPROVED_SCOPE=routes-matrix-transient`. Oba `isolated-test` prepínače ostávajú false. Release preflight stále blokuje centrálnu Google aktiváciu. Pre schválené okno treba samostatne zladiť a overiť nasadzovací preflight. |
| Routes | Presný HTTPS `computeRoutes` endpoint, serverový `TAXIDO_GOOGLE_ROUTES_API_KEY`, schválený `TAXIDO_GOOGLE_ROUTES_COVERAGE_FILE`, tarifa a obmedzenie verejného odhadu. `TRAFFIC_UNAWARE` s najviac 8 VIA zodpovedá Compute Routes Essentials. Jedna odpoveď prepočítava štyri kategórie. Aktuálny živý režim umožňuje prechodný odhad. Uložená ponuka vyžaduje podmienky #69 a následnú zmenu Java/DB ochrany. |
| Matrix | Presný HTTPS `computeRouteMatrix` endpoint, samostatný serverový `TAXIDO_DISPATCH_AUTOMATIC_APIKEY`, `TRAFFIC_AWARE` (Compute Route Matrix Pro). Jedno kolo a pokus na booking, najviac dvaja vhodní kandidáti a jeden cieľ. Existujúci worker pridá SYSTEM ponuku iba pri platnom ETA a splnenej admission. Platnosť ponuky je 15 sekúnd. |
| FinOps | Zapnúť `TAXIDO_GOOGLE_USAGE_PAID_CALLS_ENABLED` len po schválení; `TAXIDO_GOOGLE_USAGE_BILLING_SCOPE` musí zodpovedať schválenej DB politike. Zadať Routes denné a mesačné limity a owned rezervy, samostatne Matrix denné a mesačné elementy. Pozri [V50 postup](../product/d2-staging-architecture.md#google-free-tier). Oba adaptéry používajú HTTP/1.1. Na JVM nastaviť `-Djdk.httpclient.disableRetryConnect=true` a `-Djdk.httpclient.enableAllMethodRetry=false`. Preset má 0 aplikačných retry. Pred otvorením okna overiť kvóty, povolenia a skutočný egress. |

| Priame volanie klienta | Vlastné obmedzenia a sledovanie v Google Cloud |
|---|---|
| Web Maps JavaScript a Places UI Kit | Browser kľúč obmedzený na schválené HTTPS origins a používané API. Sledovať map loads a Places požiadavky podľa aktívnych funkcií. |
| Customer Android Maps SDK a Places | Kľúče obmedziť podľa package a SHA podpisu daného buildu a povoleného SDK/API. Sledovať mapy a Places výber samostatne. |
| Driver Android Maps a Navigation SDK | Kľúč obmedziť na Driver package, podpis a povolené SDK. Sledovať mapy, navigačné destinations a rerouting podľa konkrétneho účtu. |

Nastavenie HTTP/1.1 odstraňuje retry odmietnutého HTTP/2 streamu. Vlastnosti JDK v tabuľke
riadia opakovanie spojenia a neidempotentných metód v klientovi `java.net.http.HttpClient`.
Lokálne fixtures overujú počet prijatých POST-ov pri konkrétnych simulovaných výpadkoch.
[Vlastnosti HTTP klienta Java 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.net.http/module-summary.html)

Backendové čítače pokrývajú iba serverové HTTP pokusy a Matrix elementy. Cloud kvóty a billing
sledovať pre každý aktívny produkt. Podmienky a spotrebu overiť pre schválený účet a jurisdikciu.
[Účtovanie Routes](https://developers.google.com/maps/documentation/routes/usage-and-billing) ·
[Obmedzenia kľúčov](https://developers.google.com/maps/api-security-best-practices)

Places zostáva náhľadom aj po potvrdení výberu. Pre objednateľnosť treba povolený zdroj bodov,
atribúciu a retenciu konkrétnych polí v [#69](https://github.com/jelgorn/TAXIDO/issues/69).
Pri ukončení schváleného okna zavrieť nové vstupy a dobehnúť existujúce záväzky pred vypnutím
workerov. Úplný CARD finančný tok vlastní [#83](https://github.com/jelgorn/TAXIDO/issues/83).
Presun regresií na loopback HTTP popisuje [#127](https://github.com/jelgorn/TAXIDO/issues/127).

### GOOGLE-ROUTING-01

Predchádzajúci lokálny prechodný Routes odhad a jeho podmienky sú zachytené v
[historickej evidencii DEV-GOOGLE-ROUTES-01](../STATUS.md#dev-google-routes-01).
Pre aktuálny rozsah sa riaď [ADR-006](../architecture/adr-006-google-routing.md)
a schválením konkrétneho Google režimu v [#7](https://github.com/jelgorn/TAXIDO/issues/7).

Živá uložená ponuka v lokálnom DEMO zostáva **BLOCKED**. Google Compute Routes pre
ukladaný quote V2 vracia `503 ROUTING_UNAVAILABLE` pred rezerváciou a HTTP pokusom aj pri
lokálnom opt-in. Povolenie pre metriky a geometriu musí doložiť [#69](https://github.com/jelgorn/TAXIDO/issues/69)
a zavedenie povoleného toku vyžaduje samostatnú zmenu. Matrix vyžaduje vlastné potvrdenie
povoleného prenosu syntetických bodov a krátkodobého použitia ETA pred zapnutím.
Podkladom pre prípadný smoke je vyhradená lokálna PostgreSQL/PostGIS DB na V63.
Nižšie uvedený historický launcher je viazaný na V35 a syntetický Matrix. Pre tento smoke použite
[bežný štart backendu s profilom local](../../backend/README.md#spustenie-backendu-runtime-účtom).

1. Vlastník potvrdí presný build, použitie už schváleného coverage vrátane snapu a platných taríf,
   syntetické body a zmluvné oprávnenia na zvolené operácie. K účtu a rozsahu uveďte doklad
   bez súkromných údajov. Historická `LOCAL_DEMO_` geometria a draft coverage sú podklady.
2. V Google Cloud overte, že `taxido-backend-demo` má iba Routes API a IP restriction
   na skutočnú verejnú egress IP. Overte aktivované Routes API, billing account a jeho jurisdikciu,
   všetky pripojené projekty, spotrebu a rezervu na oneskorené účtovanie v aktuálnom pacifickom mesiaci.
   Nastavte schválené kvóty pre Compute Routes a Matrix elements a overte, kto ešte môže používať
   rovnakú alokáciu. Browser/Android Maps, Places a Navigation SDK majú vlastné kľúče, obmedzenia
   a Cloud monitoring. [Google Cloud ceny](https://developers.google.com/maps/billing-and-pricing/pricing) · [Účtovanie Routes](https://developers.google.com/maps/documentation/routes/usage-and-billing) · [Obmedzenia kľúčov](https://developers.google.com/maps/api-security-best-practices)
3. Použite [V50 FINOPS runbook](../product/d2-staging-architecture.md#google-free-tier) na správu
   jedného scope v DB a schválených `TAXIDO_GOOGLE_USAGE_*` hodnôt pre obe SKU. Zmerajte read-only
   zostatok dňa a mesiaca, pre quote aj owned/non-owned rezerva podľa účelu. Zohľadnite oddelené
   databázy a pokusy mimo TAXIDO. Nižší pevný denný limit vedome odloží zvyšok mesačnej kapacity
   do ďalšieho UTC dňa. Ak schválená politika povoľuje čerpanie celého zostatku v ľubovoľný deň,
   zvoľte pri schvaľovaní obdobia denný strop rovný mesačnej alokácii a analogicky owned rezervu.
   Mesačný strop zostáva autoritou pre všetky dni. Hodnoty pripnuté v otvorenom období nemeňte
   kvôli smoke a nenulujte počítadlá.

#### Ohraničený živý smoke

- **Max. 1 Compute Routes Essentials pokus, odložený** do povolenia a zavedenia V2 toku.
  Pôvodný návrh počíta s jedným autorizovaným Customer POST quote s pickup
  pri Rybnom námestí (48.1397, 17.1049), VIA (48.1430, 17.1080) a dropoff (48.1460, 17.1120).
  Všetky body musia prejsť schválením pokrytia. Overte poradie, dôveryhodné kladné metriky, účtovanie
  jedného pokusu, cenu a GET pôvodného snapshotu. GET nevytvára ďalší pokus.
- **Max. 2 Compute Route Matrix Pro elementy**. Jeden Matrix request, dva čerstvé syntetické
  driver originy (48.1362, 17.1060 a 48.1452, 17.1080), jedna destinácia (pickup).
  Izolujte presne jeden oprávnený SEARCHING booking s overenou CARD autorizáciou a iba dvoch
  oprávnených vodičov. Booking potrebuje povolený syntetický V2 podklad a samostatne overenú
  sandbox autorizáciu. Pri nesplnení tejto brány ostáva Matrix smoke BLOCKED. Overte mapovanie elementov a poradie podľa vrátenej cestnej ETA. Syntetická
  bridge regresia má samostatný očakávaný výsledok. Živé poradie závisí od cesty a premávky.
- Pred prvým volaním zaznamenajte schválený zostatok oboch SKU, maximá vyššie a výslovný súhlas
  vlastníka s týmto rozsahom. Vylúčte ostatné traffic sources, vypnite retry a po prvom výsledku
  alebo chybe ukončite okno. Evidujte checkout, rezervácie a odoslania podľa SKU, výsledok a následné
  Cloud účtovanie. Sanitizovaná evidencia obsahuje iba agregáty a výsledky kontrol.

<a id="voliteľný-google-režim-taxido-google-01"></a>
### Historický Google režim (TAXIDO-GOOGLE-01)

[Aktuálny backendový postup](#google-routing-01) má vlastné brány pre pricing a dispatch.

Google sa aktivuje výhradne `-Action Start -GoogleConfig <absolútna-cesta>` v interaktívnom
perzistentnom deme. `-VerifyFullJourney`, disposable a automatizované gates zostávajú syntetické;
Google kombinácia sa odmietne. Default `web/public/map-config.json` sa nemení. Launcher zapíše
iba verejný browser key a map ID do chráneného pracovného webu konkrétneho behu. Routes key
zdedí iba Spring; Next/Android procesy ho nedostanú. Existujúce účty, immutable quotes,
bookingy, platby, ledger, volume a perzistentné Android userdata zostávajú zachované.

1. V používateľskom Google Cloud projekte výslovne pripravte Maps JavaScript API, Places API
   (New), Routes API a Navigation SDK for Android. Launcher nezapína API ani billing.
2. Pripravte tri rôzne kľúče podľa [oficiálnych bezpečnostných pravidiel](https://developers.google.com/maps/api-security-best-practices):
   browser: HTTP referrer origin `https://127.0.0.1:8443` bez obmedzenia na konkrétnu cestu
   (loader používa authReferrerPolicy=origin), iba Maps JavaScript/Places; Android:
   `eu.taxido.mobile.debug` + SHA-1 z `./gradlew.bat :app:signingReport`, iba Navigation SDK;
   server: iba Routes API a verejná výstupná IP servera, kde je stabilná a technicky použiteľná.
   Nepoužite localhost ako Google server IP restriction. Nastavte nízke Cloud kvóty a
   [billing alerts](https://developers.google.com/maps/billing-and-pricing/manage-costs);
   samotný budget alert nie je hard limit výdavkov.
3. Doplňte `taxido.debug.navigation.apiKey` do existujúceho ignorovaného
   `mobile/driver-android/local.properties`; ostatné hodnoty zachovajte. Súbor necommitujte.
   Debug endpoint musí zostať `http://127.0.0.1:18130`. Kľúč sa porovná s BuildConfig aj
   skutočným manifestom APK pred inštaláciou; Firebase aj ostatné gate kontroly zostávajú.
4. V existujúcom ACL chránenom `C:/Temp/taxido-persistent-demo` vytvorte `google.json`:

   ```json
   {"browserApiKey":"<restricted-browser-key>","mapId":"<real-map-id>","routesApiKey":"<restricted-server-key>","coverageFile":"C:/Temp/taxido-persistent-demo/google-coverage.json"}
   ```

   Placeholdery zámerne neprejdú validáciou. Súbor ani reálne hodnoty nepatria do repozitára,
   `.env.example`, dokumentácie či testov. Nové súbory musia dediť existujúci user/SYSTEM-only
   ACL. Rovnaká kontrola ako pri database.env odmieta cudzieho vlastníka, široké práva a reparse point.
5. `google-coverage.json` musí obsahovať výslovne lokálne zvolenú oblasť. Príklad obmedzeného
   demo obdĺžnika (nie schválená administratívna hranica Bratislavy):

   ```json
   {"approvalReference":"LOCAL_DEMO_OPERATOR_SELECTED","cells":[{"regionCode":"DEMO_BA","municipalityCode":"DEMO_CITY","minLatitude":48.10,"maxLatitude":48.18,"minLongitude":17.07,"maxLongitude":17.15}]}
   ```

   Launcher povoľuje iba `LOCAL_DEMO_` approval a `DEMO_` kódy; Java ďalej overuje geometriu,
   veľkosť, neprekrývanie a striktné vnútro buniek. Súradnice mimo pokrytia vrátia 422;
   chýbajúca tarifa 409. Existujúce globálne interné DEMO tarify sa nemenia a nejde o
   komerčnú cenu. Produkčné Bratislava coverage/tarify týmto nevznikajú.
6. Keď je existujúce demo riadne zastavené jeho vlastníkom, spustite:

   ```powershell
   ./backend/demo/Run-LocalDemo.ps1 -Action Start -GoogleConfig 'C:/Temp/taxido-persistent-demo/google.json' `
     -Node '<Node 24 node.exe>' -Nginx '<nginx.exe>'
   ```

   `TAXIDO_ROUTING_PROVIDER=GOOGLE`, `TAXIDO_GOOGLE_ROUTES_API_KEY` a coverage sa nastavia iba
   procesu tohto behu; po ukončení sa prostredie obnoví. Matrix zostáva existujúci loopback stub.
   Emulátorové GPS zostáva syntetické; mapa a výslovne spustená navigácia používajú Google.
   Bežné spustenie bez `-GoogleConfig` ostáva offline; pred ním odstráňte iba navigation key
   z lokálnych properties, pretože automatizovaný offline gate zámerne odmieta provider keys.

Google režim mení iba vygenerovaný lokálny nginx header z `same-origin` na
`strict-origin-when-cross-origin`, aby Google dostal origin Referer potrebný pre restricted
browser key. Cesty/query sa Googlu týmto neposielajú. Versionovaná proxy šablóna ostáva zachovaná;
produkčná aktivácia vyžaduje vlastnú kontrolu tejto [loader podmienky](https://developers.google.com/maps/documentation/javascript/load-maps-js-api).

### Web-only smoke s Maps Demo Key (2026-11-07)

Existujúci `-GoogleConfig` má explicitný `-WebOnly` režim: rovnaký Spring/Next/nginx a persistent
DB, bez Android runnera, kľúča, APK alebo zásahu do AVD/userdata. Povolený je iba interaktívny
persistent Start; kombinácia s `-VerifyFullJourney` alebo disposable gate sa odmietne.

Súkromný google.json má `"credentialMode":"MAPS_DEMO"` a používateľom dodaný kľúč iba v
browserApiKey. routesApiKey môže zostať prázdny: výlučne tento explicitný web-only prototype
režim použije ten istý Demo Key aj pre podporované Compute Routes. Štandardný režim naďalej
vyžaduje oddelené restricted kľúče. [Google Demo Key kontrakt](https://developers.google.com/maps/demo-key)
podporuje uvedené webové služby; žiadne Cloud restriction alebo billing nastavenie sa nemení.

Pre smoke sa použil Google sample map ID `4504f8b37365c3d0`
([oficiálny marker príklad](https://developers.google.com/maps/documentation/javascript/examples/advanced-markers-simple))
a vyššie uvedený lokálny DEMO coverage obdĺžnik. Súbory musia zostať mimo repozitára a prejsť
pôvodnou user/SYSTEM-only ACL/path validáciou. Nejde o produkčný map ID/coverage/tarify.

```powershell
./backend/demo/Run-LocalDemo.ps1 -Action Start -WebOnly `
  -GoogleConfig 'C:/Temp/taxido-persistent-demo/google.json' `
  -Node '<Node 24 node.exe>' -Nginx '<nginx.exe>'
```

Po riadnom ukončení predchádzajúceho behu čakajte `PERSISTENT_LOCAL_GOOGLE_WEB_READY`.
Web: `https://127.0.0.1:8443`. STOP zostáva `Run-LocalDemo.ps1 -Action Stop`; volume sa zachová.
Web-only čaká na stop-demo alebo 110-minútový lokálny limit. Kľúč nikdy nevypisujte do chatu,
CLI argumentov, raw browser logov, reporta ani verzionovaných súborov. Verejný browser config
vzniká iba v chránenej pracovnej kópii daného behu.

[Čerstvý LIVE WEB výsledok](../STATUS.md#google01-live-web): Maps/Places/Routes PASS, bez Android
volania a Booking/payment creation. Demo Key je iba pre prototyp, má meniteľné denné kvóty a
neposkytuje UGC fotografie/recenzie. Konkrétne Cloud HTTP referrer/IP/API restrictions sa z kľúča
samotného neoverili a zostávajú UNKNOWN; nesmú sa domyslieť z HTTP 200.

Pôvodný GOOGLE-01 live gate bol **CONFIGURATION_REQUIRED**: pri jeho práci neboli dostupné Google kľúče.
Novší web-only výsledok je uvedený vyššie; Android live gate ostáva neoverený.
`TAXIDO_API_37` je bežiaci AOSP `default` API 37 emulátor bez `com.google.android.gms`.
Existujúca definícia/image ani userdata sa nemenia; Google-kompatibilné zariadenie/image
potrebuje samostatne vyriešený device gate. Druhý smoke na tom istom AVD bol odmietnutý
emulátorom pred testami; bežiace demo nebolo zastavené. Výsledky sú v [STATUS](../STATUS.md#google01).
Pri bežnom štarte používajte príkaz bez tohto prepínača.

### Driver workflow bez plateného Navigation key

TAXIDO-GOOGLE-DEMO-02 overil živý Google Web → existujúci Driver APK na `TAXIDO_API_37`
v tej istej perzistentnej DB. Web-only launcher sám Android nespúšťa. Pri samostatnom spustení
existujúceho APK zachovajte súkromné userdata a `adb reverse tcp:18130 tcp:18160`; APK musí
mať prázdnu Navigation/Firebase konfiguráciu. Navigačné SDK sa tým neaktivuje. Existujúce
ACCEPT → ARRIVE → START → COMPLETE a Zárobky fungujú aj pri nedostupnej navigačnej trase.
Nejde o overenie navádzania, fyzickej jazdy ani inkasa hotovosti.

Pri `NO_NEARBY_DRIVER` kontrolujte skutočné pravidlá backendu: aktívny overený účet s DRIVER
rolou, schválený online vodič, aktívne priradené schválené vozidlo správnej kategórie,
zodpovedajúce aktívne fleet väzby, voľná kapacita a čerstvá poloha v dosahu. V tomto deme
chýbal riadok `driver_current_location`, hoci účet, vozidlo aj ONLINE boli v poriadku.
V APK povoľte systémovú polohu a cez **Zapnúť polohu → Súhlasím a začať službu** aktivujte
existujúcu foreground službu. Vzorka musí spĺňať freshness 30 s, skew 2 s a presnosť do 100 m.
Emulované súradnice sú iba lokálny testovací vstup; nevydávajte ich za fyzického vodiča.
Po obnovení vzoriek verejné API správne vracia `AVAILABILITY_UNKNOWN`, pretože samotný
kandidát nepotvrdzuje zdravie dispatch workeru. Automatická ponuka má response window
20 s; prijmite ju v APK aj s potvrdením pred vypršaním. Neoslabujte TTL ani eligibility.

Web používa živé Places a Compute Routes; dispatch Matrix ETA a sadzby tohto lokálneho
dema zostávajú syntetické. Po TAXIDO-GOPAY-01 CASH dokončenie nevytvorí nový syntetický zárobok ani potvrdenie úhrady.
Výsledky a limity sú v [STATUS](../STATUS.md#google-demo02).

<a id="driver-map-demo-01"></a>
### Google mapa v Driver APK (DRIVER-MAP-DEMO-01)

Najprv spustite zachovaný emulátor TAXIDO_API_37 na porte 5554. V existujúcom
príkaze lokálneho dema zvoľte `-Action Start -DriverDemoMap -GoogleConfig <súkromný google.json>`
a použite svoje existujúce cesty `-Node` a `-Nginx`. Launcher vypíše
`PERSISTENT_LOCAL_GOOGLE_DRIVER_MAP_READY` s cestou `resources=`.
Tento režim používa spustený emulátor a doplní chýbajúce ADB reverse mapovania.

V druhom PowerShell okne z koreňa repozitára:

```powershell
$mapResources = '<cesta resources= z výpisu launchera>'
./mobile/driver-android/gradlew.bat -p mobile/driver-android :app:assembleDebug "-Ptaxido.uat.driverMapResources=$mapResources" "-Ptaxido.uat.rideTracking=true"
adb -s emulator-5554 install -r mobile/driver-android/app/build/outputs/apk/debug/app-debug.apk
```

Otvorte Driver a prejdite ONLINE. Na pohyb počas jazdy musí byť zvolený existujúci
opt-in zdieľania a UAT ride tracking. GPX spustite existujúcim nástrojom s voľbou
`--ride-tracking`. Tlačidlo vycentrovania sleduje vozidlo, posun mapy sledovanie vypne.
Náhľad zobrazuje celú cestnú trasu priradenej jazdy. Pri chýbajúcej geometrii zostávajú
body a správa o nedostupnej trase. Kroky jazdy vykonávajte ručne.

Po novom štarte dema zostavte APK s novou cestou resources. Použite iba verejný
certifikát pripravený launcherom. Stránka mapy je dostupná iba pri opt-in behu.
[Architektúra](../architecture/adr-002-driver-demo-map.md).

### GPS simulátor na dvojklik (TAXIDO-GPS-SIM-01)

Z koreňa repozitára otvorte **Start-TAXIDO-GPS-Simulator.cmd** dvojklikom. Potrebujete Python
3.10+ s tkinter, Android SDK (`ANDROID_HOME`, predvolene `C:/Android/Sdk`), spustené perzistentné
lokálne demo a existujúci `TAXIDO_API_37` API 37. Nástroj emulátor nespúšťa, neinštaluje APK
a nemení userdata. Driver debug APK musí zodpovedať lokálnemu `app/build/outputs/apk/debug/app-debug.apk`
a mať pôvodnú offline gate konfiguráciu: loopback API 18130, prázdne Navigation/Firebase keys,
ride tracking flag OFF. Predvolený explicitný serial je `emulator-5554`; iný lokálny serial možno
zadať ako `--serial emulator-5556` v odkaze na launcher. Pre iný SDK použite `--sdk <cesta>`.
Potrebné `adb reverse tcp:18130 tcp:18160` nastavuje existujúci demo launcher; web-only režim
Android ani reverse nepripravuje. Nepoužívajte súčasne iný GPS feed alebo Extended Controls playback.

1. **Vybrať GPX/KML:** v dialógu vyberte vlastný súbor uložený **mimo repozitára**. Podporovaná
   je jedna GPX trkseg/rte alebo KML LineString/gx:Track. Súbor do 10 MB, 2–100000 bodov,
   platné konečné súradnice, úseky do 500 m. Nesúvislé segmenty/waypointy sa nespájajú.
   Ide o validáciu geometrie, nie dôkaz cestného pokrytia: cestnú trasu musí dodať autor súboru.
2. **Nastaviť začiatok:** overí sa AVD, API, emulator flag, reverse, aktívna lokálna fixture,
   skutočný BuildConfig z APK a hash nainštalovaného APK. Drží čerstvé fixy na začiatku trasy.
   Vodič musí sám povoliť OS polohu a potvrdiť zdieľanie v APK; simulátor nič z toho neudeľuje.
3. **Začať jazdu:** nastavte násobok 0,1–10× (predvolene 1×). Ak súbor obsahuje úplné UTC/offset
   časy, rešpektuje ich; inak používa 36 km/h pozdĺž importovanej geometrie. Platné časy striktne
   narastajú. Medzi susednými bodmi interpoluje; pri oneskorení hosta obmedzí krok na 3 s, aby
   nepreskočil veľkú časť trasy. Nevytvára route medzi adresami ani nevolá Google.
4. **Pause / Resume:** pohyb stojí/pokračuje. Počas Pause ostávajú čerstvé GPS fixy na rovnakom
   mieste. **Stop** zastaví všetky ďalšie injekcie. Stop po návrate z práve bežiaceho ADB príkazu
   neposiela ďalší fix; jednotlivý ADB príkaz má timeout 15 s. Zatvorenie okna tiež zastaví feed.
5. **Stav:** znova overí pripojenie. AVD/reverse/active-run sa kontrolujú pred každým fixom;
   chyba zastaví prehrávanie. Na konci sa odošle cieľový bod a feed skončí, bez automatického COMPLETE.

Vytvorenie trasy priamo v emulátore: **More (…) → Location → Routes**, vyhľadajte cieľ,
vyberte výsledok a Navigate, zvoľte nástup (prípadne Add destination), potom Save route a názov.
Saved routes → Play route prehráva trasu vlastným mechanizmom emulátora. Existujúce GPX/KML
možno importovať cez Load GPX/KML. Uloženie v Routes nie je prísľubom GPX exportu; náš nástroj
číta samostatne dodaný GPX/KML súbor. Postup podľa
[Android Extended Controls](https://developer.android.com/studio/run/emulator-extended-controls);
host nástroj používa [oficiálne geo fix longitude latitude](https://developer.android.com/studio/run/emulator-console).
Neexportuje ani neukladá Google Routes odpovede. Použite vlastnú alebo oprávnene získanú trasu;
Google geometriu neprekladajte do trvalých GPX súborov bez overenia príslušných data-use podmienok.

Manuálna jazda: držte GPS pri nástupe → Driver ONLINE/consent → Customer Places/Routes/quote/CASH
→ automatická ponuka → v APK ACCEPT/ARRIVE/START → spustite prehrávanie → na konci v APK COMPLETE.
Overte Customer históriu, Driver Zárobky, jeden ledger záznam, províziu a RELEASED kapacitu.
GPS nikdy nemení booking stav. Ride tracking vyžaduje vlastný aktívny gate; táto konfigurácia
overuje AD01 driver availability upload, nie TRACK-03 aktívnej jazdy. Navigation zostáva neaktívna.
Súkromné trasy, userdata, credentials a logy necommitujte. Výsledok smoke: [STATUS](../STATUS.md#gps-sim01).

### GPS-SIM-02: sledovanie počas aktívnej jazdy

**Nadväznosť DRV-LOCATION-UX-01:** aktuálny Driver spája úvodné vysvetlenie, Android permission
a ONLINE do jedného setupu. Voliteľné customer sharing zvoľte v tomto úvodnom vysvetlení;
pri ACCEPT/START už netreba ďalší ride consent. Po COMPLETE sa vedome aktívna ONLINE služba
vráti k dispatchu. Login ani obnovenie procesu službu samy nezapnú. Starší GPS-SIM-02 postup
nižšie opisuje pôvodný overený build so samostatnými consentmi; [aktuálny kontrakt](../product/android-driver-shift-service.md)
a [overenie](../STATUS.md#drv-location-ux01) ho pre nový APK nahrádzajú. Host simulátor, GPX,
licencia, lokálne porty aj potreba explicitného UAT tracking buildu zostávajú zachované.

Systémové povolenie a TAXIDO consent sú dve samostatné veci. Manifest obsahuje FINE/COARSE,
ale čerstvá inštalácia ich nemá udelené. Používateľ vyberie **Precise / While using the app**.
Po návrate z Android dialógu musí znova vedome zvoliť **Zapnúť polohu → Súhlasím a začať službu**;
permission callback sám foreground službu nespustí. Consent sa zámerne neukladá na ďalší štart.

Pre existujúce debug/UAT zdieľanie počas jazdy vytvorte APK s Gradle parametrom
`'-Ptaxido.uat.rideTracking=true'`. Release aj štandardné syntetické gates zostávajú OFF.
Simulátor pre tento APK spustite s **`--ride-tracking`**: výslovne požaduje práve taký build,
zatiaľ čo bežný štart naďalej odmieta tracking-enabled APK. Kontrola ostatných BuildConfig
polí, installed hash, lokálneho backendu, AVD a reverse sa nemení. Pripravte si Windows odkaz
na pôvodný CMD launcher s týmto argumentom; netreba nový simulátor ani platený Navigation key.

V tomto lokálnom prostredí je pripravený **C:/Temp/taxido-gps-routes/TAXIDO-GPS-UAT.lnk** na
dvojklik a **Bratislava-Hodzovo-Eurovea-OSM.gpx** v rovnakom adresári. Trasa má 131 cestných
bodov / 3039,5 m, vznikla jedným OSRM/FOSSGIS výpočtom nad OpenStreetMap a prehráva sa offline.
Priložené provenance JSON a PRECITAJTE-MA.txt obsahujú atribúciu © OpenStreetMap contributors,
ODbL 1.0, [licenciu](https://www.openstreetmap.org/copyright),
[FOSSGIS službu a limity](https://routing.openstreetmap.de/about.html) a odkaz na opravy mapy.
Neobsahuje Google geometriu a nie je verzionovaná. Jej dĺžka nemusí zodpovedať Google quote;
cena naďalej pochádza výlučne zo serverovej ponuky, nie zo simulátora.

Rozlišujte tri ovládania: **HOLD** drží čerstvé GPS pri nástupe; **START v Driver APK** mení
serverový stav jazdy; až **3. Začať jazdu v simulátore** spustí pohyb (DRIVING a rastúci čas).
Po prijatí ponuky dispatch zber končí. V Driver **Podrobnosti** osobitne a manuálne potvrďte
**Zdieľať polohu počas jazdy**. Až tento consent spustí existujúci ride upload cez tú istú
location foreground službu. V Customer detaile zapnite **Sledovať vodiča → Zobraziť vodiča na mape**.
Web číta autorizovaný endpoint periodicky, najskôr každých 20 s; nezobrazuje nepretržitú animáciu.
Po expirácii vzorky marker skryje. COMPLETE zostáva ručný krok, nie reakcia na GPS dojazd.

Ak je emulátor čierny a ADB offline, nejde ešte o permission flow. V GPS-SIM-02 pôvodné userdata
zlyhalo pred štartom aplikácií s `cryptfs init_user0`, status 25 / `init_user0_failed` a reboot loop.
Nerobte Wipe Data ani DB reset. Na overenie sa použila tá istá AVD TAXIDO_API_37 s oddeleným
novým userdata adresárom mimo repozitára; pôvodné userdata zostalo zachované. Nový adresár
potrebuje vlastné manuálne runtime povolenia a consent. Výsledok: [STATUS](../STATUS.md#gps-sim02).

## DEMO-01: Customer Web a Driver APK v jednom prostredí

Launcher používa existujúci HTTPS gate, reálny Next.js production build, jeden Spring na
`127.0.0.1:18160` a jednu jednorazovú PostgreSQL 17.11 databázu s Flyway V31.
nginx na `https://127.0.0.1:8443` smeruje do Nextu na porte 3002. Driver debug APK volá
`http://127.0.0.1:18130` v emulátore. Runner mapuje tento port cez `adb reverse` na hostiteľský
Spring 18160. `localhost` emulátora je odlišný od hostiteľského localhostu. Docker port DB
je dostupný iba z hostiteľského loopbacku a APK sa k nemu nepripája.

Potrebujete Windows PowerShell 7, JDK 21, Docker s Linux kontajnermi, Python 3, ADB a existujúcu
šablónu `TAXIDO_API_37`. Ďalej potrebujete
Node 24.15+ (<25), nainštalované závislosti z web lockfile, nginx, OpenSSL a Chrome pre automatický
beh. Nastavte `ANDROID_HOME`, ak SDK nepoužíva existujúcu lokálnu cestu runnera.
V Driver `local.properties` nastavte `taxido.debug.baseUrl=http://127.0.0.1:18130`.
Testované APK nesmie obsahovať aktívne Navigation/Firebase konfigurácie. Nechajte voľné porty
3002, 8088, 8443, 18160, 18161 a serial zvoleného emulátora.

Z koreňa repozitára spustite v samostatnom termináli:

```powershell
$env:TAXIDO_GATE_AVD = 'TAXIDO_API_37'
$demoDirectory = 'C:/Temp/taxido-demo01-manual-1' # nový ASCII adresár mimo repozitára
./ops/staging/Run-NextHttpsGate.ps1 -ConfirmIsolated -FullDemo -Interactive `
  -CommissionRate '0.12345678' -PrivateDirectory $demoDirectory `
  -Node '<cesta k Node 24 node.exe>' -Nginx '<cesta k nginx.exe>'
```

Sadzba v príklade je výslovne syntetický podiel provízie pre izolovaný beh. Launcher použije
nemennú verziu `DEMO01_SYNTHETIC` v novej DB. Bez `-Interactive` spustí dva automatizované
Playwright/APK scenáre a overí ich na tej istej inštancii. V oboch režimoch sa build webu pripravuje
v chránenom adresári z aktuálnych zdrojových súborov. Launcher nevytvára trvalý DB volume.

Keď launcher oznámi pripravený web, otvorte `https://127.0.0.1:8443` a viditeľný emulátor.
nginx používa krátkodobý self-signed certifikát. Overte lokálnu adresu a certifikát z
`cert.pem` pred udelením výnimky pre túto lokálnu stránku v samostatnom testovacom profile.
Globálne kontroly TLS ostávajú zapnuté.

| Účet | Syntetický login |
|---|---|
| Customer | `one@next-auth.example.test` |
| Driver | `driver@next-auth.example.test` |
| Druhý Driver | `driver-two@next-auth.example.test` |
| ADMIN | `pricing-admin@next-auth.example.test` |

Jednorazové heslo je v chránenom `ready.json` pod zvoleným adresárom. Otvorte ho lokálne v editore
a neposielajte do logov. Prvý Driver začína OFFLINE so schváleným vozidlom. Customer prvý raz doplní
syntetický profil. Druhý Driver ostane OFFLINE.

1. Na webe zadajte súradnice vyzdvihnutia `48.1, 17.1` a cieľa `48.2, 17.2`.
   Vyberte Economy, overte a odsúhlaste serverovú cenu. Vyberte CASH a vytvorte objednávku; CARD sa neponúka.
2. V APK sa prihláste ako Driver. Prejdite online, povoľte polohu a potvrďte spustenie zdieľania.
   Runner dodáva syntetickú GPS polohu pri vyzdvihnutí. Počkajte na SYSTEM ponuku z AD03, otvorte ju a prijmite.
3. V APK potvrďte príchod, začatie a dokončenie. Web zobrazí stav jazdy a históriu.
   Nový syntetický zárobok ani potvrdená úhrada nevznikajú. Historické Zárobky ostávajú čitateľné.
4. ADMIN demo authorize/settle/reconcile už neexistujú. COMPLETE ani CASH nepreukazujú prijatie peňazí.
   Skutočné GoPay Sandbox E2E možno overiť až po provisioningu, implementácii durable lifecycle a public HTTPS callbacku.

Pre ďalšiu jazdu vytvorte novú objednávku a obnovte zdieľanie polohy, ak bolo vypnuté. Čistý reset
znamená bezpečne zastaviť beh a zvoliť nový chránený adresár. V druhom termináli zastavte demo:

```powershell
New-Item -ItemType File -Path (Join-Path 'C:/Temp/taxido-demo01-manual-1' 'stop-demo')
```

Počkajte na `DEMO01_SHARED_STACK_STOPPED`. Launcher ukončí svoj emulátor a proxy, odstráni adb reverse
a overí ukončenie svojho Spring procesu a odstránenie jednorazového PostgreSQL kontajnera. Chránené
logy a dôkazy ostávajú lokálne. Nedotýkajte sa cudzích kontajnerov ani existujúcich AVD dát.

Ak ponuka nepríde, skontrolujte online stav, povolenie polohy, zdieľanie a súradnice. Ak HTTPS alebo
APK preflight zlyhá, skontrolujte lokálny certifikát, debug loopback, prázdne provider kľúče a voľné porty.
Po uplynutí vyhľadávania vytvorte novú objednávku. Routing a Matrix sú syntetické; nové elektronické platby sú vypnuté.
Výsledky automatického overenia vlastní [STATUS](../STATUS.md#demo01).

## Pôvodný API demo runner

Runner používa len syntetické dáta. Pôvodné rozhodnutie a dôkazy sú v
[readiness reporte](../migration/backend-demo-readiness.md). Súčasný test beží s PostGIS a schémou V35.

## Odporúčaný reprodukovateľný beh

Predpoklady: Windows PowerShell 7, JDK 21, Docker Desktop v Linux režime, dostupné Maven dependencies,
[pripnutý PostGIS image](../../backend/README.md#postgis-only) a `axllent/mailpit:v1.32.0`.
Maven poskytuje existujúci wrapper.
Spustite **nové lokálne PowerShell okno**, bez produkčného Spring nastavenia a privilegovaných credentials:

```powershell
Set-Location -LiteralPath '<repo>\backend'
java -version
docker info --format '{{.ServerVersion}}'
.\demo\Run-Demo.ps1
```

Launcher je spustiteľný manuálny vstup do celého automatizovaného scenára. Ekvivalentný prenositeľný
HTTP scenár je Java test `BackendDemoIntegrationTest`, používajúci JDK HttpClient a reálny TCP server;
Postman nie je potrebný. `DEMO HTTP method path -> status` ukazuje priebeh bez credentials a telies.
Heslá aj bearer tokeny vznikajú náhodne v pamäti a neukladajú sa do zdrojov, kolekcie ani logu.
Launcher nečíta `.env`, neprijíma cieľovú URL a zmeny JAVA_TOOL_OPTIONS obnoví vo finally.

Pri úspechu čakajte `DEMO PASS`, **1 test, 0 failures/errors/skipped, BUILD SUCCESS**.
Log: `backend/target/demo-run.log`; detail: Surefire XML. Samotný vytlačený medzikrok nie je dôkaz
úspechu celého testu. Pri chybe sa beh nesmie označiť za GO.

Každý beh vytvorí prázdnu izolovanú DB `taxido_demo_local`, nové credentials a nové účty. Nepoužíva
trvalý Compose volume. PostgreSQL a SMTP/Mailpit porty sa publikujú len na `127.0.0.1` s náhodnými
portmi; test kontroluje binding. Tomcat a GoogleRoutesMock počúvajú na loopback. Testcontainers/Ryuk spravujú
kontajnery; Spring kontext, Hikari, HTTP klienti, mock executor a coverage súbor sa zatvárajú.
Nemažte cudzie kontajnery ani trvalé volumes. Po havárii JVM skontrolujte iba session labely daného behu.

## Architektúra a presné poradie

Tabuľky a requesty po časť „Samostatný Compose / Spring Boot JAR“ zachytávajú historický
manuálny scenár. Aktuálny `BackendDemoIntegrationTest` tvorí ponuku automaticky cez syntetické
GPS a ETA, overuje odstránený ADMIN abort endpoint a čitateľnosť historického ABORTED po importe
migračnou rolou do jednorazovej databázy.

| Krok | Transport / principal | Výsledok |
|---|---|---|
| DB bootstrap | PostgreSQL image init ako test_bootstrap | taxido_migration, taxido_app, taxido_role_writer NOLOGIN a taxido_admin_provisioner NOLOGIN |
| Flyway | Samostatné migration TCP spojenie | V1–V20, validate, opakovaný migrate bez zmien |
| Backend | Spring/Tomcat, datasource taxido_app | Hibernate validate, runtime Flyway a SQL init vypnuté |
| Registrácia piatich účtov | HTTP register / login / verify-email / auth/me | Neoverený login 401; po verify login 200, iba CUSTOMER |
| Doručenie tokenu | **Interný IdentityEmailDispatcher.deliverNext** → skutočné SMTP → Mailpit HTTP read | Deterministický supported testovací delivery tick; scheduler sa tu netestuje |
| Prvý ADMIN | **Offline LocalAdminBootstrap**, oddelený taxido_demo_provisioner TCP login | Verified účet + LOCAL_BOOTSTRAP audit; druhý bootstrap odmietnutý; provisioner potom NOLOGIN |
| Customer profil | HTTP CUSTOMER | Syntetický kontakt, nikdy reálne telefónne číslo alebo osobné dáta |
| Driver onboarding | HTTP ADMIN | Create z existujúceho účtu → DRIVER rola → approve |
| Vozidlo | HTTP ADMIN | Create → approve → activity true |
| Fleet | HTTP ADMIN | Create → activity true → driver affiliation → vehicle affiliation |
| Assignment | HTTP ADMIN | Platné vehicle-assignments po Fleet väzbách |
| Online | **Interný DriverService.setOnline**, reálne autentifikovaný aktuálny ADMIN principal | Existujúca autorizácia a audit; bez SQL update alebo nového endpointu |
| Tarifa | HTTP ADMIN | Vytvorenie a aktivácia regionCode DEMO |
| Quote a Booking | HTTP CUSTOMER | Nemenná ponuka, SEARCHING, CASH, ownership, retry |
| Offer | **Interný DispatchService.offer(bookingId, driverId)** | Reálne eligibility/Fleet/assignment/state kontroly, transakcia a audit |
| Prijatie a lifecycle | HTTP DRIVER | ASSIGNED → ARRIVED → IN_PROGRESS → COMPLETED |
| Druhá jazda | HTTP CUSTOMER + interný offer + HTTP DRIVER | Rovnaký Driver/Vehicle znovu rezervované po COMPLETE commite |
| Recovery | HTTP ADMIN suspend; HTTP DRIVER complete odmietnuté; HTTP ADMIN abort | ABORTED + RIDE_ABORTED release; vodič zostáva SUSPENDED |
| Security a teardown | HTTP / runtime ACL SELECT a očakávaný zakázaný INSERT | Vlastníctvo, CSRF, session logout, runtime nevie vytvoriť ADMIN; cleanup |

Všetky business fixtures vznikajú cez existujúce use cases. Bootstrap DDL pripravuje iba dedikovaný
DB login; SQL čítania overujú výsledky a runtime zakázaný role INSERT musí zlyhať. Žiadny Booking,
Reservation, účet, session či cena sa nesíduje priamym SQL.

Interný offer nie je matcher a **nerobí capacity reservation**. Kapacitu rezervuje až atomický HTTP
accept s opätovným eligibility/assignment/state/occupancy overením. Opakovaný offer pre rovnakú dvojicu
vracia pôvodnú ponuku. Harness nemení pravidlá týchto služieb.

## HTTP kontrakty a syntetické requesty

Premenné `$base`, `$customerHeaders`, `$driverHeaders`, `$adminHeaders` reprezentujú loopback adresu
a sessions získané skutočným loginom. Pre kontrolu jednotlivých requestov proti samostatnému lokálnemu
backendu možno použiť nasledovný PowerShell ekvivalent. Tieto ukážky nenahrádzajú interné kroky.

```powershell
# V novom lokálnom procese; URL si nastavte podľa .env, nikdy externý host.
$base = 'http://127.0.0.1:8081'
$demoPassword = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
$demoEmail = "demo-$([guid]::NewGuid().ToString('N'))@example.test"
$credentials = @{ email=$demoEmail; password=$demoPassword } | ConvertTo-Json
Invoke-WebRequest -Method Post -Uri "$base/api/v1/auth/register" -ContentType application/json -Body $credentials
# Mailpit je lokálny sink, štandardne http://127.0.0.1:18025; kód nevypisujte do logu.
# I03 vyžaduje externý HMAC key a zapnuté delivery podľa docs/product/web-registration.md.
$verificationCode = Read-Host 'Šesťmiestny kód z lokálneho Mailpit' -MaskInput
Invoke-WebRequest -Method Post -Uri "$base/api/v1/auth/verify-email" -ContentType application/json `
    -Body (@{email=$demoEmail;code=$verificationCode} | ConvertTo-Json)
$session = Invoke-RestMethod -Method Post -Uri "$base/api/v1/auth/login" -ContentType application/json -Body $credentials
$customerHeaders = @{Authorization="Bearer $($session.accessToken)"}
Invoke-RestMethod -Uri "$base/api/v1/auth/me" -Headers $customerHeaders
Invoke-RestMethod -Method Post -Uri "$base/api/v1/customers/me" -Headers $customerHeaders -ContentType application/json `
    -Body (@{firstName='Synthetic';lastName='Demo';phoneNumber='+999123456789'} | ConvertTo-Json)
```

Po príprave ADMIN, vodiča, vozidla, Fleet a tarify v poradí vyššie:

| Metóda / cesta | JSON / hlavička | Očakávanie |
|---|---|---|
| POST /api/v1/admin/drivers | accountId | 201; driverId |
| POST /api/v1/admin/drivers/{id}/approve | Bez tela | 200 |
| POST /api/v1/admin/vehicles | registrationNumber DEMO001, brand Synthetic, model Demo, passengerCapacity 4, category ECONOMY | 201; vehicleId |
| POST /api/v1/admin/vehicles/{id}/approve | Bez tela | 200 |
| POST /api/v1/admin/vehicles/{id}/activity | active true | 200 |
| POST /api/v1/admin/fleets | name SYNTHETIC DEMO ONLY | 201; fleetId |
| POST /api/v1/admin/fleets/{id}/activity | active true | 200 |
| POST /api/v1/admin/fleets/{id}/drivers | driverId | 201 |
| POST /api/v1/admin/fleets/{id}/vehicles | vehicleId | 201 |
| POST /api/v1/admin/drivers/{id}/vehicle-assignments | vehicleId | 201 |
| POST /api/v1/admin/pricing/tariffs | Pozri nižšie | 201; id |
| POST /api/v1/admin/pricing/tariffs/{id}/activate | Bez tela | 200 |
| POST /api/v1/quotes | pickup, dropoff, stops, serviceType TAXI, vehicleCategory ECONOMY | 201; quoteId |
| POST /api/v1/bookings | quoteId, paymentMethod CASH; nový Idempotency-Key | 201; bookingId, SEARCHING; identický retry 201 s rovnakým snapshotom |
| GET /api/v1/bookings/{id} | CUSTOMER session | 200 vlastník; iný CUSTOMER 404 |
| GET /api/v1/drivers/me/offers | DRIVER session | 200; adresné ponuky |
| POST /api/v1/drivers/me/offers/{offerId}/accept | prázdny JSON | 200 ASSIGNED; retry bez druhej rezervácie |
| GET /api/v1/drivers/me/active-booking | DRIVER session | 200 počas aktívnej jazdy, 404 po COMPLETE |
| POST /api/v1/drivers/me/bookings/{id}/arrive | prázdny JSON | 200 ARRIVED, arrivedAt, ACTIVE kapacita |
| POST /api/v1/drivers/me/bookings/{id}/start | prázdny JSON | 200 IN_PROGRESS, startedAt, ACTIVE kapacita |
| POST /api/v1/drivers/me/bookings/{id}/complete | prázdny JSON | 200 COMPLETED, completedAt, RELEASED/RIDE_COMPLETED |
| POST /api/v1/admin/drivers/{id}/suspend | reason Synthetic demo recovery | 200 SUSPENDED/offline |
| POST /api/v1/admin/bookings/{id}/abort | reasonCode DRIVER_UNAVAILABLE, note SYNTHETIC DEMO ONLY; Idempotency-Key | 200 ABORTED; RELEASED/RIDE_ABORTED; retry bez duplicity |

Syntetická tarifa: versionNumber 1, regionCode DEMO, serviceType TAXI, vehicleCategory ECONOMY,
currency EUR, perKmNet 1, outsidePerKmNet 1, minimumNet 0, vatPercent 23, validFrom aktuálny UTC čas
mínus minúta, validUntil plus hodina. Žiadne fixné historické dátumy. Quote TTL je 5 minút,
Booking search timeout 10 minút a offer TTL 2 minúty; vykonajte requesty v ich platnosti.

```powershell
$quoteBody = @{pickup=@{latitude=48.1;longitude=17.1};dropoff=@{latitude=48.3;longitude=17.3};
    stops=@(@{latitude=48.2;longitude=17.2});serviceType='TAXI';vehicleCategory='ECONOMY'} | ConvertTo-Json -Depth 5
$quote = Invoke-RestMethod -Method Post -Uri "$base/api/v1/quotes" -Headers $customerHeaders -ContentType application/json -Body $quoteBody
$createHeaders = @{Authorization=$customerHeaders.Authorization;'Idempotency-Key'=[guid]::NewGuid().ToString()}
$bookingBody = @{quoteId=$quote.quoteId;paymentMethod='CASH'} | ConvertTo-Json
$booking = Invoke-RestMethod -Method Post -Uri "$base/api/v1/bookings" -Headers $createHeaders -ContentType application/json -Body $bookingBody
```

**Demo trasa je vymyslená:** GoogleRoutesMock vráti 1 000 m / 60 s na každý leg, spolu 2 000 m / 120 s pre
pickup → via → dropoff. Konzervatívna syntetická bunka má otvorený rozsah latitude (48,49), longitude
(17,18), region DEMO a municipality DEMO_CITY. Cena 2,46 EUR je iba výsledok testovacej aritmetiky,
nepredstavuje skutočnú trasu, coverage ani cenu taxislužby.

Po Complete aj ABORT sa kontroluje release audit, čas a pôvodné receipts. Cena, quote a kontaktný
snapshot sa nemenia. CASH nie je PAID: neexistuje platobné spracovanie ani automatické vyúčtovanie.

## Samostatný Compose / Spring Boot JAR

Táto cesta slúži na lokálny bootstrap a kontrolu existujúceho HTTP API. Celý automatický lifecycle
proti samostatnému JAR vyžaduje povolený worker, čerstvé GPS a nastavený ETA provider.
Odporúčaný izolovaný demo beh používa syntetické vstupy.

Presný existujúci postup je v [backend README](../../backend/README.md), sekcie lokálna konfigurácia,
bootstrap rolí, samostatné Flyway migrácie, onboarding/ADMIN a runtime štart. Poradie:

1. Vytvoriť ignorované `.env` z `.env.example`, nastaviť tri odlišné náhodné heslá a vyhradené
   PostGIS volume. Existujúce Alpine volume zachovať podľa [runbooku](../../backend/README.md#postgis-only).
2. `docker compose --env-file .env config --quiet`, potom `docker compose --env-file .env up -d --wait`.
   Nové prázdne volume spustí `00-bootstrap.sh` a `bootstrap.sql`; porty sú loopback. Nevykonávať
   `down -v` na existujúcom volume iba kvôli ukážke. Čistý začiatok bez jeho zmazania poskytuje harness.
3. Pri V19 upgrade pred V20 spustiť ako bootstrap owner `prepare-v20-roles.sql` podľa README; nové
   volume už správne NOLOGIN roly má. Migration nemá CREATEROLE. Neopravovať to rozšírením runtime práv.
4. V oddelenom migration shelli načítať iba DB meno/port a migration password; spustiť
   `.\mvnw.cmd -B -ntp -Pmigration flyway:migrate flyway:validate`, potom odstrániť migration heslo z env.
5. Zostaviť JAR cez verify. V novom runtime shelli nastaviť len app heslo, DB meno/port, HTTP/SMTP port;
   `java -jar target/taxido-backend-0.1.0-SNAPSHOT.jar --spring.profiles.active=local`.
   Datasource je taxido_app, Flyway false a ddl-auto validate. Žiadny provisioning/migration password.
6. Register → Mailpit token → verify pre budúceho ADMIN. V samostatnom psql ako bootstrap owner
   vytvoriť dedikovaný neprivilegovaný login člena taxido_admin_provisioner, nastaviť heslo cez
   maskované `\password`. Presný SQL a offline PropertiesLauncher príkaz sú v README onboarding sekcii.
7. LocalAdminBootstrap vyžaduje `TAXIDO_LOCAL_ADMIN_BOOTSTRAP=confirm-local-initial-admin`, *_local DB,
   loopback port, verified email a dedikované provisioning username/password; TAXIDO_DB_URL musí chýbať.
   Po jedinom úspešnom grante odstrániť provisioning env; ako bootstrap owner zakázať dedikovanému
   loginu LOGIN. Backend sa nikdy nespúšťa s týmto principalom.
8. Login pre ADMIN a syntetické účty, HTTP onboarding/Fleet/tarifa podľa tabuľky. Na celý automatický
   lifecycle použite izolovaný harness.

Defaultne routing, search a dispatch nie sú zapnuté. Samotný profil local nevytvára tarifu ani mock.
Nevymýšľajte coverage/reálne tarify na účely pilotu. Testové dynamické property nastavenia sú iba
v test zdrojoch, neexistuje produkčný demo profil ani endpoint aktivovateľný env prepínačom.

## Bezpečnostné hranice a chýbajúce funkcie

Spring Security ostáva aktívne. Bearer vyžaduje skutočný login; cookie transport stále vyžaduje CSRF,
bearer + session cookie je odmietnutý. Iný zákazník nečíta Booking, iný vodič neprijme ponuku ani
nedokončí jazdu. Runtime nemá ADMIN provisioning EXECUTE ani priame role INSERT.
Kompletné varianty concurrency, revoked ADMIN role/session,
Fleet scope a DB guardov poskytujú existujúce integračné sady, nie iba tento jeden happy path.

Lokálny harness používa syntetické GPS a ETA, lokálny SMTP sink a testovacie účty.
Pilot potrebuje samostatné produktové a prevádzkové rozhodnutia; podrobné A–D rozdelenie je v reporte.
Žiadny benchmark sa z doby trvania testov neodvodzuje.
