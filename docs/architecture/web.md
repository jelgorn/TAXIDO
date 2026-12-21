# Architektúra Next.js webu TAXIDO

| Pole | Hodnota |
|---|---|
| type | REFERENCE |
| checked_ref_web_route_ux_01 | 2026-12-16 · `af09f2a` + rozpracovaná vetva `codex/local-dev-simplification-01`. [Overenie](../STATUS.md#web-route-ux-01). |
| checked_ref_data_fix_01 | 2026-11-30 · `main` / `d3ec612bcc00305b51e62d684402b230009d3567` + DATA-FIX-01 WIP; ABORTED snapshot a payment časové validácie. [Overenie](../STATUS.md#data-fix-01). |
| status | CURRENT |
| owner | Web maintainer; Backend maintainer pre integračné hranice |
| scope | Súčasný Next.js runtime, klientský stav, auth, customer booking a provider hranice |
| sources | [Web zdroje](../../web/src), [Next konfigurácia](../../web/next.config.ts), [package](../../web/package.json), [backend](backend.md), [matica](../FEATURE_MATRIX.md) |
| checked_at | 2026-11-21 |
| checked_ref | 8a6a3cd8bcb59d34c8daef37125be57b137a530a + P6 documentation WIP; statická kontrola bez nových aplikačných/live behov. |
| checked_scope | CLEANUP-15: commitnutý web/Full-App kontrakt a TLS limit; staršie RIDE-DETAIL commit-blocked výsledky sú historické. Predchádzajúce rozsahy: RIDE-DETAIL-01 (2026-11-19): nová sekcia; ostatné sekcie zachovávajú pôvodnú provenance. Evidencia a source identity v STATUS#ride-detail-01. RIDE-DETAIL-02 (2026-11-19): hardening a nové dôkazy/návrhy, vlastné source identity v STATUS#ride-detail-02. RIDE-DETAIL-03 (2026-11-19): web-only MagicPath UI parita, vlastná evidencia v STATUS#ride-detail-03. RIDE-DETAIL FINALIZATION: výslovný vizuálny súhlas pre Moje jazdy/detail v dev; pás odstránený z capture harnessu; commit BLOCKED, evidencia v STATUS#ride-detail-finalization. |

## 1. Účel a overený baseline

Toto je referencia Next.js projektu na `8a6a3cd8bcb59d34c8daef37125be57b137a530a` + P6 dokumentačný WIP.
Pôvodný DOC-03D1 baseline `898cfb36de6afd6f011eaf0b1f2ff00c4a875c70` a jeho vtedajšie dirty/ref poznámky
sú historické. Webový CARD-only Full-App test a skutočná V41 provenance sú commitnuté v
`5e3b3d521a310dbbb548528ebae1f7e63f3583bb`; predchádzajúce build/TS, checkout 24/24, browser 1/1
a Android fázy 2/2 patria CLEANUP-10 identite v [STATUS](../STATUS.md#cleanup-15).
Full-App Playwright používa `ignoreHTTPSErrors: true`: browser beh neoveruje produkčnú TLS dôveru.
GoPay je mock, AUTHORIZED nie je CAPTURED a CAPTURE zostáva iba queued. CLEANUP-15 nespustil nový build/E2E.

[Overview](overview.md) vlastní systémový kontext, [backend](backend.md) business/security orchestráciu,
[data-model](data-model.md) konceptuálnu DB architektúru a Flyway fyzickú schému.
[FEATURE_MATRIX](../FEATURE_MATRIX.md) zostáva autoritou rozsahu/aktivácie,
[STATUS](../STATUS.md#overenie) vykonaných testov a gates. Testové odkazy nižšie sú definície, nie nový PASS.

## Customer UX/UI refaktor — 2026-11-19

Existujúci RidePicker/RideScreen používa 400–480 px formulár a veľkú Google mapu od 1024 px;
pod touto hranicou je formulár pred mapou. Manuálne súradnice, jednorazový GPS a diagnostika
sú v „Ďalšie možnosti“. Rozšírená mapa používa rovnaký renderer, lokálny náhľad bodu a explicitné
potvrdenie/zrušenie; revízny guard ostáva pri potvrdení. Piny A/B rozlišujú nástup a cieľ.
Overený výber nastaví aj aktívne mapové pole; oneskorený výsledok nesmie meniť novšiu revíziu.

„Zobraziť jazdy“ alebo „Zobraziť ceny“ na úvode vyžiada jeden odhad po prihlásení zákazníka.
Retry, expirácia alebo session zmena samy nový výpočet nespúšťajú. Návrat „Zmeniť auto“
z potvrdenia používa rovnaký vstupný tok. RideEstimates/PendingRide/BookingCreation, autorizácia,
cookie/CSRF a API kontrakty zostávajú pôvodnými vlastníkmi. Nový quote a odsúhlasenie ceny
zostávajú oddelené od CARD PaymentIntent a vytvorenia Bookingu; vypnutá capability sa neobchádza.

História/detail/BookingResult používajú lokalizované stavy a zákaznícke názvy kategórií.
UUID a súradnice sú rozbaliteľné; stavy sú lokalizované aj v detailoch; časová os používa iba serverové timestamps.
List API neobsahuje overené adresy a detail ich nenahrádza vymysleným textom. Kompaktný
platobný prehľad ponecháva viditeľné rozlíšenie DEMO/SANDBOX a stav úhrady.
[Štýly](../../web/src/styles/CustomerExperience.css) dopĺňajú existujúci TAXIDO CSS systém;
nevzniká nová aplikácia, backendová vrstva ani UI dependency. Overenie vlastní
[STATUS](../STATUS.md#web-ux01), vizuálny súhlas zostáva samostatný gate.

### WEB UX-02 — prezentácia a hranice

Výber vozidla používa mapu iba na prehliadanie trasy; click/drag nemenia RouteDraft.
Editácia trasy znovu sprístupní map-target a výber stredu. Mapová inštancia sa pri zväčšení
nemení; plný App Router prechod medzi stránkami má vlastný mount/unmount. Readiness používa
tilesloaded, nie samotnú prítomnosť polyline. Mobilné hlavné menu je disclosure s Escape,
aria-expanded a návratom fokusu; neorezáva vodorovný zoznam odkazov.

CardPaymentMethod používa oficiálny GoPay asset a žiadny vlastný formulár údajov karty.
QuoteCheckout číta pôvodnú private capability; loading/error/unavailable sú odlíšené a retry
opakuje iba GET capability. Predchádzajúci odhad je viditeľný iba pri zmene ceny; aj nezmenenú
platnú ponuku treba explicitne odsúhlasiť. PaymentSummary rozlišuje rezerváciu, inkaso,
vrátenie a neznámy výsledok; demo a sandbox označenie nemení finančné dáta.
[Overenie a otvorené gates](../STATUS.md#web-ux02); [payment referencia](web-payment-intent-lifecycle.md#web-ux02).

## 2. Runtime a štruktúra projektu

[package.json](../../web/package.json), lockfile a lokálne nainštalované package metadata sa zhodujú:
Next.js a eslint-config-next 16.4.6, React/react-dom 19.3.1. Node engines vyžaduje >=24.15.0 <25.
TypeScript má [strict/noEmit/bundler konfiguráciu](../../web/tsconfig.json), alias @/* smeruje do src/*.
Výsledok build/start je Next server, nie iba priečinok statických Vite assets.

WEB-SEC-01 opravuje zraniteľnú 16.4.3 minimálnym patch upgrade; lockfile mení iba rodinu
Next.js. Vstavaná `agentUpgrade: security` kontrola zostáva aktívna. Registry assessment pre
16.4.3 identifikoval [GHSA-mfr8-8qww-v76h](https://github.com/vercel/next.js/security/advisories/GHSA-mfr8-8qww-v76h)
a [GHSA-vc7v-qv4w-wrv8](https://github.com/vercel/next.js/security/advisories/GHSA-vc7v-qv4w-wrv8),
opravené od 16.4.5; použitá stabilná verzia je 16.4.6. Nejde o dôkaz zneužitia TAXIDO.
Cookie/CSRF, RouteDraft, cenový výpočet a Booking API sa týmto upgrade nemenia.
Aktuálne kontroly a ich dirty source identitu vlastní [STATUS](../STATUS.md#web-sec-01).

| Koreň | Zodpovednosť |
|---|---|
| [src/app](../../web/src/app) | App Router pages/layout, metadata, not-found a dynamický detail |
| [features/screens](../../web/src/features/screens) | Client screen vstupy; prepínanie backend/preview vetvy |
| [features/experience](../../web/src/features/experience) | Zdieľaný klientský orchestration context |
| [features/route](../../web/src/features/route) | RouteDraft, verejné odhady, PendingRide, GPS, Maps/Places |
| [features/booking](../../web/src/features/booking) | Create/recovery, detail/polling, list, payment summary, tracking mapa |
| [lib/api](../../web/src/lib/api) | Spring transport, session owner, typed parsers a owning API adaptéry |
| [components](../../web/src/components), [styles](../../web/src/styles) | Layout, design komponenty a CSS |
| [public](../../web/public), [tests](../../web/tests) | Assets/map config a samostatné testové scopes |

## 3. Next architektúra a rendering

[Root layout](../../web/src/app/layout.tsx) je Server Component s metadata, font preload a CSS importmi.
Vkladá client ExperienceProvider okolo layoutu a children; tým sa neprepisuje každý vložený serverový child na Client Component.
Pages sú prevažne serverové wrappers, interaktívne screens majú use client.
[ExperienceProvider](../../web/src/features/experience/ExperienceProvider.tsx) vlastní React state a subscribuje WebSession,
PendingRide, RideEstimates a BookingCreation cez useSyncExternalStore.

Client hranica zahŕňa aj importované interaktívne potomky bez vlastnej direktívy, napríklad mapové hooks.
Client Components môžu byť predvykreslené Nextom; browser API/fetch efekty sa spúšťajú po mountnutí.
Súkromné customer dáta tieto pages nenačítavajú server-side do personalizovaného RSC cache.

[Dynamická page](../../web/src/app/moje-jazdy/[rideId]/page.tsx) čaká Promise params, kontroluje UUID a vyberá client BookingDetailScreen.
UUID kontrola je routing validácia, nie autorizácia. Číselné preview detaily 1–3 sú mimo backend režimu.
V src/app sa nenachádzajú vlastné API route handlery ani Server Actions pre auth/booking.
Proxy mechanizmus je rewrite allowlist v next.config.ts.

```mermaid
flowchart LR
    B[Browser: client screens a state owners] -->|stránky a assets| N[Next App Router server]
    N -->|server layout a page wrappers| B
    B -->|same-origin API allowlist| R[Next rewrites]
    R --> S[Spring Boot]
    B -->|credential-free map config| P[public/map-config.json]
    B -->|Maps a Places SDK pri zapnutí| G[Google browser služby]
    S --> D[(PostgreSQL)]
```

Šípka Spring → DB je iba navigácia k owning backendu; web nemá vlastný DB prístup.

## 4. Hlavné cesty a zodpovednosti

Cesty a navigačné mapovanie vlastní [routes.ts](../../web/src/lib/routes.ts), runtime entries sú v src/app.
Nasleduje funkčná mapa, nie úplný katalóg komponentov.

| Cesta / scope | Hlavný klientský vstup a hranica |
|---|---|
| / | HomeScreen a TaxidoLanding so spoločným výberom trasy. Aktivácia editora načíta konfiguráciu, zo vstupov v úvode nezostavuje URL. |
| /pre-vodicov, /pomoc, /pravne/* | Driver/Help/Legal screens, marketing a informačný obsah. /pre-vodicov nie je Driver operačný workspace |
| /jazda | RideScreen, RouteDraft a route tools; vyzdvihnutie/cieľ z overených bodov, samotný text nestačí |
| /jazda/vyber | RideEstimates po prihlásení CUSTOMER a výber kategórie. Pri chýbajúcej trase editor, po expirácii nový výpočet na vyžiadanie. |
| /prihlasenie, /registracia, /overenie-emailu | AuthScreen/[AuthPanel](../../web/src/components/design/AuthPanel.tsx); Spring login, register, verification/resend |
| /obnova-hesla, /nove-heslo | Request/confirm reset cez Spring; token sa číta z URL do formulárového stavu, nie ako nová web session |
| /ucet | [AccountScreen](../../web/src/features/screens/AccountScreen.tsx), customer profil cez customerApi; UI gate a backend ownership |
| /jazda/potvrdenie | [ConfirmScreen](../../web/src/features/screens/ConfirmScreen.tsx), PendingRide → autorizovaný quote → explicitný súhlas → BookingCreation |
| /moje-jazdy | [RidesScreen](../../web/src/features/screens/RidesScreen.tsx) pripája CustomerBookingScreen: ACTIVE/HISTORY a keyset stránky |
| /aktivna-jazda | [ActiveScreen](../../web/src/features/screens/ActiveScreen.tsx) v backend režime používa activeOnly customer list, nie simulovaný postup jazdy |
| /moje-jazdy/UUID | [BookingDetailScreen](../../web/src/features/booking/BookingDetailScreen.tsx): serverový stav, cancellation, assignment, payment summary a opt-in tracking |

API vlastní Spring: profil /customers/me, quote /quotes, booking /bookings, payment-intents a booking-scoped reads.
Presný request/response kontrakt sa tu nekopíruje. Referenčné testy:
[customer-profile.test](../../web/tests/customer-profile.test.ts), [pending-ride.test](../../web/tests/pending-ride.test.ts),
[booking-create.test](../../web/tests/booking-create.test.ts), [booking-detail.test](../../web/tests/booking-detail.test.ts) a [booking-list.test](../../web/tests/booking-list.test.ts).

## 5. Browser, Next a Spring hranice

[next.config.ts](../../web/next.config.ts) validuje TAXIDO_BACKEND_ORIGIN ako HTTP(S) origin bez credentials/path/query/hash.
Vyžaduje explicitný backend režim; produkcia nemá tichý preview fallback.
Rewrites preposielajú konkrétne auth/customer/public estimate/quote/booking/payment cesty a UUID podcesty.
Nie je to všeobecný /api/* passthrough; Driver/Admin API ani Google link/unlink management týmto allowlistom nie sú sprístupnené.

Next nemá vlastný business JSON mapper, login endpoint, token issuer ani cookie rewriter.
Browser posiela cookies pre same-origin request; rewrite ich dopraví k Springu a jeho Set-Cookie odpoveď späť.
Konfigurácia nemení Spring doménové chyby na lokálne úspechy. HTTPS ingress/runbook má vlastné podmienky:
[web HTTPS deployment gate](../development/web-next-https-deployment-gate.md).
Same-origin proxy sama nepreukazuje bezpečný nasadený TLS endpoint.

[SpringClient](../../web/src/lib/api/client.ts) používa credentials=same-origin, cache=no-store, redirect=error a 15 s deadline.
Samostatný [requestRideOptions](../../web/src/lib/api/ride-options.ts) tiež ide cez rewrite, ale má credentials=omit,
vlastný 30 s deadline a nevstupuje do auth/CSRF queue.
Map config je verejný statický asset; Google SDK, Places a OIDC browser navigácia majú odlišné cesty.
Neplatí teda, že všetky browser sieťové požiadavky prechádzajú SpringClientom alebo backend proxy.

## 6. Autentifikácia a bezpečnosť

Spring vlastní HttpOnly session/refresh cookies a ich Secure, host-only, SameSite=Lax politiku v HTTPS režime.
Web ich nečíta ako bearer tokeny a neukladá do localStorage.
Čitateľná CSRF cookie má iný účel: pred mutáciou SpringClient načíta /web/auth/csrf,
overí cookie/header metadata, dekóduje presne jednu cookie a odošle X-XSRF-TOKEN.
Pravidlá transportu a autorizácie vlastní [backend security](backend.md), nie React routing.

[WebSession](../../web/src/lib/api/session.ts) má loading/anonymous/authenticated/refreshing/expired/unavailable/logging-out stavy.
Pri pripojení a focus okna WebSession najprv overí `/web/auth/me`. Pri 401 môže obnoviť
credentials cez Spring. Overenie rovnakého účtu a jeho rolí zachová identity epoch (`generation`),
rozpracovanú trasu aj dirty profil. Pri prebiehajúcom overovaní už potvrdeného účtu vyžadujú chránené
čítania a mutácie čerstvé serverové overenie. Pri dočasnom zlyhaní sa súkromné údaje a mutácie pozastavia.
Po overení rovnakého účtu možno pokračovať v drafte uloženom v pamäti.

Chránený GET vrátane kontroly `/me` používa WebSession a najviac jeden retry po 401.
Súbežné 401 v karte zdieľajú obnovu, oneskorená 401 využije už potvrdenú obnovu.
SpringClient drží kontrolu vlastníka a GET pod zdieľaným Web Lockom, mutácie a rotáciu pod výhradným
lockom. Pri 401 z `/me` znovu overí cookie pod výhradným lockom. Pri 401 z dátového GET porovná
identifikátor obnovy zachytený pri začatí čítania s aktuálnym identifikátorom pod výhradným lockom.
Po potvrdení refresh odpovede 204 uloží pod výhradným lockom náhodný identifikátor do jedného
kľúča `localStorage`. Uloženie predchádza následnému CSRF a `/me`, ktoré overujú pripravenosť
relácie a identitu. Novšia hodnota je podnet na serverové `/me`. Identifikátor neobsahuje účet
ani credentials. Pri nejednoznačnej odpovedi refreshu sa signál nevytvorí. Bez použiteľného
zdieľaného úložiska je spoločné zlučovanie dátových 401 medzi kartami obmedzené.
Bez Web Locks platí lokálna serializácia, jeden retry GET a kontrola epochy v každej karte.
BroadcastChannel oznamuje zmenu účtu a logout bez credentials. `ownedMutation` kontroluje
aktuálny CUSTOMER účet a CSRF pred zápisom.
Obnova relácie sa spúšťa z overenia alebo bezpečného čítania. Zápisy podliehajú pôvodnej
explicitnej akcii, kontrole aktuálneho kontextu a existujúcej idempotencii.

Login, logout, zmena účtu alebo rolí a definitívna invalidácia posunú bezpečnostnú epochu.
`snapshot` a `subscribe` poskytujú stav a epochu pre ukončenie práce pri strate oprávnenia.
Oneskorené odpovede sa po prechode nepoužijú. Neistý logout blokuje obnovenie v aktívnej karte,
kým používateľ nezopakuje odhlásenie alebo sa výslovne neprihlási.
Pri stave `unavailable` spustí `online` alebo tlačidlo „Obnoviť pripojenie“ overenie v tom
istom WebSession mechanizme ako focus. Súbežné podnety zdieľajú jednu operáciu a rešpektujú
`Retry-After`. Po úspešnom overení pokračujú existujúce čítania a payment polling. Odhlásenie
a definitívna invalidácia blokujú obnovu. Listener sa odstráni pri odpojení posledného odberateľa.

AuthPanel validuje formuláre a používa backend odpovede; client validácia nenahrádza serverovú.
UI podmienky pre účet/detail/confirm nechránia API: Spring znovu kontroluje live session, rolu a vlastníctvo.
Neexistuje tu Next serverový auth middleware, ktorý by dokazoval oprávnenie na Booking.

Google sign-in najprv overí capability, potom vyžiada /web/auth/google/login.
[beginGoogle](../../web/src/lib/api/client.ts) prijme iba presný relatívny authorizationUrl s ticketom a AuthPanel vykoná navigáciu.
Spring vlastní OIDC correlation, PKCE, redirect a vydanie session; konfigurácia ani stub test nie sú live Google dôkaz.
Bežné vnútorné navigácie používajú mapovanie routes, nie ľubovoľný používateľský returnTo URL.
Pamäťový checkout sa cez plnú Google navigáciu negarantuje; podporovaný password handoff je osobitná cesta.

Relevantné testy: [api.test](../../web/tests/api.test.ts), [session.test](../../web/tests/session.test.ts),
[backend-contract auth](../../web/tests/backend-contract/auth.spec.ts), [https-auth](../../web/tests/https-auth/auth.spec.ts).
Úspešné vykreslenie formulára nepreukazuje tieto integračné gates.

```mermaid
sequenceDiagram
    participant B as Browser SpringClient
    participant N as Next rewrite
    participant S as Spring Identity
    B->>N: GET csrf
    N->>S: forward request
    S-->>B: CSRF metadata a cookie cez Next
    B->>N: POST login + CSRF header
    N->>S: credentials a cookies
    S-->>B: HttpOnly auth cookies cez Next
    B->>N: GET me
    N->>S: session cookie
    S-->>B: identity cez Next
    Note over B,S: Spring vlastní session aj authorization, browser len UI stav
```

## 7. Customer booking journey

1. RouteDraft potrebuje dva odlišné coordinate body. Web tok neposiela stops; Spring neprázdne stops odmietne. Jazda je vždy jedna preprava z A do B bez medzizastávok.
2. Úvod aj /jazda používajú rovnaký editor a jediný RouteDraft v ExperienceProvider. „Zobraziť ceny“ vyžaduje CUSTOMER. Prihlásenie heslom vrátane registrácie, overenia a opakovania po zamietnutí zachová trasu v pamäti. Prenáša sa revízia a očakávaná generácia session. Reload, externý OIDC redirect a zmena účtu vyžadujú nový výber. Až po prihlásení RideEstimates volá existujúci verejný endpoint bez credentials. acceptanceGuaranteed=false nie je rezervácia vodiča.
3. Výber vytvorí [PendingRide](../../web/src/features/route/pending-ride.ts), viazaný na revision/account/session generation.
   Neočakávaná zmena session ruší väzbu.
4. V potvrdení používateľ vyžiada nový autorizovaný quote. Server určuje cenu a expiry;
   PendingRide obmedzí lokálnu platnosť, kontroluje createdAt a po expiry vyžaduje nový quote.
5. QuoteCheckout oddelí odsúhlasenie ceny od tlačidla vytvorenia objednávky. Chýbajúci platný customer profil create zastaví;
   po doplnení používateľ znovu vyberá trasu/cenu.
6. [BookingCreation](../../web/src/features/booking/create-booking.ts) uloží nový recovery záznam s UUID kľúčom
   a cenovým digestom až na hranici odoslania. [SpringClient](../../web/src/lib/api/client.ts) pod existujúcim
   zámkom skontroluje serverom overeného vlastníka, CSRF a aktuálnu platnosť odsúhlaseného quote.
   Po synchrónnom zápise ešte raz skontroluje platnosť a aktuálny kontext tesne pred POST transportom.
7. Nový checkout ponúka CARD podľa platobnej capability backendu. Najprv odošle payment intent.
   Booking ID potvrdí serverový binding. Web zobrazuje stav úhrady podľa príslušnej serverovej odpovede.
8. Receipt sa overí GET detailom. Neistý výsledok neznamená, že Booking nevznikol.
   Recovery používa uložený kľúč/intent a bounded reads; POST replay/reconcile vyžaduje explicitnú akciu.
9. Detail zobrazuje serverové lifecycle stavy. Cancel je potvrdená SEARCHING operácia; po neistom POST nasleduje GET,
   nie automatické opakovanie mutácie. Driver ride prechody web zákazník nevykonáva.

Platobný detail a recovery vlastní [payment intent lifecycle](web-payment-intent-lifecycle.md) a backend.md.
[Payment intent API](../../web/src/lib/api/payment-intents.ts) neimplementuje reálny PSP.
[Recovery journal](../../web/src/features/booking/recovery.ts) používa sessionStorage na kartu:
najviac štyri account sloty, 24 h retention s blokujúcou expired/corrupt tombstone politikou.
Obsahuje identity/kľúče/digest, nie plaintext trasu a customer kontakt; nejde o úložisko auth credentials.
Nedostupné úložisko blokuje nový POST. Journal patrí jednej karte. Karta otvorená s kópiou journalu
prevezme identitu pokusu, serverový deadline a overený terminálny výsledok platné v okamihu kopírovania.
Neskoršie zmeny journalu sa medzi kartami neprenášajú. Klon preberie aj prípadný otvorený marker
čítania. Zapísaný kľúč zostáva použiteľný pre serverovú idempotenciu.

- **NOT_SENT** vznikne, keď čerstvý lokálny pokus nedosiahne hranicu pred odoslaním. Napríklad po expirácii
  quote počas CSRF nezačne POST ani reconciliation. Ďalší checkout môže pracovať s novým platným quote.
- **POSSIBLY_SENT** platí od úspešného zápisu na hranici transportu a pre každý už existujúci pokus.
  Timeout, abort a stratená odpoveď zachovajú pôvodný kľúč. Kópia journalu v druhej karte uchová
  ten istý pokus aj vtedy, keď vlastný preflight explicitného replay skončí bez odoslania.
  Ak quote vyprší počas zápisu, posledná kontrola zastaví lokálny POST. Už uložený a potenciálne klonovaný
  záznam ostáva v bezpečnej obnove s pôvodným kľúčom.

```mermaid
flowchart TD
    R[RouteDraft a výber trasy] --> L{CUSTOMER session?}
    L -->|nie| A[Prihlásenie alebo registrácia a prihlásenie]
    A --> E[Odhad a výber kategórie]
    L -->|áno| E
    E --> Q[Autorizovaný quote]
    Q --> C[Explicitný súhlas s cenou]
    C --> J[Profil, owner preflight, CSRF a platnosť quote]
    J --> P[Durable recovery journal na hranici odoslania]
    P -->|CARD capability| I[Payment intent a authorization/binding]
    I --> D[GET overenie Booking detailu]
    D --> H[Detail, history a povolené cancel/tracking reads]
```

Diagram zobrazuje úspešnú vetvu; neistota vedie do explicitného recovery, nie do náhradnej objednávky.

## 8. Stav a freshness

URL vlastní výber page a UUID detailu; [RouteDraft](../../web/src/features/route/draft.ts) a PendingRide sú pamäťové.
Rozpracovaná trasa a quote sú v pamäti aktuálnej karty. Zmena epochy invaliduje transient dáta
s výnimkou schváleného prechodu anonymného výberu cez explicitný login. Obnova rovnakého účtu
nemení deadline serverového quote ani jeho väzbu na účet, revíziu trasy a kategóriu.
Editácia trasy zruší quote aj jeho odsúhlasenie.
Recovery journal je osobitná výnimka z tejto pamäťovej politiky.
ExperienceProvider obsahuje aj preview stav; jeho ukážkové ceny, receipts a automatické UI prechody sa nepoužívajú ako backend pravda.

[CustomerBookingList](../../web/src/features/booking/customer-booking-list.ts) má ACTIVE/HISTORY cursory, single flight a stale/error stav;
nemá persistent cache ani polling. Focus po 30 s môže vyžiadať refresh.
[BookingDetail](../../web/src/features/booking/booking-detail.ts) polluje pri viditeľnom oprávnenom detaile, bežne s odstupom aspoň 10 s.
Pozastavuje sa mimo foreground a pri terminálnom stave; failures/backoff/Retry-After obmedzujú ďalšie pokusy,
po piatich chybách sa automatické plánovanie zastaví. Počká aj na dokončenie abortovaného transportu.
Stará odpoveď sa nesmie priradiť novej session alebo novému detailu.
Autoritatívny snapshot aktualizuje stav jazdy nezávisle od otvoreného potvrdenia storna.
Pri rovnakom SEARCHING ostáva potvrdenie otvorené a počas čítania je jeho príkaz neaktívny.
Zmena stavu mimo SEARCHING potvrdenie zatvorí. Nezmenená väzba zachová overené priradenie,
dočasná chyba označí posledný ride snapshot ako stale a neoverené údaje vodiča skryje.

[BookingCreation](../../web/src/features/booking/create-booking.ts) vlastní jeden timer a jeden aktívny
recovery GET. Viditeľný checkout používa zdravý interval 3 s. Opakované chyby zvyšujú odstup od 6 s
po maximum 60 s podľa série zlyhaní. Platný `Retry-After` ukladá absolútny deadline v zázname účtu
a pokusu. Neskorší zápis môže deadline iba predĺžiť. Počas neho čakajú focus, online, manuálna kontrola
aj opätovné načítanie dokumentu. Úspešná autoritatívna odpoveď vynuluje pamäťovú sériu chýb.
Ak sa journal nedá bezpečne obnoviť alebo aktualizovať, čítanie sa pozastaví. Automatické čítania sa končia
15 minút od času durable záznamu,
pri ukončenom výsledku a pri neplatnej relácii. Skrytie alebo odchod z checkoutu zastaví timer
a abortuje bežiace automatické čítanie. Explicitná kontrola stavu ostáva dostupná po 15 minútach,
keď vyprší aj prípadný serverový cooldown.
Overené `REJECTED`, `EXPIRED` a validované `BOOKING_CREATED` sa uchovajú cez remount aj reload.
Manuálna kontrola zobrazuje dočasnú chybu oddelene a zachová potvrdený výsledok aj možnosť nového checkoutu.
Po reloade má potvrdený výsledok uložený súhrn. Podrobnosti jazdy sa môžu dočítať explicitným overením.

Pred každým skutočným recovery GET pre payment intent alebo súvisiaci Booking detail sa po owner
preflighte zapíše marker pokusu do toho istého `sessionStorage` záznamu. Zlyhanie zápisu zastaví daný
GET. Spracovaná HTTP odpoveď uzavrie svoj marker v jedinom durable zápise s prípadným `Retry-After`.
Ak dokument skončí pred týmto zápisom, výsledok sa stratí alebo úložisko zápis odmietne, marker zostáva
otvorený. Reload, focus, online, manuálny retry ani uplynutie 15 minút ho neuvoľnia.
Kontrola potom ukáže pozastavenú obnovu a vyžiada pomoc podpory. Terminálny finančný výsledok už overený
pred prerušením manuálneho čítania sa ďalej zobrazí. Staršia odpoveď smie uzavrieť iba marker, ktorý sama otvorila.
Garancia vychádza zo zachovaného journalu danej karty. Úplná strata `sessionStorage` odstráni aj jeho evidenciu.
Všetky automatické payment recovery požiadavky sú GET.
REST snapshoty a príkazy zostávajú v tomto lokálnom kandidátovi aktívne. SSE migráciu vlastní
[#55](https://github.com/jelgorn/TAXIDO/issues/55) a provider recovery vlastní [#25](https://github.com/jelgorn/TAXIDO/issues/25).

Tracking je opt-in v detaile. BookingDetail plánuje GPS read s odstupom aspoň 20 s v oprávnenom assignment kontexte;
GPS čítanie používa rovnakú session obnovu a má vlastnú expiry/backoff hranicu;
204 je absencia bodu, nie dôkaz odpojenia vodiča.
Expirovaný marker sa odstráni. Nie je to websocket ani plynulá telemetria; nezobrazuje sa odvodená garancia ETA.

## 9. Backend API integrácia

Autoritatívne web adaptéry sú [bookings](../../web/src/lib/api/bookings.ts), [quotes](../../web/src/lib/api/quotes.ts),
[customer-profile](../../web/src/lib/api/customer-profile.ts), [payment-intents](../../web/src/lib/api/payment-intents.ts),
[assignment](../../web/src/lib/api/assignment.ts) a [driver-location](../../web/src/lib/api/driver-location.ts).
Runtime parsers preverujú identifikátory, stavy, sumy a časové údaje; TypeScript typ nie je validácia sieťovej odpovede.
Chybné dáta sa nesmú zmeniť na potvrdenú cenu/Booking. Starší [services.ts](../../web/src/lib/api/services.ts)
obsahuje pripravené adaptéry a zastaraný komentár o nezapojených screens; nie je kompletnou mapou dnešného toku.

Serverové no-store a klientské fetch no-store chránia odlišné vrstvy.
Next pages necacheujú personalizovaný backend výsledok cez serverový fetch; netvrdiť tým globálne vypnutie cache
pre marketing HTML, assets alebo celý Next runtime.

## 10. Mapy a externí provideri

[public/map-config.json](../../web/public/map-config.json) je verzionovane disabled. Keď je zapnutý,
obsahuje verejný browser key/Map ID; nie je vhodný na serverové secrets.
[useGoogleMaps](../../web/src/features/route/useGoogleMaps.ts) načíta config až po mountnutí mapového toku,
lazy importuje loader a požadované Maps/marker/Places knižnice. Nejde o lazy import celého UI mapového komponentu.
[google-maps](../../web/src/features/route/google-maps.ts) fixuje jednu konfiguráciu loadera na stránku.
Zmena konfigurácie vyžaduje reload; API verziu žiada weekly.

[PlaceSearch](../../web/src/features/route/PlaceSearch.tsx) používa BasicPlaceAutocompleteElement pre SK;
[places](../../web/src/features/route/places.ts) načíta location vybraného place.
Samotný napísaný názov neoveruje bod. Map click nie je overená poštová adresa.
[RouteTools](../../web/src/features/route/RouteTools.tsx) ponúka mapový editor a pri nástupe jednorazové GPS
s accuracy kontrolou; neposiela priebežnú Customer GPS telemetriu.
[GoogleRouteMap](../../web/src/features/route/GoogleRouteMap.tsx) slúži na výber bodov,
[DriverTrackingMap](../../web/src/features/booking/DriverTrackingMap.tsx) zobrazuje backend stops a posledný platný Driver bod.
Ilustračný [design RouteMap](../../web/src/components/design/RouteMap.tsx) nie je cestný routing provider.

Cestná trasa/cena sa overuje backendom; browser key nedáva právo určovať cenu.
Disabled/error/timeout stavy ponechávajú manuálny/textový fallback a explicitné opakovanie.
Oprávnenia, referrer obmedzenia, billing, kvóty a živé Maps/Places/Routes/Matrix sa z renderu ani fixture neodvodzujú.

### WEB-ROUTE-UX-01

[Basic Autocomplete](https://developers.google.com/maps/documentation/javascript/places-ui-kit/basic-autocomplete) po výbere vyprázdni vstup. Klient ho nahradí kompaktným detailom Google a ponechá atribúciu a odkazy. Cez [verejné rozhranie](https://developers.google.com/maps/documentation/javascript/adopt-places-ui-kit) kontroluje ID a polohu po `gmp-load`. Po opätovnom pripojení editora s ID môže UI Kit znovu načítať detail. Presúvanie značky nevolá geokódovanie ani routing. Mapu cesty kreslí iba geometria z overenej odpovede.

**Lokálny kontrakt.** Google Places ostáva náhľad s atribúciou. Na výpočet ceny zákazník vyberie samostatný bod na mape alebo použije GPS. Server odmietne deklarované Places súradnice pred výpočtom. Tarifný resolver dnes robí priestorovú klasifikáciu voči coverage bunkám a použitie Places súradníc na takúto analýzu obmedzuje Google EEA §3.3.2(c). V65/V67 uchovávajú schému a cleanup pre dočasné vstupy. [Lokálny postup](../demo/README.md#lokálne-taxido-demo-s-google-api-a-gopay-sandbox) · [Google EEA Terms](https://cloud.google.com/terms/maps-platform/eea)

[Routes](https://developers.google.com/maps/documentation/routes/specify_location) prijíma súradnice. [EEA §15–16 a §20](https://cloud.google.com/terms/maps-platform/eea/maps-service-terms) rozlišujú Places API, UI Kit a Routes. Pre súradnice povoľujú dočasnú cache do 30 dní s následným výmazom. §16.1 chráni atribúciu, odkazy a oznámenia. [Places API policies](https://developers.google.com/maps/documentation/places/web-service/policies) osobitne upozorňujú na priestorovú analýzu bodu voči polygónu. Pred priamym použitím treba v [#69](https://github.com/jelgorn/TAXIDO/issues/69) doložiť aplikovateľnú zmluvu účtu, rozsah pre routing, coverage, PostGIS/dispatch, odvodené finančné dáta, atribúciu a výmaz vrátane kópií a záloh. Samotné časovanie databázovej údržby tieto práva nedokazuje.

### WEB-ROUTE-UX-02

Úvod a objednávka používajú rovnaké orámovanie poľa, slot polohy a odstránenia a kontextové možnosti. Natívne výsledky ostávajú v Places UI Kit. Aplikácia používa dokumentované meno formulárového prvku a povoľuje iba jedno vlastné tlačidlo X. Alt+šípka nadol sprístupní lokálne možnosti. Escape ich zatvorí. GPS vykonáva jednorazovú požiadavku po aktivácii používateľom.

Mapový editor používa natívny modálny dialog v hornej vrstve prehliadača. Posun stredu, klik a presun značky menia iba rozpracovaný bod. Potvrdenie zachová revíznu kontrolu a pôvod bodu.

Názvy a adresy Places vykresľuje atribučný detail Google aj pri výbere vozidla a v checkoute. Zobrazenie môže načítať detail pre existujúce Place ID pri zmene obrazovky. UI Kit sprístupňuje ID, polohu a viewport. Názvy neposkytuje do stavu aplikácie. Mapový bod bez dostupnej adresy zostáva označený podľa spôsobu výberu. [Dokumentované rozhranie Google](https://developers.google.com/maps/documentation/javascript/adopt-places-ui-kit#access_element_data_programmatically).

### WEB-ROUTE-UX-03

#### Audit správ a ich vlastníkov

| Obrazovka | Zdroj pred úpravou | Spoločné správanie |
|---|---|---|
| Úvod a editor | [RideScreen](../../web/src/features/screens/RideScreen.tsx), [PlaceSearch](../../web/src/features/route/PlaceSearch.tsx), [RouteTools](../../web/src/features/route/RouteTools.tsx) a [GoogleRouteMap](../../web/src/features/route/GoogleRouteMap.tsx) mali vlastné texty, statusy a stav načítavania. | Detail Places a GPS používajú hlásenia pri poli. Výpadok Maps má kompaktné obnovenie a vlastnú hranicu od Places. Prázdny formulár čaká na akciu. |
| Prihlásenie, registrácia a obnova hesla | [AuthPanel](../../web/src/components/design/AuthPanel.tsx) používal auth notice, samostatné heslové chyby a [apiMessage](../../web/src/lib/api/client.ts). | Prihlasovací banner a heslové chyby majú rovnaký renderer. Polia si ponechávajú väzby na konkrétnu chybu aj pravidlá hesla. |
| Vozidlo a checkout | [RidePicker](../../web/src/components/design/RidePicker.tsx), [Checkout](../../web/src/components/design/Checkout.tsx), [ride-options](../../web/src/lib/api/ride-options.ts), [quotes](../../web/src/lib/api/quotes.ts) a PendingRide rozlišovali cenu, expiráciu a capability platby. | Výpadok routingu a ceny má aktívnu spätnú väzbu. Samostatný stav platby vysvetľuje, kedy sa dá overiť cena. Expirácia a neistota zostávajú viazané na serverový stav. |
| Platba, hľadanie vodiča a detail | [PaymentProgress](../../web/src/features/booking/PaymentProgress.tsx), [PaymentSummary](../../web/src/features/booking/PaymentSummary.tsx), [DriverSearch](../../web/src/features/booking/DriverSearch.tsx) a [BookingDetailScreen](../../web/src/features/booking/BookingDetailScreen.tsx) zobrazovali stavové obrazovky a lokálne výstrahy. | Obrazovky zachovávajú stavové automaty. Detail a hľadanie používajú spoločné varovanie a jeden modálny dialóg na rozhodnutie o zrušení. |
| História a profil | [CustomerBookingScreen](../../web/src/features/booking/CustomerBookingScreen.tsx), [AccountScreen](../../web/src/features/screens/AccountScreen.tsx), [customer-profile](../../web/src/lib/api/customer-profile.ts) a [SessionUnavailable](../../web/src/features/experience/SessionUnavailable.tsx) vlastnili chybové správy, loading, priebeh uloženia a retry. | Trvajúce správy používa spoločný banner. Serverové vlastníctvo a odlíšenie odmietnutia, neistoty a výsledku ostávajú v príslušnom toku. |

#### Špecifikácia jazykových a zobrazovacích pravidiel

[Katalóg](../../web/src/lib/feedback.ts) určuje slovenský text, tón, umiestnenie a voliteľný popis ďalšej akcie. [Feedback](../../web/src/components/design/Feedback.tsx) vykresľuje stav a natívny dialóg. Doménové stavové automaty naďalej vlastnia retry, potvrdenie a časovanie. Stav mimo katalógu môže renderer vykresliť z existujúceho doménového mappera. Spring transport zachytí identifikátor požiadavky vo formáte UUID alebo hex, ak ho server poskytne. Diagnostika serverovej chyby zaznamenáva HTTP stav a identifikátor. Prezentačný kód používa slovenský text bez technického kódu alebo obsahu HTTP odpovede.

- Krátka spätná väzba má neurgentný toast pri akcii. Výmena sa oznámi raz a správa zmizne po troch sekundách.
- Chyba konkrétneho vstupu ostáva pod rámom, so zachovanými `aria-invalid` a `aria-describedby` pri validácii. Dostupnosť GPS je chyba pomocnej akcie a adresa zostáva editovateľná.
- Banner ostáva pri príčine alebo akcii potrebnej na obnovu. Urgentné odmietnutie oznamuje `alert`. Priebeh oznamuje `status`.
- Natívny modálny dialóg poskytuje blokovanie pozadia, fokus a Escape. Zrušenie objednávky ostáva explicitným serverovým krokom.

Spoločný renderer nahrádza lokálny banner chyby prihlasovania, panel chyby ponuky, varovania detailu a histórie jazdy a doterajšie prezentácie potvrdenia storna. Spoločný katalóg preberá opakované texty výpadku routingu a platby. Prázdny editor, načítavanie miesta a čakanie na potvrdenie platby majú vlastné neurgentné stavy.

Lokálne možnosti adresy sa otvárajú pod poľom v rozložení formulára, mimo plochy tlačidla na pokračovanie. Pri písaní ostáva jeden panel výsledkov, ktorý spravuje UI Kit. Alt+šípka nadol sprístupní lokálne možnosti aj pri rozpísanom vstupe. Aplikácia používa verejné rozhranie komponentu. Jedno X sa riadi stavom bodu a formulárovou hodnotou komponentu. Na týždennom kanáli používa dokumentované `noClearButton`, `noInputIcon`, `input` a `focus-ring`. Google uvádza pre weekly verziu 3.67. Skutočná verzia obslúžená pre lokálny projekt ostáva neoverená. [Google referencie](https://developers.google.com/maps/documentation/javascript/reference) · [Places widget](https://developers.google.com/maps/documentation/javascript/reference/places-widget) · [Spracovanie chýb Google](https://developers.google.com/maps/documentation/javascript/error-handling).

Krátke oznámenie a trvalý banner majú rozdielne účely podľa Base Web. Chyba vstupu pomenúva príčinu a spôsob opravy podľa NN/g a GOV.UK. Prístup k ručnej adrese a úprave mapového bodu zachováva používateľskú voľbu známu z jazdných aplikácií. [Toast](https://baseweb.design/components/toast/) · [Snackbar](https://baseweb.design/components/snackbar/) · [Banner](https://baseweb.design/components/banner/) · [Notification](https://baseweb.design/components/notification/) · [NN/g](https://www.nngroup.com/articles/error-message-guidelines/) · [GOV.UK](https://design-system.service.gov.uk/components/error-message/) · [Uber](https://www.uber.com/us/en/ride/how-it-works/change-location/) · [Lyft](https://help.lyft.com/hc/en-us/all/articles/115013079988-Ride-history-and-receipts) · [Bolt](https://bolt.eu/en-fi/support/articles/7392556548114/).
Google SDK requesty môžu mať náklad; táto úloha ich neaktivovala ani nespustila.
Referencie: [route-draft.test](../../web/tests/route-draft.test.ts), [driver-location.test](../../web/tests/driver-location.test.ts)
a [provider fixture](../../web/tests/fixtures/google-provider.js).

#### WEB-ROUTE-UX-03-FINAL

Rám a focus indikátor vlastní vonkajší adresný riadok. Dokumentované časti `input` a `focus-ring` odovzdajú rám aplikácii. `prediction-list` využíva šírku celého riadka vrátane slotu X a rešpektuje priestor vizuálneho viewportu. Výber, atribúciu a načítavanie Places spravuje UI Kit. Čakajúci detail možno zrušiť cez X. Potvrdená adresa používa vertikálny atribučný detail s hlavným názvom a adresou podľa dostupnosti. Mapový bod sa kontroluje v existujúcom mapovom dialógu. [Verejné rozhranie widgetu](https://developers.google.com/maps/documentation/javascript/reference/places-widget#BasicPlaceAutocompleteElement).

Odmietnutie GPS ponúkne pomoc, pričom ďalší klik na ikonu nevytvára nový dialóg prehliadača. Stav adresy sa tým nemení. Výmena oznamuje výsledok iba v živej oblasti pre čítačky. Spoločný toast má pevnú polohu, neblokuje kliknutia a zaniká po troch sekundách. Formulárové hlásenie je pri prihlasovacom tlačidle. Pri spoločnom výpadku mapa a Places používajú jedinú obnovu, chyba Routes má retry vo svojom bannere. Mobilný súhrn vozidiel necháva viac priestoru poslednej karte a zachováva cenu, dostupnosť aj čas platnosti. [Overenie](../STATUS.md#web-route-ux-03-final).

## 11. Chyby, výkon a prístupnosť

ApiError zachová sanitizovaný backend code a prípadný Retry-After; transport chybu odlíši od business potvrdenia.
Owner classes používajú AbortController, generation/epoch/current kontroly a single-flight podľa konkrétneho toku;
nejde o všeobecnú request deduplication knižnicu.
UI má lokálne loading/status/error vetvy, manuálny recovery a textový fallback.
V src/app nie sú vlastné error.tsx/loading.tsx hranice; nemožno im pripísať existujúcu recovery implementáciu.

Komponenty používajú label/fieldset, role=status/alert, aria-pressed a responsive CSS podľa funkcie.
[Browser UI test](../../web/tests/browser/ui.spec.ts) je navigácia k layout/accessibility kontrolám, nie potvrdený súlad pre každé zariadenie.
[Globálne CSS](../../web/src/app/globals.css) a vrstvy styles sú súčasťou aktuálneho layoutu; táto úloha ich nepreusporadúva.
Široký ExperienceProvider/client screen graph znamená klientský JS aj pri serverových wrappers;
nemeral sa bundle size ani výkon. Existencia Server Components nepreukazuje minimálny klientský bundle.

## 12. Testy a build

[package scripts](../../web/package.json) definujú typecheck, lint, Node strip-types unit testy, build/start a Playwright.
[Frontend CI](../../.github/workflows/frontend-ci.yml) robí npm ci, typecheck, lint, unit testy,
backend-enabled production build a Playwright preview v Chrome. HTTPS/backend-contract a ďalšie
integračné suites sa spúšťajú podľa vlastných predpokladov.
[Default Playwright](../../web/playwright.config.ts) cieli preview tests/browser. Backend-contract, HTTPS, live-auth a ostatné
suite majú vlastné konfigurácie/predpoklady; samotné slovo live v názve neznamená živý platený provider.
Screenshot/video/trace sú v default konfigurácii vypnuté; v DOC-03D1 sa nezachytávali.

NEXT_PUBLIC_BACKEND_ENABLED je build-time verejný prepínač klienta.
TAXIDO_WEB_PREVIEW=true je dovolené iba v next dev s backend disabled.
Production build vyžaduje backend enabled a TAXIDO_BACKEND_ORIGIN; konfigurácia sama neoveruje dostupnosť backendu.
TAXIDO_BACKEND_ORIGIN sa nepoužíva ako verejný browser endpoint a neobsahuje secrets.
Predchádzajúce hosted výsledky/vulnerability upozornenia vlastní STATUS; nový build/test výsledok sa tu nevytvára.

## 13. Limity a dokumentačný dlh

- Preview simulácie nie sú dôkaz backend funkcionality; starý React/Vite kód a migračné návrhy nie sú dnešné runtime entry points.
- RouteDraft/PendingRide neprežijú reload; recovery rieši už začatú mutáciu, nie automatické obnovenie celej cesty.
- No-store, UI guards a browser storage nenahrádzajú Spring authorization. Cross-tab koordinácia má browser capability limity.
- Reálny PSP, bankové operácie, živé Google a fyzické zariadenia zostávajú mimo tohto statického overenia.
- [Web README](../../web/README.md) a tematické checkpointy majú historické tvrdenia; [legacy test inventory](../../web/docs/legacy-test-inventory.md)
  vysvetľuje staré testy. Pôvodné záznamy sa nemenia.
- Aktuálny stav neznamená všeobecný accessibility/performance/release PASS; neexistuje tu nový runtime výsledok.

## 14. Navigácia a údržba

Vnútornú architektúru webu vlastní tento dokument, presné správanie kód a testové definície.
[Register](../README.md) určuje kanonickú autoritu a [GOVERNANCE](../GOVERNANCE.md) lifecycle.
Zmenu klientského state ownera, proxy/auth alebo recovery hranice premietnuť sem;
backend business pravidlá meniť v owning backend referencii, aktiváciu vo FEATURE_MATRIX a vykonané gates v STATUS.

## RIDE-DETAIL-01 — história a detail zákazníckej jazdy

Aktuálny web posiela v quote `labels` iba pôvod, ostatné polia sú null. Históriu a detail zásobuje výlučne perzistentné
Booking API, bez rekonštrukcie adresy z aktuálneho draftu. Zmeny výberu/účtu rušia pôvodné väzby.
Opis zostáva serverom neoverený; chýbajúci opis má pravdivý fallback „Adresa nie je dostupná“.

Kompaktná história ukazuje trasu, dátum, stav, kategóriu, cenu a odkaz na detail. Detail v šírke
max. 780 px zobrazuje stav/dátum, vertikálnu trasu, cenu a skutočnú platbu, historického vodiča
s backendovým agregátom, vozidlo/EČV, podporu a sekundárne údaje. Zachováva zákaznícku slivkovú
identitu a existujúce privacy/session/polling/tracking owners. Pri stale výsledku sa profil skrýva;
nové údaje sa musia zhodovať s aktívnym assignmentom. Starý aktívny kontrakt má fallback cez
existujúce assignment API, historický profil sa nikdy nevymýšľa. `PaymentSummary` naďalej používa
skutočný payment endpoint a rozlišuje autorizáciu, úhradu, DEMO a SANDBOX.

Hodnotenie sa odošle raz, bez automatického mutation retry; výsledok sa zosúladí novým GET.
Profilový obrázok používa originový autorizovaný `driver-image` s `unoptimized` Next Image;
payload validator odmieta cudzie URL. Rewrite allowlist pridáva iba rating a driver-image.
Browser/axe a vizuálny súhlas: [STATUS](../STATUS.md#ride-detail-01).


## RIDE-DETAIL-02 — adresný audit a malé layout opravy (2026-11-19)

Historický kontrakt opisných polí z novembra. Pre aktuálne vstupy platí [WEB-ROUTE-UX-01](#web-route-ux-01).

| Výber trasy na webe | Perzistentné opisné polia po quote → Booking | Pôvod / hranica |
|---|---|---|
| Google Places | Voliteľný displayName, povinná formattedAddress a Place ID z vybraného výsledku | PLACES / UNVERIFIED; klientsky opis, nie serverové overenie |
| Klik alebo potvrdenie stredu mapy | name/address/placeId null; súradnice sa zachovajú | MAP / UNVERIFIED |
| GPS zariadenia | name/address/placeId null; súradnice sa zachovajú | GPS / UNVERIFIED |
| Manuálne súradnice | name/address/placeId null; súradnice sa zachovajú | MANUAL / UNVERIFIED |
| Swap | Prehodí celý bod vrátane názvu/adresy/Place ID/source aj súradníc | Nevytvorí chýbajúcu adresu; quote sa znovu naviaže na nové poradie |
| Ručné prepísanie textu / súradníc | Zruší pôvodnú Places identitu a platnosť bodu do nového potvrdenia | Zabráni prenosu starej adresy na nové súradnice |
| Legacy / request bez labels / súčasný Customer Android | name/address/placeId null, zdroj UNKNOWN | Žiadny backfill dnešným providerom |

`RouteDraft` → detached `PendingRide` → owned quote → booking stop je jediná cesta uloženia opisov;
reload/history používa Booking API. Fallback „Adresa nie je dostupná“ je úmyselný. Offline test
`all route sources and swap preserve only selected descriptive identities` kontroluje všetky zdroje,
vymazanie starej identity a swap. HTTP perzistenciu a historické nuly overujú backendové testy.
Návrh chýbajúceho reverse provider-a vlastní [backend](backend.md#ride-detail-02), jeho aktivácia je OFF.

Mobilný label journey kroku sa môže zalomiť: pri 320 px a pozdržanom fonte bola jeho pravá hrana
321,875 px. Odkazy späť/pomoc v detaile používajú inline-flex, aby sa aplikovala existujúca min-height 44 px
(predtým 37 px). Nezmenili sa texty, brand tokeny, stavové rozhodnutia ani navigační owners.
Regresia meria 320/375/390/768/1280/1440 px, layout počas načítania fontov, dotykové plochy a axe.
Pôvodný jednorazový výsledok 394/390 nie je automaticky vysvetlený reprodukciou 322/320; výsledok
je samostatne evidovaný v [STATUS](../STATUS.md#ride-detail-02).

Hierarchia oproti aktuálnemu Customer Android `BookingStatusPanel`: oba klienty začínajú stavom a
rozlišujú cenu od skutočného payment výsledku. Android dnes ukazuje cenu/kategóriu/čas pred surovými
súradnicami a iba aktívne potvrdené vozidlo. Web povýšil trasu pred cenu a zachováva historický profil,
EČV a rating, pričom technické súradnice má v sekundárnom disclosure. Je to vedomý rozdiel dostupného
kontraktu; Android nové label/profile/rating polia ešte nemapuje. Fyzický Android vizuálny/device proof
ani produktové schválenie tým nevznikli.


<a id="ride-detail-03"></a>
## RIDE-DETAIL-03 — webová parita s Customer MagicPath (2026-11-19)

Scope: výhradne produkčný zákaznícky web. Dizajnovým zdrojom je dodaný archív `TAXIDO-MagicPath.zip`,
vetva `03-interaktivny-prototyp`: Parts/DriverCard/LicensePlate, RideViews/StarRating/RideHistoryCard,
RatingStar a ride-review/detail-sheet/ride-views CSS. Customer Android MagicPath je neimplementovaná
UI/UX referencia; táto úloha neimplementuje Android UI ani jeho backend integráciu. Oba Android projekty
zostali bez zmien. Demo meno, fotografia, priemer, počet recenzií a EČV z prototypu sa neprenášajú.

`RideParticipants` prezentuje jeden blok: fotografia alebo neutrálny avatar, meno a serverový rating
vľavo; slovenský vizuálny motív EČV, skutočná značka/model a farba vpravo. Nedostupná fotografia má
fallback aj pri chybe načítania. `RatingStar` opätovne používa zaoblenú vektorovú kresbu referencie;
`StarRating` jej horizontálny radiogroup a klávesnicový vzor. Existujúci demo `DriverRating` s pevnými
hodnotami sa nepoužíva v tomto backend detaile. Rating count sa označuje ako hodnotenia, nie recenzie.

| Zobrazená hodnota | Existujúci autoritatívny zdroj |
|---|---|
| Meno / fotografia | `BookingView.driver.displayName/profileImageReference` zo `BookingRideData.Snapshot`; fotografia cez owner-only `/bookings/{id}/driver-image` |
| Značka / model / farba / EČV | `BookingView.vehicle.brand/model/color/registrationNumber` → `DispatchRepository.customerSnapshot` → `dispatch_ride_snapshot`; V41 trigger zmrazí pôvodné `vehicle` polia pri rezervácii |
| Aktívna legacy jazda bez nového snapshotu | Existujúci overený `assignment.vehicle` ako fallback; žiadny vymyslený profil alebo farba |
| Priemer a počet vodiča | `BookingRepository.ratingSummary(driverId)`: `round(avg(stars),2),count(*)` z `booking_driver_rating`; nula znamená „Zatiaľ bez hodnotení“, nie odhad priemeru |
| Vlastné uložené hodnotenie | `BookingView.rating` / `BookingRepository.rating(bookingId)`; hodnota konkrétnej dokončenej jazdy |
| Kategória | `price.vehicleCategory` cez existujúce názvy `publicVehicles`; nikdy sa nepoužíva ako značka/model |

Zachované owners: `BookingDetail`, `CustomerBookingList`, `PaymentSummary`, assignment/tracking a
Spring cookie/CSRF/bearer transport. Aktívny profil sa zobrazí až po zhodnom assignment ID; stale profil
sa skrýva. COMPLETED aj ABORTED používajú historický snapshot. Parser prijíma ABORTED s párom vodič/vozidlo
aj bez snapshotu pri legacy údajoch; zachováva kontrolu kategórie, owner image cesty a zákaz ratingu pre ABORTED.
Detail zobrazí historický profil ABORTED bez požiadavky na dnešný aktívny assignment alebo tracking.
SEARCHING nemá vodiča/auto. CANCELLED/EXPIRED majú
plánované body; legacy bez snapshotu nevytvorí profil, rating ani adresu. Cenový/payment stav sa neodvodzuje
zo stavu jazdy. Kompaktný `PaymentSummary` stále samostatne číta autorizovaný payment endpoint a rozlišuje
stav, metódu, DEMO/SANDBOX a neistotu. Fotografia ostáva same-origin `unoptimized`, bez Next image cache.

Rating flow: lokálny výber 1–5 nič neodosiela; samostatné potvrdenie volá existujúci
`bookingApi.rate` → `rateBooking` → `spring.ownedMutation` → `POST /api/v1/bookings/{id}/rating`.
Zostáva jediný flight. Aj po chybe/strate response nasleduje GET, nikdy automatický mutation retry.
Serverom potvrdená hodnota je read-only s poďakovaním. Ak GET potvrdí chýbajúce hodnotenie, formulár
zachová výber a ponúkne explicitný nový pokus. Ak GET zlyhá, výber ostáva viditeľný a disabled až po
bezpečnom obnovení stavu; neexistuje tvrdenie o úspechu bez serverového dôkazu. Logout/zmena účtu
vymaže stav a oneskorený výsledok nesmie obnoviť cudzie údaje. PK/completed/ownership rozhoduje Spring/DB.

Hviezdičky majú jeden nezalamovaný rad, minimálne 44×44 px, roving tabindex, šípky/Home/End,
Space/Enter na výber, explicitné potvrdenie, aria-checked/disabled a stavovú odozvu. Hover/focus/selected
stavy používajú existujúcu farbu a CSS opacity/transform do 150 ms; reduced-motion vypne star transition.
Nová knižnica, styling systém, backend, schéma alebo lifecycle nevznikli.

Hierarchia detailu: stav/dátum → trasa → cena/platba → kategória → vodič/vozidlo → dokončené hodnotenie
→ pomoc → zbalené sekundárne údaje. Desktop do 1040 px má trasu a payment vedľa seba; mobil jednu kolónu.
Opakované vysvetlenia, timeline/súradnice a časy obnovy sú sekundárne. Moje jazdy zachováva pôvodný
zoznam/taby/pagináciu: trasa a cena sú dominantné, stav krátky, dátum/kategória sekundárne, desktop dve
kompaktné karty v riadku. Nadpisy kariet majú správnu h2 hierarchiu bez duplicitného názvu tabu.

Implementácia a overenie patria [STATUS](../STATUS.md#ride-detail-03); následný výslovný vizuálny súhlas pre aktuálny dev eviduje [FINALIZATION](../STATUS.md#ride-detail-finalization).
Nevzniká serverový reverse geocoding, retenčné schválenie, live provider ani release aktivácia.

## RIDE-DETAIL FINALIZATION — pôvod testových snímok

Žlté označenie izolovaného fixture vkladali do DOM iba screenshotové vetvy testov
`ride-detail-parity.spec.ts`, `ride-detail-hardening.spec.ts` a `handoff.spec.ts`.
Finalizácia odstránila tieto injekcie pri zdroji; produkčný UI kód a layout zostali nezmenené.
Capture opt-in sa zachoval, nepribudlo automatické snímanie. Fixture anotácia je súčasťou
Playwright výsledku a každá capture má JSON prílohu `synthetic: true`, `provider: mock`,
scenár/šírku alebo font stage. Report označuje syntetické snímky mimo zákazníckeho UI.
Staršie reporty a snímky ostávajú historickým dôkazom. Podmienené demo platobné upozornenia
v root layout/TaxidoFrame a všetky bezpečnostné/environmentálne gates zostali nezmenené.

Používateľ výslovne schválil Moje jazdy a Detail jazdy pre aktuálny dev vzhľad; bez ďalšieho redizajnu.
Tento súhlas nie je produkčný release gate ani schválenie ostatných obrazoviek. Finálne overenie
a blokovanie kompletného commitu pre neoddelené staršie WIP závislosti vlastní
[STATUS](../STATUS.md#ride-detail-finalization).

### BOOKING-EXPERIENCE-01

Trasa a vozidlá používajú jeden objednávkový priestor. Prihlásenému zákazníkovi sa po potvrdení dvoch použiteľných bodov načíta jeden odhad. Rovnaká odpoveď nesie cestnú geometriu, dĺžku, čas jazdy a štyri kategórie. URL `/jazda/vyber` zostáva funkčná aj pri návrate z prihlásenia. Checkout používa záväzný session/CSRF quote s novým serverovým výpočtom a explicitné odsúhlasenie aktuálnej ceny pred existujúcim GoPay postupom. [ExperienceProvider](../../web/src/features/experience/ExperienceProvider.tsx) · [Checkout](../../web/src/components/design/Checkout.tsx)

Identitu odhadu tvorí relácia a účet, potvrdené body v poradí, ich pôvod, prípadné Place ID. Tarifná oblasť vzniká pri klasifikácii potvrdených bodov na serveri. Platnosť určuje existujúci čas odhadu. Nová identita zruší čakajúcu odpoveď. Rovnakú identitu používa výber vozidla, zmena témy, viewport aj návrat z checkoutu. Prázdny a rozpracovaný anonymný formulár nevytvára odhad. Klient používa existujúci limitovaný transport pre verejný odhad iba v oprávnenom objednávkovom režime. Trasa nezačína Matrix. [Odhad](../../web/src/features/route/ride-options.ts) · [Kontrakt](../../web/src/lib/api/ride-options.ts)

Adresný editor používa natívne predikcie Basic Places UI Kit, skrátený horizontálny detail s názvom a adresou a verejné `gmp-select`/`gmp-load`. Mapu aktualizujú potvrdené body a overená cestná polyline. Vymazanie odstráni bod a odhad, pričom druhý bod zostáva. Editor mapy používa stredovú značku s jedným potvrdením. Stav mapy sa počas výberu vozidla nemení. Výber z Places ostáva náhľadom. Skutočné počty `GetPlace` a `GetPhotoMedia` závisia aj od správania natívneho SDK. [Mapový komponent](../../web/src/features/route/GoogleRouteMap.tsx) · [Google UI Kit](https://developers.google.com/maps/documentation/javascript/adopt-places-ui-kit)

Basic UI Kit sa účtuje za autocomplete session. Detail UI Kit má samostatné SKU. Basic vystavuje iba ID a detail verejne vystavuje ID, polohu a viewport. `PlaceAutocompleteElement` a vlastný editor nad Autocomplete Data API alebo Places (New) vedia získať názov cez pole predikcie alebo field mask detailu. Pri EEA pravidlách má vizuálne spojenie Places API názvu/adresy s mapou obmedzenie, ktoré výnimka pre UI Kit nerieši pre Places API. Geocoding podľa Place ID má podobné obmedzenie pre formátovaný názov. Kvôli existujúcej kombinácii mapy a adresy zostáva natívne zobrazenie aj s atribúciou a odkazmi. [SKU a relácie](https://developers.google.com/maps/billing-and-pricing/sku-details/places) · [EEA §6, §15–16](https://cloud.google.com/terms/maps-platform/eea/maps-service-terms)

Pre priamu jazdu je kandidát `Waypoint.placeId` plus serverový resolver obsluhovanosti a tarifnej obce s nezávislým dátovým pôvodom. Región z požiadavky sám nevypovedá o obci cieľa ani o letiskovom nástupe. Pilotné Place ID väzby môžu preukázať tento kontrakt na malej vzorke. Dlhodobý resolver má overiť pôvod a dostupnosť cestného bodu bez univerzálneho ručného zoznamu adries. Dispatch potrebuje spoľahlivý bod pre PostGIS predvýber, Matrix, navigáciu a ARRIVE. V65/V67 obsahujú časové hranice pre dočasné body, takže budúci kontrakt musí preukázať jazdu dlhšiu než retencia aj recovery a idempotentný replay s nezávislým finančným záznamom. [Otvorený kontrakt #69](https://github.com/jelgorn/TAXIDO/issues/69#issuecomment-7805148814) · [EEA §3.3.2](https://cloud.google.com/terms/maps-platform/eea) · [Routes waypoints](https://developers.google.com/maps/documentation/routes/specify_location)
