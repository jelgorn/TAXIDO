> **DRV-01:** nový Driver Android shell, Login a stavový Home na DS-01/C2/Lato; serverová presence, GPS/FGS a pôvodné ponuky/I22/MN01 zachované. [Shell](../design/drv01-driver-shell.md), [Home](../design/drv01-driver-home.md), [mapová hranica](../design/drv01-map-sdk-boundary.md), [aktuálne testy a screenshoty](../design/drv01-evidence/README.md). DRV-02 prezentácia čaká; **VISUAL_APPROVAL_PENDING**, **LIVE_GOOGLE_BLOCKED**, D2B/D2-LIVE BLOCKED, fyzický TalkBack/OEM NOT RUN.

> **CUST-03 / I25:** CASH create a šifrované durable recovery, ACTIVE/detail/assignment/cancel/HISTORY a skutočný Android↔Android AD03 lifecycle.
> Samostatné [A/B/C gates a aktuálne výsledky](../design/cust03-evidence/README.md). **VISUAL_APPROVAL_PENDING**, fyzický TalkBack/OEM OPEN, D2B/D2-LIVE BLOCKED; KMP/iOS ON HOLD.

# TAXIDO 1.0 — Frontend architektúra, MVP a backlog

**CUST-AP01:** Customer Android má nové Login/Register/Verify/Password Reset a Profile Onboarding/Detail/Edit nad CUST-01/CUST-02/DS-01. Account/Profile už nepoužívajú LegacyPresentation; celé aktuálne Customer UI používa C2/Lato. [Account](../design/cust-ap01-account-experience.md), [Profile](../design/cust-ap01-profile-experience.md), [security/navigácia](../design/cust-ap01-security-navigation.md), [referencie](../design/cust-ap01-reference-comparison.md), [aktuálne gates](../design/cust-ap01-evidence/README.md). **VISUAL_APPROVAL_PENDING**, fyzická accessibility otvorená, CUST-03/I25 implementované v samostatných A/B/C gates, D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD.

Dátum: 25. 10. 2026. Rozhodnutia vychádzajú z [legacy inventára](legacy-feature-inventory.md) a [API gap analýzy](frontend-api-gap-analysis.md). Toto je plán ďalšej práce; Issues, branche, commity ani PR sa teraz nevytvárajú.

## Aktualizácia 29. 10. 2026 — schválený nový UI/UX handoff

**DS-01-A implementované:** originálny blueprint/JSON importované s overenými SHA-256,
nový izolovaný C2/Lato contract a Button/Surface pre web a obe Android APK.
[Architektúra](../design/ds01-token-architecture.md), [kontrakty](../design/ds01-component-contracts.md),
[aktuálna evidencia](../design/ds01-evidence/README.md). Existujúce obrazovky a auth/booking/provider
logika zostali nezmenené; nejde o ich facelift ani vizuálne schválenie.
CUST-01 nahrádza Customer shell/Home; CUST-02 Route/category/quote; CUST-AP01 autentifikáciu/profil. CUST-03/I25 pridáva booking lifecycle; jeho vizuálne a fyzické accessibility gates ostávajú samostatné. 03M/04B2/04C boli dodatočne nájdené v Downloads ZIP, originálny 04A stále chýba. I25 má samostatné A/B/C technické gates, D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD.

**Aktuálna funkčná etapa je I25 (booking/recovery/status/cancel/history a Android↔Android E2E); I24 route/quote a CUST-01 shell/Home ostávajú základom.** Používateľ schválil nový produktový vizuálny smer (Lato, C2 `#664B68`, map-first Customer/Driver, krokový web Variant A). Implementačné pravidlá sú v [docs/design/README.md](../design/README.md); dodaný ZIP obsahuje blueprint a referenčné tokeny, nie všetky odkazované HTML/PNG návrhy.

**Poradie pred I25:** DS-00 read-only audit aktuálneho webu/oboch Android app/API → DS-01 token contract → postupné WEB/CUST/DRV UI úpravy po malých testovaných rezoch → I25 Customer booking/idempotency/história a Android↔Android E2E až po zosúladení Customer obrazoviek s novým návrhom. Dizajnové úpravy neospravedlňujú nové backend CARD/scheduled/guest quote/tracking API. **D2B/D2-LIVE stále BLOCKED; iOS/KMP ON HOLD.**

## Odporúčané poradie a najmenší úplný tok

Aktualizácia 26. 10. 2026: I05.1 nahrádza MapLibre platformou Google Maps + Places UI Kit. Nasledujúce I06 zahŕňa Google Routes adaptér a serverový Pricing/quote. Historické I05 zostáva zachované; aktuálna architektúra a konfigurácia sú v [Google integrácii](google-maps-integration.md).

**Začať malým customer webom nad hotovým API. Najmenší úplný jazdný tok vznikne spojením M1 + M2: customer web → oprávnené vytvorenie ponuky → driver integračný web → serverový complete.** Android driver potom používa rovnaké už overené kontrakty. Legacy Android je zákaznícky a jeho DB/auth vrstva sa nesmie preniesť; legacy driver web je lepší zdroj poradia vodičských úkonov, nie bezpečný kód na port.

**Produktové rozhodnutie 26. 10. 2026:** Manuálne ADMIN dispatch operácie sú interná fallback a testovacia schopnosť. Cieľový produkčný systém používa automatický matching a distribúciu ponúk, ktoré budú samostatnou backendovou etapou. I16 je diagnostická/núdzová konzola a nezavádza požiadavku ručného pridelenia každej produkčnej jazdy.

Oproti predbežnému poradiu posúvame **aktiváciu reálneho routingu/coverage a použiteľný adresný výber pred otvorenie customer pilotu**. OSRM adaptér už je implementovaný [N26][N26]; odložiť celú tému do M4 by znamenalo quote len so syntetickým providerom. M4 môže niesť GPS, route geometry a rozšírenú coverage. M1 sa dá medzitým vyvíjať s ručným/mapovým výberom bodov proti izolovanému backendu.

| Fáza | Rozsah a používateľský výsledok | Podmienka ukončenia / čo ešte nie je produkt |
|---|---|---|
| M1a Customer web jadro | Register → overenie email kódom → cookie login → profil → pickup/via/dropoff + kategória → server quote → CASH booking → status → cancel SEARCHING | Skutočné HTTP/auth/CSRF; známe ID možno obnoviť cez URL; ceny/stavy sa nesimulujú. Samotné SEARCHING nie je dokončená jazda |
| M1b Samostatný customer pilotný klient | Owner booking discovery/zoznam; reálne address selection, schválený routing/coverage/tarifa a identity delivery | Relogin/iné zariadenie obnoví všetky aktívne objednávky; provider failure/coverage je zrozumiteľná. Reálnu dopravu neotvoriť bez M2 |
| M2 Dispatch/Driver integration | Driver online/offline; ADMIN queue + kandidáti + bezpečný offer command; interný fallback operátor a driver web; accept/decline → arrive → start → complete; minimálne pickup údaje | Nový HTTP-only E2E bez interného setOnline/offer bridge, ownership/capacity/race/retry testy, reálna prevádzková/dokladová a cash dohoda. Produkčný automatický matching/distribúcia ponúk sú samostatná backendová etapa |
| M3 Android Driver | Bearer login/refresh/logout → driver profil/current vehicle → online/offline → foreground offer polling → active ride/lifecycle a process-death recovery | Rovnaký backend; mobile auth/secure storage overené. Bez background offer kontraktu nesľubovať trvalý príjem na pozadí |
| M4 Customer Android a rozšírenia | Customer auth/profil, route/quote, booking/recovery/cancel; GPS/tracking až po schválení návrhu; ďalšie UX podľa potrieb | Žiadny prenos JDBC/OTP/state writerov; tracking/notifications/plánovanie/platby sú samostatné rozhodnutia, nie povinné skryté súčasti prvého rezu |

Backendový blocker = potrebný kontrakt/use case chýba (online, offer-create, queue/discovery/fulfillment pre daný pilot). Konfiguračná brána = adaptér existuje, ale treba schválené prevádzkové vstupy (routing/tarifa/email/expiry). Odložiteľná funkcia = napr. SSE/push, live GPS pri dohliadanom foreground pilote, karty, promo, paušál, plánovanie, chat, plný admin editor.

## Jednoduchá feature-based architektúra

```mermaid
flowchart LR
    W["React + TypeScript + Vite<br/>cookie + CSRF"] --> A["Java REST API<br/>autentifikácia a oprávnenia"]
    M["Kotlin + Compose<br/>opaque bearer"] --> A
    A --> B["Bookings / Pricing / Dispatch<br/>Drivers / Vehicles / Fleet / Identity"]
    B --> P[("PostgreSQL")]
    B --> R["Dôveryhodný routing adaptér"]
```

Backend je jediným vlastníkom ceny, prechodov, dispatch rozhodnutia, rezervácie kapacity, oprávnení a timestamps. Klienti môžu zobrazovať status a odvodzovať prezentačnú dostupnosť akcie, ale server ju znova overuje. Žiadny nezávislý klientský transition engine, lokálna zmena na COMPLETED či automatický krok po uplynutí countdownu.

### Web

