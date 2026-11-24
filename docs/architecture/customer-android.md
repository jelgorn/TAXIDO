# Architektúra Customer Android TAXIDO

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Customer Android maintainer, Backend maintainer pre integračné hranice |
| scope | Vnútorná architektúra Customer APK, mobilná relácia, quote a booking, lokálne recovery a tracking |
| sources | [Gradle projekt](../../mobile/customer-android/settings.gradle.kts), [Customer zdroje](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/), [backend](backend.md), [dátový model](data-model.md), [matica](../FEATURE_MATRIX.md) |
| checked_at | 2026-11-24 |
| checked_ref | d69bf5188bc973bbf02a7efd231e13d1fd8e7153 + MOBILE-BRAND-01 WIP; iba nový branding scope. Predchádzajúce sekcie zachovávajú vlastnú provenance. |
| checked_scope | MOBILE-BRAND-01: iba natívny branding oboch APK; výsledky v STATUS#mobile-brand-01. Predchádzajúci scope: CLEANUP-15: P3 CARD intent, V1/V2 recovery a testová provenance; historické I23–I26 zostávajú svojimi checkpointmi. Predchádzajúce rozsahy: RIDE-DETAIL-01 (2026-11-19): nová sekcia; ostatné sekcie zachovávajú pôvodnú provenance. Evidencia a source identity v STATUS#ride-detail-01. |

## 1. Rozsah a baseline

