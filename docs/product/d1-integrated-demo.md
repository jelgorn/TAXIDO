# D1 — reprodukovateľné integrované demo

Rozsah: CUSTOMER React/Vite browser + DRIVER Kotlin/Compose API37 + Java21 Spring + PostgreSQL17.11,
Flyway V1–V26. [Aktuálne výsledky a verdikty](d1-readiness-assessment.md),
[pilotné brány](d1-pilot-gates.md), [evidencia a recovery matica](d1-evidence/README.md).
Historický [backend runbook](../demo/README.md) zostáva dôkazom svojho pôvodného manuálneho rozsahu.
Jeho interný `DispatchService.offer` nie je automatický dispatch a nie je súčasťou hlavného D1 toku.

## Architektúra a hranica dôkazu

```mermaid
flowchart LR
  W[React / Playwright / cookie + CSRF] --> S[Skutočný Spring REST server]
  A[Driver Android / API37 / bearer] --> S
  S --> D[(PostgreSQL17.11 / taxido_app)]
  F[Flyway / taxido_migration] --> D
  S --> M[Mailpit / SMTP]
  S --> R[Loopback Routes + Matrix contract]
  S --> O[AD03 scheduler / MD01 durable outbox worker]
  O --> C[Loopback FCM contract]
  C --> I[Test APK handler injection / notification tap]
  I --> A
  A --> N[Test APK fake navigation adapter]
```

Hlavný customer booking vzniká výlučne potvrdením v React UI. Android sa prihlasuje cez skutočné
login UI a mobile bearer; vedome zapne ONLINE a MD02 FGS. `adb emu geo fix` dodáva syntetický
platformový GPS vstup produkčnému LocationManager. AD03 sám vytvára SYSTEM offer. MD01 skutočne
zapíše outbox a worker odošle lokálny HTTP provider request. Test APK prenesie tento prijatý payload
do produkčného notification handlera; PendingIntent otvorí čerstvý autorizovaný GET, potom vodič potvrdí ACCEPT.
Provider acceptance ani handler injection nie sú live Firebase delivery.

Navigation test najprv overí produkčný NOT_CONFIGURED, potom explicitne injektuje fake cez existujúci
konštruktor DriverWorkspace. Reálne Android UI, serverové stops a ARRIVE/START/COMPLETE zostávajú.
Fake viewport nie je Google mapa. Arrival callback nikdy automaticky neposiela business command.
Web následne prečíta históriu tej istej jazdy, refreshne ju a vykoná logout/relogin.
Testové controllery sú iba v `src/test`; D1 Kotlin/fake sú iba v test APK. Produkčný JAR/APK nemá D1 režim.

## Konfiguračná matica

| Komponent | D1-TECH | D1-LIVE |
|---|---|---|
| PostgreSQL | Nový disposable 17.11-alpine; migration/runtime oddelene | Schválený staging, backup/restore a oddelené identity |
| Spring | Skutočný server, local/test, loopback; taxido_app | Schválený staging, TLS a produkčné cookie pravidlá |
| React | Skutočný production build v Edge/Playwright | Skutočný staging browser |
| Android | Skutočná debug APK, API37 emulator | Schválená staging APK a fyzický telefón |
| GPS | Emulator → LocationManager → MD02 → AD01 | Fyzický pohyb, accuracy/freshness/OEM |
| Routes / Matrix | Samostatné lokálne kontrakty, isolated-test=true | Restricted server credentials, coverage, billing/kvóty |
| FCM | Lokálny HTTP contract + test APK handler injection | Firebase projekt, ADC, app registration a pozorované doručenie |
| Navigation | Fake adaptér v test APK; produkčný NOT_CONFIGURED | Google SDK Terms/init/route/guidance, Android restricted key |
| SMTP / SMS | Mailpit SMTP; SMS sa neposiela | Schválený delivery provider; SMS iba ak je osobitne potrebná |
| Dispatch | Skutočný AD03 scheduler; bez evaluate/ADMIN offer | Skutočný AD03 scheduler s odsúhlasenými limitmi |
| Tarifa / CASH | Syntetická EUR aritmetika, bez PAID/dokladu | Schválená tarifa, cash proces a doklady |

## Spustenie od čistej DB

Windows PowerShell7, Java21, Git sh, Docker Linux engine, Node24, npm lock dependencies,
Android SDK37/build-tools36 a existujúci Gradle wrapper. Linux port launchera tu nie je overený.
Prvý beh potrebuje Maven/Gradle/npm balíky a Docker images. Neotvárať produkčné `.env`.

1. Overiť `git status --short`, `git rev-parse HEAD`, `git fetch origin main`, `git rev-parse origin/main`.
   Ak ide o reprodukciu historického behu, použiť jeho evidovanú revíziu. Fast-forward iba pri čistom strome.
2. V novom shelli bez `TAXIDO_*`, `SPRING_*` a ADC konfigurácie nastaviť Node24 na PATH.
   U: je iba ASCII `subst` alias tohto checkoutu; pred použitím overiť cieľ cez `subst`.
   Neobsadiť písmeno patriace inému checkoutu.
3. Ignorovaný `mobile/driver-android/local.properties`: `sdk.dir=C\:/Android/Sdk`,
   `taxido.debug.baseUrl=http://127.0.0.1:18130`; všetky Firebase a Navigation keys pre oba varianty prázdne.
   Existujúce live nastavenie neprepisovať, použiť schválenú oddelenú lokálnu konfiguráciu.
