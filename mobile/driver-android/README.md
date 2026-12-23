# TAXIDO Driver Android

Natívna aplikácia v Kotline a Jetpack Compose. Produkčný vstup je `app/MainActivity.kt`. V projekte je jedna téma a jedna implementácia jednotlivých obrazoviek.

Tento adresár je jediný zdroj aplikačného UI. Staré renderery, alternatívna téma a migračné názvy boli odstránené; pôvodný dizajn sa pri čistení nemenil. Rozbalený React export a zastarané migračné reporty už nie sú súčasťou pracovných zdrojov. Natívna Compose integrácia podľa návrhu MagicPath vrátane mapového náhľadu a obnovy polohy/session je commitnutá; live integrácie, overenie na fyzických zariadeniach a produkčné schválenie zostávajú samostatnými otvorenými bránami. Pôvodný ZIP vlastník repozitára zámerne odstránil.

## Stav a backend

MainActivity explicitne používa `WindowCompat.setDecorFitsSystemWindows(window, false)`;
existujúce Compose safeDrawing/IME padding spravujú systémové a klávesnicové insets aj na starších
Androidoch. Zabraňuje to dvojitému zmenšeniu textových formulárov pri `adjustResize`.
Oprava a cielené fyzické overenie API 29: [STATUS](../../docs/STATUS.md#android-ime-fix).

`DriverTextField` vlastní jediný rámik pre default/focus/error/disabled stav a natívne
zviditeľnenie celého poľa cez `BringIntoViewRequester`. IME padding zostáva v prihlasovacom
hoste. E-mail používa Next, heslo Done; Done používa rovnakú validáciu a prihlasovaciu akciu
ako tlačidlo. Rozsah overenia: [STATUS](../../docs/STATUS.md#android-input-ime-20261125).

```text
Compose obrazovka -> DriverViewModel -> DriverCommands / DriverRepository
                   -> AuthRepository / MobileHttpApi -> Java Spring Boot API
```

`DriverState` vo `DriverViewModel` je autoritatívny stav funkcií vodiča. `DriverUiMapper` ho iba premieta na údaje pre vykreslenie; neposúva jazdu ani nevytvára potvrdenia. Session vlastní `AuthRepository` a navigačný SDK stav `DriverNavigationOwner`.

Prihlásenie/session, profil a priradené vozidlá, ONLINE/OFFLINE, ponuky, ACCEPT/DECLINE, ARRIVE/START/COMPLETE a obnova príkazov používajú existujúce repozitáre a serverové API. GPS, foreground service, FCM a navigácia zostávajú v pôvodných natívnych adaptéroch.

Pri návrate do popredia dočasná NETWORK/UNAVAILABLE/RATE_LIMITED chyba `/auth/me`
nezruší existujúce prihlasovacie údaje ani epoch. Feature reads, autorizácia každého príkazu
a časovo obmedzené GPS overenie naďalej vyžadujú server. Odmietnuté oprávnenie, neplatný
protokol alebo neúspešná rotácia ostávajú fail-closed; neistý refresh token sa neopakuje.
`revalidate()` vracia výsledok čerstvého overenia oddelene od zachovania credentials.
Push tap pri neúspešnom `/auth/me` skončí bez načítania alebo otvorenia ponuky; zachovaná
session sama neudeľuje nové overenie. Úspešná bezpečná rotácia naďalej overí identitu cez `/me`.

`DriverCommands` má predvolený kontext `Dispatchers.IO`; aj aplikačný vlastník ho dodáva explicitne. Čítanie, Keystore/šifrovanie, atómový zápis a čistenie ostávajú pod jediným mutexom mimo Main. Pred HTTP musí úspešne skončiť zápis pôvodného intentu, kontrola zrušenia a kontrola session/epochu. Zrušenie počas blokujúceho zápisu ho nemusí prerušiť: zapísaný intent ostáva na obnovu, bez následného HTTP. Návrat do ViewModelu zachováva jeho dispatcher. JVM fixtures s pamäťovým úložiskom a virtuálnym časom dodávajú svoj testovací dispatcher explicitne.

Pri neistom ACCEPT použite **Obnova príkazu → Overiť výsledok**. Číta pôvodnú ponuku aj
bez GPS. Ak server ešte neuložil konečný stav alebo je nedostupný, použite overenie neskôr.
ARRIVE/START po skončení pôvodnej jazdy používa vlastný terminálny doklad a zobrazí,
či audit príkaz potvrdil. Aktuálna jazda sa zobrazuje samostatne. Pri COMPLETE ostáva
k dispozícii výslovné zopakovanie pôvodného príkazu.
[Kontrakt obnovy](../../docs/product/android-driver-operations.md#obnova-pôvodného-príkazu-50) ·
[Overenie](../../docs/STATUS.md#client-fix-09).

Zápis osobných údajov/dokladov, registrácia vodiča a vlastná zmena priradeného vozidla zatiaľ nemajú podporovaný kontrakt v tomto klientovi. Profil a registračná pomoc preto odkazujú na správcu; nezbierajú údaje do neukladateľného formulára. Prihlásenie a zobrazenie potvrdenej identity/vozidla zostávajú zapojené.

## Poloha počas ONLINE služby

DRV-LOCATION-UX-01 používa jeden DriverShift, GPS owner a foreground service. Pri prvom
vedomom ONLINE vodič prečíta účely, voliteľne zvolí customer sharing (default vypnuté) a povolí
presnú polohu. Po úspešnom Android grante pokračuje ten istý setup; netreba druhé potvrdenie.
Account/purpose-versioned acknowledgement nie je aktívna session a nenahrádza OS povolenie.
Prihlásenie, boot a nový proces nikdy samy nezapnú GPS. Ďalší ONLINE s platným nastavením
neopakuje dialóg. Approximate/denial majú inline vysvetlenie a kontextovú obnovu cez Android.
Domovská ONLINE obrazovka pri aktívnej službe zobrazuje aj nepotvrdený stav polohy
(hľadanie, nepresnosť, zastaranie alebo čakanie na server). Samotný ONLINE ani bežiaci FGS
nepotvrdzujú čerstvú polohu; platný receipt môže potvrdiť iba server.

Po ACCEPT/ARRIVE/START sa nemení consent: opt-in upload sa viaže na aktuálny autorizovaný
booking pod rovnakou službou; po COMPLETE sa služba vráti k dispatchu. Bez customer opt-in
sa počas jazdy GPS nezbiera. Stop/OFFLINE/logout/revokácia zber zrušia. Manuálne ride tlačidlá
zostávajú použiteľné pri chybe GPS; pri prerušenom GPS je dostupná kontextová obnova.
Detail jazdy nemá kartu zdieľania polohy. Stop a receipt
diagnostika sú v nastaveniach, Stop aj v notifikácii. Nastavenie možno upraviť v Poloha a upozornenia; zmena
najprv zastaví službu. Ride gate zostáva existujúci explicitný debug/UAT opt-in, release OFF.
[Kontrakt](../../docs/product/android-driver-shift-service.md), [testy](../../docs/STATUS.md#drv-location-ux01).

## Menu vodiča

Plávajúci spodný panel má štyri sekcie **Jazdiť**, **História**, **Zárobky** a **Účet**. Jeho viditeľnosť
určuje iba `navigationSection` v `DriverNavigation.kt`: skryje sa pri ponuke, aktívnej jazde, obnove príkazu,
otvorenom dialógu a klávesnici. Zoznam ponúk je na obrazovke
Jazdiť počas ONLINE. Pridelená jazda má prednosť a dostupný kontakt na zákazníka ostáva pri jazde.
Účet združuje profil, schválenie vodiča a vozidla, vozidlo, nastavenia polohy a upozornení,
oprávnenia Androidu, Pomoc a odhlásenie. Vzhľad sa riadi motívom Androidu. Správca naďalej
spravuje doklady a priradenie vozidla. Pomoc vysvetľuje tieto dostupné možnosti.

## História jázd

Sekcia **História** aj **Zárobky → História jázd** otvárajú `DriverDestination.HISTORY` aj pri OFFLINE stave.
Skratka po dokončení jazdy vedie do rovnakého zoznamu. Z detailu sa vodič vráti do zoznamu a odtiaľ
do zárobkov, ak z nich prišiel, inak na Jazdiť. `DriverHistoryRoute` viaže
`DriverHistoryOwner` na aktuálny `DriverRepository`, identitu a epochu. Pri otvorení a ON_RESUME
načíta prvú stránku. Odchod, ON_PAUSE, logout a zmena účtu rušia požiadavku a čistia pamäťový
stav. Po novom procese sekcia načíta serverové dáta. Zoznam podporuje loading, empty, error,
retry, obnovu a stránkovanie cez serverové `hasMore`. Detail má vlastný GET, návrat a obnovu.

`DriverHistoryJson` overuje tvar oboch odpovedí aj identitu detailu. Obrazovka zobrazuje
dokončené a ukončené jazdy, cenu zákazníka, metódu a osobitný stav platby. Dátumy sú
v Europe/Bratislava. Pri chýbajúcom historickom štítku alebo snímke vozidla je dostupný
textový fallback. Zobrazenie používa C2/Lato, existujúce prístupnostné komponenty. `FLAG_SECURE` sa nepoužíva.
História má vlastný lifecycle čítania a nepoužíva GPS, foreground service ani mapové SDK.

[API](../../docs/product/booking-fulfillment-details.md#driver-ride-history),
[overenie](../../docs/STATUS.md#demo-04-h).

## Zárobky

Sandbox je predvolený pohľad v existujúcej sekcii Zárobky. Číta serverový denný súhrn
Europe/Bratislava, celé obdobie a stránkovanú evidenciu. Rozpis oddeľuje čakajúce a potvrdené
sumy za deň a celé obdobie. Rozpis jazdy ukazuje cenu s DPH,
províziu podľa uloženého snapshotu, evidovaný zárobok a payment/reconciliation stav.
Plný refund ukáže korekciu a nulový čistý zárobok. Prehľad a detail sú označené
ako nevyplatiteľná demo evidencia. Completion a história čítajú ten istý owner earning
detail. Pri chýbajúcom receipte zobrazia nedostupnosť. Klient prenáša a formátuje serverové sumy.
Prepínač **Historická DEMO evidencia** používa pôvodné V31 API so súhrnom za celé obdobie.
[Sandbox kontrakt](../../docs/architecture/backend.md#sandbox-driver-earnings).

Obrazovka číta EARN-01 súhrn a históriu cez existujúci bearer transport. Oba GET používajú aktuálnu identitu a epochu. Sumu uchováva `BigDecimal` a zobrazuje ju v EUR na dve desatinné miesta. Súhrn a história sú dva samostatné serverové čítania.

Stav patrí cieľu Earnings v rámci existujúceho workspace. Vstup, návrat do popredia a tlačidlo obnovy načítajú prvú stránku. Odchod, pozastavenie a zmena session zrušia čítanie a vyčistia stav. História používa veľkosť 20, serverové `hasMore` a poradie podľa času dokončenia a ID. Záznamy sa pri posune stránok deduplikujú. Stav sa neukladá na disk.

`EARNING_RECORDED` je evidovaný zárobok. `PAYMENT_CONFIRMED_DEMO` je simulované potvrdenie platby. Zobrazenie rozlišuje CASH a CARD a označuje internú DEMO evidenciu.

MOBILE-UX-POLISH-01 (2026-11-24) prenáša hierarchiu Driver predlohy MagicPath
`468745397620326400`, prototyp `468745431694856192`, revízia `472044952008921088`:
charcoal pozadie, Lato, lavender akcent, jedna dominantná suma a oddelené riadky histórie.
Read-only export nie je runtime kód. Prvý údaj je serverový zárobok za **celé obdobie**,
nasleduje počet dokončených jázd. Potvrdené/čakajúce DEMO sumy, hrubá hodnota a provízia
sú v rozbaliteľnom rozpise. UI zachováva stručné upozornenie, že nejde o zostatok na vyplatenie.
Denné/týždenné súhrny, filtre, grafy a výplaty sa bez príslušného kontraktu nezobrazujú;
nepočítajú sa z neúplnej stránky histórie. Potvrdená nula, prázdna história, loading a chyba
sú odlišné stavy. Existujúce retry/refresh/paging callbacky a autorizovaný read owner sa nemenili.

Prázdne ponuky a stavy histórie používajú `DriverEmptyState` s lokálnou dekoratívnou
3D glossy ilustráciou. História rozlišuje prázdnu serverovú odpoveď a chybu čítania. Sandbox zárobok jednotlivého bookingu môže byť nedostupný. Provenance, úplné image_gen prompty a SHA-256
sú v `app/src/main/assets/licenses/empty-state-art.json`. Nejde o launcher/splash assety.
Research oficiálnych Uber/Bolt/Lyft help stránok, výsledky kontrol a zostávajúce gates:
[STATUS](../../docs/STATUS.md#mobile-ux-polish-01). Vizuálny súhlas zostáva PENDING.

Izolované overenie aktuálneho APK, V31 a serverového DEMO potvrdenia používa existujúci snapshot runner:

```powershell
$env:TAXIDO_GATE_AVD = 'TAXIDO_API_37'
python -B mobile/driver-android/scripts/run_integration_gate.py --gate earn02 --serial emulator-5554
```

Runner vyžaduje debug loopback na porte 18130, Docker Linux a voľný emulátorový port. Zariadenie aj DB vlastní fixture a po teste ich uprace. Zachováva capture OFF. Aktuálne výsledky eviduje [STATUS](../../docs/STATUS.md#earn02).

## Kde upravovať UI

Všetky cesty nižšie sú pod `app/src/main/java/eu/taxido/mobile/`:

| Súbor / adresár | Zodpovednosť |
|---|---|
| `core/ui/TaxidoTheme.kt` | Jediná téma aplikácie |
| `core/ui/DriverComponents.kt` | Farby, Lato typografia, tlačidlá, polia, ikony a značky zastávok |
| `core/ui/DriverDialogs.kt` | Spoločné potvrdenia a dočasná spätná väzba |
| `feature/driver/DriverWorkspace.kt` | Existujúci ViewModel, jeho životný cyklus, udalosti a navigácia |
| `feature/driver/DriverScreen.kt` | Mapa, offline/online, ponuka a priebeh jazdy |
| `feature/driver/DriverUiState.kt`, `DriverUiMapper.kt` | Údaje pre UI a ich mapovanie zo serverového stavu |
| `feature/driver/DriverBottomNavigation.kt`, `DriverNavigation.kt` | Spodný navigačný panel, jeho viditeľnosť a navigačné ciele |
| `feature/login/` | Prihlásenie a registračná prezentácia |
| `feature/account/`, `feature/profile/`, `feature/vehicle/` | Profil, osobné údaje/doklady a vozidlo |
| `feature/earnings/` | Zárobky v podporovanom stave dostupnosti údajov |
| `feature/settings/`, `feature/notifications/` | Poloha, súhlas, služba a upozornenia |
| `feature/session/SessionStatusScreen.kt`, `feature/recovery/` | Prístup, bezpečnostné stavy a obnova pôvodného príkazu |
| `feature/navigation/`, `core/navigation/` | Ovládanie navigácie a jediný SDK adaptér/vlastník |

Podrobnosti jazdy používajú skutočné zastávky vrátane medzizastávok a existujúci autorizovaný kontakt. Nie je tu druhý renderer, alternatívna téma ani produkčný prepínač testovacieho náhľadu. Testy dodávajú dáta rovnakým komponentom, ktoré používa aplikácia.

## Lokálne pripojenie

Base URL sa načítava z `local.properties` cez `taxido.debug.baseUrl`; nie je uložená v obrazovkách. Java backend a PostgreSQL sa spúšťajú podľa `../../backend/README.md` s reálnym nakonfigurovaným portom.

Pri URL `http://127.0.0.1:<port>` v emulátore nastav `adb -s <serial> reverse tcp:<port> tcp:<port>`. Pre priamy prístup na hostiteľa môže debug konfigurácia použiť `10.0.2.2` s príslušným portom. Release naďalej vyžaduje HTTPS; nastavenia TLS sa nemenili.

Pri ručnom výbere serialu over `adb -s <serial> emu avd name`. Na TAXIDO testy používaj `TAXIDO_API_37`.

## Overenie

### Fyzický telefón — DRV-DEVICE-01

Aktuálny výsledok a hranice: [STATUS](../../docs/STATUS.md#drv-device-01).
DRV-DEVICE-02 pridáva iba debug časovú diagnostiku existujúceho dispatch location toku:
[význam eventov a postup](../../docs/product/android-driver-availability-operations.md#drv-device-02--cielená-diagnostika-kontinuity),
[aktuálny gate](../../docs/STATUS.md#drv-device-02). Tag `TaxidoLocation` neobsahuje polohu,
identitu ani tokeny; release ho nezapína. Nezamieňať meranie network providera za GNSS.
DRV-DEVICE-03 dopĺňa bounded zachovanie dispatch providera pri obnove session: existujúca
15 s serverová lease sa nepredlžuje, upload čaká na nové overenie credentials a profilu.
Vonkajší bez-USB výsledok a neaktivovaný lokálny coverage návrh vlastní
[samostatný gate](../../docs/STATUS.md#drv-device-03), nie starší emulátorový PASS.
Existujúce `Run-DriverDeviceGate.ps1` / `run_integration_gate.py` vlastnia jednorazový
emulátor a čistia jeho dáta. Ich serial guard sa pre osobný telefón nesmie uvoľniť.
Fyzický test používa samostatné ADB príkazy s explicitným serialom, bez wipe/`pm clear`.

```powershell
adb devices -l
$deviceSerial = '<autorizovaný fyzický serial>'
adb -s $deviceSerial shell getprop ro.build.version.release
adb -s $deviceSerial shell getprop ro.build.version.sdk
adb -s $deviceSerial shell pm path com.google.android.gms
adb -s $deviceSerial shell pm list packages eu.taxido
adb -s $deviceSerial reverse --list
```

Najprv overiť existujúci package/podpis a bezpečný debug APK: `eu.taxido.mobile.debug`,
loopback `http://127.0.0.1:18130`, prázdne Navigation/Firebase kľúče, Firebase auto-init OFF.
Použiť existujúce APK preflight funkcie v `run_integration_gate.py`; nespúšťať jeho emulator main.
Izolovaný runtime vlastní test-classpath `FullAppE2eFixture`: nová PostGIS DB, loopback Google Routes a Matrix,
API 18160/control 18161, GoPay worker/checkout OFF. Vyžaduje explicitné
`TAXIDO_FULL_APP_E2E=confirm-isolated-controlled-card-only`, súkromný nový
`TAXIDO_NEXT_AUTH_READY` manifest.
Manifest, prihlasovacie údaje a presné polohy nevypisovať do evidencie.

Po štarte runtime a overení neprítomnosti konfliktu vytvoriť iba vlastný tunnel
`adb -s $deviceSerial reverse --no-rebind tcp:18130 tcp:18160`. Debug loopback cez USB
nemení TLS validáciu; pri HTTPS musí byť certifikát riadne dôveryhodný. Inštalácia používa
`adb -s $deviceSerial install -r -t <overený-debug.apk>` a zachováva dáta existujúceho debug účtu.

Cez UI overiť login, zamietnutie/povolenie polohy, ONLINE, jediný FGS a notifikáciu,
serverom prijaté vzorky, background, zamknutie, výpadok/obnovu vlastného USB tunnelu,
OFFLINE a nový štart/session. Výpadok tunnelu je výpadok API cesty, nie vypnutie internetu.
Rozlíšiť Android network location od satelitného GNSS; FGS bez nových fixov nie je GPS PASS.
Pri process death overiť skutočný zánik/starý a nový PID; odmietnutý SIGKILL nie je vykonaný test.
Force Stop/instrumentation ani výmena APK sa nesmú označiť ako bežné systémové ukončenie procesu.
Nepoužívať `emu geo fix` ani iný writer pre fyzickú identitu. Dispatch/CARD E2E vyžaduje
schválenú coverage pre skutočnú polohu; existujúca FULL_APP coverage nezahŕňa Ružomberok.
Na konci OFFLINE/stop, autorizovaný `/stop` vlastnej fixture a odstrániť iba pridaný reverse.
Screenshoty zostávajú OFF; FCM/Navigation bez konfigurácie sú NOT_VERIFIED.

FULL-APP-E2E-01 používa spoločný HTTPS launcher z koreňa repozitára:
`ops/staging/Run-NextHttpsGate.ps1 -ConfirmIsolated -FullAppE2e -PrivateDirectory <nový-ASCII-adresár> -Node <Node24.exe> -Nginx <nginx.exe>`.
Použije sa testovací Google Routes a Matrix HTTP server,
čerstvá PostGIS DB a jediný Spring backend. [Web README](../../web/README.md#full-app-e2e-01-web-card--native-driver--customer-history)
vlastní úplný príkaz a predpoklady.

Historický V41 beh odmietol manifest, ktorý deklaroval V40. Aktuálny runner očakáva V45
a overenú identitu Flyway manifestu. Výsledky konkrétnych behov eviduje STATUS.

Browser vytvára nový CARD intent/Booking cez skutočný UI/API tok s kontrolovaným test-only
providerom. Dve cielené Android metódy vykonajú ONLINE/GPS, prijatie SYSTEM ponuky so stratou
odpovede a lifecycle po skutočnom ukončení procesu. Každý prechod čaká na overenie v browseri.
Produkčný APK/UI a session/GPS owners sa nemenia. Test APK, jeho hash a nainštalované bajty
overuje existujúci snapshot runner. Nejde o fyzický GPS, reálny GoPay alebo vykonaný capture;
finančný výsledok je kontrolovaný AUTHORIZED a CAPTURE vo fronte. CASH zostáva zakázaný.
[Výsledok](../../docs/STATUS.md#full-app-e2e-01).

DRV-REAL-01 používa existujúci izolovaný I21 recovery runner s lokálnymi Google HTTP fixtures:

```powershell
$env:TAXIDO_GATE_AVD = 'TAXIDO_API_37'
python -B mobile/driver-android/scripts/run_integration_gate.py --gate i21 --serial emulator-5554 --recover-lost-accept
```

Príkaz je z koreňa repozitára.
Runner používa disposable Spring/PostgreSQL/PostGIS a emulované GPS. Predpokladom je
kontrolovaný AUTHORIZED CARD fixture, nie skutočný GoPay checkout. Po COMPLETE sa CAPTURE
iba zaradí; test nevykonáva CAPTURE/VOID/REFUND ani cez kontrolovaný provider.
Kontroluje stratu ACCEPT odpovede, nový proces, manuálny lifecycle, cudzieho vodiča,
idempotentné replay a Customer HTTP detail. Nie je to úplný I21, Web Customer E2E,
fyzický GPS ani vizuálny súhlas. Nové CASH bookingy zostávajú zakázané; web má iba
neaktívne tlačidlo Hotovosť. Výsledok konkrétneho behu vlastní [STATUS](../../docs/STATUS.md#drv-real-01).

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
python scripts/run_device_tests.py --serial emulator-5554
```

Runner používa aktuálne UI, kontroluje potvrdenia/obnovu/ochranu kontaktu, reálne systémové písmo 200 % a landscape. Obnoví pôvodné nastavenia emulátora. Logy ukladá do `.cache/driver-android/device/` v koreni repozitára; snímky iba pri výslovnom `--capture-screenshots`. Vyžaduje izolovaný emulátor; nečistí jeho dáta automaticky.

Rovnaký opt-in podporuje kompatibilný vstup `python docs/design/run_ds01_device.py --product driver --serial <emulator> --capture-screenshots` z koreňa repozitára. Bez prepínača runner vždy odovzdá `captureScreenshots=false`; pri priamom spustení instrumentation je jediný opt-in `-e captureScreenshots true`. I21/MD01 vždy zachovávajú capture OFF. Funkčné a layout assertions sa vykonávajú aj bez snímok. Opt-in píše iba syntetické testové obrazovky do aplikačného `no_backup/driver-ui-*.png` alebo `no_backup/drv02c-*.png` a exportuje tieto povolené názvy do ignorovaného `.cache/driver-android/device/screenshots/`. Runner nemaže staršie dôkazy ani cudzie súbory; izolovaný emulátor a lokálna cache ostávajú vo vlastníctve testu. Offline host test overuje aj export zo syntetických bajtov a zlyhanie bez capture, bez snímania zariadenia.

Časť workspace testov používa skutočné ViewModely/Commands/Repository s riadeným transportom. Nenahrádza to živý Android -> Spring Boot/PostgreSQL E2E test. Existujúce špecializované backendové/providerové brány zostávajú samostatné.

### Historické DRV02C a I22 procesné recovery brány

Používajú rovnaký snapshot, BuildConfig/DEX preflight, kontrolu nainštalovaných APK a cleanup ako I21/MD01 nižšie. Vyžadujú samostatný API 37 emulátor zo zadanej AVD šablóny, JDK 21 a Docker Linux engine; runner vlastní jeho jednorazové dáta aj Spring/PostgreSQL fixture. Capture/export zostáva OFF.

```powershell
$env:TAXIDO_GATE_AVD = 'TAXIDO_API_37'
python -B mobile/driver-android/scripts/run_drv02c_offers_recovery.py --serial emulator-5554 --operation DECLINE
python -B mobile/driver-android/scripts/run_drv02c_offers_recovery.py --serial emulator-5554 --operation ACCEPT
python -B mobile/driver-android/scripts/run_drv02c_recovery.py --serial emulator-5554
```

Vstupy delegujú na `run_integration_gate.py --gate drv02c --operation ...` alebo `--gate i22`. Nevykonávajú vlastnú inštaláciu. Offer brána má pôvodné prepare/restore metódy; I22 spája permission matrix, aktuálne lifecycle/recovery UI assertions, reálnu prípravu a pôvodný COMPLETE A/B/contact recovery scenár. Počty aktuálnych metód sa overujú explicitne; historický počet vykonaní sa neprenáša na nový strom.

Runner odovzdáva testovej fixture explicitný `TAXIDO_I21_FIXTURE_SCENARIO`: predvolený `I21`
vyžaduje presne dve straty odpovede, `ACCEPT_RECOVERY` a `DECLINE_RECOVERY` presne jednu.
Výber vychádza z CLI brány/operácie; diagnostika `-RecoverLostAccept` používa `ACCEPT_RECOVERY`.
Neznámy scenár je chyba, chýbajúca alebo nadbytočná strata zlyhá assertion. Fixture neodvodzuje
očakávanie z pozorovaného počtu. Spúšťajte tieto brány aj samostatné Gradle overenia sériovo.

`LogoutStorageDeviceTest` overuje skutočný AtomicFile a Android Keystore nad vlastnými
syntetickými súbormi/aliasmi vrátane odobratých práv, neobnoviteľnej `.bak` a chyby po otvorení.
Spúšťa sa cez snapshot runner ako cielená diagnostika `--gate i21 --test-class eu.taxido.mobile.LogoutStorageDeviceTest`.
Jeho riadený auth transport nie je Spring E2E; reálny login/logout overuje predvolený I21.

Po explicitnom UI opakovaní COMPLETE A aktuálny workspace uprednostní aktívnu B pred starým textovým potvrdením s UUID. Test preto čítaním skutočného stavu APK overí dekódované potvrdenie A (booking, driver, vehicle, terminal status a časy), zatiaľ čo viditeľná obrazovka aj autorizovaný GET musia naďalej zobrazovať ASSIGNED B bez potvrdenia jej dokončenia. SQL kontrola vyžaduje jediný terminálny prechod A a nedotknutú kapacitu B; žiadny ViewModel príkaz sa z testu nevolá.

Pozastavenie profilu počas aktívnej jazdy sa kontroluje cez načítaný stav SUSPENDED, skutočne zakázané lifecycle/call ovládanie a neprítomnosť kontaktu. Starý profilový text sa na tejto obrazovke nezobrazuje; fixture zároveň naďalej vyžaduje autorizovaný read, odmietnutý lifecycle zápis a neprístupný kontakt.

Normálny bootstrap sa overí pred Phase B: UID-scoped SIGKILL, zánik PID, nový PID, nezmenený šifrovaný intent a žiadna business mutácia. I22 navyše overí ukončenie procesu po odobratí polohy. Phase B instrumentation vytvorí vlastného nového Compose vlastníka; výsledok preto rozlišuje native Phase A PID, host PID pred/po ukončení a inspector PID. Referencie intentu aj account sa porovnávajú v APK; host porovná ciphertext s hashom uloženým natívnou prípravou. Výsledky sú iba v ignorovaných `.cache/drv02c/gate-*/results.json` a `.cache/i22/gate-*/results.json`. FAIL/SKIP/zero-test, nesúlad APK alebo nenulový fixture exit bránu neuzavrú úspešne; cleanup chyby ostávajú oddelené. Cielený `--test-class` je vždy iba diagnostika, nie celý recovery gate.

### I21 a MD01 nad aktuálnym UI

Z koreňa repozitára, s JDK 21, Maven, Python 3, Docker Linux engine a šablónou `TAXIDO_API_37`.
Port emulátora musí byť voľný. Runner spustí vlastnú inštanciu s jednorazovými dátami:

```powershell
$env:TAXIDO_GATE_AVD = 'TAXIDO_API_37' # Názov lokálnej AVD šablóny.
mobile/driver-android/scripts/Run-DriverDeviceGate.ps1 -Serial emulator-5554
mobile/driver-android/scripts/Run-PushDeviceGate.ps1 -Serial emulator-5554
```

Spúšťajú sa postupne. Efektívna debug konfigurácia musí mať `API_BASE_URL` presne `http://127.0.0.1:18130`,
prázdne `NAVIGATION_API_KEY`, `PUSH_APIKEY`, `PUSH_APPID`, `PUSH_PROJECTID`, `PUSH_SENDERID`,
`PUSH_ENVIRONMENT=test` a `RIDE_TRACKING_ENABLED=false`. Hodnoty rieši existujúci Gradle loader
`local.properties`; prítomnosť povoleného textového riadka nie je bezpečnostný dôkaz.
Runner vynúti nový build oboch debug APK cez `--rerun-tasks` do výstupu Gradle určeného pre tento beh.
APK, BuildConfig a výstupné metadáta skopíruje do samostatného súkromného adresára behu. Na Windows
prístup nastaví pomocou ACL aktuálneho účtu. Pred štartom fixture alebo inštaláciou overí generovaný
BuildConfig proti skutočnej DEX triede v kópii APK. Používa SDK
`cmdline-tools/latest/bin/apkanalyzer` a `build-tools/36.0.0/aapt2`; chýbajúce nástroje alebo neznámy
formát BuildConfig znamenajú FAIL. Overí debug variant/package/version, test runner/target,
prázdny Google manifest key, vypnutý Firebase messaging/analytics auto-init a neprítomnosť
`google_app_id` resource. ADB dostane iba absolútne cesty k týmto kópiám. Zmeny výstupu Gradle ich
neprepíšu. Runner overí hashe kópií pred inštaláciou a po nej a porovná ich s hashmi oboch
nainštalovaných base APK. Táto kontrola predpokladá dôveryhodný ADB a lokálny účet runnera.
Runner overí vlastníka lokálneho konzolového portu podľa vlastného procesu a jeho jednorazového
dátového adresára. Pred zásahom do balíkov kontroluje identitu bootu. Reverse mappings musia byť prázdne.
Runner zostaví backend test sources,
vytvorí čerstvú fixture cez existujúci
`AndroidDriverDeviceFixture` alebo `AndroidPushDeviceFixture`, použije loopback 18130/18131 a syntetické GPS.
Spring, Flyway a disposable PostgreSQL sú skutočné; Matrix/FCM sú lokálne HTTP stubs. Nie je to live Firebase delivery.

I21 predvolene vykoná permission matrix, prístupové/UI/Keystore/auth testy a aktuálny `LiveDriverDeviceTest`
vrátane pozastavenia účtu, ONLINE/OFFLINE, expiry, cudzej ponuky, DECLINE/ACCEPT s post-commit response loss,
obnovy a ARRIVE/START/COMPLETE. Host potom overí nový PID, zachovanie neistého intentu a nulový bootstrap replay.
`-TestClass` a `-RecoverLostAccept` sú iba označené cielené diagnostiky, nie plný I21 PASS.

MD01 vykoná notification UI, permission denial/grant, reálnu registráciu, scheduler/outbox, systémový
PendingIntent, rovnaký event opakovane, expiry, explicitný ACCEPT a zmenu účtu. Fáza A uloží testový stav
iba do app-private no-backup súborov. Pôvodné produkčné PendingIntenty sa zachovajú v testových notifikáciách
s dlhším timeoutom, testovými názvami a vypnutým auto-cancel, aby sa dala overiť aj podporovaná post-TTL
deduplikácia a opakovaný systémový tap. UI scenár končí riadnym JUnit PASS. Po ňom runner spustí normálnu
aplikáciu a pripojí procesovú prípravu `prepareNotificationForActualProcessDeath` cez
`am instrument --no-restart`, aby štart ani JUnit koniec nezrušili notifikáciu implicitným force-stop.
Táto príprava cez existujúce HTTP obnoví syntetický GPS sample B, vytvorí novú skutočnú SYSTEM ponuku/outbox
pre B, použije produkčný `AndroidPush.receive` a pôvodný PendingIntent. Po prvom otvorení a serverovom
zrušení objednávky ponechá notifikáciu pre post-TTL replay. Nepoužíva Compose test rule: jej coroutine-test
handler sa na tomto toolchaine nevie pripojiť po štarte Application. UI assertions zostávajú v prvom scenári.
Host zaznamená PID, vykoná UID-scoped SIGKILL a overí zánik PID aj zachovanie systémovej ponukovej notifikácie.
Cez notification shade otvorí už spotrebovaný event v normálnom **novom PID**; overí nezmenený ledger/ciphertext,
nulové detailové GET a žiadne automatické rozhodnutie. Produkčný bootstrap počas overovania session odstráni
staré notifikácie; runner to overí, neobchádza tento bezpečnostný postup. Opakované doručenie pôvodného
PendingIntentu aj starý účet sa navyše overujú v UI scenári. Kontrolná fáza B (`md01Recovery=yes`, runner ju
zadáva automaticky) sa cez `--no-restart` pripojí do tohto nového PID a overí vlastníka, ciphertext kontextu,
v2 ledger, odmietnutie starého kontextu a podporované deduplikačné okno. Všetky instrumentation fázy musia
vrátiť riadny JUnit PASS.
[AOSP implementácia no-restart](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/am/ActivityManagerService.java)
vysvetľuje odlíšenie od predvoleného force-stop. Následné workspace
regresie používajú riadený transport a sú tak aj označené; nenahrádzajú Spring/PostgreSQL scenáre.
Predvolený MD01 dopĺňa tri workspace prípady: rovnaký event po zmene epochu, pending rozhodnutie a
prioritu všetkých troch fáz aktívnej jazdy vrátane reálneho súboru/rollbacku. Samostatne overí zachovanie
INCONSISTENT varovania. Ostatné workspace prípady zostávajú v plnej UI sade `run_device_tests.py`.

Fixture obsahuje `email`, `otherEmail`, `password`, `controlKey`, `driverId`; ID a secrets generuje existujúci
backend test setup. Runtime manifest v `.cache/i21/` alebo `.cache/md01/` sa nesmie commitovať ani vypisovať.
Runner ho prenesie cez stdin do `no_backup`, nie cez argumenty. Predvolený beh vlastní fixture a pri ukončení
zavolá jej autorizovaný shutdown; zavrú sa iba jej kontajnery a odstráni sa manifest. Vyčistí iba debug APK dáta
a svoje reverse mappings. Po neúspešnej inštalácii alebo kontrole identity runner na overenom
vlastnom emulátore odinštaluje iba presné balíky, o ktorých inštaláciu sa pokúsil, a overí ich neprítomnosť.
Strata dôkazu vlastníctva alebo nepotvrdené odinštalovanie sú kritické chyby cleanup. Pri nich je potrebné
overiť izoláciu pred ďalším behom. Po úspešnom overení identity sa aplikačné dáta čistia aj pri čiastočnom
prenose fixture. Runner ukončí vlastný emulátor a odstráni súkromný pracovný adresár vytvorený pre tento beh.
Vlastnená fixture musí po autorizovanom shutdown skončiť kódom 0; predčasný exit (aj 0), nonzero exit
alebo timeout znamenajú FAIL. Primárna chyba aj chyby cleanup zostávajú v `results.json` samostatne.
Voliteľný `-FixtureFile` vyžaduje existujúcu čerstvú fixture; jej shutdown vlastní volajúci a runner
nepreukazuje jej procesový exit code.

Screenshoty sú **OFF** aj pri UI testoch. Logy, použité cesty APK, ich hashe, počty testov a starý/nový PID sú v ignorovanom
`.cache/<i21|md01>/gate-*/`. Nulový počet testov, skip, nesprávny očakávaný počet, zlyhanie alebo neúplný cleanup
vrátia nenulový exit code. Startup fixture má limit 180 s, instrumentation 900 s a obnova UI 40 s.
Pre každý nový úplný beh sa používa nová fixture, bez SQL resetu business stavu. Historické návody s
`mobile/android/` a starými UI selektormi nie sú aktuálnym vstupom týchto gate.

Hostiteľské regresie konfigurácie/identity APK, fixture lifecycle, výsledkov a cleanup (bez SDK procesov či siete):

```powershell
python -B -m unittest discover -s mobile/driver-android/scripts -p test_integration_gate.py
```

Výsledok čistenia, 2026-11-04:

| Kontrola | Výsledok |
|---|---|
| Čisté zostavenie debug APK a testovacieho APK | PASS |
| JVM testy | PASS — 206, bez vynechaných testov |
| Android lint | PASS — 0 chýb, 8 upozornení |
| Emulátor: aktuálne UI / systémové písmo 200 % / landscape 200 % | PASS — 37 + 2 + 1 vykonaní testov |
| Existujúci HTTP kontrakt Java backendu s PostgreSQL | PASS — 1 integračný test |
| Porovnanie s natívnym UI pred čistením | PASS — 24 snímok, 23 totožných; vozidlo teraz aj v teste ukazuje pôvodné produkčné vysvetlenie zmeny priradenia správcom |
| Živý Android -> backend E2E, fyzické GPS, reálne FCM a živý navigačný provider | NOT RUN |

Porovnanie kontroluje regresiu po čistení, nie pixelovú zhodu s pôvodným webovým exportom. Historické SHA-256 pôvodného, dnes odstráneného ZIP bolo `778c8a650c77c56e4f284afd1ff83879f21c53a1251732a21c678eb1da1641da`. Prihlásenie, úložisko session/príkazov, GPS/foreground service, FCM, SDK adaptér a existujúce ViewModel/Repository/Commands zostali zachované; 27 kontrolovaných súborov infraštruktúry je bajtovo totožných s pracovným stavom pred čistením.

APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Natívny branding a splash

MOBILE-BRAND-01 používa pre Driver druhý dodaný originál: fialové pozadie, biele auto
so žltými detailmi. Customer má prvý žltý originál s postavičkou a volantom.
Adaptive/round/themed ikony a samostatný 150 dp splash asset sa generujú z nezmenených
[originálov](../branding/source/provenance.json) cez `python mobile/branding/generate_assets.py`
z koreňa repozitára (závislosť `mobile/branding/requirements.txt`).
AndroidX SplashScreen má čierne pozadie v Light/Dark mode a 200 ms fade-out pri prvom frame;
nezadržiava štart na backend a nemení session, push ani navigáciu.
[Technická konfigurácia](../../docs/architecture/customer-android.md#natívny-branding-a-štart-mobile-brand-01)
a [overenia/gates](../../docs/STATUS.md#mobile-brand-01) rozlišujú implementáciu od vizuálneho súhlasu.


## Driver realtime a lokálny kontrakt RT-03

Driver SSE je predvolene vypnuté. Na izolovaný debug build slúži `-Ptaxido.uat.driverSse=true`.
Debug build bez tejto vlastnosti aj release používajú agregované REST čítanie. Výmena APK ukončí
proces aj jeho stream. Nasadenie backendu ani zapnutie zberu nepatria do tohto prepínača.

UI a služba zdieľajú `DriverSessionCoordinator`. Pri aktívnom vlastníkovi a autorizovanej Driver
session načíta active-v2 snapshot, potom otvorí stream od aplikovaného watermarku. Durable rámce
čakajú vo fronte s kapacitou 16. Jeden konzument overuje active-v2 event proof. Publikácia do
StateFlow súčasne mení aktívnu projekciu, generáciu histórie, revízie a podpísaný cursor.
Po 409, neplatnom dôkaze alebo prekročení lokálneho limitu 4096 identít sa vykoná nový bootstrap.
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

Výsledky kontrolovanej časovej fixture, HTTP počty a fyzické brány sú v [STATUS](../../docs/STATUS.md#rt-03-54--driver-sse-liveness-a-finančná-obnova).

Testy `DriverRealtimeCoordinatorTest` a `DriverRt03IndependentTest` používajú virtuálny čas.
Test `DriverRt03RestParityTest` kontroluje predvolený REST režim na pôvodnom základe aj kandidátovi.
Pre skutočný Android/Spring kontrakt
priprav v backend projekte `test-compile dependency:build-classpath -Dmdep.includeScope=test -Dmdep.outputFile=target/rt03-cp.txt`.
V Driver projekte zostav `:app:assembleDebug :app:assembleDebugAndroidTest`. S lokálnym Dockerom
a samostatným emulátorom spusti `python scripts/run_rt03_device.py emulator-5554` s jeho skutočným
ADB identifikátorom. Runner nainštaluje obe APK a používa dočasné loopback spojenie so Spring/PostGIS.