Navrhovaná štruktúra (vzniká až v implementačných Issues):

```text
web/src/
  app/                  # composition root, router, query provider
  shared/api/           # fetch transport, CSRF/session koordinácia, ApiError
  shared/ui/            # pár skutočne zdieľaných formulárov a status prvkov
  shared/styles/        # schválené brand tokeny a základný responzívny layout
  features/
    auth/               # formuláre, session bootstrap a vlastné DTO/API volania
    profile/
    route/              # draft, výber bodov/adresy; bez výpočtu ceny
    quote/
    booking/
    dispatch/           # M2 operátor
    driver/             # M2 integračný klient
```

V každej feature stačí api.ts, types.ts, príslušná obrazovka a hooks podľa skutočnej potreby. Nevytvárať generický repository/use-case framework, osobitný backend-for-frontend, mikroservisy ani univerzálny CRUD engine. TypeScript DTO kopírujú aktuálny overený wire kontrakt; nie legacy model. OpenAPI generation až ak existuje spravovaná schéma — dnes ju nepredpokladáme. Priebežne chrániť kontrakty integračnými fixture odpoveďami a HTTP testami.

Pre navigáciu malý [React Router v deklaratívnom režime](https://reactrouter.com/start/declarative/installation); pre fetching, cache a invalidácie [TanStack Query](https://tanstack.com/query/latest/docs/framework/react/overview). Lokálny draft/form state patrí do komponentu alebo feature hooku, session bootstrap má malého koordinátora. Redux ani druhú server-state cache netreba. Konkrétne kompatibilné verzie sa overia a uzamknú lockfile až pri inicializácii, nie v tomto audite.

HTTP adapter rozlišuje public register/verify (`credentials:omit`) od cookie doménového API (`credentials:same-origin` + CSRF pri unsafe metódach). Postup login/refresh/CSRF je presne v [API dokumente](frontend-api-gap-analysis.md). Access/refresh tokens web neskladá do localStorage ani ich nečíta z HttpOnly cookies. Produkčne rovnaký HTTPS origin; lokálne /api proxy s explicitným existujúcim loopback cookie režimom. Bez wildcard CORS a bez browser API/provider secrets.

Server-state keys zahŕňajú identitu účtu a resource ID. Pri logout/relogin/zmene role zmazať relevantnú cache a zastaviť polls; rovnaké bookingId v inej session nezaručuje prístup. Mutácie invalidujú detail/zoznam; nemajú optimisticky meniť cenu, assignment, online či booking status. Serverové role sa získajú z /me, driverId/vehicleId z /drivers/me a serverových výsledkov. Enum typy/stavové texty sú legitímne; falošná runtime rola/ID/status nie.

Foreground polling je prvý transport pre status, offers a active ride. Návrh počiatočného intervalu 3–5 s pre aktívny pohľad je **konfigurovateľný UX návrh**, nie namerané SLA ani schopnosť backendu; po meraní ho upraviť. Bez prekrývania requestov, s jitter/backoff pri chybe, pause pri skrytej karte a immediate revalidate pri focus/reconnect. Terminálny booking zastaví status polling. Stale/offline stav je viditeľný a posledná odpoveď nie je vydávaná za živú GPS polohu. Žiadny SSE endpoint netreba pre prvú iteráciu.

### Android

Nový projekt v existujúcom `mobile/driver-android/`. Malý composition root, jeden HTTP transport s bearer intercept pravidlami a konkrétne serializované DTO; feature packages auth, profile, presence, offers, activeRide. Customer route/quote/booking pridávať v M4. Závislosti odovzdávať konštruktormi; veľký DI/framework/multimodule setup sa nezavádza bez skutočnej potreby.

Použiť malý Jetpack navigation graph; [Android Navigation](https://developer.android.com/guide/navigation) poskytuje graf/back stack a návraty. ViewModel drží immutable UI state cez StateFlow a prijíma používateľské udalosti; Compose číta lifecycle-aware stav a zobrazuje ho. Per-feature repository má zmysel iba tam, kde koordinuje fetch/cache/mutáciu — nevytvárať prázdne vrstvy ku každému endpointu. Malý draft UI stav môže zostať rememberSaveable/SavedStateHandle, autoritatívny booking/current vehicle sa po obnove načíta zo servera. Prístup k state hoistingu opisuje [Compose dokumentácia](https://developer.android.com/develop/ui/compose/state-hoisting).

Mobilné sessions sú opaque bearer/refresh, nie JWT odvodené roly. Access token držať primárne v pamäti; refresh token uložiť ako ciphertext v app-private súbore, šifrovací kľúč spravovať cez [Android Keystore](https://developer.android.com/privacy-and-security/keystore). Keystore drží **kľúč**, nie ľubovoľný token string; nepredpokladať zaručený hardware backing. Použiť platformové autentizované šifrovanie a unikátne nonce, nevyvíjať vlastnú kryptografiu. Tokenové súbory vylúčiť z backup, nelogovať, vymazať pri logout/invalid refresh; neukladať heslo. Pri strate/invalidácii kľúča prejsť na login.

Refresh serializovať; pri úspešnej rotácii atómovo uložiť nový refresh údaj. Pri strate odpovede nesmie klient nekontrolovane opakovať starý refresh a predstierať úspech; explicitný login je bezpečný fallback. Po 401 bez obnovy zastaviť polls a vyčistiť účet/cache. Doménové requesty používajú len Authorization, bez cookie jar/CSRF. Oba klienty musia rešpektovať serverové odvolanie role/session.

Driver M3 je foreground-only offer klient s jasným produktovým obmedzením. Polling sa riadi lifecycle a po resume načíta profil/active booking/offers; WorkManager nie je náhrada garantovaného živého dispatch príjmu. Background delivery/presence heartbeat/GPS sú samostatný schválený kontrakt, ak to prevádzka vyžaduje. Neprenášať legacy offline mutation queue ani MainActivity globálny stav.

### UI, chyby a dostupnosť

Každá obrazovka musí mať initial/loading, prázdny výsledok, úspech, validation error, permission/session error, conflict a offline/provider error podľa operácie. 404 profilu/active booking nie je všeobecný crash. Chyby sa mapujú podľa skutočných {status,code,message}; fieldErrors/correlationId nevymýšľať. Po 409 refresh a jasné vysvetlenie, pri quote expiry nové výslovné potvrdenie ceny.

Mobile-first od 320 px, formuláre so skutočnými labelmi, keyboard focus/return, minimálne 44–48 px dotykové ciele, font scaling, čitateľný kontrast a nefarbové rozlíšenie statusov. Mapový picker má textovú alternatívu a pri odmietnutom GPS sa dá pokračovať ručne. Nereplikovať legacy fixné overlaye, user-agent mobile/desktop vetvy ani template Purple/Pink theme. Logo/ikony sa použijú len po schválení pôvodu; výber je v [asset matici](legacy-feature-inventory.md).

### Idempotencia a ochrana rozpracovaného zámeru

Create booking a ADMIN abort potrebujú jeden stabilný Idempotency-Key pre jeden potvrdený request; pri timeoute zostáva ten istý kľúč/payload. Kľúč sa môže uložiť spolu s nevyhnutnými neosobnými recovery metadátami scoped na účet, nie s kontaktným/route payloadom. UI po response loss ponúkne kontrolovaný retry a serverový discovery. Už potvrdený receipt môže obsahovať historický snapshot, preto nasleduje čerstvý GET.

Pri accept/decline/arrive/start/complete/cancel používať existujúce resource retry semantics a read/reconcile; nevynucovať neexistujúci univerzálny key contract. Po refresh sa mutácie nereplayujú plošne ani nezoraďujú offline; žiadna automatická séria arrive → start → complete. Zablokovanie tlačidla pomáha UX, idempotenciu garantuje server.

## Testovanie a postupná integrácia

| Vrstva | Relevantné overenie |
|---|---|
| Type/adapter | Request shape, wire error mapping, enum fallback, omit vs cookie credentials, idempotency kľúč stabilný pre retry; nie duplicita business state machine testov |
| Web komponent/feature | Form validation, loading/empty/error, route edit invaliduje quote, out-of-order responses, disable počas mutácie, focus/a11y |
| Browser HTTP | Skutočné HttpOnly cookies/CSRF/login/refresh/logout, register/verify Mailpit, quote/book/cancel, cudzí owner, expired quote a timeout po commite |
| Backend gaps | Živá auth/role, správne scope/eligibility, bounded reads, concurrency a audit; najprv úzka príslušná sada, pri integračnom gate plný verify |
| Android | ViewModel/DTO/HTTP adapter testy, Compose UI, Keystore/backup/log kontrola, session rotácia, process death a lifecycle polling |
| Celý M2 tok | Izolovaný PostgreSQL + Mailpit + loopback routing stub + reálne API: customer → operator → driver → complete, retry a ďalšia jazda s uvoľnenou kapacitou |

Lokálne uložené výsledky aktuálneho backendu uvádzajú 1 354 úspešných testov; v tejto dokumentačnej etape sa testy znovu nespúšťajú. Budúce mocky používajú iba označené syntetické test fixtures mimo produktového UI; žiadne osobné dáta, reálne provider kontakty alebo SQL seedovanie business lifecycle. HTTP-only gate nahradí interný online/offer bridge [N33][N33] až po nových kontraktoch.

Priebežná integrácia: najprv I01–I04 proti auth/profile, potom route/quote/booking, potom recovery a reálne provider nastavenia. Backend I12–I15 možno implementovať nezávisle od customer obrazoviek, ale M2 sa nevyhlási za hotové bez HTTP-only testu. React/Android kompilácia sa pridá do CI samostatnými jobmi až s implementovanými klientmi; backend CI a migračné pravidlá zachovať.

## GitHub backlog pripravený na vytvorenie

Čísla I01–I26 sú **lokálne plánovacie identifikátory, nie skutočné GitHub Issue čísla**. Žiadna úloha ani branch nevznikla. Každá úloha je samostatný review; závislosti nie sú pokyn na port legacy. Backend zmeny môžu iba pridať nový kontrakt/use case, nesmú prepísať V1–V20. Novú migráciu pridať až keď ju vyžaduje schválený návrh.

### I01 — Web základ: React/TypeScript/Vite a HTTP hranica

- **Priorita / fáza:** P0 / M1.
- **Cieľ a scope:** Spustiteľný prázdny shell v existujúcom web/, routy auth/profile/booking, jeden fetch adapter, DTO pre už použité kontrakty, normalizácia {status,code,message}, loading/empty/error a /api proxy; žiadne falošné jazdy ani demo ceny.
- **Dotknuté časti:** web/, lokálny runbook.
- **Závislosti:** —.
- **Acceptance criteria:** Typecheck a production build prejdú; neautorizovaný boot má login stav, žiadne klientské secrets; iba read health/session bootstrap podľa pripravenosti.
- **Testy:** Typecheck/build, adapter mapping 400/401/403/409/503 a network timeout; jednoduchý browser smoke shellu.
- **Branch:** `codex/web-foundation`.

### I02 — Web cookie session: login, refresh a logout

- **Priorita / fáza:** P0 / M1.
- **Cieľ a scope:** Implementovať existujúce csrf/login/me/refresh/logout; CSRF rotáciu, jeden refresh naraz a cache reset pri zmene účtu. Základný login formulár a guard z /me.
- **Dotknuté časti:** web/features/auth, web/shared/api; existujúce identity API.
- **Závislosti:** I01.
- **Acceptance criteria:** Session token nie je v JS storage; POST bez CSRF zlyhá; login/refresh načíta nový CSRF; odhlásený účet nevidí cache druhého účtu; bearer sa web requests nepridáva.
- **Testy:** Browser cez skutočný cookie transport, 401 refresh success/failure, CSRF rotation, dve súbežné 401 a zmena účtu.
- **Branch:** `codex/web-cookie-session`.

### I03 — Registrácia a šesťmiestny e-mailový kód

- **Priorita / fáza:** P0 / M1.
- **Cieľ a scope:** `/registracia` → neutrálne 202 → `/overenie-emailu` s email + serverovým 6-miestnym code → 204 a manuálny login. A01/A02/A02R používajú credentials:omit. Novšie zadanie I03 výslovne nahrádza historický 43-znakový verify token jedným novým kontraktom; pridáva samostatný resend a append-only V22.
- **Dotknuté časti:** web/features/auth, IdentityController/Service/Repository/EmailDispatcher, HMAC konfigurácia, Mailpit a V22.
- **Závislosti:** I01; I02 pre následný login.
- **Acceptance criteria:** Funguje aj so starými session cookies; serverový SecureRandom kód platí 10 minút od vydania a funguje raz. Samostatný HMAC secret a kontext výzvy; 5 chybných pokusov/okno bez resetu resend, cooldown 60 s, spoločné email/IP limity. Registrácia/resend sú neutrálne, heslo pending ani Google-only účtu sa neprepisuje. Žiadna automatická session po overení.
- **Testy:** UI validácia/paste/keyboard/storage, skutočný izolovaný Spring/PostgreSQL/Mailpit E2E; wrong/expired/reused/leading-zero kód, resend/SMTP races, concurrency, V22 a DB grants; bez credentials v trace.
- **Vetva realizácie:** `dev`, bez nového worktree podľa novšieho zadania. [Implementácia a výsledky](web-registration.md).
- **Stav I03:** Implementované a lokálne overené; 1 387 backend testov, 103 web unit, 71 mock browser a 1 skutočný Mailpit browser E2E. Produkčné SMTP/doručiteľnosť je samostatná prevádzková konfigurácia.

### I04 — Customer profil cez /me

- **Priorita / fáza:** P0 / M1.
- **Cieľ a scope:** Read/create/patch základného customer profilu: firstName/lastName/phoneNumber/preferredLanguage. Bez foto, bankových údajov a preneseného legacy formulára.
- **Dotknuté časti:** web/features/profile, existujúce CustomerController DTO.
- **Závislosti:** I02.
- **Acceptance criteria:** 404 profilu otvorí onboarding; server-validný profil sa po reload obnoví; PATCH neodosiela null pre nezmenené polia; quote/bookovanie nedokončeného profilu dá jasnú opravu.
- **Testy:** Create/get/patch UI integration, field limits/E.164, 404 vs 401, null omission a switch account.
- **Branch:** `codex/web-customer-profile`.

### I05 — Editor pickup, stops a dropoff z mapových bodov

- **Priorita / fáza:** P0 / M1 interný rez.
- **Cieľ a scope:** Mobile-first editor súradníc/mapových bodov, poradie a odstránenie najviac 8 stops, kategória podľa API enumu, route review. Google mapa a adresné suggestions nadväzujú v I05.1.
- **Dotknuté časti:** web/features/route, mapové prezentačné UI.
- **Závislosti:** I01.
- **Acceptance criteria:** Nemožno potvrdiť chýbajúci dropoff alebo susedné rovnaké body; zmena draftu invaliduje quote; UI nepočíta cenu a nevymýšľa route geometry/ETA. Nezadávať predvyplnené reálne trasy.
- **Testy:** Form/editor interakcie, reorder/remove stops, max limit, keyboard focus, denied geolocation; 320 px šírka bez overflow.
- **Vetva realizácie:** `dev`, bez nového worktree podľa novšieho zadania.
- **Stav I05:** Historická implementácia MapLibre editora: [pôvodný záznam, testy a screenshoty](web-route-editor.md). Renderer bol v I05.1 odstránený; RouteDraft, validácia a manuálny editor pokračujú.

### I05.1 — Google Maps + Places

- **Priorita / fáza:** P0 / M1.
- **Cieľ a scope:** Google Maps JavaScript API, AdvancedMarkerElement, Basic Places UI Kit pre pickup/dropoff a každú zastávku; EHP pravidlá, runtime browser key a Map ID, bez starého renderera alebo OSM fallbacku.
- **Architektúra:** Jediný RouteDraft; Places ID → fetchFields iba location → overené súradnice. Opätovné vyhľadávanie vymaže starý bod; zmena draftu/session zruší použitie oneskorenej odpovede.
- **Validácia:** Lokálne Google API stuby, ručný editor bez konfigurácie, nedostupnosť/kvóty/oprávnenia, keyboard/mobile/light/dark/200 % text. Skutočné Google načítanie vyžaduje prevádzkovú konfiguráciu a samostatný smoke.
- **Vetva realizácie:** `dev`, bez nového worktree; [technický záznam](google-maps-integration.md).

### I06 — Google Routes + Pricing a potvrdenie ceny

- **Priorita / fáza:** P0 / M1.
- **Cieľ a scope:** Serverový Google Routes adaptér cez existujúci RoutingProvider, POST/GET quote a Pricing, zobrazenie serverových metrík/ceny/meny/DPH/expiry, opätovné potvrdenie po zmene trasy. Bez lokálnej cenotvorby a bez predstieranej dostupnosti auta. Serverový Routes key nikdy nepatrí do webu.
- **Dotknuté časti:** web/features/quote; existujúci QuoteController, backend RoutingProvider adaptér. Táto práca nezačína v I05.1.
- **Závislosti:** I02, I04, I05.1; I10 pre coverage a reálne prevádzkové nastavenia.
- **Acceptance criteria:** UI zobrazuje iba response; stará pomalá odpoveď neprepíše novší route draft; QUOTE_EXPIRED/TARIFF_UNAVAILABLE/coverage/provider chyba má samostatný použiteľný stav.
- **Testy:** Request DTO/response mapping, out-of-order replies, expiry, 422/429/503 a neplatná tarifa; izolovaný backend/Google Routes stub, regresia existujúceho OSRM adaptéra.
- **Vetva realizácie:** `dev`, bez nového worktree podľa novšieho zadania.
- **Stav I06:** Google Routes adaptér, explicitný výber providerov, zachovaný serverový PriceCalculator/PilotCoverage a webový POST/GET quote lifecycle. Default routing je DISABLED; bez schválených údajov nevzniká cena. [Implementácia, konfigurácia, výsledky a E2E hranice](google-routes-pricing.md). Booking/Payments zostávajú mimo tejto etapy.

### I07 — Booking create, detail, polling a zrušenie SEARCHING

- **Priorita / fáza:** P0 / M1.
- **Cieľ a scope:** Potvrdenie CASH, stabilný Idempotency-Key, URL s bookingId, GET detail, foreground polling a POST cancel. Ukladať len nevyhnutné recovery metadata bez osobného payloadu.
- **Dotknuté časti:** web/features/booking; existujúce BookingController.
- **Závislosti:** I02, I04, I06.
- **Acceptance criteria:** Dvojklik/timeout nevytvorí druhý booking; retry receipt je nasledovaný GET; 409 pri accept-vs-cancel obnoví stav; customer nemá start/complete ani rušenie ASSIGNED.
- **Testy:** Browser contract flow, timeout po commite + rovnaký kľúč, reload URL, terminal polling stop, 404 own/foreign, cancel race; žiadne odhadnuté status prechody.
- **Stav I07:** Implementované na `dev`: explicitné CASH potvrdenie, account-bound pending recovery s rovnakým kľúčom, aktuálny GET detail, foreground polling a potvrdené zrušenie SEARCHING s reconciliáciou. [Kontrakty, testy a evidencia](web-booking-lifecycle.md). Backendová production logika a migrácie zostávajú nezmenené; zoznam jázd patrí do I08.

### I08 — Owner-scoped paginovaný booking zoznam pre recovery

- **Priorita / fáza:** P0 / M1 pilot.
- **Cieľ a scope:** Doplniť jeden bounded list s aktívnym/terminálnym filtrom a stabilným triedením; exact URI/DTO odsúhlasiť v tomto Issue. Pokryť viac súčasných aktívnych bookingov aj históriu bez faktúrového JOIN.
- **Dotknuté časti:** backend/bookings API/application/repository; prípadná nová migrácia až od V23, iba ak nutná.
- **Závislosti:** Existujúce BookingService/ownership pravidlá.
- **Acceptance criteria:** Žiadne customerId zo vstupu neurčuje ownera; cudzie/cancelled/expired/completed výsledky sú korektne filtrované; limit a konzistentné poradie pre rovnaký timestamp. Nevytvoriť druhý duplicitný active endpoint.
- **Testy:** HTTP ownership/session revoke, page bounds, stable pagination, viac aktívnych/žiadne aktívne, terminálne bez faktúry; existujúce lifecycle sady.
- **Stav I08:** Implementované na `dev`: GET `/api/v1/bookings`, scope ACTIVE/HISTORY, limit default 20/max 50, opaque keyset cursor, aktuálny owner-scoped kompaktný read model. Existujúci index postačuje, bez migrácie. [Kontrakt, indexové rozhodnutie a testy](customer-booking-list-api.md). I09 React UI zostáva ďalšou etapou.

### I09 — Web obnovenie objednávok po relogine/inom zariadení

- **Priorita / fáza:** P0 / M1 pilot.
- **Cieľ a scope:** Napojenie recovery listu na home; zobraziť všetky aktívne bookings a prechod na detail. Základný terminálny list; rozšírené historické filtre odložiť.
- **Dotknuté časti:** web/features/booking.
- **Závislosti:** I02, I07, I08.
- **Acceptance criteria:** Nový browser bez lokálnych ID obnoví serverové aktívne objednávky; žiadne aktívne je empty stav; prepnutie účtu nevytiahne cudzie ID/cache.
- **Testy:** Dva browser contexts, relogin, account switch, viac bookingov, paginácia a API 404/503.
- **Stav I09:** Implementované na `dev`: skutočné `/moje-jazdy`, ACTIVE/HISTORY, oddelená cursor pagination, explicitný refresh, CUSTOMER navigácia a obnova na inom zariadení bez lokálnych ID. I07 idempotency pending sa zachováva do aktuálneho GET detailu. [Implementácia, testy a cross-device evidencia](web-my-rides.md).

### I10 — Pripraviť reálny routing, coverage a identity delivery pre pilot

- **Priorita / fáza:** P0 / pilot.
- **Cieľ a scope:** Konkrétne konfiguračné/runbook nastavenie a oddelený smoke plán pre existujúce adaptéry. Schváliť coverage/reálne tarify, SMTP delivery a HTTPS origin, TTL/expiry workers; žiadne nové cenové API, provider secrets necommitovať.
- **Dotknuté časti:** backend/config a docs/pilot; existujúca routing/identity infra.
- **Závislosti:** Existujúce OsrmRoutingProvider/PilotCoverage/tariff/email kontrakty; schválený prevádzkovateľ/provider.
- **Acceptance criteria:** Je zaznamenaný provider/coverage approval a outage postup; vlastník určí reálnu tarifu, cash/dokladový postup a incident kontakty; mimo coverage/provider výpadok nedá fallback cenu. Bez schválených vstupov zostáva pilot zatvorený.
- **Testy:** Konfiguračná validácia a izolovaný smoke s chybovými odpoveďami; skutočný provider smoke iba v explicitne autorizovanom prostredí. Neopakovať legacy requesty.
- **Branch:** `codex/pilot-api-configuration`.

### I11 — Následné adresné/reverse potreby

- **Priorita / fáza:** P0 / verejný M1 UX.
- **Cieľ a scope:** Základný adresný výber preberá I05.1 cez Google Places UI Kit. I11 zostáva pre neskôr potvrdené reverse/label potreby s EHP obmedzeniami; nevytvára druhé vyhľadávanie, proxy ani routing bez nového zadania.
- **Dotknuté časti:** web/features/route; backend iba ak vznikne overená potreba nového kontraktu.
- **Závislosti:** I05.1; prevádzkové nastavenia podľa I10.
- **Acceptance criteria:** Provider ID/výsledok dá lat/lon, výber potvrdí používateľ; editovaný text bez novej voľby nezachová staré súradnice; debounce/cancel, kvóty, coverage a atribúcia sú jasné; server stále sám routuje quote.
- **Testy:** Provider stub contract, empty/429/timeout, out-of-order search, neplatné súradnice, deny geolocation; keyboard/screen-reader suggestions.
- **Branch:** `codex/address-selection`.

### I12 — Driver self-service online/offline

- **Implementované:** [Driver presence API](driver-presence-api.md), `PATCH /api/v1/drivers/me/presence` s povinným JSON boolean `online`, živou vlastnou identitou, auditom a no-op idempotenciou. OFFLINE zachová accepted rezerváciu a lifecycle; Dispatch znovu overuje eligibility pod lockmi. React UI zostáva I17.
- **Priorita / fáza:** P0 / M2.
- **Cieľ a scope:** Pridať nový vlastný driver command odvodený z principal a audit aktéra; existujúci ADMIN setOnline nepreznačiť na driver. Definovať offline počas active ride tak, aby sa neuvoľnila rezervácia.
- **Dotknuté časti:** backend/drivers, identity authorization; tests.
- **Závislosti:** Aktuálna driver identity/approval; samostatné od I01–I11.
- **Acceptance criteria:** Cudzí driverId nemožno poslať ako owner; suspended/inactive driver sa nezapne; duplicitný toggle je stabilný; offline neprejde na customer cancel ani release; nový offer/accept rešpektuje server eligibility.
- **Testy:** Cookie+CSRF aj bearer, cudzie ID, role revoke/suspend, active reservation, assignment zmena a súbeh offline-vs-accept; bez zásahu V1–V20.
- **Realizácia I12:** existujúca vetva `dev`, podľa zadania bez nového worktree/PR.

### I13 — ADMIN dispatch queue a eligible candidate reads

- **Implementované:** [I13 read API](admin-dispatch-read-model.md): ADMIN-only SEARCHING queue a candidate discovery, bounded keyset, minimálne DTO, bez mutácií. I14 command a [I16 interná konzola](web-dispatch-console.md) používajú tieto hranice. Realizácia na `dev` bez nového worktree/PR.

- **Priorita / fáza:** P0 / M2.
- **Cieľ a scope:** Paginované SEARCHING queue a minimálny kandidátsky read model; najprv presná scope/PII/ordering dohoda. Reuse existujúcich Fleet listov, kde poskytujú potrebné údaje; nepridávať generický CRUD všetkých účtov.
- **Dotknuté časti:** backend/dispatch read API + vlastniace application rozhrania.
- **Závislosti:** Existujúce Booking/Drivers/Vehicles/Fleet guardy.
- **Acceptance criteria:** Operátor objaví booking/kandidáta bez DB/UUID ručného seedovania; neaktívni/mismatched/busy kandidáti nie sú prezentovaní ako použiteľní; read nikdy nerezervuje kapacitu a je len snapshot.
- **Testy:** ADMIN/customer/driver permission tests, bounded pagination, fleet/independent kombinácie, busy/suspended/expiry; súbeh je znovu vynútený v command testoch.
- **Realizácia I13:** `dev`, bez nového worktree/PR podľa zadania.

### I14 — Bezpečný ADMIN command vytvorenia DispatchOffer

- **Implementované:** [I14 ADMIN create](admin-dispatch-offer-command.md), živá authorization, V23 actor audit, 201/200 pair idempotencia, revalidácia eligibility/kapacity pod lockmi a skutočný HTTP create/accept E2E. [I16 konzola](web-dispatch-console.md) používa command; I17 webové ponuky aj I19 úplný integračný gate sú implementované a overené.

- **Priorita / fáza:** P0 / M2.
- **Cieľ a scope:** Tenký autorizovaný command s principal/actor auditom nad existujúcou službou. Žiadny matching, autoaccept, SQL seeding, forceAssign ani voliteľný skipEligibility.
- **Dotknuté časti:** backend/dispatch API/application/audit podľa potreby.
- **Závislosti:** I13 pre použiteľný UI tok; interné DispatchService.offer už existuje.
- **Acceptance criteria:** Len živý ADMIN vytvorí ponuku; category/online/approval/Fleet/deadline guardy zostávajú; identický retry nevytvorí duplicitu; rezervácia vzniká až acceptom. Idempotency/retry kontrakt je explicitne určený.
- **Testy:** Owner/role revocation, invalid/expired booking, suspended/offline/busy kandidat, duplicate request, concurrency accept-vs-offer; HTTP test bez interného test bridge.
- **Realizácia I14:** `dev`, bez nového worktree/PR podľa zadania.

### I15 — Minimálny read model pre bezpečné vyzdvihnutie

- **Implementované:** [I15 fulfillment API](booking-fulfillment-details.md), owner-only identifikácia prijatého vozidla a kontakt zo snapshotu iba pre vlastného schváleného vodiča s ACTIVE accepted rezerváciou. Terminálne stavy sú neprístupné; bez migrácie a UI.

- **Priorita / fáza:** P0 / nesprevádzaný pilot.
- **Cieľ a scope:** Doplniť iba schválené priradené driver/vehicle identifikačné údaje pre customer a customer contact pre prijímajúceho vodiča. Presnú response hranicu určiť v Issue; bez GPS a bez ďalšieho state writeru.
- **Dotknuté časti:** backend/bookings/dispatch read DTO a application hranice.
- **Závislosti:** Existujúce accepted booking/reservation/ownership; G07 z API analýzy.
- **Acceptance criteria:** Pred accept sa neodhalí presný pickup/contact; po accept ich číta len vlastník/priradený vodič; po revoke/suspend/terminal je dostupnosť podľa výslovnej politiky. Žiadne plošné customer/driver katalogy.
- **Testy:** Negatívne cross-account/driver tests, pred/po accept, druhá jazda a staré receipts, terminal/revoked access, PII payload minimization.
- **Realizácia I15:** `dev`, bez nového worktree/PR podľa zadania.

### I16 — Interná Web Dispatch Console: diagnostika a bezpečný fallback

- **Dokončené a overené:** [Web Dispatch Console](web-dispatch-console.md), [samostatná evidencia](web-dispatch-evidence/README.md). ADMIN route/navigácia, queue/candidates, explicitný create/replay a response-loss reconciliation, recovery detail a potvrdený abort so stabilným kľúčom. Gate: 388 Vitest/RTL, 283 mock browser, 4 reálne Spring/PostgreSQL/browser a 1714 backend testov; bez failov/skipov.
- **Priorita / fáza:** P0 / M2.
- **Cieľ a scope:** ADMIN-only route s queue/detailom, výberom overeného kandidáta a create-offer výsledkom. Recovery detail a existujúci abort len s osobitným potvrdením; žiadny univerzálny status editor.
- **Dotknuté časti:** web/features/dispatch; API I13/I14 a A30/A31.
- **Závislosti:** I02, I13, I14.
- **Acceptance criteria:** Žiadne tvrdé ID; po stale candidate/409 obnoví queue a detail; role sa číta z /me; command chyba sa nezamieňa s priradením; abort používa vlastný stabilný kľúč.
- **Testy:** Browser ADMIN/customer rozdiel, expired/stale queue, ponuka vs priradenie, double submit; abort auth/Idempotency-Key integration.
- **Realizácia I16:** existujúca `dev`, bez nového worktree/branch/PR/Actions. I16 je interná fallback/testovacia schopnosť podľa rozhodnutia z 26. 10. 2026; automatický matching a distribúcia ponúk zostávajú samostatnou backendovou etapou.

### I17 — Web driver ponuky a accept/decline ako integračný klient

- **Dokončené a overené:** [Driver Web](web-driver-offers.md), [samostatná evidencia](web-driver-evidence/README.md): DRIVER-only profil/vozidlá/presence, page/size ponuky a detail, explicitný accept/decline, foreground polling a response-loss reconciliation. Gate: 479 Vitest/RTL, 303 mock browser, 3 reálne Spring/PostgreSQL/browser a 1714 backend testov, bez failov/skipov. Aktívny booking sa obnovuje read-only; arrive/start/complete a contact UI zostávajú I18. I16 je interný fallback, I17 používateľský web vodiča a automatický matching samostatná budúca backendová etapa.
- **Priorita / fáza:** P0 / M2.
- **Cieľ a scope:** Profil/current vehicle, ručný online toggle, foreground offers polling, accept/decline podľa existujúcich DTO. Tento malý web rez overí API pred Androidom.
- **Dotknuté časti:** web/features/driver.
- **Závislosti:** I02, I12, I14; pripravený driver/vehicle cez existujúce API.
- **Acceptance criteria:** Pri expired alebo !actionable sa nič automaticky neprijme; 409 obnoví zoznam; accept otvorí active booking; session roles sa nevymýšľajú; current vehicle absent má zrozumiteľný stav.
- **Testy:** Browser dva vodiči jedna ponuka, súbeh ponúk na rovnakú kapacitu, poll/reconnect, 401/403/409/503; reálne pripravené ponuky bez SQL.
- **Realizácia I17:** existujúca vetva `dev`, bez nového worktree/branch/PR/Actions podľa aktuálneho pracovného postupu.

### I18 — Web driver active ride: arrive/start/complete

- **Priorita / fáza:** P0 / M2.
- **Cieľ a scope:** GET active-booking a tri existujúce mutácie, zobrazenie serverových timestamps a completion result. Po obnove session načítať active, neprenášať PHP sémantiku.
- **Dotknuté časti:** web/features/driver/active-ride.
- **Závislosti:** I17; I15 pre reálne vyzdvihnutie.
- **Acceptance criteria:** Každý krok čaká na server; odpoveď/stale request neprepíše novšiu jazdu; retry complete starej jazdy nezasiahne ďalšiu rezerváciu; po complete sa 404 active zobrazuje ako prázdny stav.
- **Testy:** UI conflict/retry/response-loss, suspend a ADMIN recovery, process/reload restore; backend capacity/lifecycle integration regressions.
- **Vetva realizácie:** `dev`, bez novej vetvy alebo worktree. [I18 implementácia](web-driver-active-ride.md), [evidencia a reprodukcia](web-driver-active-ride-evidence/README.md).
- **Implementované:** presné serverové zastávky, I15 kontakt viazaný na active snapshot, explicitný arrive/start/complete, serverový receipt a spoločný I17/I18 pending lock. Lost COMPLETE sa nepotvrdí cez active 404; replay zostáva viazaný na pôvodnú jazdu aj počas novej rezervácie. Aktuálny gate je v samostatnej I18 evidencii; historické výsledky I17 vyššie zostávajú zachované.
- **Overené:** 541 Vitest/RTL, 314 mock browser, 4 reálne Spring/PostgreSQL/browser a 1714 backend testov; finálny gate bez failov a skipov. Reálne SQL potvrdzuje jediný ARRIVE/START/COMPLETE/release audit, konzistentné časy, replay po strate odpovede a zachovanie novej jazdy B.

### I19 — HTTP-only customer → dispatch → driver integračný gate

- **Stav I19:** Dokončené 26. 10. 2026. Nezávislý Gate A: 2 HTTP testy; Gate B: 3 skutočné Spring/PostgreSQL/Mailpit/React browser scenáre vrátane celého register-to-history toku. Celý backend verify: 1 716 PASS, web unit: 541 PASS, mock browser regresia: 314 PASS; všetky povinné gates bez FAIL/SKIP. [Dôkazy a limity](full-ride-evidence/README.md).

- **Historický priebežný dôkaz I14:** serverový HTTP-only queue → candidate → ADMIN create/retry → DRIVER accept bol overený v izolovanej DB. I19 teraz spája celý register-to-completion/history tok cez HTTP aj React UI; automatický matching/distribúcia ostávajú samostatnou budúcou backendovou etapou.

- **Priorita / fáza:** P0 / koniec M2.
- **Cieľ a scope:** Samostatný integračný scenár bez interného drivers.setOnline/dispatch.offer. Všetko produktové prejde HTTP; oddelený offline prvý ADMIN bootstrap zostane dôveryhodný infra krok.
- **Dotknuté časti:** backend integration tests, web browser E2E a docs/demo.
- **Závislosti:** I07–I09, I12–I18; izolované SMTP/routing fixtures.
- **Acceptance criteria:** Register/verify/profile/quote/book → discover queue → online → create offer → accept → arrive/start/complete funguje; owner zákaz, retry a kapacita potvrdené. Existujúci harness ostáva referenciou, nie API bypassom.
- **Testy:** Úzky nový HTTP suite + relevantné existujúce auth/dispatch/lifecycle testy, potom úplný verify pri integrácii; oddelené browser cookie testy; legacy/external provideri sa nepoužijú.
- **Vetva realizácie:** existujúca `dev`, bez novej vetvy, worktree alebo PR. [I19 implementácia](full-ride-integration.md), [gate a reprodukcia](full-ride-evidence/README.md).

### I20 — Android základ a bezpečná bearer session

**Stav 27. 10. 2026:** Implementované v existujúcom `dev`: jeden Kotlin/Compose modul, MOBILE login/me/refresh/logout,
Keystore AES-GCM, atomic rotation marker, session epoch, bezpečný GET-only replay a pravdivé nepotvrdené odhlásenie.
[Architektúra a spustenie](android-foundation.md), [auth kontrakt](android-authentication.md),
[presné gates a device limity](android-auth-evidence/README.md). Fyzický hardware-backed Keystore nie je potvrdený.

- **Priorita / fáza:** P0 / M3.
- **Cieľ a scope:** Nový Kotlin Compose projekt v mobile/driver-android, jeden HTTP adapter/DTO, auth navigácia, login/me/refresh/logout. Access token v pamäti, refresh ciphertext v app-private storage s Android Keystore kľúčom, bez hesla/DB secrets.
- **Dotknuté časti:** mobile/driver-android/app, lokálna build konfigurácia.
- **Závislosti:** Stabilné A03–A06; M2 contract gate pred pilotom.
- **Acceptance criteria:** Reštart obnoví session iba úspešným server refresh/me; tokeny nie sú v logoch/backup/BuildConfig; refresh je serializovaný a pri neistej rotácii vedie bezpečne k loginu; žiadne cookie transporty.
- **Testy:** HTTP adapter contract, refresh rotation/error race, app restart/logout, screenshot/log secret kontrola, build/lint; Keystore device/instrumentation test.
- **Realizácia:** existujúci `dev`, bez novej vetvy/worktree/PR a bez spúšťania GitHub Actions.

### I21 — Android driver profil, presence a ponuky

**Stav 27. 10. 2026:** Implementované nad I20 a AD01–AD03: serverový DRIVER profil/assignment/vozidlo,
presence, vedomý foreground GPS súhlas, platformový LocationManager, ponuky, potvrdenia a durable
command recovery. [Operations/GPS](android-driver-operations.md), [ponuky/recovery](android-driver-offers.md),
[pravdivé gates a device limity](android-driver-evidence/README.md). Background delivery a I22 lifecycle zostávajú samostatné.

- **Priorita / fáza:** P0 / M3.
- **Cieľ a scope:** Malé profile/presence/offers ViewModels a Compose screens, assigned vehicle, foreground poll s lifecycle cancel/resume, accept/decline. Použiť tie isté Java DTO významy ako web.
- **Dotknuté časti:** mobile/driver-android/app: core/location, feature/driver, feature/offers a existujúca I20 HTTP hranica.
- **Závislosti:** I20, I12, I14, AD01–AD03; kontrakty overené I19.
- **Acceptance criteria:** Driver identita/online pochádza zo servera; accept/decline nevyrába nový stav lokálne; návrat do app načíta active aj offers. App jasne prizná, že background ponuky zatiaľ negarantuje.
- **Testy:** ViewModel fake transport tests, Compose UI pending/empty/conflict, MockWebServer alebo ekvivalentný HTTP server, foreground/background reconnect; dva vodiči integration.
- **Realizácia:** existujúci `dev`, bez novej vetvy/worktree/PR a bez GitHub Actions.

### I22 — Android driver aktívna jazda a recovery

**Stav 27. 10. 2026:** Implementované nad I21 a existujúcim backend lifecycle: presné stops,
korelovaný in-memory customer contact, potvrdené ARRIVE/START/COMPLETE, jeden command mutex
a spätne kompatibilný encrypted v1 pending. Skutočný post-commit response loss, active 404,
nová B a process death sú pokryté Android/Spring gate. [Implementácia](android-driver-active-ride.md),
[finálne výsledky a reprodukcia](android-driver-active-ride-evidence/README.md). Fyzický GPS,
hardware-backed Keystore a background delivery zostávajú samostatné produkčné gates.

- **Priorita / fáza:** P0 / M3.
- **Cieľ a scope:** Route body + oprávnené pickup info, arrive/start/complete, návrat po process death, completion response. Prezentačné legacy komponenty len po oddelení singletonov/DB.
- **Dotknuté časti:** mobile/driver-android/app: feature/ride a existujúce feature/driver, feature/offers.
- **Závislosti:** I21, I15, existujúce A26–A29.
- **Acceptance criteria:** Po reštarte app vychádza z GET active, nie saved status; zákaz neplatných/cudzích mutácií; retry complete pre rovnaký booking; offline stav nespúšťa queue business príkazov.
- **Testy:** ViewModel/Compose tests, procesná obnova, response-loss, revoked session/suspend, capacity reuse cez reálny backend HTTP; accessibility font scale.
- **Realizácia:** existujúci `dev`, bez novej vetvy/worktree/PR a bez spúšťania GitHub Actions.

## Nové rozhodnutie po I22 — oddelené mobilné produkty (27. 10. 2026)

**Aktuálna priorita (28. 10. 2026): dokončiť dve samostatné Android aplikácie — Driver a Customer.** iOS a KMP sú výslovne **ON HOLD** až do Android A-READY; nejde o závislosť I23–I25. Existujúci `mobile/driver-android/` ostáva Driver Android implementáciou I20–I22/MD01/MD02/MN01; nemeníme applicationId. Samostatný Customer Android vzniká v I23; [foundation a aktuálne výsledky](android-customer-foundation.md). Spoločný backend a React web ostávajú.

**Technologický smer teraz:** Kotlin + Jetpack Compose pre obe nezávislé Android aplikácie. Bez KMP modulu, iOS targetov, Compose Multiplatform či AGP úprav kvôli iOS. Zdieľajú backend API kontrakt, nie credentials/session; prípadný spoločný kód rozhodneme až po dokončení Androidu.

**Nové poradie:** dokončené MD01/MD02/MN01 a D1-TECH + D2A → **I23** samostatný Customer Android/auth/profil → **I24** mapa/trasa/quote → **I25** booking/status/cancel/history → **I26** autorizovaný customer tracking/notification scope podľa produktu → **A-READY** obe Android APK, fyzické/live/provider/release gates. **D2B pokračuje nezávisle** po dodaní schváleného hostingu a provider konfigurácie. **KMP01/IOS01/IOS02 ON HOLD** až po A-READY.

**D1 technický scenár už existuje** v izolovanom I22 E2E; ešte nepreukazuje fyzické GPS, background delivery, Google produkčný routing, komerčné cash/doklady ani podpísanú distribúciu. MD01/MD02/MN01 preto netreba zamieňať s hotovou produkčnou infraštruktúrou. Pilot ostáva default-off a podlieha explicitnému rollout rozhodnutiu. Podrobné deliverables, závislosti, cieľová štruktúra a limity: [mobilná produktová architektúra](mobile-product-architecture.md).

### A-READY — obe Android aplikácie pred iOS

**Rozhodnutie 28. 10. 2026:** Po I23–I25 overiť celý Customer Android → AD03 → Driver Android → customer history tok na fyzických zariadeniach so schváleným staging Google/Firebase/SMTP/TLS, bezpečným signing, privacy/Play, dostupnosťou, battery/OEM a UX. D2B je externý blokujúci gate pre live; nesmie sa považovať za PASS podľa D2A offline testov. **KMP01/IOS01/IOS02 sú ON HOLD** a nie sú závislosťou Android práce.

### I23 — Android customer registrácia, verifikácia a profil

- **Priorita / fáza:** P0 / Android Customer.
- **Cieľ a scope:** **Nová samostatná Customer Android aplikácia s vlastným applicationId**, register/verify/login/refresh/logout/me a GET/POST/PATCH profil. Kotlin/Jetpack Compose bez KMP. Zachovať backend Identity kontrakt a server-derived CUSTOMER rolu, bez driver UI, GPS/FCM Driver flow či prenášania legacy MainApp/DatabaseHelper.
- **Dotknuté časti:** samostatná `mobile/customer-android/` APK/Gradle build a schválený `git mv` Driver do `mobile/driver-android/`, bez zmeny Driver identity/business kódu a bez `mobile/shared/` KMP.
- **Závislosti:** existujúce Identity/Customer REST kontrakty a bezpečnostný audit I20; **KMP/iOS nie sú závislosť**.
- **Acceptance criteria:** Overený token spracuje server; 404 profilu je onboarding, 401 session recovery; Customer app je CUSTOMER-only navigačný produkt a DRIVER operácie neodhaľuje; /me zostáva serverová autorita; citlivé tokeny sa neobnovujú zo saved UI state.
- **Testy:** Compose formuláre a HTTP ownership, wrong/expired token, null PATCH omission, zmena účtu a restart.
- **Realizácia:** I23 na existujúcom `dev`, po samostatnom Driver migration gate; [auth](android-customer-authentication.md), [profil](android-customer-profile.md), [nová evidencia a limity](android-customer-evidence/README.md). Live/pilot gates ostávajú oddelené.

### I24 — Android customer výber trasy a quote

- **Priorita / fáza:** P0 / Android Customer.
- **Cieľ a scope:** Mapový/address editor, pickup/VIA/dropoff, service/category a server quote confirmation. Bez booking mutácií, bez klientského výpočtu ceny; provider config/usage/permission politika samostatne.
- **Dotknuté časti:** samostatná `mobile/customer-android/`, Kotlin/Compose/Android-specific mapový provider; nie Driver APK ani KMP.
- **Závislosti:** I23, I11, stabilný web M1 kontrakt.
- **Acceptance criteria:** Rovnaké field/stop limity ako web; server quote je jediná cena; stale address/quote sa nepoužije, geolocation deny má manuálnu alternatívu.
- **Testy:** DTO/quote tests, geocoding empty/429/timeout, Compose stops/confirmation a out-of-order requests.
- **Realizácia:** implementované na existujúcom `dev`, samostatná Customer Android aplikácia. Auth-first trojkrokový flow; Maps20.1.0/Compose9.0.1/Places(New)6.0.2 sú skutočné závislosti s default-off konfiguráciou. [Route builder](android-customer-route-builder.md), [quotes](android-customer-quotes.md), [aktuálne testy a live limity](android-customer-route-evidence/README.md). Bez booking, Driver zmien, KMP/iOS a bez live provider PASS odvodeného z fake testov.

### I25 — Android customer booking, stav a zrušenie

- **Priorita / fáza:** P0 / Android Customer.
- **Cieľ a scope:** CASH create s pôvodným idempotency key, recovery list/detail, polling, SEARCHING cancel, assignment/history/terminal stavy; bez customer ARRIVE/START/COMPLETE. Overené cross-app E2E so skutočným Driver Android a AD03 workerom.
- **Dotknuté časti:** samostatná `mobile/customer-android/`, bez KMP ani zásahu do Driver APK.
- **Závislosti:** I24, I08, I15.
- **Acceptance criteria:** Po strate odpovede/reštarte sa nezdvojí booking; nový device vidí aktívne bookings; po ASSIGNED sa nepovoľuje cancel podľa legacy; terminal result je serverový.
- **Testy:** HTTP cookie-independent bearer ownership tests, process-death retry, Compose loading/empty/409/503; Customer Android ↔ Driver Android scenár s read-only PostgreSQL auditom a oboma víťazmi CANCEL/ACCEPT súbehu.
- **Realizácia:** implementované na `dev` v samostatných A/B/C checkpointoch. [Booking](android-customer-booking.md), [recovery](android-customer-booking-recovery.md), [status/history](android-customer-ride-status.md), [cross-app](android-cross-app-e2e.md), [evidencia](../design/cust03-evidence/README.md). Vizuálny approval PENDING; A-READY/live/physical sú samostatné gates.

### I26 — Autorizovaný GPS/tracking návrh pred implementáciou

- **Priorita / fáza:** P1 / Android scope ADR.
- **Cieľ a scope:** Rozhodnúť o **Customer-visible live tracking** a customer notification UX; prípadná implementácia vyžaduje autorizovaný read, privacy/retention/accuracy kontrakt. AD01 interné GPS nie je zákaznícke tracking API. Bez verejného tracking snapshotu podľa booking ID.
- **Dotknuté časti:** docs/product a budúce kontrakty backend/mobile/web.
- **Závislosti:** Schválená potreba/rozsah pilotu, I15.
- **Acceptance criteria:** Explicitná threat/owner matica, žiadne sledovanie podľa číselného ID; jasný stale GPS UX; rozhodnutie foreground/background. Push riešiť až so schváleným device registration/recovery kontraktom.
- **Testy:** Review scenáre cudzieho účtu/vodiča, ukončenej jazdy, odvolaného oprávnenia, replay/stale/false polohy; testovací plán pred kódom.
- **Realizácia:** plánované po schválení pilotných tracking/privacy požiadaviek; implementácia nie je automaticky schválená.

## Prvé odporúčané Issues

- I01 — Web základ: React/TypeScript/Vite a HTTP hranica (`codex/web-foundation`).
- I02 — Web cookie session: login, refresh a logout (`codex/web-cookie-session`).
- I03 — Registrácia a šesťmiestny e-mailový kód (implementované na `dev`, pozri [výsledky](web-registration.md)).
- I04 — Customer profil cez /me (`codex/web-customer-profile`).
- I05 — Editor pickup, stops a dropoff z mapových bodov (implementované na `dev`, pozri [výsledky](web-route-editor.md)).
- I05.1 — Google Maps + Places na `dev` ([integrácia](google-maps-integration.md)).
- I06 — Google Routes + Pricing a web quotes na `dev` ([integrácia](google-routes-pricing.md)).
- I07 — Booking create, detail, polling a zrušenie SEARCHING na `dev` ([implementácia](web-booking-lifecycle.md)).
- I08 — Owner-scoped paginovaný booking zoznam pre recovery na `dev` ([API](customer-booking-list-api.md)).
- I09 — Moje jazdy a serverová obnova na inom zariadení na `dev` ([implementácia](web-my-rides.md)).
- I10 — Pripraviť reálny routing, coverage a identity delivery pre pilot (`codex/pilot-api-configuration`).

I08 možno riešiť súbežne s webovými rezmi, I10 je prevádzková brána s potrebnými schválenými vstupmi. I12–I14 sú prvé ďalšie backend práce pre jazdu; nie sú dôvodom blokovať I01–I07. Detaily všetkých acceptance criteria a testov sú vyššie. Tento backlog nie je autorizácia na spúšťanie produkčných providerov, odosielanie správ alebo zavádzanie platieb.

Plný Fleet/admin portál, tariff browsing/editor, documents onboarding, history filtre, ride push, plánovanie, promo, paušály, ratings/tips, chat a payment provider integrácia sú odložené. Pre prvý pilot sa onboarding/approval/vehicle assignment/Fleet väzby/tarifa pripravia existujúcimi autorizovanými HTTP operáciami podľa API katalógu. Všeobecný „Implementovať frontend“ Issue sa nenavrhuje.

## Záverečné odpovede požadované etapou 4A

| # | Otázka | Výsledok |
|---|---|---|
| 1 | Koľko funkcií legacy reálne obsahuje? | 49 auditovaných oblastí, **46 dosiahnuteľných zdrojových implementačných ciest**. 32 PARTIALLY_IMPLEMENTED, 15 BROKEN_OR_UNSAFE, 1 DEMO_ONLY, 1 UNKNOWN; 0 IMPLEMENTED_AND_VERIFIED runtime. Z 15 unsafe oblastí je jedna nedosiahnuteľná cenová vetva. Nie je podložené tvrdiť, že máme 46 hotových bezpečných funkcií |
| 2 | Čo preniesť do MVP? | Zmysel auth/profilu, route/stops/review, kategórie, quote confirmation, CASH booking/status/SEARCHING cancel; driver ponuky a ručný lifecycle; prevádzkový dispatch. Všetko cez nový backend |
| 3 | Čo možno bezpečne znovu použiť? | Po overení pôvodu brand logá/ikony, typografickú hierarchiu/farebné tokeny; UX poradie a malé prezentačné Compose prvky po odpojení singletonov/DB |
| 4 | Čo neprenášať? | JDBC/DB credentials/DDL/SQL business logiku, DEV login, klientský OTP/SMTP, verejný tracking podľa ID, shared provider auth, payment code, lokálnu cenu, duplicitné lifecycle writery a offline mutation queue |
| 5 | Ktoré nové API už stačia? | Auth register/verify + cookie/CSRF aj bearer sessions/refresh/reset; customer profil, quote/book/detail/cancel; driver profil/vehicles/offers/accept/decline/active/arrive/start/complete; ADMIN onboarding/approval/assignment/recovery, Fleet a tarifné commands. Presné endpointy v API analýze |
| 6 | Čo blokuje reálnu jazdu? | Chýbajúci driver self-service online a bezpečný offer-create s operátorským discovery; pre samostatný pilot aj customer recovery/pickup read modely. Potrebné prevádzkové routing/coverage/tarifa/email/expiry a cash/dokladové rozhodnutia. Automatický matcher ani karty nie sú nutné pre ručný CASH pilot |
| 7 | Frontend architektúra? | React/TS/Vite + fetch/cookie/CSRF + jedna server-state cache a feature folders; Android Compose + ViewModel/StateFlow + bearer/Keystore. Jedno Java REST API a jediný vlastník business rozhodnutí na serveri |
| 8 | Prvých 5–10 Issues? | I01–I10 vyššie, každý s cieľom, scope, dependencies, acceptance criteria, testami a branchom; nič nevytvorené na GitHube |
| 9 | Konkrétna ďalšia implementačná úloha? | **I01: vytvoriť minimálny React + TypeScript + Vite shell v web/ s jedným fetch adaptérom, normalizáciou existujúcej ApiError a /api proxy.** Overiť typecheck/build a loading/unauthenticated/error shell bez fake dát. Cookie auth samotný ostáva reviewovateľný I02 |

## Kontrola odovzdania a stop bod

V etape 4A vznikli iba tri súbory v docs/product. Záverečná kontrola potvrdila 128 platných lokálnych odkazov/riadkov, 49 unikátnych F-ID a 26 unikátnych I-ID, konzistentné Markdown tabuľky a uzavreté code fences. SHA-256 porovnanie našlo 0 zmien v 235 pôvodných tracked súboroch nového projektu vrátane V1–V20 a 0 zmien v 338 legacy súboroch porovnávaného rozsahu. Git working tree ukazuje iba nové docs/product/. Java/React/Android implementácia sa nezmenila; funkčné testy sa preto znovu nespúšťali. Zdrojové a dokumentačné kontroly nenahrádzajú budúce browser/device E2E.

Po vytvorení a overení týchto dokumentov práca končí. Ďalšia implementácia, Issue, commit, PR ani push sa automaticky nespúšťa.

[N26]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/main/java/eu/taxido/backend/pricing/infrastructure/OsrmRoutingProvider.java:54>
[N33]: <C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0/backend/src/test/java/eu/taxido/backend/BackendDemoIntegrationTest.java:154>


## Automatický dispatch — samostatné etapy AD01–AD03

### D2 — staging pripravenosť a živé provider brány

28. 10. 2026: nad úspešným D1-TECH sa pripravuje samostatný staging deployment, offline preflight,
secret/IAM matica a kontrolovaný rollout existujúcich AD03/MD01/MD02/MN01. [Architektúra/runbook](d2-staging-architecture.md),
[konfigurácia](d2-provider-configuration.md), [live checklist](d2-live-validation.md),
[náklady](d2-cost-controls.md), [aktuálne dôkazy](d2-evidence/README.md).
D2A nevyžaduje platené volania; D2B ostáva BLOCKED bez schválených Google/Firebase, TLS/SMTP,
fyzického/OEM testu a explicitného opt-in. Customer web a I22 sa znovu neimplementujú.
Issue #14 zostáva otvorené pre neskorší TCO; D2 nemigruje navigačného providera.

### D1 — spoločný produktový integračný gate

Aktualizácia 28. 10. 2026: [D1 runbook](d1-integrated-demo.md) spája existujúci CUSTOMER React browser
a DRIVER Android API37 proti jednému Spring/PostgreSQL. CUSTOMER booking a história idú cez skutočné UI;
ponuku vytvára skutočný AD03 scheduler, nie historický manuálny I19 offer. MD01 lokálny contract,
MD02 platformové GPS a MN01 test adapter majú priznané hranice. [Aktuálne výsledky](d1-readiness-assessment.md)
sa nesmú zamieňať za [D1-LIVE alebo komerčný pilot](d1-pilot-gates.md). Táto etapa nepridáva Customer APK,
KMP, platby ani nový backendový modul.

### MN01 — Google navigácia v existujúcej Driver APK

Aktualizácia 28. 10. 2026: Google Navigation SDK 8.0.0, provider boundary, explicitný PICKUP a VIA/DROPOFF,
server-only I22 lifecycle a foreground-only owner s cleanup/epoch/lease/dedup. Chýbajúca konfigurácia
zobrazuje NOT_CONFIGURED bez blokovania jazdy. [Implementácia](android-driver-navigation.md),
[konfigurácia a billing](google-navigation-integration.md), [provider hranica](navigation-provider-boundary.md),
[skutočné výsledky](android-navigation-evidence/README.md). Fake Android/Spring dôkaz sa nezamieňa za
Google live route. Live Google, fyzické/OEM, locked-screen guidance a Play distribúcia zostávajú samostatné
pilotné gates; [Issue #14](https://github.com/jelgorn/TAXIDO/issues/14) ostáva otvorené pre produkčný TCO/quality gate.

### MD02 — vedomá služba vodiča a dostupnosť pri zamknutí

Implementovaná Android location FGS so samostatným notification channelom, explicitným START/STOP,
jedným application/session GPS ownerom a bounded serverovou revalidáciou. ONLINE, bežiaca služba
a serverový location receipt sú oddelené. Aktívna jazda ukončí dispatch zber; COMPLETE/process death
GPS neobnovia. Bez nového produkčného endpointu, migrácie alebo background-location permission.
[Architektúra](android-driver-shift-service.md), [Android/Play audit](android-background-location.md),
[operácie a battery plán](android-driver-availability-operations.md),
[skutočné výsledky a otvorené gates](android-background-location-evidence/README.md).
MN01 navigácia, fyzický/OEM pilot, live Firebase a Play distribúcia zostávajú samostatné schvaľovacie hranice.

### MD01 — bezpečná Driver push registrácia a delivery

MD01 dopĺňa existujúcu Driver APK a backend Notifications modul: server-derived mobile DRIVER device
ownership, proof-bound account switch, chránený Firebase FID, aditívna V26 a event v tej istej transakcii
ako nový SYSTEM OFFERED. Default-off multi-instance worker revaliduje ponuku a doručuje generic signál;
Android permissions, dedup a tap vyžadujú nový `/me` + own bearer GET. I21/I22 command lock zostáva autoritou.
Konkrétne výsledky a reprodukcia sú v [MD01 evidencii](mobile-push-evidence/README.md), kontrakty v
[delivery](mobile-push-delivery.md), [registrácii](mobile-device-registration.md) a [prevádzke](mobile-push-operations.md).
Live Firebase, fyzický delivery/OEM pilot, background GPS/foreground service (MD02) a navigácia (MN01) sú samostatné gates.

Produktové rozhodnutie: produkčné jazdy majú byť prideľované automaticky podľa čerstvej GPS polohy a reálneho cestného ETA. I16 je výhradne diagnostický/núdzový fallback. Existujúce I20–I22 sa neprečíslujú.

### AD01 — Driver Location Foundation

**Stav:** Dokončené a overené 26. 10. 2026: 40 focused backend, 1 756 celý verify, 553 unit/RTL, 314 mock browser, 2 reálne AD01 E2E a 3 reálne I19 regression scenáre; finálne gates bez FAIL/ERROR/SKIP. Fyzický GPS smoke zostáva samostatný pilotný gate.

- DRIVER-only vlastný GPS upload, strict typy/accuracy/time/freshness, current-record V24, rate/order/concurrency a retencia; interná matchable projekcia nad existujúcou eligibility/Fleet/kapacitou.
- Existujúci web `/vodic`: výslovný súhlas a foreground watch, hidden/offline/account cleanup, bez GPS storage/history. Fyzický GPS smoke je samostatný pilotný gate.
- [Implementácia a hranice](driver-location-foundation.md), [gate a reprodukcia](driver-location-evidence/README.md). Realizácia na existujúcom `dev`, bez branch/worktree/PR. Stav plného gate je v evidencii.

### AD02 — Pickup ETA a hardened SYSTEM offer-create

**Stav:** Dokončené a overené 27. 10. 2026: celý Maven verify 1862/1862, focused 130/130, samostatný AD02 fixture 11/11 scenárov, web 553 unit/314 mock browser, reálny AD01 2/2 a I19 3/3; finálne gates bez FAIL/ERROR/SKIP. Automatické vyhodnotenie ostáva default DISABLED a bez background workerov.

- Globálny geografický prefilter top K až nad celou oprávnenou GPS relation, skutočný cestný ETA, provider deadline/budget a deterministické tie-break pravidlá.
- Nový bezpečný SYSTEM command s revalidáciou GPS/eligibility/kapacity pod existujúcim lock ordering, SYSTEM auditom a permanent pair idempotenciou; OFFERED bez rezervácie a bez autoacceptu.
- Implementované cez interné `AutomaticDispatchEvaluation.evaluate` a `createAutomaticOffer`, Google Route Matrix TRAFFIC_AWARE, default DISABLED. Bez HTTP triggera/schedulera; I16 zostáva fallback. [ETA](automatic-dispatch-eta.md), [SYSTEM command](automatic-dispatch-system-offer.md), [finálny stav gate a reprodukcia](automatic-dispatch-ad02-evidence/README.md).
- Historický trusted `DispatchService.offer` nie je hardened automatic command. AD02 samo neznamená produkčne hotové automatické prideľovanie; sekvenčná distribúcia a workers zostávajú AD03.

### AD03 — Sekvenčná distribúcia a prevádzkový pilot

- Pokračovanie po decline/expiry/strate eligibility, bounded roundy do search deadline, concurrency workerov, fairness a privacy-safe monitoring/outage postup.
- Explicitný DRIVER accept/decline ostáva autoritou. Background notifikácie/GPS, schválené provider kvóty a fyzický mobile GPS smoke sa nepredstierajú foreground browser testom.
- Stav: implementované default-off nad AD01/AD02; PostgreSQL claim/lease/fencing, atomický offer/workflow commit, sekvenčné pokračovanie, trvalé ETA budgety a auditovaný ADMIN takeover. I16 má minimálne ovládanie prevzatia; foreground GPS má jedného ownera medzi dashboardom a ponukami. [Overenie AD03](automatic-dispatch-ad03-evidence/README.md), [rollout/rollback](automatic-dispatch-operations.md). Verejný matching a mobile-background doručovanie tým nie sú schválené.

DRV-01 final checkpoint: I22 remains OPEN / INCONCLUSIVE, with no confirmed production bug or implemented fix. Original 6/1 failure and later 35/35 diagnostic PASS (10/10 gestures) are retained. See [I22 release gate](../design/drv01-evidence/i22-touch-checkpoint.md). DRV-02 may start after Git delivery but is not implemented here.