Aktuálna statická referencia vychádza z `8a6a3cd8bcb59d34c8daef37125be57b137a530a` + P6 dokumentačný WIP.
P3 je commitnutý v `6913f663bf1386a4e1fe73f3b46e6b501a2e0f78`; jeho predchádzajúce JVM 190/190,
offline instrumentation 2/2 a build/lint výsledky patria presnej CLEANUP-05 identite v [STATUS](../STATUS.md#cleanup-15).
Pôvodný DOC-03D2 baseline `b19555746af14826c8c0d56e68f31c274108e013` zostáva historický.
CLEANUP-15 nespustil nový APK, device ani provider beh; nasadenie a live služby majú samostatné gates.

## 2. Projekt, závislosti a zostavenie

[settings.gradle.kts](../../mobile/customer-android/settings.gradle.kts) zahŕňa jediný modul `:app`.
[Gradle wrapper](../../mobile/customer-android/gradle/wrapper/gradle-wrapper.properties) používa
Gradle 9.6.1. [Katalóg](../../mobile/customer-android/gradle/libs.versions.toml) a
[build konfigurácia](../../mobile/customer-android/app/build.gradle.kts) definujú AGP 9.4.1,
Kotlin 2.4.21, JVM target 17, minSdk 26, compileSdk a targetSdk 37 a dependency locking.
Release má ID `eu.taxido.customer`, debug pridáva `.debug`. Release signing sa rieši mimo Git.

- `app/` vlastní spustenie, zostavenie objektov a shell. `feature/` združuje obrazovky,
  ViewModels, modely, parsery a aplikačné operácie podľa funkcie. `core/` obsahuje spoločný
  transport, auth, bezpečné úložiská, platformové adaptéry a UI prvky v rámci tej istej APK.
- Compose Material 3 a Activity Compose skladajú UI. AndroidX Lifecycle a coroutines spravujú
  zber StateFlow a životnosť práce. OkHttp prenáša HTTP, kotlinx.serialization JSON sa používa
  na explicitné skladanie a validáciu payloadov. Maps Compose a Places SDK majú vlastné adaptéry.
- [CustomerApplication](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/app/CustomerApplication.kt) zostaví ručne jeden procesový graf
  `MobileHttpApi`, `AuthRepository`, `AccountRepository`, `ProfileRepository`,
  `QuoteRepository` a `BookingCommands`. Prázdny alebo odmietnutý API origin vedie na
  konfiguračný panel. Platný origin spustí bootstrap relácie v aplikačnom IO scope.

```mermaid
flowchart LR
    App["CustomerApplication"] -->|"zostaví graf"| Repos["Account, Profile, Quote a BookingCommands"]
    UI["MainActivity a Compose shell"] --> VM["Activity ViewModels a StateFlow"]
    VM --> Repos
    VM --> Auth["AuthRepository"]
    Repos -->|"profil, quote, booking"| Auth
    Repos -->|"registrácia a obnova hesla"| HTTP["MobileHttpApi"]
    Auth --> HTTP
    HTTP -->|"priame JSON API"| Spring["Spring Boot"]
    Auth --> Session["Šifrovaný refresh záznam"]
    Repos -->|"BookingCommands"| Intent["Šifrovaný booking zámer"]
    VM -->|"výber bodu"| Inputs["Places a Android LocationManager"]
    UI -->|"viewport"| Map["Maps Compose adaptér"]
```

## 3. Compose, navigácia a stav

[MainActivity](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/app/MainActivity.kt) používa vlastnú `ViewModelProvider.Factory` a
`collectAsStateWithLifecycle`. [CustomerAppShell](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/app/CustomerAppShell.kt) vyberá obsah
podľa aktuálnej relácie a [CustomerShellViewModel](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/app/CustomerNavigation.kt) drží vlastný
enum destinácií, stav Home sheetu, scope zoznamu a UUID detailu. Auth formuláre majú vlastný
`AccountPage`. Po overení role CUSTOMER je vstupom Home, odkiaľ sa otvára Route, Profile alebo
aktívne jazdy. Route vedie na Booking Confirmation, zoznamy ACTIVE/HISTORY a potvrdenka na detail.
Back z detailu vracia do príslušného zoznamu. Shell počas overovania skryje chránený obsah, pri zmene
epochy/vlastníka resetuje navigáciu a pri rovnakom refreshi ju môže zachovať.

| Vlastník | Stav a životnosť |
|---|---|
| Shell a Activity ViewModels | Navigácia, formuláre, profil, draft, quote, zoznam a detail sú v pamäti. Activity ViewModels môžu prežiť rekonfiguráciu, ale opätovná validácia relácie napríklad resetuje profilový formulár a načíta profil znova. Po smrti procesu vznikne nový shell na HOME a najprv rozhodne bootstrap relácie. |
| Compose | Dialógy a rozpracovaná požiadavka o permission používajú lokálne `remember`. Presná kamera route mapy sa zámerne nedáva do Bundle cez saveable camera helper. |
| Privátne úložiská | Refresh záznam a booking zámer sú oddelené trvalé záznamy. Zámer neobnovuje draft, quote UI ani poslednú destináciu. |
| Spring | Identita a roly, profil, quote, objednávka, jej stav, priradenie a dostupný tracking bod. |

Compose volá akcie modelov a renderuje loading, empty, error, stale alebo potvrdený stav podľa toku.
`SideEffect` synchronizuje shell s reláciou. `LaunchedEffect` po overenej objednávke invaliduje
zodpovedajúci quote v RouteViewModel. Lifecycle observer pri `ON_RESUME` volá overenie identity,
route ruší vstupné operácie pri `ON_STOP` a ride screen riadi viditeľnosť read loopu cez lifecycle
observer a jeho odstránenie pri opustení obrazovky.

## 4. Mobilná autentifikácia a bezpečnosť

[AccountViewModel](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/authentication/AccountViewModel.kt) vlastní prihlasovací,
registračný, verifikačný a reset formulár. [AccountRepository](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/authentication/AccountRepository.kt)
volá mobilné `/api/v1/auth` operácie registrácie, overenia kódu, resend a resetu hesla.
Registrácia a reset request používajú generické potvrdenie. Po overení e-mailu alebo dokončení
resetu používateľ prejde na login. [AuthRepository](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/auth/AuthRepository.kt) pri password
logine vyčistí predošlý refresh záznam, uloží nový refresh a pred chráneným UI načíta `/auth/me`.
Prístup vyžaduje serverom vrátenú rolu CUSTOMER. Epochy rušia staré požiadavky a oddeľujú dáta
účtov aj pri zmene identity alebo rolí.

Access token a identita zostávajú v pamäti. [AndroidSessionStore](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/security/AndroidSessionStore.kt)
a [EncryptedSessionStore](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/security/SessionStore.kt) zapisujú iba refresh token, expiry
a recovery marker. Používajú AtomicFile v `noBackupFilesDir`, AES-256-GCM s náhodným IV a
kľúč Android Keystore. Nečitateľný záznam zlyhá bezpečne a nemôže autorizovať UI.
[Manifest](../../mobile/customer-android/app/src/main/AndroidManifest.xml) vypína backup a
Activity nastavuje `FLAG_SECURE`. Kód neposkytuje dôkaz hardvérovej úrovne Keystore.

- Bootstrap z platného READY rotuje refresh priamo a následne overí `/me`. Pred odoslaním
  jednorazového tokenu musí uložiť ROTATING. Po prerušenej rotácii alebo expirácii bootstrap
  záznam odstráni a vyžiada obnovu relácie alebo prihlásenie. Čerstvé `/me` pri návrate do
  popredia môže zopakovať sieťovo zlyhané čítanie raz. Pri 401 použije refresh.
- Login, refresh a logout zdieľajú mutex. Revision umožní súbežným odpovediam 401 použiť už
  vymenené credentials. Spring rotuje tokeny v rodine viazanej na MOBILE, ruší staré access
  sessions a pri zistenom opätovnom použití spotrebovaného refreshu revokuje rodinu.
  Lokálne markery chránia klienta pri výpadku, serverovú revokáciu vykonáva
  [RefreshSessionService](../../backend/src/main/java/eu/taxido/backend/identity/application/RefreshSessionService.java).
- Logout skryje obsah a pred odoslaním refresh-only požiadavky uloží `LOGOUT_PENDING`.
  Potvrdenie alebo 401 vedie k lokálnemu vyčisteniu s odlišným výsledkom. Pri neukončenom
  odhlásení stav `LOGOUT_UNCONFIRMED` v aktuálnom procese skryje chránené UI a ponúkne
  opakovanie odhlásenia alebo výslovné lokálne zabudnutie. Lokálne zabudnutie nevykonáva
  serverovú revokáciu. Po reštarte rozhoduje uložený stav:
  - Ak zostal trvalo zapísaný `LOGOUT_PENDING`, bootstrap prejde do `LOGOUT_UNCONFIRMED`
    bez refreshu.
  - Ak zápis markera zlyhal, ale náhradné odstránenie pôvodného `READY` uspelo, bootstrap
    nemá pôvodný refresh záznam a prejde do anonymného stavu.
  - Ak zlyhal zápis aj odstránenie a pôvodný `READY` zostal čitateľný a neexpirovaný,
    bootstrap môže skúsiť refresh a obnoviť reláciu, ak ho server prijme a `/me` potvrdí identitu.

  Prihlásenie iného účtu používa novú epochu a nový scope recovery.
- Android posiela bearer a na login/refresh/logout používa mobilné JSON. Nepoužíva web cookies,
  CSRF bootstrap ani CSRF header. Spring vynecháva CSRF pre explicitné mobilné auth cesty
  a požiadavky označené filtrom ako overený bearer. Server nezávisle overuje platnú reláciu,
  rolu a vlastníctvo profilu, quote a bookingu.
  [SecurityConfiguration](../../backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java)

```mermaid
flowchart TD
    Start["Bootstrap"] --> Store{"Refresh záznam"}
    Store -->|"chýba"| Login["Login formulár"]
    Store -->|"expiruje alebo ROTATING"| Expired["Vyčistiť a vyžiadať prihlásenie"]
    Store -->|"LOGOUT_PENDING"| Blocked["Opakovať logout alebo lokálne zabudnúť"]
    Store -->|"platný READY"| Rotate["Uložiť ROTATING a POST refresh"]
    Login -->|"POST login úspešný"| Save["Uložiť nový refresh ako READY"]
    Rotate -->|"úspech"| Save
    Save --> Me["GET auth/me"]
    Me -->|"platná rola CUSTOMER"| Home["Chránený shell"]
    Me -->|"iná rola"| Denied["Prístup odmietnutý"]
    Home -->|"401 pri overení alebo API čítaní"| Rotate
```

## 5. HTTP, profil a odolnosť

[MobileHttpApi](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/network/MobileHttpApi.kt) volá Spring priamo, s originom z
`taxido.debug.baseUrl` alebo `taxido.release.baseUrl` v lokálnej konfigurácii zostavenia.
Origin vyžaduje HTTPS a odmieta credentials, cestu mimo koreňa, query a fragment. Debug
povoľuje HTTP iba na `10.0.2.2`, `127.0.0.1` a `localhost`, aj cez
[debug network config](../../mobile/customer-android/app/src/debug/res/xml/network_security_config.xml).
[Release sieťová politika](../../mobile/customer-android/app/src/main/res/xml/network_security_config.xml)
cleartext zakazuje. Konfigurácia zostavenia nedokladá funkčný TLS ingress ani podpísané APK.

OkHttp používa timeouty connect/read/write/call 10/15/15/25 s, vypnuté redirecty a
connection retry, žiadny cookie jar ani logging interceptor. Business POST/PATCH majú
one-shot body. Špecifický network interceptor upraví 503 na driver-location ceste, aby
OkHttp nevykonal okamžitý follow-up. Transport ruší call s coroutine alebo pri zmene
epochy. Auth vrstva môže po 401 a úspešnom refreshi zopakovať iba bezpečný GET raz, pri
zhodnej identite a epoche. Driver-location GET má vlastný časový rozpočet a okamžitý replay
je vypnutý. Epochy, generačné kontroly a validácia ID v modeloch blokujú zastarané výsledky.

Transport odlišuje 401, 403, 404, 409, 422, 429, serverovú nedostupnosť, sieťovú a protokolovú
chybu. Kontroluje očakávané statusy, JSON typ a limit tela 64 KiB. UI dostáva povolené strojové
kódy a lokálne texty. Do výnimky neprenáša raw server text ani auth payload. Citlivé modely majú
redigovaný `toString`. Výpadok sa zobrazuje v stave príslušnej obrazovky. Aplikácia nemá lokálnu
offline kópiu profilov a jázd ani front mutácií na neskoršie odoslanie.

[ProfileScreen](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/profile/ProfileScreen.kt) a [ProfileViewModel](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/profile/ProfileViewModel.kt)
načítajú vlastný profil po prihlásení. [ProfileRepository](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/profile/ProfileRepository.kt)
volá GET/POST/PATCH `/api/v1/customers/me`, overuje vlastníka a rozlišuje chýbajúci profil
od výpadku. Pri vybraných neistých výsledkoch uloženia vykoná GET, zobrazené serverové dáta
označí ako výsledok čítania a nepotvrdí pôvodnú mutáciu. Samotné uloženie automaticky neopakuje.

## 6. Trasa, kategória a serverový quote

[RouteScreen](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/route/RouteScreen.kt) vedie cez výber bodov, kategóriu a kontrolu ceny.
[RouteViewModel](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/route/RouteViewModel.kt) vlastní [RouteDraft](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/route/RouteDraft.kt)
s pickup, drop-off, najviac ôsmimi zoraditeľnými via bodmi a kategóriou. Potvrdené súradnice sú
povinné, susedné body sa musia líšiť. Úprava draftu zvyšuje revision a zahodí väzbu na quote.

Explicitná akcia vyžiada `POST /api/v1/quotes`. [QuoteRepository](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/quote/QuoteRepository.kt)
podporuje aj GET známeho quote. Overuje account, kategóriu, zhodu a poradie bodov, EUR, súčty,
tarifu a časové hranice. ViewModel sleduje expiry a blokuje staré výsledky podľa session,
draft revision a generation. Pri strate odpovede na POST vyžaduje ďalší výpočet novú explicitnú
akciu. Cestný routing, pokrytie, tarifu, výslednú cenu a platnosť určuje Spring Pricing.
Platný quote neposkytuje rezerváciu vodiča.

## 7. Booking, idempotencia a recovery

[BookingScreen](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingScreen.kt)
ponúka CARD checkout cez capability `GET /api/v1/payments/methods`. Bez potvrdeného GoPay/card capability
zostáva nová objednávka nedostupná (`GOPAY_CHECKOUT_DISABLED`), bez CASH fallbacku.
[BookingViewModel](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingViewModel.kt)
a procesový [BookingCommands](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingCommands.kt)
blokujú súbežný príkaz, overujú účet, profil, draft/quote/expiry a nevyriešený predchádzajúci zámer.

1. **Durable zámer pred POST.** Schema V2 uloží account, quote, pôvodný idempotency key,
   intent ID, customer ID, amount, CARD, čas a fázu. [EncryptedBookingStore](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/PendingBookingStore.kt)
   a [AndroidBookingStore](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/security/AndroidBookingStore.kt)
   používajú AtomicFile v `noBackupFilesDir`, vlastný Keystore alias a AES-GCM viazané na účet.
   Ciphertext version byte a AAD `TAXIDO/customer-booking/v1/<account>` zostávajú v1;
   **JSON schema 1** je legacy CASH, **schema 2** je CARD. Verzia ciphertextu nie je verzia JSON modelu.
   Poškodený alebo nedostupný store blokuje create; `createdAt` nespúšťa automatické TTL mazanie.
2. **Server vlastní vytvorenie.** Nový CARD ide cez `POST /api/v1/payment-intents` so stabilnými
   ID/quote/kľúčom. Hosted checkout používa Custom Tabs. Až serverové overenie GoPay autorizácie
   môže trusted bindingom vytvoriť Booking; redirect ani lokálny klient nepotvrdzuje platbu či jazdu.
3. **GET-first recovery.** Restore vykoná iba čítanie intentu. Klient kontroluje intent/quote,
   amount, owner/customer a známu Booking väzbu. Po `BOOKING_CREATED` uloží RECEIVED s ID,
   načíta autorizovaný Booking detail a overí quote, metódu, customer a amount. Až po úspešnom
   detaile a vyčistení store publikuje overenú objednávku. Nejednoznačnosť zostáva pending.
4. **Explicitný replay.** Znovu začne GET recovery. Ak už Booking našiel, neposiela nový create.
   Pri `UNKNOWN` vyžaduje explicitnú reconcile operáciu; inak môže použiť pôvodný intent create
   s pôvodným kľúčom. Restore nikdy automaticky neopakuje finančný POST. REJECTED/EXPIRED
   intent sa uzavrie podľa validovaného serverového výsledku, nie podľa lokálneho timeoutu.

Schema V1 zostáva čitateľná pre historické CASH recovery: známe Booking ID vedie na GET detail,
inak bounded discovery ACTIVE aj HISTORY (najviac desať strán po 20 položiek na scope).
Aktuálny parser akceptuje CASH aj CARD. Neúplný, prázdny alebo nejednoznačný zoznam nepreukazuje,
že Booking nevznikol; historický replay nesmie vytvoriť nový CASH Booking. Vymazanie APK/store neruší serverovú objednávku.
Pôvodný CASH checkpoint [I25-A](../product/android-customer-booking-recovery.md) je historická referencia.

```mermaid
flowchart TD
    Quote["Spring quote + potvrdenie CARD"] --> Capability{"GoPay capability"}
    Capability -->|"OFF"| Disabled["Nová objednávka nedostupná"]
    Capability -->|"ON"| Pending["Zapísať V2 pending identity"]
    Pending --> Post["POST pôvodný payment intent"]
    Post --> Read["GET intent / serverový výsledok"]
    Restore["Restore alebo explicitný replay"] --> Read
    Read -->|"BOOKING_CREATED + validované väzby"| Detail["GET Booking detail"]
    Detail -->|"zhoda + store clear"| Confirmed["Overená objednávka"]
    Read -->|"nevyriešené"| Wait["Pending ostáva; ďalší POST iba explicitne"]
```

## 8. Detail, história a zrušenie

[RideScreen](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideScreen.kt) prepína ACTIVE/HISTORY a detail.
[RideViewModel](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/RideViewModel.kt) drží pamäťový zoznam s opaque
keyset cursorom, odmieta opakované cursory a deduplikuje UUID. Zoznam načíta na vstupe,
pri návrate do popredia a na vyžiadanie, ďalšie stránky na explicitnú akciu. V detaile
polluje pri RESUMED a autentifikovanom výbere. Medzi úspešnými cyklami čaká 5 s, pri
chybách predlžuje odstup najviac na 30 s. Pri známom terminálnom stave, odchode alebo
zmene relácie/obrazovky sa loop zastaví alebo zruší. Pri ASSIGNED, ARRIVED a IN_PROGRESS
načítava doplnkové assignment údaje. Server vlastní lifecycle vrátane ukončenia.

Cancel je explicitne potvrdený pre čerstvý SEARCHING detail. Model zastaví súbežné čítanie,
`BookingCommands` vykoná jeden POST cancel a overí stav GET detailom aj pri nejednoznačnej
odpovedi. Ak stav nemožno potvrdiť, UI označí neistotu a vyžaduje nové čítanie.
App neodošle automatický cancel replay. Backend rozhoduje aj pri súbehu s pridelením vodiča.

## 9. Poloha, mapy a tracking

- **Vlastná poloha.** RouteScreen na stlačenie tlačidla požiada o coarse/fine permission
  a model overí, že výsledok patrí k aktuálnemu výberu. [AndroidCustomerLocationProvider](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/location/CustomerLocationProvider.kt)
  vykoná jedno zrušiteľné `LocationManagerCompat.getCurrentLocation`. S presným oprávnením
  preferuje zapnuté GPS, inak môže použiť network provider. ViewModel dáva 12 s, fix
  musí mať najviac 60 s a accuracy do 200 m pri presnom alebo do 5 km pri približnom
  oprávnení. Výsledok slúži ako bod draftu. APK neposiela priebežnú polohu cestujúceho
  a nemá GPS foreground service ani background location permission.
- **Maps a Places.** [CustomerMapAdapter](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/maps/CustomerMapAdapter.kt) vykresľuje
  Home viewport, výber bodov a read-only body bookingu. [GooglePlacesProvider](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/places/GooglePlacesProvider.kt)
  používa Places (New), SK autocomplete a session token pre získanie vybraných súradníc.
  Pre debug/release je integrácia opt-in cez `taxido.<variant>.google.enabled` a príslušný
  kľúč. Mapu v editore trasy a detaile otvára používateľ. Bez konfigurácie alebo pri
  výpadku UI ponúka textový stav a dostupné vstupy, ručné
  diagnostické súradnice sú debug-only. Klik na mapu vyberá súradnice, neposkytuje reverse
  geocode ani cestnú trasu. Funkčný kľúč, pokrytie, billing a live kvalita potrebujú vlastné overenie.
- **Poloha vodiča.** [CustomerTrackingCore](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/CustomerTracking.kt)
  existuje, ale `trackingEnabled` je predvolene false a MainActivity ho nezapína.
  RideScreen nepripája renderer k `driverLocation`. Pri testovom zapnutí používa core
  existujúci read loop pre vybraný RESUMED detail v ACTIVE scope, autorizovanú reláciu
  a priradený stav. Volá booking-scoped GET driver-location. Má jeden let naraz,
  najmenej 15 s medzi pokusmi a dočasný backoff 15/30/60 s pri sieti, 429 a
  nedostupnosti. Trvalá chyba zastaví čítanie pre daný výber. HTTP 204 zmaže bod.
  Parser kontroluje rozsah súradníc, presnosť do 100 m a čas pozorovania od menej
  než 45 s v minulosti po najviac 2 s v budúcnosti. Lokálna expiry rešpektuje
  serverovú hranicu, latenciu a monotónny limit 45 s. Bod sa maže aj pri strate
  viditeľnosti, oprávnenia alebo freshness. Core neuchováva históriu ani nedokladuje
  spotrebu batérie na fyzickom zariadení. Upload polohy vlastní Driver APK.
  [I26 core](../product/i26-customer-tracking-core.md)

## 10. Platby a hranice parity

Customer Android má durable CARD intent, capability kontrolu, hosted checkout cez Custom Tabs a GET-first recovery.
[BookingJson](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/Booking.kt)
číta historické CASH aj CARD detaily/zoznamy; nové CASH zostáva zakázané backendom a DB.
Predvolene vypnutý GoPay checkout nemá lokálny bypass. AUTHORIZED nie je CAPTURED a dokončenie jazdy
iba frontuje serverový CAPTURE; APK neimplementuje settlement, refund ani finančnú autoritu.
Presný serverový lifecycle a default-OFF podmienky vlastní [payment referencia](web-payment-intent-lifecycle.md).
Predchádzajúce offline testy nepreukazujú live PSP, produkčnú PKI alebo fyzické zariadenie.

## 11. Testy, evidencia a údržba

| Rozsah | Existujúce definície |
|---|---|
| Auth, HTTP a storage | [AuthRepositoryTest](../../mobile/customer-android/app/src/test/java/eu/taxido/customer/AuthRepositoryTest.kt) pre súbeh 401, rotáciu, logout a zmenu identity, [MobileHttpApiTest](../../mobile/customer-android/app/src/test/java/eu/taxido/customer/MobileHttpApiTest.kt) a [AccountHttpTest](../../mobile/customer-android/app/src/test/java/eu/taxido/customer/AccountHttpTest.kt) pre MockWebServer kontrakty a ochranu pred replayom, [SecureStorageDeviceTest](../../mobile/customer-android/app/src/androidTest/java/eu/taxido/customer/SecureStorageDeviceTest.kt) pre Android storage. |
| Shell, profil a trasa | [CustomerNavigationTest](../../mobile/customer-android/app/src/test/java/eu/taxido/customer/CustomerNavigationTest.kt), [ProfileRepositoryTest](../../mobile/customer-android/app/src/test/java/eu/taxido/customer/ProfileRepositoryTest.kt), [QuoteTest](../../mobile/customer-android/app/src/test/java/eu/taxido/customer/QuoteTest.kt), [PlacesAndLocationTest](../../mobile/customer-android/app/src/test/java/eu/taxido/customer/PlacesAndLocationTest.kt) a [RouteE2eDeviceTest](../../mobile/customer-android/app/src/androidTest/java/eu/taxido/customer/RouteE2eDeviceTest.kt). |
| Create, recovery a lifecycle | [BookingCreateTest](../../mobile/customer-android/app/src/test/java/eu/taxido/customer/BookingCreateTest.kt) pre stratu odpovede po commite, nový procesový graf nad uloženým zámerom, rovnaký replay kľúč a oddelenie účtov, [BookingCreateE2eDeviceTest](../../mobile/customer-android/app/src/androidTest/java/eu/taxido/customer/BookingCreateE2eDeviceTest.kt), [RideLifecycleTest](../../mobile/customer-android/app/src/test/java/eu/taxido/customer/RideLifecycleTest.kt), [CrossAppE2eDeviceTest](../../mobile/customer-android/app/src/androidTest/java/eu/taxido/customer/CrossAppE2eDeviceTest.kt) a serverový [BookingCreationIntegrationTest](../../backend/src/test/java/eu/taxido/backend/BookingCreationIntegrationTest.java). |
| Tracking | [CustomerTrackingTest](../../mobile/customer-android/app/src/test/java/eu/taxido/customer/CustomerTrackingTest.kt) pre freshness, backoff a session race, [CustomerTrackingDeviceTest](../../mobile/customer-android/app/src/androidTest/java/eu/taxido/customer/CustomerTrackingDeviceTest.kt) a [LiveCustomerTrackingDeviceTest](../../mobile/customer-android/app/src/androidTest/java/eu/taxido/customer/LiveCustomerTrackingDeviceTest.kt) pre opt-in čítací harness. Názov harnessu sám nepreukazuje živý Google provider ani fyzickú GPS. |

Aktuálny P3 testový rozsah dopĺňajú [PaymentIntentTest](../../mobile/customer-android/app/src/test/java/eu/taxido/customer/PaymentIntentTest.kt) a [BookingConfirmationDeviceTest](../../mobile/customer-android/app/src/androidTest/java/eu/taxido/customer/BookingConfirmationDeviceTest.kt); predchádzajúce výsledky a source identita sú v [STATUS](../STATUS.md#cleanup-15).

Historické I23/I24 emulator/server checkpointy a I25 cross-app výsledky patria svojim
revíziám a fixture podmienkam. I26 dokumentuje opt-in core vrátane emulátora a kontrolovaného
serverového toku. DOC-03D2 vykonal statickú kontrolu. JVM, instrumentácia, build, reálny
provider, fyzický GPS/OEM/TalkBack, vizuálne schválenie a podpísaný release nemajú nový
výsledok na `checked_ref`.
[I23 foundation](../product/android-customer-foundation.md),
[I24 route](../product/android-customer-route-builder.md),
[I25 evidencia](../design/cust03-evidence/README.md),
[I26 evidencia](../product/i26-customer-tracking-core.md),
[STATUS](../STATUS.md).

Hlavné hranice údržby sú bounded discovery pri neznámom ID, blokujúci poškodený zámer bez
automatického cleanupu, zatiaľ nemapované rozšírené údaje RIDE-DETAIL-01 a vypnutá integrácia tracking renderera.
Pri zmene klientského ownera, transportu alebo recovery aktualizovať túto referenciu.
Serverové kontrakty a transakcie patria backendu a dátovému modelu, aktivácia do matice
a výsledky behov do STATUS. [Register](../README.md), [governance](../GOVERNANCE.md),
[systémový prehľad](overview.md), [backend](backend.md), [dátový model](data-model.md),
[matica](../FEATURE_MATRIX.md).

## RIDE-DETAIL-01 — aditívna kompatibilita (2026-11-19)

Customer Android UI ani session/Keystore owners sa touto úlohou nemenia. Ručný parser
`feature/booking/Booking.kt` číta pomenované polia JsonObject a nové polia ignoruje;
existujúce stop súradnice, poradie, price, lifecycle timestamps a paymentMethod ostávajú rovnaké.
Backend detail navyše poskytuje stop `name/formattedAddress/placeId/source/verification`, `driver`,
`vehicle`, `payment`, `rating`; zoznam navyše `stops` (adresný súhrn bez súradníc). Aktuálne Android dátové triedy tieto nové
údaje nemapujú a aktuálne quote requesty neposielajú `labels`, takže nové mobilné jazdy bez
budúcej adaptácie Places labelov majú UNKNOWN/UNVERIFIED nullable opisy. Rating endpoint
`POST /api/v1/bookings/{id}/rating` a booking-scoped fotografia sú dostupné aj s existujúcim bearer
transportom, no Android na ne touto úlohou nepridáva UI ani duplikovanú business logiku.
Statická kompatibilita nie je fyzický device PASS. Výsledky/hranice: [STATUS](../STATUS.md#ride-detail-01).

## Natívny branding a štart (MOBILE-BRAND-01)

Testovaná implementácia na `d69bf5188bc973bbf02a7efd231e13d1fd8e7153` + MOBILE-BRAND-01 WIP
používa prvý dodaný originál (žltá plocha, postavička s volantom) pre Customer.
Driver používa druhý originál (fialová plocha, biele auto); ich identity ani session stores sa nemenia.
Originály a SHA-256 sú v [mobile/branding/source](../../mobile/branding/source/provenance.json).
Resources sa reprodukujú z koreňa cez `python -m pip install -r mobile/branding/requirements.txt`
a `python mobile/branding/generate_assets.py`; výstupy sa neupravujú ručne.

Obe APK majú adaptive foreground/background, round odkazy a API 33 monochrome vrstvu.
`minSdk=26` znamená, že raster fallback pre staršie nepodporované verzie netreba.
Symboly sú odsadené do 66 dp safe kruhu na 108 dp ploche. Splash má samostatnú 288 dp
transparentnú plochu s približne 150 dp originálnym zaobleným logom v 192 dp kruhu;
pomer strán aj vnútorná biela zostávajú zachované. Launcher pozadie vypĺňa celú vrstvu.

AndroidX `core-splashscreen:1.2.0` je pripnutý v katalógoch a Gradle lockoch.
Existujúca `MainActivity` volá `installSplashScreen()` pred `super.onCreate()`.
`Theme.Taxido.Starting` určuje čierne pozadie a systémové lišty v oboch režimoch;
`Theme.Taxido` má čierne window pozadie, kým sa vykreslí existujúci Compose obsah.
Splash sa odstráni pri prvom frame s 200 ms fade-outom bez časového zadržiavania.
Asynchrónny bootstrap a jeho existujúce recovery/session obrazovky ostávajú vlastníkmi auth toku;
splash nečaká na sieť. Nepribudla Activity, Compose splash ani zmena edge-to-edge/routingu.
Etapa MOBILE-BRAND-01 je podľa výslovného schválenia používateľa 2026-11-24 uzavretá ako PASS.
Existujúce výsledky, NOT_RUN kontroly presunuté do všeobecnej predprodukčnej validácie
a samostatný vizuálny súhlas PENDING vlastní [STATUS](../STATUS.md#mobile-brand-01).
