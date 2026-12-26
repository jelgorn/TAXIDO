# TAXIDO Driver Android

Natívna aplikácia v Kotline a Jetpack Compose (`eu.taxido.mobile`, debug `.debug`). Produkčný vstup je
`app/MainActivity.kt`; jedna téma a jedna implementácia obrazoviek. Server vlastní ceny, prístup a prechody jazdy.

```text
Compose obrazovka -> DriverViewModel -> DriverCommands / DriverRepository
                   -> AuthRepository / MobileHttpApi -> Spring Boot API
```

`DriverState` vo `DriverViewModel` je autoritatívny stav; `DriverUiMapper` ho iba premieta, jazdu neposúva ani
nevytvára potvrdenia. Jazda je jedna preprava z bodu A do bodu B.

Podpora je iba e-mail: adresa je build property `taxido.support.email` v `gradle.properties`; kontakt je v časti
Pomoc aj na prihlasovacích obrazovkách.

## Session a obnova príkazov

- Po návrate do popredia dočasná chyba `/auth/me` (NETWORK/UNAVAILABLE/RATE_LIMITED) nezruší údaje ani epoch;
  čítania a príkazy naďalej vyžadujú server. Odmietnuté oprávnenie, neplatný protokol alebo odmietnutá rotácia
  zostávajú fail-closed. Rotácia bez odpovede sa zopakuje iba s uloženým tajomstvom, aj po zabití procesu
  ([pravidlá servera](../../docs/architecture/backend.md#login-protection)).
- `DriverCommands` beží na `Dispatchers.IO` a pod jedným mutexom (čítanie, Keystore, atómový zápis, čistenie).
- Journal nedokončeného príkazu je per účet: spoločný súbor patrí účtu, ktorý v ňom má zápis, ďalší účet používa
  vlastný `driver-command-<accountId>.v1`. Cudzí zápis sa nečíta, neblokuje ani nemaže.
- Odmietnutá zmena zostáva viditeľná (`operationError`), aj keď ďalšie čítanie uspeje; zmizne novým pokusom alebo
  keď server ukáže, že jej príčina pominula.
- Pri neistom ACCEPT použi **Obnova príkazu → Overiť výsledok**. ARRIVE/START po skončení jazdy čítajú vlastný
  terminálny doklad; COMPLETE ponúka výslovné zopakovanie pôvodného príkazu.

## Poloha počas ONLINE služby

Jeden `DriverShift`, jeden GPS owner a foreground service. Po reštarte procesu alebo zastavení služby systémom
viditeľná appka polohu online vodiča obnoví sama, ak ju na zariadení už raz spustil, má presnú polohu a zdieľanie
sám nezastavil. Bez otvorenej appky (ani po boote) sa GPS nezapne.
Samotné ONLINE ani bežiaci FGS nepotvrdzujú čerstvú polohu; potvrdiť ju môže iba server. Po ACCEPT/ARRIVE/START
sa upload viaže na autorizovaný booking; po COMPLETE sa služba vráti k dispatchu. Stop/OFFLINE/logout/revokácia
zber zrušia. Ride tracking je predvolene zapnutý v debug aj release
([ADR-001](../../docs/architecture/adr-001-driver-shift-location.md), [ride tracking API](../../docs/architecture/ride-tracking.md)).
Navigačné SDK nikdy samo nepotvrdí príchod ani dokončenie ([nastavenie](../../docs/operations/google-navigation.md)).

## Obrazovky

Spodný panel: **Jazdiť**, **História**, **Zárobky**, **Účet**; skryje sa pri ponuke, aktívnej jazde, obnove
príkazu, dialógu a klávesnici (`navigationSection` v `DriverNavigation.kt`). História a zárobky čítajú iba
serverové dáta viazané na identitu a epochu; zárobky sú nevyplatiteľná evidencia. `FLAG_SECURE` sa nepoužíva.

Cesty pod `app/src/main/java/eu/taxido/mobile/`:

| Súbor / adresár | Zodpovednosť |
|---|---|
| `core/ui/TaxidoTheme.kt`, `DriverComponents.kt`, `DriverDialogs.kt` | Téma, farby, typografia, komponenty, dialógy |
| `feature/driver/` | Workspace, ViewModel, mapa, ponuka a priebeh jazdy, navigačný panel, mapovanie stavu |
| `feature/login/`, `registration/`, `account/`, `vehicle/`, `earnings/` | Prihlásenie, registrácia, účet, vozidlo, zárobky |
| `feature/settings/`, `notifications/`, `session/`, `recovery/` | Poloha a súhlas, upozornenia, prístup, obnova príkazu |
| `feature/offers/` | Krátky zvuk novej ponuky |
| `feature/navigation/`, `core/navigation/` | Ovládanie navigácie a jediný SDK adaptér |

Launcher ikony a splash generuje `python mobile/branding/generate_assets.py` z `mobile/branding/source/`.

## Lokálne pripojenie

Base URL je `taxido.debug.baseUrl` v `local.properties`. Backend podľa [backend README](../../backend/README.md).
Pre `http://127.0.0.1:<port>` nastav `adb -s <serial> reverse tcp:<port> tcp:<port>`, prípadne `10.0.2.2`.
Podmienky a ochrana údajov sa otvárajú z webu `taxido.debug.webUrl` / `taxido.release.webUrl` (bez hodnoty z API originu).
Release vyžaduje HTTPS. Testy používaj na AVD `TAXIDO_API_37`; serial guard sa pre osobný telefón neuvoľňuje.

## Overenie

Z tohto adresára (JDK 21):

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
python scripts/run_device_tests.py --serial emulator-5554
```

Z koreňa repozitára, s Docker Linux engine a voľným emulátorovým portom; runner vlastní jednorazové dáta:

```powershell
$env:TAXIDO_GATE_AVD = 'TAXIDO_API_37'
mobile/driver-android/scripts/Run-DriverDeviceGate.ps1 -Serial emulator-5554   # i21
python -B mobile/driver-android/scripts/run_drv02c_offers_recovery.py --serial emulator-5554 --operation ACCEPT
python -B mobile/driver-android/scripts/run_drv02c_recovery.py --serial emulator-5554
python -B mobile/driver-android/scripts/run_integration_gate.py --gate earn02 --serial emulator-5554
python -B -m unittest discover -s mobile/driver-android/scripts -p test_integration_gate.py
```

Screenshoty sú predvolene vypnuté; jediný opt-in je `-e captureScreenshots true` alebo
`python docs/design/run_ds01_device.py --product driver --serial <emulator> --capture-screenshots`.
Párové scenáre s Customer spúšťa `mobile/customer-android/scripts/run_cust03_cross_app.py`.

## Zvuk novej ponuky

`OfferSound` prehrá `res/raw/new_offer.ogg` raz na každú novú platnú ponuku, keď je vodič ONLINE.
Rovnaké ID ponuky zo SSE aj z REST zaznie iba raz. V tichom režime, v režime Nerušiť, OFFLINE a po
expirácii alebo zrušení ponuky je ticho. Appka neposiela systémovú notifikáciu ponuky ani push.

Na pozadí zvuk funguje, kým je vodič ONLINE bez jazdy a beží služba polohy. Appka vtedy číta ponuky cez
REST rovnako ako v popredí (každých 5 s), alebo ich dostáva cez Driver SSE, ak je zapnuté. Bez bežiacej
služby polohy a po násilnom ukončení appky zvuk nezaznie. Po reštarte procesu môže stále otvorená ponuka
zaznieť ešte raz.

## Driver realtime a lokálny kontrakt RT-03

Driver SSE je predvolene vypnuté. Na izolovaný debug build slúži `-Ptaxido.uat.driverSse=true`.
Ďalšie debug/UAT prepínače, v release vždy vypnuté: `-Ptaxido.uat.trackingGrant=true`,
`-Ptaxido.uat.rideTracking=true` a `-Ptaxido.uat.adaptiveGps=true` (rollback: zostaviť APK bez parametra).
Debug build bez tejto vlastnosti aj release používajú agregované REST čítanie. Výmena APK ukončí
proces aj jeho stream. Nasadenie backendu ani zapnutie zberu nepatria do tohto prepínača.

UI a služba zdieľajú `DriverSessionCoordinator`. Pri aktívnom vlastníkovi a autorizovanej Driver
session načíta active-v2 snapshot, potom otvorí stream od aplikovaného watermarku. Durable rámce
čakajú vo fronte s kapacitou 16. Jeden konzument overuje active-v2 event proof. Publikácia do
StateFlow súčasne mení aktívnu projekciu, generáciu histórie, revízie a podpísaný cursor.
Po 409, neplatnom dôkaze alebo prekročení lokálneho limitu 4096 identít sa vykoná nový bootstrap.
Výpadok pri obnove prihlásenia vodiča neodhlási: ak jednorazový token preukázateľne neopustil zariadenie (alebo
po úspešnej rotácii zlyhalo len čítanie profilu), appka obnovu sama opakuje a nechá potvrdenú jazdu viditeľnú.
Ak mohol byť token spotrebovaný a odpoveď sa stratila, neposiela sa znova a appka požiada o prihlásenie.

Sieťový výpadok zachová posledný dokončený prefix tej istej access session. HTTP open registruje
otvorené spojenie. Heartbeat alebo úspešne spracovaný platný event potvrdí zdravý transport.
Pri rozpore s novšou REST projekciou sa snapshot alebo dôkaz zopakuje
s backoffom. Otvorená história zneplatní staré dáta hneď a zlúči ďalšie obnovy stránky a detailu.
Medzi dokončením obnovy a štartom nasledujúcej je aspoň 500 ms.

Po publikácii živej ponuky môže jeden worker odoslať receipt viazaný na event, ponuku a session.
Fronta má kapacitu 16 čakajúcich receiptov popri jednom rozbehnutom. Pri preplnení sa zahodí
nový receipt a aplikovaný kurzor zostáva platný. Pri strate odpovede je povolený jeden ďalší
pokus pred expiráciou. Rotácia, odhlásenie alebo zmena účtu ruší staré doručovanie.
Po páde procesu môže na serveri chýbať potvrdenie starej session. Nový proces rotuje prihlasovacie
údaje a obnovuje živé ponuky zo snapshotu. Cursor aj rozpracovaný ACK patria iba pôvodnej access
session. Pre rozhodnutie o jazde platia existujúce REST príkazy a ich journal.

Reconnect začína na 1,5 s, pri opakovaných výpadkoch základ rastie dvojnásobne najviac na 48 s.
Rovnomerný jitter pridá 0 až 25 %, najviac na 60 s. Dlhší serverový Retry-After má prednosť.
Pri nečinnosti posiela server Driver heartbeat najviac každé 4 s. Driver ukončí stream
po 9 s bez platnej aktivity. Socket má 8 s connect a 12 s read timeout. Snapshot má samostatný
limit 4 s a proof 3 s. Pri prekročení limitu sa koordinátor vráti k REST a pokračuje od
aplikovaného kurzora. Zoznam ponúk v degradovanom režime má limit 8 s na GET a odstup aspoň
5 s medzi začiatkami aj počas revalidácie známej ponuky podľa Variant B.
Transport plánovaného fallback GET deleguje ďalší pokus na koordinátor aj pri `503 Retry-After: 0`.
Pri prekročení limitu 1 024 evidovaných ID koordinátor skryje ponuky a zneplatní staršie čítania.
REST zoznam ani detail nepublikujú ponuky, kým neuplynie 15 s a úspešne sa neaplikuje nový
autoritatívny snapshot pre aktuálnu session a epochu evidencie. Zlyhanie alebo konflikt snapshotu
ponechá ponuky skryté a použije existujúci backoff. Po úspešnej aplikácii obnoví koordinátor
stream od watermarku práve aplikovaného snapshotu.
Počas obnovy koordinátor spracuje chybu REST zoznamu z aktuálneho čítania. `FORBIDDEN` odoberie
lokálnu autoritu a zastaví realtime. `UNAVAILABLE` zobrazí chybu ponúk a rešpektuje `Retry-After`.
Aktuálny úspech vynuluje počet po sebe idúcich zlyhaní. Neaktuálny výsledok ponechá počet
zlyhaní aj platné retry termíny a ďalší GET sa riadi minimálnym odstupom a pauzou obnovy.
Čerstvosť detailu vychádza zo začiatku zdieľaného GET a najneskôr končí pri pôvodnom TTL.
Readiness má vlastný 15 s lease a počas realtime režimu typicky 10 s obnovu. GPS a predpríkazové
overenia používajú pôvodných vlastníkov. Čerstvá aplikovaná ponuka pripraví potvrdenie priamo.
Po potvrdení vodičom prebehnú finálny readiness GET a offer detail GET pred zápisom zámeru a
serverovým ACCEPT. Opakované doručenie drží najskorší monotónny deadline a pôvodný serverový TTL.
Expirácia alebo zrušenie vyradia akciu aj po replayi. Pri výpadku môže zvyšok pôvodného TTL
uplynúť skôr, než sa použiteľná ponuka obnoví. [Časový rozpočet, kompatibilita a rollback](../../docs/architecture/adr-005-transactional-realtime.md#časový-rozpočet-ponuky-pri-výpadku).

Completion panel obnoví vlastnený detail jazdy a sandbox earning po aplikovanej udalosti
`payment.changed` pre tento booking, po novom snapshote, pri návrate na obrazovku a po stlačení
**Obnoviť**. Každé čítanie má najviac tri 3 s pokusy, s odstupom 500 ms a 1 s alebo s
`Retry-After` do 2 s. Finančná obnova pri odchode, rotácii alebo zmene účtu ruší staré čítanie
a generácia bráni publikácii oneskoreného výsledku. Stav jazdy, potvrdená úhrada, otvorené
overovanie a evidovaný sandbox zárobok majú samostatné indikácie. Pri vypnutom SSE možno
otvorený panel obnoviť ručne alebo opätovným otvorením.

Testy `DriverRealtimeCoordinatorTest` a `DriverRt03IndependentTest` používajú virtuálny čas,
`DriverRt03RestParityTest` kontroluje predvolený REST režim. Skutočný Android/Spring kontrakt: v backende
`test-compile dependency:build-classpath -Dmdep.includeScope=test -Dmdep.outputFile=target/rt03-cp.txt`, zostav
`:app:assembleDebug :app:assembleDebugAndroidTest` a spusti `python scripts/run_rt03_device.py <serial>`.

`DriverWorkspaceDeviceTest` simuluje povolenú polohu a GPS (`DeviceLocationRule`); zostavuje sa s predvolenými
prepínačmi. Po `pm clear` netreba oprávnenia udeľovať ručne.
