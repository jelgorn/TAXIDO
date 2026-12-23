# Architektúra Customer Android TAXIDO

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| status | CURRENT |
| owner | Customer Android maintainer, Backend maintainer pre integračné hranice |
| scope | Vnútorná architektúra Customer APK, mobilná relácia, quote a booking, lokálne recovery a tracking |
| sources | [Gradle projekt](../../mobile/customer-android/settings.gradle.kts), [Customer zdroje](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/), [backend](backend.md), [dátový model](data-model.md), [matica](../FEATURE_MATRIX.md) |
| checked_at | 2026-11-25 |
| checked_ref_demo08 | 2026-11-27 · `922305777777205a7f04eee7b667a8019c778ad7` + zachovaný WIP. [Rozsah a overenia](../STATUS.md#demo-08-i). |
| checked_ref | 922305777777205a7f04eee7b667a8019c778ad7 + AUTH-UX-01/AUTH-UX-02/CUST-UX-03/CUST-UX-04 WIP; aktuálna source identity a overenia v STATUS#auth-ux-01. Predchádzajúca referencia: 22cc02157703266eda28432f5e1bdf12f8443cc2 + ANDROID-INPUT-IME-20261125 WIP; source identity a overenia v STATUS#android-input-ime-20261125. Predchádzajúca referencia: 22cc02157703266eda28432f5e1bdf12f8443cc2 + lokálny CUST-UI-02/IME/Moje jazdy/MOBILE-UX-POLISH-01 WIP; aktuálna source identity a overenia v STATUS#mobile-ux-polish-01. Staršie sekcie zachovávajú pôvodnú provenance. |
| checked_scope | CUST-UX-04: doladenie motion a zachovanie velocity pri retarget; evidencia v STATUS#cust-ux-04. Predchádzajúci scope: CUST-UX-03: floating glass navigácia a uchovanie Home camera state; evidencia v STATUS#cust-ux-03. Predchádzajúci scope: AUTH-UX-01: Identity V42, Customer verification/recovery a web fallback; konfigurácia a overenie v STATUS#auth-ux-01. Predchádzajúci scope: ANDROID-INPUT-IME-20261125: spoločné rámiky a keyboard/focus handling oboch APK; rozsah a gates v STATUS#android-input-ime-20261125. Predchádzajúci scope: MOBILE-UX-POLISH-01: natívny Customer/Driver cleanup a empty stavy; Driver earnings podľa MagicPath/research, UI PASS v uvedenom rozsahu, celkovo PARTIAL, visual PENDING; evidencia v STATUS#mobile-ux-polish-01. Predchádzajúci scope: Customer Moje jazdy podľa dodaného MagicPath ZIP: prezentácia, adresné mapping a scoped overview; evidencia v STATUS#customer-rides-magicpath. Predchádzajúci scope: Android IME fix: nastavenie okna oboch APK a cielený fyzický API 29 probe v STATUS#android-ime-fix. Predchádzajúci scope: CUST-UI-02: iba natívny Customer redesign, navigácia a scoped tracking renderer; UI PASS, integrácia PARTIAL, visual PENDING v STATUS#cust-ui-02. Predchádzajúci scope: MOBILE-BRAND-01: iba natívny branding oboch APK; výsledky v STATUS#mobile-brand-01. Predchádzajúci scope: CLEANUP-15: P3 CARD intent, V1/V2 recovery a testová provenance; historické I23–I26 zostávajú svojimi checkpointmi. Predchádzajúce rozsahy: RIDE-DETAIL-01 (2026-11-19): nová sekcia; ostatné sekcie zachovávajú pôvodnú provenance. Evidencia a source identity v STATUS#ride-detail-01. |

## 1. Rozsah a baseline

### Customer push v DEMO-08-I

`CustomerApplication` vlastní jeden Firebase Messaging adaptér a jednu registráciu viazanú na
existujúci `AuthRepository`. Routing údaje sú v samostatnom no-backup súbore s Customer Keystore kľúčom.
Keď sa zmení kontext účtu, aplikácia odstráni jeho systémové upozornenia a krátkodobé dedup značky.
Nastavenia Upozornenia vysvetľujú povolenie Android 13+, zamietnutie a blokovanie kanála.

Foreground hint používa rozpočet existujúceho `RideViewModel`. Tap počká na obnovenie relácie,
overí čerstvé `/me` a načíta konkrétny booking cez jeho owner GET. Prijatie FCM signálu neposúva
stav jazdy alebo platby. Firebase zostáva bez privátnej build konfigurácie vypnutý.
[Kontrakt, eventy a aktivačný checklist](../product/mobile-push-delivery.md).

Oprava IME z 2026-11-24: MainActivity explicitne vypína decor fitting cez
`WindowCompat.setDecorFitsSystemWindows(window, false)`. Compose safeDrawing/IME padding zostáva
vlastníkom insets aj na starších Androidoch; systémový resize nesmie druhýkrát zmenšiť formulár.
Fyzické overenie API 29 a vlastnú source identity uvádza [STATUS](../STATUS.md#android-ime-fix).

Vstupné polia od opravy 2026-11-25 kreslia iba natívny rámik `OutlinedTextField`
v `TaxidoTextField`; vonkajší focus rámik sa na ne nepridáva. Focus používa primary,
chyba danger a disabled utlmený border. Shell zostáva vlastníkom safeDrawing/IME
paddingu, formuláre vlastnia scroll a spoločné pole cez `BringIntoViewRequester`
zviditeľňuje aj label a supporting/error text pri focuse a zmene IME. Nevkladá ďalší IME padding.
Adresy a diagnostické súradnice používajú rovnaké pole; telefón v profile ukončuje vstup cez Done.
Rozsah overenia a neoverené gates: [STATUS](../STATUS.md#android-input-ime-20261125).

Aktuálna statická referencia vychádza z `8a6a3cd8bcb59d34c8daef37125be57b137a530a` + P6 dokumentačný WIP.
P3 je commitnutý v `6913f663bf1386a4e1fe73f3b46e6b501a2e0f78`; jeho predchádzajúce JVM 190/190,
offline instrumentation 2/2 a build/lint výsledky patria presnej CLEANUP-05 identite v [STATUS](../STATUS.md#cleanup-15).
Pôvodný DOC-03D2 baseline `b19555746af14826c8c0d56e68f31c274108e013` zostáva historický.
CLEANUP-15 nespustil nový APK, device ani provider beh; nasadenie a live služby majú samostatné gates.

AUTH-UX-01 (2026-11-25) pridáva nad existujúci I23 session owner natívny OTP/resend,
credential-bound opravu pending adresy, recovery hint v no-backup úložisku a striktne validovaný
HTTPS App Link do reset formulára. Reset token nie je editovateľný vstup ani durable stav.
[Kontrakt a konfigurácia](../product/android-customer-authentication.md) vlastnia tieto nové hranice;
[STATUS](../STATUS.md#auth-ux-01) vlastní overenie a CONFIGURATION_REQUIRED gates.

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

Pri overovaní rovnakého vlastníka (`REVALIDATING`, `REFRESHING`, `UNAVAILABLE`) a mimo popredia zostávajú
jeho obrazovky v composition, ale
[ProtectedContent](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/app/ProtectedContent.kt)
ich nevykreslí, umiestni mimo okno (aby ich nezasiahol ani hit test natívnej mapy), vyradí zo sémantiky a prístupnosti, zablokuje dotyk a focus a obmedzí ich lifecycle
(`CREATED` počas overovania, `STARTED` pri pauze). Mapa sa preto pozastaví, nie zruší. Čo opúšťa vlastnú
plochu obrazovky (dialóg, otvorenie platobnej brány, programová navigácia) čaká na `LocalContentShown`;
nový takýto efekt ho musí rešpektovať. Iná epocha alebo strata prístupu obrazovky zruší. Od Android 13
aplikácia vypína snímku v prehľade nedávnych aplikácií; na starších verziách ju nahrádza iba kryt
vykreslený pri pauze, čo systém nezaručuje. `FLAG_SECURE` sa nepoužíva.

| Vlastník | Stav a životnosť |
|---|---|
| Shell a Activity ViewModels | Navigácia, formuláre, profil, draft, quote, zoznam a detail sú v pamäti. Activity ViewModels môžu prežiť rekonfiguráciu, ale opätovná validácia relácie napríklad resetuje profilový formulár a načíta profil znova. Po smrti procesu vznikne nový shell na HOME a najprv rozhodne bootstrap relácie. |
| Compose | Dialógy a rozpracovaná požiadavka o permission používajú lokálne `remember`. Presná kamera route mapy sa zámerne nedáva do Bundle cez saveable camera helper. |
| Privátne úložiská | Refresh záznam a booking zámer sú oddelené trvalé záznamy. Zámer neobnovuje draft, quote UI ani poslednú destináciu. |
| Spring | Identita a roly, profil, quote, objednávka, jej stav, priradenie a dostupný tracking bod. |

Compose volá akcie modelov a renderuje loading, empty, error, stale alebo potvrdený stav podľa toku.
`SideEffect` synchronizuje shell s reláciou. `LaunchedEffect` po overenej objednávke invaliduje
zodpovedajúci quote v RouteViewModel. Lifecycle observer pri `ON_RESUME` volá overenie identity
(stav `REVALIDATING` je publikovaný ešte pred zložením krytu z pauzy), route ruší vstupné operácie pri `ON_STOP` a ride screen riadi viditeľnosť read loopu cez lifecycle
observer a jeho odstránenie pri opustení obrazovky.

## 4. Mobilná autentifikácia a bezpečnosť

[AccountViewModel](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/authentication/AccountViewModel.kt) vlastní prihlasovací,
registračný, verifikačný a reset formulár. [AccountRepository](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/authentication/AccountRepository.kt)
volá mobilné `/api/v1/auth` operácie registrácie, overenia kódu, resend a resetu hesla.
Registrácia, oprava adresy a reset request používajú generické potvrdenie. Po overení e-mailu alebo dokončení
resetu používateľ prejde cez success obrazovku na login. `MainActivity` spracuje validovaný HTTPS reset link
aj počas prihlásenej relácie a skryje business obsah. Pending recovery hint prežije reštart procesu; heslá/OTP/reset token nie. [AuthRepository](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/auth/AuthRepository.kt) pri password
logine vyčistí predošlý refresh záznam, uloží nový refresh a pred chráneným UI načíta `/auth/me`.
Prístup vyžaduje serverom vrátenú rolu CUSTOMER. Epochy rušia staré požiadavky a oddeľujú dáta
účtov aj pri zmene identity alebo rolí.

Access token a identita zostávajú v pamäti. [AndroidSessionStore](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/security/AndroidSessionStore.kt)
a [EncryptedSessionStore](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/security/SessionStore.kt) zapisujú iba refresh token, expiry
a recovery marker. Používajú AtomicFile v `noBackupFilesDir`, AES-256-GCM s náhodným IV a
kľúč Android Keystore. Nečitateľný záznam zlyhá bezpečne a nemôže autorizovať UI.
[Manifest](../../mobile/customer-android/app/src/main/AndroidManifest.xml) vypína backup a
Activity už nenastavuje `FLAG_SECURE` (odstránené na žiadosť produktu; snímky obrazovky sú povolené). Kód neposkytuje dôkaz hardvérovej úrovne Keystore.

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
s pickup, drop-off a kategóriou; jazda je vždy jedna preprava z bodu A do bodu B bez medzizastávok (produktové rozhodnutie). Potvrdené súradnice sú
povinné, susedné body sa musia líšiť. Úprava draftu zvyšuje revision a zahodí väzbu na quote.

Explicitná akcia vyžiada `POST /api/v1/quotes`. [QuoteRepository](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/quote/QuoteRepository.kt)
podporuje aj GET známeho quote. Overuje account, kategóriu, zhodu a poradie bodov, EUR, súčty,
tarifu a časové hranice. ViewModel sleduje expiry a blokuje staré výsledky podľa session,
draft revision a generation. Pri strate odpovede na POST vyžaduje ďalší výpočet novú explicitnú
akciu. Cestný routing, pokrytie, tarifu, výslednú cenu a platnosť určuje Spring Pricing.
Platný quote neposkytuje rezerváciu vodiča.

INT-04: v kroku výberu kategórie `RouteViewModel` pošle pre potvrdenú trasu jednu verejnú požiadavku `POST /api/v1/public/ride-options`
(cez `MobileHttpApi`, bez Authorization a bez cookies) a dostane orientačné ceny štyroch kategórií (ECONOMY = Economy, BUSINESS, FIRST_CLASS,
XX7 = XXL). `RideOptionsCoordinator` drží najviac jednu požiadavku, zahadzuje neskoré odpovede podľa revízie trasy a nič neopakuje sám.
Záväzný quote sa naďalej vyžiada len pre vybranú kategóriu existujúcim `POST /api/v1/quotes`; ak sa jeho cena líši od odhadu, zákazník ju musí
explicitne potvrdiť skôr, než ho kontextové CTA pustí do checkoutu. Zmena trasy zneplatní odhady aj quote, zmena kategórie len quote. Ak sú odhady
nedostupné (vypnuté, offline, odmietnuté), ostáva pôvodný výber kategórie a quote bez porovnania ceny. Odhad nie je ponuka ani rezervácia vodiča.
Odpovede s neprázdnym `stops` Customer odmieta; stará história s VIA sa číta tolerantne.

INT-05: checkout ([BookingScreen](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/booking/BookingScreen.kt)) ukazuje vybranú kategóriu s obrázkom vozidla,
nástup a cieľ, „Upraviť trasu“, serverovú celkovú cenu s DPH (`vatTotal`, `vatPercent` z quote) a jedinú platbu kartou cez GoPay s CTA „Pokračovať k platbe“; priebeh
vytvárania zámeru je priamo v CTA a ďalší ťuk nespustí druhý príkaz (`BookingViewModel.run`). Po vytvorení zámeru sa GoPay otvorí raz a len z tejto obrazovky
(obnovený zámer ho znovu neotvára; ručne ho otvorí „Otvoriť GoPay“). Návrat z GoPay nič nepotvrdzuje: stav určuje čítanie zámeru cez backend (poll počas RESUMED),
AUTHORIZED ani UNKNOWN nie je „zaplatené“ a UNKNOWN nikdy nevytvorí náhradný zámer (replay používa pôvodný kľúč). Až serverom vytvorená rezervácia (`BOOKING_CREATED`)
automaticky otvorí existujúcu aktívnu jazdu. Zmena kategórie zo zhrnutia ceny uvoľní držanú ponuku (`RouteViewModel.changeCategory`).

<a id="int-06b"></a>INT-06B/07B: `ActiveBookingScreen` pre SEARCHING, ASSIGNED, ARRIVED, IN_PROGRESS a EXPIRED skladá jeden `ActiveRidePanel` nad existujúcim mapovým
adaptérom (výšku panelu ohraničuje hostiteľ, zrušenie iba v SEARCHING, EČV je najvýraznejší údaj, bez ETA/fotky/hodnotenia mimo kontraktu). EXPIRED vzniká iba zo SEARCHING
po serverovom termíne, preto text „Nenašli sme vodiča.“; nie je to expirácia quote ani ponuky vodičovi. `restoredAfterRecovery` sa nepremosťuje: obnovu určuje len serverový stav
(žiadny falošný „recovery“ po rotácii). Dokončená jazda ostáva v existujúcej vetve (`PaymentResult`, `CompletedRideDetail`, `RideRatingSection`). „Zaplatené kartou“ iba pri CAPTURED;
kým je dokončená jazda PROCESSING/UNDER_REVIEW/UNCONFIRMED, existujúca jediná čítacia slučka `RideViewModel` pokračuje (min. 8 s) až do serverového výsledku, aj keď je realtime zdravý.

DEMO-06 zachová potvrdený draft aj quote počas vyhľadávania. Quote expiry pokračuje.
Pozadie Home mapy používa jeden foreground location request a jednorazovú akciu kamery.
Platný quote odovzdá dekódovanú serverovú cestu do existujúceho mapového adaptéra.
[Route a quote kontrakt](../product/android-customer-quotes.md#demo-06-na-v43).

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
pri návrate do popredia a na vyžiadanie, ďalšie stránky na explicitnú akciu. Pri zdravej SSE
vyvoláva čítanie detailu invalidácia alebo explicitný refresh. Bez zdravej SSE detail používa
existujúci REST fallback pri RESUMED a autentifikovanom výbere. Jeho základný interval je 5 s,
pri chybe uplatní backoff a serverový `Retry-After`, ak ho poskytne SSE koordinácia.
Terminálny detail ukončí periodické čítanie a tracking. Účtové invalidácie a ručný GET
môžu ďalej obnoviť jeho platobný receipt. Driver a vehicle snapshot číta z
`BookingView`. Doplnkový assignment GET je kompatibilný fallback pri chýbajúcom vozidle
aktívnej jazdy. Historický snapshot a lifecycle vlastní server.

Detail načíta owner PNG cez autorizovaný transport a drží ho v pamäti aktuálneho výberu.
Zmena session epoch alebo odchod zruší rozpracovaný image read a odstráni obrázok z detailu.
Platobný panel číta existujúci receipt vrátane príznaku reconciliácie. Serverová suma s DPH
a CARD metóda sú oddelené od potvrdenia úhrady.

Z potvrdeného vlastného COMPLETED detailu `BookingCommands` najprv načíta stav a potom môže
vykonať explicitný POST rating. Pri strate odpovede sa použije GET, výsledok sa priradí iba
aktívnej session a vybranej jazde. Shell otvára existujúce FAQ s návratom na detail.
[Aktuálny kontrakt DEMO-05](../product/android-customer-ride-status.md#aktuálny-kontrakt-demo-05-v43).

Shell vlastní výber. `RideViewModel` viaže cancel alebo rating na jedného vlastníka mutácie,
account ID, epochu relácie, booking ID a generáciu výberu. Zmena výberu ruší rozpracované čítanie.
Výsledok mutácie sa môže publikovať iba do pôvodného výberu a pri platnej revízii poverenia.
Pri dočasnej rotácii ostáva vlastník príkazu viazaný na tú istú epochu. Logout, zmena účtu
a zánik ViewModelu ho zbavia práva publikovať výsledok alebo obnoviť pôvodné čítanie.

Procesový `BookingCommands` vykoná jeden explicitný cancel POST. Pri úspechu, strate odpovede
aj denial potvrdí stav GET detailom cez existujúci read budget. Počas mutácie si model zapamätá
refresh aktuálneho viditeľného výberu. Pre pôvodný výber ho môže pokryť GET začatý po poslednej
požiadavke a pod platnou revíziou poverenia. Novší výber alebo invalidácia počas GET dostane
po dokončení mutácie vlastné autoritatívne čítanie cez existujúcu SSE/REST koordináciu.
Timeout odovzdá aktuálny výber tomu istému koordinátoru. Backend rozhoduje aj pri súbehu
s pridelením vodiča. [Produktový kontrakt #45](../product/android-customer-ride-status.md#obnova-po-storne-client-fix-04).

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
- **Marker vodiča.** Mapa kreslí potvrdený bod ako autíčko zhora otočené podľa smeru medzi dvoma
  potvrdenými bodmi; server smer neposiela a kompas sa nepoužíva. Kým smer nie je známy (aj po
  medzere dlhšej než 45 s alebo skoku nad 1 km), ukáže neutrálny vzpriamený odznak s autom. Státie a
  chvenie GPS smer nemenia
  ([DriverDirection](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/maps/DriverDirection.kt)).
  Pohyb medzi bodmi je iba prezentácia a starší bod je priehľadný; expiráciu, tracking ani server
  to nemení.

### Výber miesta na mape (BOOKING-LOCATION-EXPERIENCE-02, 2026-12-22)

Jeden komponent [LocationPicker](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/feature/route/LocationPicker.kt)
a [LocationPickerMap](../../mobile/customer-android/app/src/main/java/eu/taxido/customer/core/maps/LocationPickerMap.kt)
slúži pre nástup aj cieľ. Mapa sa posúva pod pevným špendlíkom, ktorého špička leží na strede mapy (camera target,
bez map paddingu). Kandidát žije v `RouteViewModel`; `RouteDraft`, odhady a quote sa menia až potvrdením.

- Bod hlási iba používateľské gesto, ktoré reálne posunie cieľ kamery. Programové centrovanie, prvé načítanie a
  zoom bez posunu ho nemenia, preto nezneplatnia Place ID.
- Pôvod: Places výsledok = `PLACES` s Place ID; jeho ručná korekcia = `PLACES` bez ID (súradnica je smerodajná,
  dočasná retencia ostáva); nezávislý bod = `MAP`; poloha zariadenia = `GPS`.
- Adresa pod špendlíkom je iba prezentačná: platformový `Geocoder` (bez ďalšieho kľúča), 500 ms debounce po
  zastavení kamery, zastaraná odpoveď sa zahodí, bez odpovede ostáva „Vybrané miesto na mape“.
- Počas posúvania sa nevolá Routes, ride-options ani quote.

#### Doplnenie FINAL-UI-POLISH-01 (2026-12-22)

- Vyhľadané miesto si ponecháva súradnice a Place ID; text z Places sa nahradí adresou zo súradníc
  ([analýza a otvorené otázky](google-places-eea-compliance.md)).
- Na kroku 2 nesie pätička jedinú akciu panela vozidiel. Checkout sa otvorí až pri záväznej ponuke; zmenenú cenu
  treba najprv potvrdiť. Krok 3 ostáva iba ako fallback bez odhadov.
- Nadvihnutie špendlíka je len vizuálne a rešpektuje vypnuté systémové animácie.

**Brána Places.** Reálny backend prijíma `PLACES` iba s `TAXIDO_LOCAL_PLACES_BOOKING_APPROVED=true`
([demo](../demo/README.md), [ADR-006](adr-006-google-routing.md)). Bez nej odmietne požiadavku
`ROUTE_POINT_SOURCE_UNSUPPORTED` a klient ju **neobchádza** prebalením súradníc na `MAP`; zobrazí návod
vybrať nezávislý bod na mape alebo polohu zariadenia.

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

<a id="cust-ui-02"></a>
## CUST-UI-02 — natívny Customer redesign

Lokálny základ `22cc02157703266eda28432f5e1bdf12f8443cc2` zodpovedá CUST-UI-AUDIT-01.
Dizajnová referencia bola načítaná read-only z MagicPath projektu `470045774672199680`:
interaktívny prototyp `470045833962881024` / revízia `470407397555445760`, prehľad
`470045839339958272` / `470205337249681408`, komponenty `470045828577390592` / `470205359718555648`.
Archív uvedený v zadaní nebol lokálne dostupný; všetky tri zdroje nahradil autentifikovaný export.
TSX/CSS zostávajú referenciou mimo repozitára, nie sú runtime kódom APK.

Customer používa jeden existujúci Taxido Compose design systém. Nové Customer-only palette/shape
hodnoty sú v implementation mapovaní DS-01; generátor vlastní TaxidoTokens.kt. Pôvodný importovaný
reference JSON zostáva nezmenený, Web/Driver výstupy sa negenerujú. Lato OFL je zachované.
MagicPath vnútorné glyphy sú lokálne Android vektory. Tri vozidlá sú bajtovo zhodné s existujúcimi
TAXIDO assetmi a hashmi prototypu; First Class má neutrálny car glyph bez náhradnej vymyslenej bitmapy.
Provenance a otvorené samostatné licenčné review sú v Customer assets/licenses/customer-ui-assets.json.

Hlavné sekcie sú Domov, Moje jazdy (aktuálne jazdy a história v jednom zozname) a Účet. Spodná navigácia je iba na týchto
root pohľadoch; profil, plánovanie, potvrdenie, detail a doplnkové stránky sú vnorené.
Session/role/epoch gate je pred obsahom aj spodnou navigáciou. ViewModels držia rozpracované údaje
pri zmene sekcie. Home používa existujúcu RideViewModel foreground read slučku pre aktívne jazdy;
likvidácia starého pohľadu nesmie zastaviť novú selection. Žiadny druhý polling alebo GPS owner nepribudol.

Home začína cieľovou adresou, potom miesto nástupu potvrdí existujúci RouteViewModel. Polohu získava
existujúci jednorazový provider až cez natívne oprávnenie. Chýbajúca mapa má kompaktný textový fallback
s prístupnou cestou do plánovania. Chýbajúci Places provider neumožní predstierať overenú adresu.
Mapové body, quote validácia, serverové ceny a GoPay CARD-only zámer/recovery
zostávajú pôvodné. Nové UI nezbiera PAN/CVC/expiráciu ani neobsahuje demo wallet alebo CASH voľbu.

Detail oddeľuje stav, potvrdené body, vozidlo a platbu. Pôvodný CUST-UI-02 checkpoint ešte nečítal
textové adresy. Aktuálna korekcia Mojich jázd nižšie mapuje existujúce serverové `name` a
`formattedAddress`; pri starých null/missing údajoch používa názov bodu, nie domyslenú adresu. Všetkých 10 BookingStatus
má zobrazenie; cancel je naďalej iba pre čerstvý SEARCHING podľa existujúceho kontraktu.
RideScreen odoberá existujúci driverLocation StateFlow a posúva bod do natívneho mapového renderera
iba pre zhodné aktívne ID, čerstvý detail a assigned fázy. Stale/terminal/history bod skryjú.
**Tracking activation zostáva OFF** cez pôvodný default RideViewModel/CustomerTrackingCore; tento redesign
neautorizuje provider/deployment/physical gates. Renderer nepridáva sieťové volania, interpolovaný pohyb ani perzistenciu polohy.

Účet zobrazuje iba potvrdené profilové údaje alebo neutrálny nadpis. Profil používa existujúci
repository (voľbu jazyka appka neponúka, uložená preferencia ostáva). Nastavenia otvárajú reálne Android app permissions; podpora obsahuje statické FAQ bez
vymyslených kontaktov alebo právnych dokumentov. Zvonček je na Domove, prístup je aj z Účtu.
Customer nemá zapojený notification inbox/event kontrakt ani schválenú lokálnu históriu. Preto stránka
Upozornenia otvorene uvádza nepripojené centrum a ponúka Moje jazdy / systémové nastavenia.
Nezobrazuje fake udalosti, počty, unread badge alebo falošnú operáciu mark-all-read.

### Samostatné follow-up kontrakty a gates

- **CUST-NOTIFY-01:** Customer event/inbox API a doručenie: stabilné event ID, booking ID, timestamp,
  account isolation, chronológia/pagination, read state a deduplikácia. Až potom plný inbox, badge,
  Dnes/Včera/Staršie a serverové loading/error stavy; lokálna história potrebuje samostatne schválenú persistenciu.
- **CUST-RIDE-DATA-01:** adresná časť zapojená korekciou Mojich jázd; driver name/photo/rating/ETA/contact
  zostávajú samostatným mapovaním a overením mobilného kontraktu.
- **CUST-SAVED-01 / CUST-RATING-01:** zapojenie uložených miest a hodnotenia až po samostatnom overení
  dostupného kontraktu a UX; žiadne falošné ukladanie alebo nefunkčné menu položky.
- **CUST-TRACK-ACTIVATION:** existujúce I26 aktivačné/privacy/live/physical gates ostávajú otvorené;
  renderovanie syntetického bodu nie je aktivácia produkčného trackingu.
- Samostatné licenčné overenie distribuovaných vozidiel pred release; nahradiť glyph First Class iba schváleným originálom.

MOBILE-BRAND-01 (splash, približne 150 dp logo, fade-out, launcher vrstvy) sa nemenia.
Vykonané kontroly, source identity a vizuálne schválenie vlastní [STATUS](../STATUS.md#cust-ui-02).

<a id="customer-rides-magicpath"></a>
### Moje jazdy — korekcia podľa priloženého MagicPath ZIP (2026-11-24)

Autoritou prezentácie je používateľom znovu dodaný `TAXIDO-MagicPath.zip`, najmä
`03-interaktivny-prototyp/RideViews.tsx`, `ride-views.css`, `ride-review.css`, `StateArt.tsx`
a `Taxido.tsx` / history a detail. Jeden pohľad bez tabov zobrazuje aktuálne jazdy a históriu
po mesiacoch. Celá karta otvára konkrétne ID; aktuálna je zvýraznená, dokončená zobrazuje cenu,
zrušená/ukončená ju nepredstiera. Prázdny stav používa existujúci lokálny Economy asset a cestu do objednania.
Detail má súhrnný nadpis, route rows a oddelené sekcie platby/kategórie; zachováva fresh/cancel/error/tracking pravidlá.

RideViewModel ostáva jediným read ownerom. Iba overview režim postupne načíta existujúce
ACTIVE a HISTORY endpointy, s oddelenými cursormi; Home naďalej číta iba ACTIVE. Jazda, ktorá sa
medzi odpoveďami presunie do histórie, sa zobrazí raz. História na Home nesmie vystupovať ako aktívna jazda.
Epoch zmena/logout vyčistí oba zoznamy, oneskorený Home dispose nezastaví overview.
Adresy sa čítajú z existujúcich BookingListItem.Stop a BookingView.Stop DTO, nullable a validované;
nepribudol backend endpoint, migrácia, reverse geocoding ani query na každý detail zoznamu.
Základné booking/cursor/security projekcie zostávajú regresne porovnávané aj pri aditívnych adresách.
Session, platby, provider flags, IME oprava a branding zostávajú zachované.
Overenia a zostávajúce obmedzenia: [STATUS](../STATUS.md#customer-rides-magicpath).

<a id="mobile-ux-polish-01"></a>
### MOBILE-UX-POLISH-01 — stavové ilustrácie a UX cleanup (2026-11-24)

Customer zachováva existujúci dizajnový smer, tokeny, Lato a navigačné ownery.
Auth/profil nemajú duplicitné podnadpisy, FAQ používa typografiu a deliace čiary.
`TaxidoIllustratedEmpty` zjednocuje dekoratívny obrázok, stručný názov, voliteľné vysvetlenie
a reálnu akciu v existujúcom design systéme. Jazdy používajú cestu do objednania,
úspešné vyhľadávanie bez výsledkov výzvu na zmenu adresy. `PlaceSearchState.noResults`
vzniká iba po úspešnej prázdnej odpovedi; nový dotaz alebo chyba sa za empty nevydávajú.
Centrum upozornení je stále pravdivo nedostupné; Moje jazdy a Android nastavenia sú reálne ciele.
Nepribudol inbox, unread stav, polling, perzistencia ani nový backend kontrakt.

3D glossy ilustrácie jazdy/inbox/search sú lokálne transparentné PNG, vytvorené na výslovnú
žiadosť používateľa built-in image_gen. Úplné prompty, pôvod a hashe vlastní
`mobile/customer-android/app/src/main/assets/licenses/empty-state-art.json`.
Ilustrácie sa nepoužívajú namiesto funkčných ikoniek, launcherov alebo natívneho splashu.
Pôvodný Economy asset z historického checkpointu Mojich jázd ostáva súčasťou vozidiel;
iba jeho empty-state použitie nahradila nová ilustrácia.

Manuálne súradnicové vstupy plánovača sú dostupné iba pri `BuildConfig.DEBUG` a explicitnom
testovom Activity extra `taxido.test.routeDiagnostics=true`. Normálny debug aj release tok
ich skrývajú. Existujúce syntetické E2E testy opt-in zadávajú výslovne; bezpečnostné assertiony
a provider flagy sa nemenili. Serverové quote/booking/payment a recovery pravidlá zostávajú pôvodné.
Natívny splash a predchádzajúca IME oprava sú zachované.
Rozsah overení, dirty source identity a PREVIEW dôkazy: [STATUS](../STATUS.md#mobile-ux-polish-01).

## CUST-UX-03 — floating glass navigácia

Existujúci CustomerBottomNavigation je plávajúca kapsula s jedným spoločným indikátorom,
ktorý číta CustomerNavigation.destination; domov, jazdy a účet používajú pôvodné callbacks.
Používateľ výslovne potvrdil Moje jazdy namiesto nesúladného názvu Moje platby v zadaní.
Shell rezervuje spodný priestor podľa nameranej výšky, používa existujúce safeDrawing/IME
insets a skrýva kapsulu pri IME alebo mimo hlavných sekcií. Text sa môže pri veľkom písme
zalamovať do dvoch riadkov; 68 dp je štandardná minimálna výška, nie pevný limit.

Pôvodný motion checkpoint CUST-UX-03 (parametre nahrádza CUST-UX-04 nižšie): indikátor používal Animatable so spring dampingRatio=1/stiffness=450;
ikona scale 1–1,08 a farba sa animujú, press scale je 0,95 a návrat 110 ms.
Outline/selected dvojice týchto ikon v existujúcej infraštruktúre nie sú, preto sa používa
rovnaká existujúca outline geometria. Zmena farby a veľkosti označuje aktívny stav.
Hlavné nemapové sekcie majú krátky 150 ms vstup; Home a vnorené mapové flows sa neanimujú.
Compose animácie používajú systémový motion duration scale. Role.Tab, selected semantics,
48 dp minimum a focus border dopĺňajú spätnú väzbu bez ripple.

Glass je priehľadný gradient, svetlý border a jemný tieň; nejde o backdrop blur.
[Android window blur](https://source.android.com/docs/core/display/window-blurs) vyžaduje
Android 12+ a podporu systému/GPU; je určený za samostatným translucent oknom, nie automaticky
za Compose prvkom nad AndroidView GoogleMap. Aktuálny renderer nemá zdieľaný backdrop buffer.
Zvolený fallback je rovnaký aj na S9/API 29: žiadne mapové screenshoty, Modifier.blur,
nové okno, závislosť ani zmena minSdk.

SaveableStateHolder zachováva existujúce saveable UI/scroll stavy po prepnutí sekcie.
Kamera, opt-in map enable a fail stav Home mapy sú v CustomerHomeMapState cez composition local,
remember v authenticated epoch shellu; kamera ani súradnice sa nezapisujú do Bundle alebo súboru.
GoogleMap sa stále pripája a odpája cez pôvodný SDK Compose lifecycle pri vstupe/odchode;
nie je držaná skrytá aktívna mapa ani nový platform lifecycle owner. Stav sa zahodí pri zmene
session epoch/prístupu. Overenie a neoverené live-map gates vlastní [STATUS](../STATUS.md#cust-ux-03).

Doplnenie podľa používateľa: kapsulu možno ťahať horizontálne. Počas dotyku indikátor
sleduje prst, po pustení sa zvolí najbližšia položka a pružina dokončí usadenie.
Zrušené gesto vracia indikátor na aktuálnu route bez navigácie. Ide o prechodný gesture
stav, nie druhý vybraný route. Ťukanie a accessibility click akcie zostali zachované.

Potiahnutie obsahu hlavnej sekcie aspoň o 56 dp prepína susednú sekciu v smere gesta;
na koncoch sa nezacykluje. Obsah počas ťahania jemne reaguje posunom (max. 33,6 dp),
po pustení sa použije pôvodný route callback. Nepribudol nový pager/back stack ani montovanie
skrytých susedných máp. Vnorené flow a otvorená IME nemajú sekčné swipe gestá.
Vertikálny scroll a gestá spotrebované vnoreným obsahom/AndroidView majú pôvodnú prioritu.
Live GoogleMap gestá zostávajú samostatný neaktivovaný provider gate.

Pre výkon sa pozícia číta až v lambda offset layout fáze; animované farby ikon a labelov
sa čítajú až pri kreslení (existujúci vector painter a BasicText color producer s TAXIDO
TextStyle). Tým sa pri každej snímke nemusí znovu skladať celá kapsula ani premeriavať text.
Postup zodpovedá [Compose performance guidance](https://developer.android.com/develop/ui/compose/performance).

## CUST-UX-04 — koordinovaný motion systém kapsuly

Nav retarget už neruší bežiacu animáciu cez znovuspustený LaunchedEffect. Nový animateTo
beží v scope komponentu a samotný Animatable vykoná vzájomné prerušenie s kontinuálnou
pozíciou aj rýchlosťou. Stop je iba pri prevzatí gestom, snap iba pri odovzdaní presnej
ťahanej polohy pružine. Click callback nemá oneskorenie na dekoratívnu animáciu.

TaxidoMotionTokens vlastní priestorový spring (NoBouncy=1, stiffness=600, prah 1 dp),
ikonový spring 600, farebnú/label zmenu 200 ms FastOutSlowIn, press 0,96/90 ms a návrat
spring 900. Test porovnáva pôvodný 450, východiskový MediumLow 400 a 300 ms tween s
FastOutSlowIn alebo CubicBezier(.2,0,0,1). Pri modelových 320/640 px presunoch a 3 px prahu
vyšiel MediumLow 335/375 ms a výsledný spring 274/306 ms. Pôvodný spring s defaultným
0,01 px prahom mal 613/648 ms dojazd. Nejde o pevnú duration všetkých vzdialeností.

Label používa oba existujúce Lato endpointy v jednom pevnom priestore a 200 ms crossfade;
fontWeight sa už neprepína skokom a väčšie písmo nemení layout pri výbere. Accessibility
stále vystavuje jeden text labelu a pôvodný selected Tab stav. Animované farby sa čítajú
pri kreslení, pozícia až pri umiestnení a press/icon scale v graphicsLayer.

Voliteľný liquid účinok je odvodený priamo z rýchlosti priestorovej pružiny: max. 6 % scaleX
a 1,5 % squash scaleY iba indikátora, žiadna deformácia ikon/textu alebo zmena layoutu.
Scale a rounded clip používajú spoločnú grafickú vrstvu. Pri zastavení/drag/reduced motion
je efekt nulový; nemá vlastný oneskorený časovač. Compose ďalej rešpektuje systémový
motion duration scale. Glass fallback, routes, obsah, kamera aj platform owners sú rovnaké.

[Oficiálny kontrakt Animatable](https://developer.android.com/reference/kotlin/androidx/compose/animation/core/Animatable)
vlastní kontinuitu pri animateTo; vykonané overenia, zdrojová identita, videá a hranice
výkonového dôkazu sú v [STATUS](../STATUS.md#cust-ux-04).
