# TAXIDO — Developer Handoff & Implementation Blueprint

**Dokument:** `docs/design/05-developer-handoff.md` (navrhované umiestnenie v repozitári)  
**Verzia:** 1.0 · **Dátum:** 2026-10-29  
**Určené:** Codex, frontend/Android vývoj, code review, QA  
**Repozitár:** [`jelgorn/TAXIDO`](https://github.com/jelgorn/TAXIDO) · pracovná vetva `dev`  
**Status:** Schválený produktový/UI smer; **implementačný návrh, nie automaticky schválené nové API alebo dokončený production design system.**

> **POZOR — prvoradé pravidlo pre Codex:** Toto je integračné zadanie pre existujúci repozitár, nie greenfield projekt. Najprv si prečítaj zdrojový kód, dokumenty, testy, typy a runtime hranice na aktuálnom `origin/dev`. Nesmieš vyvodzovať API z HTML prototypu. Pri rozpore má vykonateľný serverový controller + DTO + integračný test prednosť pred týmto dokumentom; rozpor zapíš, nezahladzuj ho vymysleným endpointom.

## 0. Záväzné rozhodnutia a hranice

### Schválený produktový UX smer

- **Customer Android**: mapa ako hlavný kontext, kontextový bottom sheet, oddelené kroky: trasa → kategória/cena → rekapitulácia → odoslanie → prijatie/čakanie → vodič → priebeh → výsledok. Stav rezervácie nie je potvrdený vodič.
- **Driver Android**: mapa + stavovo riadený panel; offline/online, ponuka, cesta k zákazníkovi, ARRIVED, IN_PROGRESS, dokončenie. Minimum úkonov počas vedenia vozidla; natívna navigácia/safety režim má prednosť pred dekoráciou.
- **Web**: verejný marketing + postupný booking „Variant A“; desktop formulár vľavo/mapa vpravo, mobil formulár prioritne. Verejná homepage primárne podporuje objednávanie. Samostatná prominentná `/pre-vodicov` sekcia pre nábor priamych partnerov a flotíl.
- **Typografia:** Lato. **Farebný smer:** C2 „Jemná slivková“ s primárnou `#664B68`. **Rytmus:** vzdušný default, kompaktný len v prevádzkových stavoch. „Pokojná presnosť“, priateľský tón, kvalitné neutrálne plochy.
- **Brand assets:** súčasné TAXIDO logo/logotyp a finálne app ikony **nie sú schválené**. Používaj neutrálne textové označenie, nepridávaj X/pin/šípku ako vymyslené logo.

### Rozdiel interné demo D1 verzus verejná R1

- **D1:** dôveryhodný lokálny end-to-end tok v hraniciach existujúcich API, často **CASH**, syntetické fixtures a kontrolované funkcie; nezamieňaj za živý platený produkt.
- **R1 cieľ:** okamžité aj plánované jazdy, karta od začiatku verejnej verzie, viac kategórií, cenová transparentnosť. **To nie je dnešný kompletný backend kontrakt.**
- **Nesmieš potichu implementovať „scheduledAt“, `CARD`, customer ETA, live driver polohu či transfer status tým, že pridáš lokálny enum/fixture, ktorý sa tvári ako serverová pravda.** Najprv samostatná backendová etapa a zmluva.
- Web UX dovoľuje trasu/cenu pred loginom ako produktový cieľ. **Dnešný `/api/v1/quotes` je identity/owner-scoped.** Guest preview potrebuje nový explicitne autorizovaný backend návrh; do dovtedy iba náhľad rozhrania alebo prihlásenie pred reálnym quote. Nesnaž sa anonimizovať zabezpečený endpoint na FE.

## 1. Zdroj pravdy a prvý krok Codexu: audit, nie refaktor

### Povinný audit aktuálneho checkoutu

1. `git status --short`, `git branch --show-current`, `git fetch --prune`, `git rev-parse HEAD`, `git rev-parse origin/dev`. Neodstraňuj lokálne zmeny ani nerebase-uj bez súhlasu.
2. Prečítaj `web/README.md`, `web/src/app/router.tsx`, `web/src/shared/styles/tokens.css`, `web/src/shared/api/http.ts`, `web/src/features/auth/session.ts`, booking/driver feature kód; `docs/product/frontend-api-gap-analysis.md` je navigátor, ale môže obsahovať historické pasáže.
3. Android: `docs/product/android-customer-foundation.md`, `android-customer-route-builder.md`, `android-customer-quotes.md`, `android-driver-operations.md`, `android-driver-offers.md`, `android-driver-active-ride.md`, `android-driver-navigation.md`, `android-background-location.md`. Reálne kódové balíky a Gradle adresáre majú prednosť pred príkladovou štruktúrou nižšie.
4. Backend: controllery a Java recordy pre `identity`, `pricing`, `bookings`, `dispatch`, `drivers`, `fleet`. Porovnaj s integračnými testami. Spíš pre každý UI krok **EXISTS / GAP / DEMO_ONLY**, API metódu, odpoveď, role, chyby a zdroj.
5. Zaznamenaj skutočné build/test príkazy a stav pred zmenami. **Žiadne prepísanie existujúcej web auth/booking/driver logiky ani Android Keystore/command recovery.**

### Overené cesty v aktuálnom repozitári (na `dev`)

```
web/
  src/app/router.tsx
  src/layouts/{PublicLayout,CustomerLayout,DriverLayout,AdminLayout}.tsx
  src/pages/{HomePage,RideShellPage,ForDriversPage,...}.tsx
  src/features/{auth,route,booking,driver,dispatch,profile,...}/
  src/shared/api/http.ts
  src/shared/styles/{tokens,global,layouts}.css
  src/shared/ui/
mobile/
  customer-android/         # samostatná CUSTOMER APK, eu.taxido.customer
  driver-android/           # samostatná DRIVER APK, eu.taxido.mobile
backend/
docs/product/
```

**Pozor na existujúci branding:** v `web/src/shared/styles/tokens.css` je dnes staršia petrol/coral/ivory paleta a self-hosted Inter; Android projekty tiež majú staré zdroje. Prechod na C2/Lato je **kontrolovaná migrácia** s porovnaním snímok, nie globálny search/replace s ignorovaním kontrastov a regresií. Netvrdiť, že už je v produkcii.

### Referenčné podklady lokálneho návrhu

- 03M Customer Interaction; 03N Driver Interaction; 03O Web Experience.
- 04A Typography & Layout; 04B.2 C2 farebné tokeny; 04C.1/04C.2 komponenty; 04C.3 interakčné stavy.
- Súbory HTML/PNG sú **vizuálne referencie, nie autoritatívny runtime kód ani DTO špecifikácia**.
- `design-tokens.reference.json` v tomto balíku je presný snapshot schváleného C2 vizuálneho kandidáta; runtime implementácia musí prejsť konkrétnymi kontrastnými/device testami.

## 2. Spoločná architektúra Design Systemu

**Zdieľame pravidlá a dátovo-nezávislé tokeny, nie binárny UI kód.** React a Compose majú oddelené komponentové implementácie. Nerieš KMP, Compose Multiplatform ani cross-platform UI knižnicu v tejto etape.

```
             TAXIDO product & design contracts
                    │
       semantic tokens + component specs
              ┌─────┴─────┐
       React / CSS     Android Compose Material3
       web/            customer-android & driver-android
              └─────┬─────┘
                    │
                 REST API
             Spring Boot backend
```

### Vlastníctvo

- **Primitives:** Button, TextField, Check/Radio, IconButton, Surface/Card, InlineFeedback, Skeleton, Modal, Sheet, StatusChip, ListRow.
- **Feature komponenty:** RouteSummary, AddressPointField, VehicleCategoryOption, PriceQuoteSummary, RideConfirmation, BookingStatusPanel, AssignedDriverCard, DriverOfferCard, DriverPresenceControl, ActiveRideActionPanel, FleetFeeDisclosure.
- **State owner:** stránka/feature ViewModel; nikdy prezentational component. Cena, status, profile, driver assignment, termín a payment status pochádzajú z príslušného serverového modelu.
- **API adapter/repository:** sérializácia, strict parsing, auth, CSRF, idempotency, versioning/epoch, cancellation. Nesmie žiť vo vizuálnom komponente.
- **Mapping:** domain DTO → typovaný feature model → view props. Komponenty nevykonávajú `fetch`, neposielajú tokeny a nevymýšľajú výsledky.

### Komponentové kontrakty (minimálne props/states)

| Komponent | Props / input | Stavy a invariants | Použitie |
|---|---|---|---|
| `TaxidoButton` | variant, label, enabled, busy, onActivate | idle/focus/pressed/loading/disabled; busy blokuje dvojklik; pevné rozmery | všetky |
| `TaxidoTextField` | value, label, help, error, onChange | validácia viazaná na pole; chyby neprerušia vstup | web/auth/adresa |
| `TaxidoSurface` | elevation, padding, density | light/dark a vlastné safe insets | panely |
| `TaxidoBottomSheet` | value(collapsed/medium/expanded), onChange, content | gesto iba pri rukoväti, CTA oddelené od drag, IME a Back bezpečné | Android Customer/Driver |
| `VehicleCategoryOption` | category, price?, currency?, availability?, eta?, selected | žiadna falošná cena ani ETA, enum mapovanie, radio semantics | Customer/web |
| `PriceQuoteSummary` | serverQuote, expiry, revision, validation | fresh/revalidating/changed/expired/unavailable; zmena draftu ruší quote | Customer/web |
| `RideConfirmation` | quote, profile, payment options, consent | confirm iba po fresh quote; žiadne optimistic booking | Customer/web |
| `BookingStatusPanel` | bookingView + supplemental verified data | SEARCHING ≠ ASSIGNED; neznáme = bezpečný fallback | Customer/web |
| `AssignedDriverCard` | verified assignment/contact/vehicle if authorized | nikdy neodhadovať EČV/ETA z BookingView; PII boundaries | Customer |
| `DriverOfferCard` | OfferView, fresh, busy | `actionable` zo servera; expiry countdown neautorizuje | Driver |
| `DriverPresenceControl` | DriverView, readiness state, onToggle | ONLINE ≠ dostupný pre matching; GPS samostatný súhlas | Driver |
| `ActiveRideActionPanel` | DriverBookingView, pending command | iba povolený next command, explicitné potvrdenie, `Back` nezruší jazdu | Driver |
| `ReservationStatusCard` | scheduled booking domain response | prijatá rezervácia ≠ potvrdený vodič; **R1 GAP** | future |
| `PaymentStatusCard` | payment intent / provider-confirmed status | authorized ≠ captured, unknown ≠ failed; **R1 GAP** | future |

## 3. Design tokens — aktuálna navrhovaná kanonická vrstva

### Farebné roly (C2)

| Rola | Light | Dark |
|---|---|---|
| primary | `#664B68` | `#E0C8E3` |
| onPrimary | `#FFFFFF` | `#342539` |
| background/page | `#FAF9F9` | `#19171B` |
| surface | `#FFFFFF` | `#242127` |
| surface-alt | `#F6F4F5` | `#302B33` |
| selection | `#F0EAF1` | `#403443` |
| foreground | `#27242A` | `#F8F4F8` |
| muted | `#625C65` | `#C9BDC9` |
| border | `#D7CED8` | `#6F6071` |

`success`, `warning`, `error` sú **sémantické a nezávislé od značky**, nesmú byť nahradené slivkovou. `focus` viditeľný aj na mapách. `disabled` komunikovať nielen farbou. Použiť hodnoty z priloženého JSON a následne preveriť skutočné páry vrátane disabled/focus/error a mapových overlayov. Žiadne iba CSS opacity ako univerzálny stav.

### Typografia

- Product UI: `Lato` (lokálne/self-hosted licencované fontové assets v repozitári po právno-technickej kontrole; neexportovať cudzie fontové súbory do handoff balíka). Fallback `system-ui, sans-serif`; Android fallback systémový font.
- Pracovné Compose role `stepTitle 24/30sp`, `sectionTitle 20/26sp`, `body 16/24sp`, `support 14/20sp`, `price 28/34sp`, `button 16/20sp`. Na webe mapovať na rem/clamp a zachovať čitateľnosť pri 200 % zoome.
- Lato **nie je schválený wordmark**; do logo komponentu nevyrezávať odvodený nový symbol.
- Podporovať slovenské diakritické znaky, európske meny, čísla, veľké font scaling, lokalizáciu a dynamické zmeny OS.

### Rytmus a povrchy

- Základná stupnica `4, 8, 12, 16, 24, 32, 48, 64` v CSS px na webe / dp v Compose podľa komponentového kontextu; neprepisovať dp na px numericky za predpokladu rovnakého fyzického rozmeru.
- Density `comfortable` default; `compact` len pri menšom priestore alebo Driver prevádzkových stavoch. **Neskracovať dôležité texty, dotykové plochy či prístupnosť.**
- Radius: pracovný základ control 14–16, panel 18–24; pred produkčným freeze skontrolovať na skutočných komponentoch a mapových sheetoch.
- Web cieľ klikateľnej plochy minimálne 44 × 44 CSS px pre primárne akcie; Android minimálne 48 × 48 dp. Respektovať WCAG 2.2 AA a native TalkBack semantics.
- Motion: uprednostniť jednoduché 120–220 ms prechody s `prefers-reduced-motion`/OS remove animations; žiadny success animation bez serverovej autority.

### Názvy tokenov a implementácia

Preferuj úrovne `primitive → semantic → component`, nie priame `#664B68` v každom prvku. Príklady:

```
color.brand.plum.600 → color.action.primary.bg → button.primary.background
color.surface.default → sheet.background
color.text.primary → body.color
space.4 → screen.gutter.compact
```

**Web:** uprav existujúci `web/src/shared/styles/tokens.css`, zachovaj existujúce CSS API tam, kde sa používa; minimálna migračná alias vrstva umožní postupnú výmenu. Komponentové CSS vlastné alebo existujúce triedy; nepridávať bez potreby globálny UI framework.

**Android:** každá APK zatiaľ samostatný `core/ui/theme/{Color,Type,Spacing,Shape}` + čisté Compose primitives. Môžeš zdieľať *špecifikačné JSON*, nie vytvárať nový runtime shared Gradle modul bez ADR. Material3 `ColorScheme` a `Typography`; reagovať na config changes, `fontScale` a systémovú tému.

## 4. React/TypeScript: rozširuj existujúcu architektúru

### Cieľová štruktúra (príklad pod existujúcim `web/src/`)

```
shared/
  styles/{tokens.css,global.css,layouts.css}
  ui/{Button,TextField,Surface,Dialog,StatusChip,InlineFeedback,...}/
  api/{http.ts, ...}
features/
  route/{...existujúci reducer, map adapter, Places...}
  booking/{...existujúci BookingProvider, booking detail, recovery...}
  driver/{...existujúci DriverWorkspace, read/commands...}
  profile/{...}
  recruitment/{ForDriversPage.sections.tsx}  # ak to výrazne pomôže
app/router.tsx                                # zachovaj existujúce cesty
```

**Neprepisuj** `AppRoutes`, `AuthProvider`, `BookingProvider`, `AuthSession`, `BookingRecovery`, `RouteDraft`, Google loader, role guards, driver command lock. Komponenty nad nimi inkrementálne. Nenahrádzaj funkčné API `use...` náhodným React Query/Redux/store. Najprv posúď potrebu nového dependency.

### Existujúca navigácia (overené na `dev`)

- Verejné: `/`, `/jazda`, `/pre-vodicov`, `/ako-to-funguje`, `/prihlasenie`, `/registracia`, `/overenie-emailu`.
- Customer: `/profil`, `/moje-jazdy`, `/jazdy/:bookingId`, `/ucet` (serverové auth/role hranice podľa existujúcej implementácie).
- Driver web: `/vodic`, `/vodic/ponuky`, `/vodic/aktivna-jazda`.
- Interné: `/admin`, `/admin/dispecing` iba s ADMIN guardom.
- Trasa/quote guest design: marketing a route editor môžu byť verejné; skutočný owner-scoped quote nesmie obísť role check. Login návrat iba na allowlisted internal route, zachovať draft bezpečne podľa existujúceho feature pravidla.
- Nav/Browser Back: medzi krokmi pred vytvorením jazdy možno ísť späť bez straty povoleného draftu; **po odoslaní Booking** Back nevolá cancel. `/jazdy/:bookingId` je pravdivý serverový detail.

### Browser auth/security invariants

- Web cookie auth má same-origin fetch; GET `/api/v1/web/auth/csrf` dodá metadata + pomenovanú JS-readable cookie s hodnotou tokenu. Unsafe request používa aktuálny header; login a refresh môžu token zrotovať. Session/refresh cookies sú HttpOnly.
- Používaj existujúci `AuthSession.request`; CSRF nedoplňovať ručne v jednotlivých kartách; nedávať bearer do localStorage. `publicAuthRequest` používaj iba na povolené public register/verify/resend s `credentials: 'omit'`.
- 401/403 a zmena account/generation odpoja starý feature tree/cache. Business mutácie sa **nereplayujú automaticky** po refresh/timeout.
- Existujúci webový `apiRequest` odmieta externé URL a nepredvídané segmenty. Nepísať druhý HTTP klient.
- Zachovaj Google Maps attribution, EHP/billing pravidlá, bezpečné lazy načítanie a fallback na textový editor bez predstierania skutočných máp.

## 5. Kotlin / Jetpack Compose: dve samostatné APK

### Existujúce umiestnenie a hranice

```
mobile/customer-android/  # eu.taxido.customer
  app/src/main/.../app,core/{auth,network,security,ui},feature/{authentication,registration,profile,home,route,...}
mobile/driver-android/    # eu.taxido.mobile
  app/src/main/.../app,core/{auth,model,network,security,ui,location},feature/{login,home,driver,offers,ride,navigation,...}
```

Cesty a package deklarácie vždy zisti z aktuálneho checkoutu; vyššie sú **feature hranice, nie povinné presné adresáre**. Zachovaj `TaxidoApplication`/`CustomerApplication` composition root, existujúci `AuthRepository`, jeden backend transport, `StateFlow` a `collectAsStateWithLifecycle`, constructor injection a jediný command owner. Nezavádzaj Hilt alebo ďalší DI framework bez dôvodu/ADR.

### Customer obrazovky / výhľad

- `Home` → `Route` (PICKUP/VIA/DROPOFF) → `Category` → `QuoteReview` → **Booking R1 / I25 až po skutočnom API napojení** → `BookingDetail/History`.
- `RouteViewModel` vlastní draft revision, potvrdené miesta a quote identity. Pri zmene trasy/kategórie: zneplatni quote. Recomposition nesmie vytvoriť platený Places/Routes/quote call.
- Google Maps Compose/Places adaptér z I24 ponechať. Kreslené cestné spojnice a live autá bez backend read modelu sú zakázané. V I24 existujú len marker body; serverový quote nemá cestnú polyline.
- Auth je na Customer Android dnes **auth-first**. Nerealizovať guest quote bez samostatného rozhodnutia/server kontraktu. Map-first bottom sheet je UI nad existujúcimi `RouteViewModel` a feature stavmi.
- Bottom sheet: collapsed/medium/expanded len podľa kontextu, IME-aware, fixed CTA pri výbere, talkback/gesture alternative; nesmie znížiť safety alebo map attribution.

### Driver obrazovky / výhľad

- Home/Offline/Online → Offers → Offer detail/Confirm → Accepted/Active ride → Arrive → Start → Complete.
- `DriverViewModel`/`DriverRepository` a **jediné `DriverCommands`** pre presence, accept/decline a lifecycle. Nezakladaj druhý command queue, mutex, GPS owner, poller alebo offline mutation queue.
- `OfferView.routePreview` je aproximácia `0.01°` pred prijatím, **nie presný pickup**. Presné stops až z own active booking po accept.
- Stav ONLINE sám nepotvrdzuje matchable driver ani real-time GPS kvalitu.
- Používaj existujúci foreground GPS/FCM/shift/nav kontrakt podľa aktuálneho dokumentu, nevymýšľaj background location povolenia alebo automatický SDK routing fallback.
- V aktívnej jazde minimalizovať dotykové interakcie; nové operácie výslovne potvrdiť pri bezpečnom zastavení; SDK navigácia má vlastný viewport a atribúciu.

### Compose state pattern (princíp, nie hotový klon implementácie)

```kotlin
sealed interface DataState<out T> {
    data object Loading : DataState<Nothing>
    data class Ready<T>(val value: T) : DataState<T>
    data class Stale<T>(val lastKnown: T) : DataState<T>
    data class Error(val kind: UiFailure) : DataState<Nothing>
}

// UI zbiera view-model StateFlow cez collectAsStateWithLifecycle().
// Business state stále pochádza zo servera; uvedený typ je iba návrh
// použiteľný ak nezdvojuje už existujúce implementované UiState sealed typy.
```

Nepridávať `rememberSaveable` pre presné body GPS, customer PII, session secrets alebo pending mutácie. Procesná obnova príkazov musí zachovať existujúci Keystore/AtomicFile formát a pôvodné identity.

## 6. Mapovanie existujúcich REST API na komponenty

> Prefix všetkých backendových ciest: `/api/v1`. Táto tabuľka je overená proti `dev` dokumentácii a vybraným Java controllerom 29.10.2026. **Nie je náhradou za kontrolu aktuálnych DTO pred commitom.**

| UI / feature | API | Request / response, poznámka | Stav |
|---|---|---|---|
| Web session | GET `/web/auth/csrf`; POST `/web/auth/login`; GET `/web/auth/me`; POST `/web/auth/refresh`, `/logout` | HttpOnly cookies + čerstvý CSRF; 204 login | EXISTUJE |
| Mobile auth | POST `/auth/login`, `/refresh`, `/logout`; GET `/auth/me` | Bearer/opaque refresh, nie web cookies | EXISTUJE |
| Register | POST `/auth/register`, `/auth/verify-email`, `/auth/verification/resend` | šesťmiestny `code`, 202/204; starý 43-char token nie aktuálny | EXISTUJE |
| Customer profile | GET/POST/PATCH `/customers/me` | chýbajúci profil 404 ≠ odhlásenie | EXISTUJE |
| Quote | POST `/quotes`, GET `/quotes/{id}` | body súradnice; `TAXI`, kategória; serverový `grossTotal`, expiresAt | EXISTUJE, prihlásenie |
| Booking create | POST `/bookings` | `{quoteId,paymentMethod:'CASH'}` + jediný `Idempotency-Key`; 201 | EXISTUJE CASH |
| Booking list/detail | GET `/bookings?scope=ACTIVE|HISTORY&limit=...&cursor=...`; GET `/bookings/{id}` | own scoped, server status, `no-store` | EXISTUJE |
| Cancel searching | POST `/bookings/{id}/cancel` | prázdne body; len SEARCHING, race 409 | EXISTUJE |
| Driver presence | GET `/drivers/me`, PATCH `/drivers/me/presence` | `{online:boolean}`; nie dispatch availability záruka | EXISTUJE |
| Driver vehicle | GET `/drivers/me/vehicles`, GET `/drivers/me/active-vehicle` | vlastný profil a current assignment | EXISTUJE |
| Driver offers | GET `/drivers/me/offers?page=&size=`, GET `/drivers/me/offers/{id}` | own OfferPage/OfferView, approximate route | EXISTUJE |
| Offer accept/decline | POST `/drivers/me/offers/{id}/accept|decline` | bez body/key, reconcile pri strate odpovede | EXISTUJE |
| Driver active | GET `/drivers/me/active-booking` | 200/404, owner-specific stops | EXISTUJE |
| Driver contact | GET `/drivers/me/active-booking/customer-contact` | len schválený aktívny driver a matching booking | EXISTUJE |
| Driver ride actions | POST `/drivers/me/bookings/{id}/arrive|start|complete` | bez body/key, serverový lifecycle | EXISTUJE |
| Driver GPS | PUT `/drivers/me/location` | foreground owner, presné povinné polia; bez customer access | EXISTUJE |
| Customer assignment display | overiť existujúci `GET /bookings/{id}/assignment` v kontroleroch a testoch | ak nie je dostupný v aktuálnom rev, obmedziť UI na BookingView | OVERIŤ NA HEAD |
| Web guest quote | anonymné `POST /quotes` | dnešný owner-scoped quote nesmie byť použitý anonymne | **GAP** |
| Scheduled booking | `scheduledAt`, confirm/dispatch-before-time | dnešný POST `/bookings` také pole neprijíma | **GAP R1** |
| Card payment | payment intent/authorize/capture/refund/webhook | dnešné BookingRequest akceptuje iba `CASH` | **GAP R1** |
| Customer live driver tracking | serverový autorizovaný driver-coordinate read stream | internal driver GPS nie je customer tracking | **GAP R1** |
| Customer pickup ETA | vlastný verejný spoľahlivý ETA read model | offer approximate route/Google Matrix interné dáta nie sú customer ETA | **GAP / OVERIŤ** |
| Fare transparency / fleets | fleet/admin APIs | role-bound, nie verejné percentá ani garantované výplaty | EXISTUJÚ PARTNER OPS; PUBLIC UX GAP |

### Veľmi dôležité DTO rozdiely oproti schválenému prototypu

- **Kategórie servera sú `ECONOMY`, `BUSINESS`, `FIRST_CLASS`, `XX7`.** Designové `Standard`, `Comfort`, `XL` sú len pracovné štítky. Vytvor explicitný `CategoryPresentation` map enum → label/icon/description; nevyrábaj novú backend enum ani nepovažuj každú kategóriu za aktuálne dostupnú.
- Quote `route.durationSeconds` predstavuje **odhad trvania jazdy**, nie ETA príchodu vodiča. Žiadne „Vodič príde za 3 min“ bez overeného assignment/ETA API.
- Quote neobsahuje road polyline. Mapa s bodmi nie je potvrdená navigačná trasa.
- `BookingView` nemá natívne driverId/auto/ŠPZ/live GPS ani adresné Google labely. Driver kartu zobraz iba z overeného samostatného modelu.
- Serverový `SEARCHING` je objednávka čakajúca na priradenie, nie dôkaz potvrdeného vodiča. `WAITING_PAYMENT` v starej state machine nie je implementovaná online platba.
- `CASH` neznamená PAID, ani dokončená jazda automaticky neznamená zúčtovanú platbu.
- UI môže načítať zoznam viacerých aktívnych bookingov; nesmie predpokladať jedinú jazdu používateľa.

### Transport, error a bezpečnosť

- Error model normalizovať podľa existujúceho adaptera `{status,code,message?}` s **bezpečnými lokálnymi textami**; nezobrazovať surové SQL/HTML/provider error. `401` auth, `403` role/CSRF, `404` own absent, `409` konflikt, `429` rate limit, `503` nedostupná služba.
- `POST /quotes`: pri neznámom výsledku nevytvoriť falošný quote; ak je známe id, GET; inak používateľ vedome vyžiada nový quote.
- `POST /bookings`: jeden zámer = rovnaký UUID idempotency key + rovnaké telo pri explicitnej obnove; po receipt čítať GET aktuálny stav. Browser existujúci `BookingRecovery` uchováva len minimálne account-bound metadata, nie full PII.
- `POST accept/decline/arrive/start/complete`: bez nového univerzálneho key, funguje serverová replay/reconciliation politika podľa konkrétneho identifikátora; v Androide zachovať durable command ledger.
- `PUT location`: nikdy nezdieľať polohu zákazníkovi/ADMIN DTO bez explicitného autorizovaného read kontraktu. GPS neskladovať vo všeobecnej analytike.
- Pri `timeout/NETWORK/503` a neznámom výsledku **neoznačovať úspech ani nezačať slepý retry**.

## 7. Navigačná a stavová špecifikácia

### Customer

```
Auth required (Android today)
  ↓
Home → RouteDraft → Category → QuoteReview
                                ↓ (future I25 booking integration)
                           SubmitPending / Unknown
                                ↓ server-confirmed
                     Booking SEARCHING / scheduled RECEIVED (future)
                                ↓
                         ASSIGNED → ARRIVED → IN_PROGRESS → COMPLETED
                                ↘ CANCELLED / EXPIRED / ABORTED (server)
```

Pred potvrdením je Back edit. Po create je Back iba navigácia, nie cancel. Pri logout/account switch odpojiť citlivý stav; po return foreground server revalidate.

### Driver

```
OFFLINE ↔ ONLINE (server) → OFFERED → ACCEPT_PENDING/UNKNOWN
                                      ↓ server ACCEPTED
                              ASSIGNED → ARRIVED → IN_PROGRESS → COMPLETED
```

Presence a dispatch eligibility sú rôzne. Stop/cancel navigácie nemení booking. Ponuka sa nesmie prijať pri expirovanom `actionable` bez server confirm. Ak cieľový stav nie je known, reconciliation číta iba povolené vlastné API.

### UI/request/domain vrstvy stavov

```
UI: idle | focus | pressed | disabled | loading
Request: notStarted | inFlight | success | definiteFailure | unknown
Domain: server status / enum, bez klientsky syntetizovaných prechodov
```

Pri zobrazení nesmie `request.success` automaticky znamenať `Booking.COMPLETED` či `Payment.CAPTURED`.

## 8. Stratégia implementácie cez malé samostatné PR

**Nezačni jedným obrovským promptom „prerob UI celého projektu“.** Každá úloha nižšie má oddelený scope a overenie. Poradie rešpektuje závislosti.

| ID | Scope | Výstup | Done gate |
|---|---|---|---|
| DS-00 | Read-only audit | delta matrix: terajší web/Android komponent, C2 gaps, API gaps | žiadny write; schválený diff scope |
| DS-01 | Spoločná token špecifikácia | zdrojová `design-tokens.json`, mapovanie CSS/Compose, kontrasty | snapshot + svetlo/tma + font scaling |
| WEB-01 | Web theme migration | Lato + C2 v existujúcich CSS tokenoch, bez zmeny auth/route | `typecheck/lint/test/build/browser`; screenshot porovnanie |
| WEB-02 | Primitives | Button/Input/Card/Feedback v `shared/ui`, postupná migrácia 1 obrazovky | Story/harness, keyboard, 320/390/1440 |
| WEB-03 | Customer booking composition | schválený step flow nad aktuálnym `RouteDraft/BookingRecovery` | quote invalidácia, CSRF, create/reconcile testy |
| WEB-04 | Public & drivers marketing | homepage + `/pre-vodicov`, bez nekrytých claims o provízii | prístupnosť, mobile, truthful copy |
| CUST-01 | Customer theme migration | Lato + C2 Compose Theme nad existujúcou Customer APK | assemble/test/lint/device screenshot |
| CUST-02 | Customer primitives + sheet | kategórie, cena, dialogy, bottom sheet na existujúcej route screen | rotation, IME, TalkBack, big font |
| CUST-03 | Customer I25 booking hookup | iba keď je serverový kontrakt overený | idempotency, error/recovery, real Spring fixture |
| DRV-01 | Driver theme migration | Lato + C2 dark/light na existujúcej Driver APK | foreground/active/offer regresie |
| DRV-02 | Driver state-specific panels | offer, presence, active ride, pending/reconcile bez zmeny commands | process death/pending testy, no fake ETA |
| QA-01 | Cross-product design QA | compare 4 key views, keyboard/TalkBack, screenshot/dark | kontrolný report s known gaps |
| R1-BE-01 | Samostatné backend plánovanie | scheduled reservation, card, guest quote, live tracking/ETA rozhodnutia | schválené DTO + tests, až potom UI |

**Odporúčané PR pravidlo:** jeden malý vertikálny slice, screenshot pred/po, zmenené súbory, bezpečnostná analýza, testy, riziká. `feature/design-tokens`, `feature/web-c2-theme` atď. sú príklady názvov; skutočné GitHub issue ID používať podľa boardu. PR do `dev`, review pred merge; `main` cez dohodnutý release gate.

## 9. QA / Definition of Done

### Web

```
cd web
npm ci
npm run typecheck
npm run lint
npm run test
npm run build
npm run test:browser
```

Použi Node 24 LTS kompatibilný s `web/package.json` (`>=24.15 <25`), pripnutý lockfile, žiadne `--force` ani `--legacy-peer-deps`. Ak špeciálny live/provider smoke nemá credentials/config, označ ho BLOCKED/NOT RUN, nie PASS.

### Android

```
cd mobile/customer-android
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lint

cd ../driver-android
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lint
```

Device/instrumentation gate používa existujúce konkrétne suite/fixtures a izolovaný backend; neinterpretuj `assemble` ako živé E2E. Zachovaj gradle lockfiles, verzované catalogs, Keystore, release restrictions a nezapínaj nové background permissions kvôli dizajnu.

### Povinné scenáre

- Web/Android: 320/360/390/768/1440 px ekvivalenty, 200 % text/zoom, dark/light, locale `sk`, dlhé adresy, nulové/fault stavy, klávesnica, focus, loading, reduced motion.
- Customer: zmena trasy po quote → nové potvrdenie; expirácia quote; neznámy create → rovnaký key/reconcile; active booking po reload; cancel race s ASSIGNED; plánovaná rezervácia explicitne future gap.
- Driver: dvojklik accept; expired offer; out-of-order read; accepted pending po process death; neskoré GPS callback; COMPLETE unknown a nové active B; foreground/background; neprezradené approximate miesto.
- Auth: cookie+CSRF, bearer iba Android, 401 refresh bez unsafe replay, role guards a account switch neukážu staré PII.
- Security/accessibility: WCAG 2.2 AA na webe, TalkBack Android, content descriptions, kontrasty, 48dp targets, no sensitive logs/screenshots, map attributions, `no-store`.
- Upozorni na chýbajúce backend/Google/platobné gates ako explicitné blokery. Nikdy nepriraď „produkčne hotové“ iba na základe HTML dema.

### Výstup každého Codex PR

1. Čo bolo zmenené a prečo (konkrétne UI a API hranice).
2. Zoznam súborov a endpointov; existencia/potreba backend zmien.
3. Výsledky príkazov s PASS/FAIL/NOT RUN a dôvodom.
4. Screenshoty či vizuálne porovnanie — bez zákazníckych PII.
5. Prístupnosť, regresie, bezpečnosť, fallbacky.
6. Žiadne tiché opravy „vedľajších“ modulov; nové zistenia do Issues.

## 10. Prompt pre Codex — začni iba auditom

> Toto vlož ako prvú úlohu do Codexu. Po audite rozdeľ implementáciu do samostatných taskov.

```text
Pracuješ v existujúcom repozitári TAXIDO na vetve dev.
Cieľ: pripraviť bezpečnú integráciu schváleného UI/UX (Lato, C2 #664B68,
map-first Customer/Driver, postupný web booking) BEZ implementácie v tomto kroku.

1. Prečítaj docs/design/05-developer-handoff.md a aktuálne dokumenty docs/product.
2. Skontroluj git stav a aktuálne web/mobile/backend komponenty a DTO.
3. Porovnaj existujúcu implementáciu s týmto dokumentom a vizuálnymi podkladmi.
4. Vytvor tabuľku ALREADY_IMPLEMENTED / NEEDS_UI_CHANGE / BACKEND_GAP / UNKNOWN.
5. Označ konflikty: dnešný web Inter/petrol-coral vs Lato/C2; CASH-only vs card,
   auth-first quotes vs guest preview; scheduled rides; driver/customer API role hranice.
6. Navrhni maximálne 6 prvých malých implementačných taskov s scope,
   súbormi, testami, acceptance criteria a rollback možnosťou.
7. Nič nemaž, nemigruj DB, nepridávaj dependency, nevytváraj commit ani PR.

Na konci poskytni audit a iba prvý odporúčaný implementačný task.
```

## 11. Otvorené rozhodnutia a stop conditions

**PRED R1:** (1) verejný guest price/route kontrakt; (2) plánovaný booking + jeho scheduling/matching, truth states; (3) karta PaymentIntent, 3DS/PSD2, capture/refund/webhook/reconciliation; (4) customer authorized assignment/ETA/tracking; (5) prístupnosť a reálne Google SDK/map/attribution/billing; (6) slovenská taxislužobná regulácia a reálne vodičské ekonomické tvrdenia.

**STOP:** ak sa kontrakt nedá doložiť controllerom/DTO/testom; ak je pokus vytvoriť lokálny pricing/matching engine; ak sa má nahradiť existujúca auth/recovery vrstva; ak sa má do logov/úložiska dostať PII/GPS/secrets; ak chýbajú reálne testy pre zmenu serverových stavov. Eskalovať ako návrh, nie improvizovať.

## 12. Súvisiace zdroje (úmyselne explicitné)

- [web/README.md](https://github.com/jelgorn/TAXIDO/blob/dev/web/README.md)
- [web/src/app/router.tsx](https://github.com/jelgorn/TAXIDO/blob/dev/web/src/app/router.tsx)
- [frontend API gap](https://github.com/jelgorn/TAXIDO/blob/dev/docs/product/frontend-api-gap-analysis.md)
- [web auth](https://github.com/jelgorn/TAXIDO/blob/dev/docs/product/web-authentication.md)
- [web booking lifecycle](https://github.com/jelgorn/TAXIDO/blob/dev/docs/product/web-booking-lifecycle.md)
- [Android customer foundation](https://github.com/jelgorn/TAXIDO/blob/dev/docs/product/android-customer-foundation.md)
- [Android customer route builder](https://github.com/jelgorn/TAXIDO/blob/dev/docs/product/android-customer-route-builder.md)
- [Android customer quotes](https://github.com/jelgorn/TAXIDO/blob/dev/docs/product/android-customer-quotes.md)
- [Android driver offers](https://github.com/jelgorn/TAXIDO/blob/dev/docs/product/android-driver-offers.md)
- [Android driver active ride](https://github.com/jelgorn/TAXIDO/blob/dev/docs/product/android-driver-active-ride.md)
- [Driver operations/GPS](https://github.com/jelgorn/TAXIDO/blob/dev/docs/product/android-driver-operations.md)
- [Google Maps web](https://github.com/jelgorn/TAXIDO/blob/dev/docs/product/google-maps-integration.md)
- [Backend quote controller](https://github.com/jelgorn/TAXIDO/blob/dev/backend/src/main/java/eu/taxido/backend/pricing/api/QuoteController.java)
- [Backend booking controller](https://github.com/jelgorn/TAXIDO/blob/dev/backend/src/main/java/eu/taxido/backend/bookings/api/BookingController.java)

**Handoff acceptance:** tento dokument je mapa implementácie. Schválený vizuálny návrh je použiteľný ako referenčný systém; konkrétny PR je úspešný až po zhodných reálnych API reakciách, regresných a prístupnostných testoch. Žiadny release sa neschvaľuje týmto textom.