4. Spustiť vlastný `TAXIDO_API_37` emulátor, počkať na boot, odomknúť. D1 runner vymaže
   dáta **eu.taxido.mobile.debug** na uvedenom emulátore; nepoužiť zariadenie s potrebnými dátami.
5. Spustiť launcher. Porty 18130/18131/4192 musia byť voľné; cudzie procesy sa nezastavujú.

```powershell
# Z koreňa checkoutu, s Node24 na PATH. U: vytvoriť iba ak je voľné.
subst U: (Get-Location).Path
& C:\Android\Sdk\emulator\emulator.exe -avd TAXIDO_API_37 -no-snapshot-load
# V druhom shelli:
& U:\backend\demo\Run-D1.ps1 -Serial emulator-5554
# Viditeľný browser pre moderovanú prezentáciu: pridať -Headed.
```

Launcher najprv zostaví web a oba debug APK, test-compile a classpath; nespúšťa produkčný JAR s fixture.
Nová DB `taxido_d1_<random>_local`, Mailpit a providery sú jednorazové. Migration principal aplikuje
nezmenené V1–V26. Existujúci LocalAdminBootstrap udeľuje ADMIN iba HTTP registrovanému/overenému účtu,
dedikovaný provisioner následne dostane NOLOGIN. Fleet, approvals, assignments a tarifa idú cez ADMIN API.
Žiadny Booking/Offer/Reservation/GPS SQL seed. D1 test SQL slúži na infra/bootstrap a assertions.

Všetky publikované aplikačné porty sú na 127.0.0.1; D1 overuje Docker port bindings.
Maven/Testcontainers vyžaduje vlastný lokálny Docker control channel, nie verejný TCP Docker daemon.
Nezapínať platené providery. Launcher odmietne live Android keys aj zdedenú provider/DB konfiguráciu.

Výsledky a privátne manifests/logy sú v ignorovanom `.cache/d1`. Heslá, cookies, verification kódy,
control key a kontakty sa nesmú publikovať. Android fixture sa prenáša privátnym stdin, nie CLI argumentmi.
Nakoniec launcher zastaví vlastný server a kontajnery; runner odstráni vlastný GPS job, fixture v app storage
a adb reverse. Nepoužíva Docker prune, persistent volumes ani cudzie kill. Po skončení vymazať test app
dáta a ukončiť iba emulátor spustený týmto behom. Pri havárii identifikovať vlastné PID/session labels.

## Presný scenár produktovej prezentácie

1. Oznámiť „D1-TECH, syntetická trasa/cena, lokálny routing/push a fake navigácia“. Ukázať dva klienty.
2. Customer: registrácia → Mailpit kód → verifikácia → login → profil.
3. Driver: login → schválený profil/vozidlo → ONLINE; vysvetliť, že ONLINE samo nestačí.
   Poloha → vedomý štart služby → server potvrdí sample. Push je signál, doručenie sa negarantuje.
4. Customer: pickup/VIA/dropoff manuálnymi súradnicami, ECONOMY → server quote **2,46 EUR**
   zo syntetických 2 km → čitateľné CASH potvrdenie. Objednať; Moje jazdy ukáže SEARCHING aj po refreshi.
5. Bez ADMIN zásahu počkať na AD03 SYSTEM ponuku a MD01 event. Notification tap → čerstvý detail
   → výslovný ACCEPT. Backend vytvorí jedinú ACTIVE rezerváciu. Customer assignment je existujúca
   obmedzená serverová projekcia, nie zákaznícke live tracking UI.
6. Driver otvorí I22. Ukázať bezpečný NOT_CONFIGURED a potom označený test adapter:
   PICKUP arrival nezmení ASSIGNED → vedomý ARRIVE → START → VIA continue → DROPOFF.
   Navigačný príchod nevykoná COMPLETE. Vodič ho samostatne potvrdí; zobrazí sa CompletionView.
7. Customer História → rovnaké bookingId COMPLETED → refresh/relogin. CASH neznamená PAID.
8. Ukázať iba sanitizované výsledky: SYSTEM audit, jedna rezervácia/release, nemenný quote a outbox.
   Predstaviť samostatné live/pilot blokery, nie tvrdenie o reálnej preprave.

## Ďalšie overenie

`D1DispatchIntegrationTest` má samostatné scheduler/HTTP scenáre dvoch vodičov a ETA outage;
hlavný tok aj táto sada nemajú priamy evaluate/orchestrator trigger. Recovery a systémové device gates
sa reprodukujú existujúcimi [I22](android-driver-active-ride-evidence/README.md),
[MD01](mobile-push-evidence/README.md), [MD02](android-background-location-evidence/README.md)
a [MN01](android-navigation-evidence/README.md) Full harnessmi nad vlastnými fresh fixtures.
Historické výsledky samy osebe nie sú výsledkom aktuálneho D1 behu.

Regression: backend `sh mvnw -B -ntp verify`; web typecheck/lint/test/build/test:browser;
Android wrapper integrity, assembleDebug/assembleRelease/lintDebug/testDebugUnitTest/connectedDebugAndroidTest.
Pri samostatných D1 regression procesoch nastaviť `TAXIDO_D1_TECH=yes`, aby test-only Testcontainers SPI
obmedzilo aj Ryuk port; po skončení ho odstrániť. Hlavný launcher tento procesný opt-in nastaví sám
a na vstupe vyžaduje čistý shell. SPI nemení produkčné JAR ani globálnu Docker konfiguráciu.
Presné aktuálne počty, pokusy a zostávajúce limity sú iba v [D1 evidencii](d1-evidence/README.md).
