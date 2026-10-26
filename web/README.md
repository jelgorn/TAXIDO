# TAXIDO web

React web pre pripravovanú službu. Cookie autentifikáciu, registráciu a profil dopĺňa na `/jazda` RouteDraft editor, jednorazová geolokácia a konfigurovateľné Google Maps + Places. Prihlásený CUSTOMER si môže explicitne vyžiadať serverový quote a potvrdiť CASH objednávku; `/moje-jazdy` načíta serverové aktívne aj historické objednávky aj na inom zariadení. Bežný backend bez schváleného routingu/pokrytia/tarify cenu nevytvorí. Verejná taxi prevádzka ešte nie je spustená. Fonty sú lokálne.

I09: [Moje jazdy, pagination a cross-device obnova](../docs/product/web-my-rides.md), [testy a 12 desktop/mobile light/dark screenshotov](../docs/product/web-my-rides-evidence/README.md). Zoznam používa iba existujúci I08 GET, uchováva údaje/cursory iba v pamäti a po logout/account/generation zmene ich zahodí. Home zobrazuje zákazníkovi iba odkaz bez duplicitnej API cache. Pôvodný I07 pending create/key sa zoznamom neodstraňuje ani automaticky neopakuje.

I06: [Google Routes + Pricing + web quotes](../docs/product/google-routes-pricing.md), [testy, desktop/mobile screenshoty a stav reálneho Spring/browser E2E](../docs/product/google-routes-evidence/README.md). Web nikdy neobsahuje serverový Routes API key ani cenový výpočet. `AuthSession.request` zabezpečuje CSRF/session; POST quote sa automaticky neopakuje.

I05.1: [Google Maps + Places, EHP hranice a Google Cloud nastavenia](../docs/product/google-maps-integration.md), [desktop/mobile light/dark screenshoty s lokálnym API stubom](../docs/product/google-maps-evidence/README.md). MapLibre, jeho worker, CSS aj OSM fallback boli odstránené. `public/map-config.json` je predvolene vypnutý; bez platnej konfigurácie sa Google skripty nenačítajú a súradnicový editor zostáva použiteľný.

Aktuálna integrácia schváleného brand kitu v3 na `dev`: [integračný záznam](../docs/branding/INTEGRATION.md), [nové screenshoty a výsledky kontrol](../docs/product/web-brand-evidence/README.md).

I02: [autentifikácia a bezpečnostné hranice](../docs/product/web-authentication.md), [testy a screenshoty loginu](../docs/product/web-auth-evidence/README.md).

## Spustenie a požiadavky

Použite **Node 24 LTS, minimálne 24.15.0, a npm 10 alebo 11**. Overené na Windows s Node **24.19.0**, npm **10.9.0**; `.nvmrc` zaznamenáva overený Node. `.npmrc` odmietne nepodporovaný engine. Systémový Node 22.11.0 tejto pracovnej stanice nevyhovuje. Globálna inštalácia ani nastavenia Node neboli menené.

Z priečinka `web/`, s vybraným podporovaným Node/npm:

```powershell
node --version
npm --version
npm ci
npm run dev
```

Lokálna adresa je `http://127.0.0.1:5173/`. Pred ďalším `npm ci` zastavte dev/preview server cez Ctrl+C: Windows môže držať natívny Rolldown modul otvorený. Neinštalujte s `--force` ani `--legacy-peer-deps` a nemažte lockfile. `npm install --save-exact` používajte iba pri úmyselnej zmene závislostí.

Na tejto pracovnej stanici bolo npm spustené explicitne bundled Node executable, pretože systémový `npm.ps1` používa vlastný susedný Node aj po zmene PATH:

```powershell
$taxidoNode = Join-Path $env:USERPROFILE '.cache/codex-runtimes/codex-primary-runtime/dependencies/node/bin/node.exe'
$taxidoNpm = 'C:/Program Files/nodejs/node_modules/npm/bin/npm-cli.js'
$env:PATH = (Split-Path $taxidoNode) + ';' + $env:PATH
& $taxidoNode $taxidoNpm ci
& $taxidoNode $taxidoNpm run dev
```

Toto je lokálny príklad dostupného runtime; pri bežnom Node 24 použite priamo npm. Nevyžaduje zmenu globálneho prostredia.

## Závislosti

Presné verzie sú v `package.json` a reprodukovateľnom npm lockfile v3. Overené 25. 10. 2026 pomocou npm registry `version`, `engines`, `peerDependencies` a `peerDependenciesMeta`; `npm ls` nemá invalid peers. Aktuálny TypeScript 7 nie je v peer rozsahu TypeScript ESLint, preto je použitý kompatibilný **6.0.3**.

| Oblasť | Pripnuté verzie | Relevantný prienik požiadaviek |
|---|---|---|
| React / React DOM | 19.3.1 / 19.3.1 | DOM vyžaduje zhodný React ^19.3.1 |
| React Router | 8.5.0 | Node >=22.22; React >=19.2.7 |
| Vite / React plugin | 8.3.5 / 6.1.2 | Plugin peer Vite ^8; Node >=22.12 v línii 22+ |
| TypeScript / TS ESLint | 6.0.3 / 8.72.0 | TS >=4.8.4 <6.1; ESLint 8/9/10 |
| ESLint / React Hooks plugin | 10.13.0 / 7.1.1 | Node 24 podporovaný; hooks plugin podporuje ESLint 10 |
| Vitest / jsdom | 5.0.5 / 30.1.3 | Vitest podporuje Vite 8; jsdom vyžaduje Node >=24.15 v línii 24 |
| Testing Library React / DOM | 16.3.3 / 10.4.2 | React 19 a DOM ^10 |
| Playwright / axe | 1.64.1 / 4.14.0 | Node 24 podporovaný; axe peer playwright-core >=1 |

Oficiálne zdroje: [Node LTS](https://nodejs.org/en/about/previous-releases), [Vite](https://vite.dev/guide/), [React Router declarative](https://reactrouter.com/start/declarative/installation), [Vitest](https://vitest.dev/guide/). npm metadata pripnutých verzií majú prednosť pred neskôr zmenenou dokumentáciou `latest`. Nie sú pridané Redux, TanStack Query, UI framework ani animačný runtime. I05.1 pridáva oficiálny `@googlemaps/js-api-loader` 2.1.3 a vývojové typy `@types/google.maps` 3.66.7; Google runtime sa načíta dynamicky po overení konfigurácie.

## Presná štruktúra

```text
web/
  .gitignore
  .npmrc
  .nvmrc
  index.html
  package.json
  package-lock.json
  tsconfig.json
  vite.config.ts
  eslint.config.js
  playwright.config.ts
  README.md
  public/.gitkeep
  e2e/foundation.spec.ts
  src/
    app/
      main.tsx
      router.tsx
      RouteAnnouncer.tsx
    layouts/
      PublicLayout.tsx
      CustomerLayout.tsx
      DriverLayout.tsx
      AdminLayout.tsx
    pages/
      HomePage.tsx
      RideShellPage.tsx
      ForDriversPage.tsx
      HowItWorksPage.tsx
      UnavailablePage.tsx
      NotFoundPage.tsx
    features/route/        # RouteDraft, RouteEditor, RouteMap, PlaceSearch, runtime konfigurácia
    shared/
      api/
        http.ts
        http.test.ts
      ui/
        Wordmark.tsx
        ActionLink.tsx
        AvailabilityNotice.tsx
        SiteHeader.tsx
        MobileNavigation.tsx
        SiteFooter.tsx
      styles/
        tokens.css
        global.css
        layouts.css
    test/
      setup.ts
      navigation.test.tsx
```

`Container` je jedna CSS trieda, netreba samostatný wrapper komponent. `UnavailablePage` zdieľa pripravovaný obsah. Oddelené customer/driver/admin outlet hranice používajú `RequireRole` až po serverovom `/me`; počas overovania sa chránený obsah nemountuje. `features/auth/` obsahuje session, provider a role guard; `LoginPage.tsx` vlastní formulár.

## Routy

| Cesty | Implementovaný obsah |
|---|---|
| `/` | Dvojkolónový hero, plánovaný postup, informácie o objednávaní, vodičská sekcia |
| `/jazda` | RouteDraft, pickup/dropoff/najviac 8 stops, kategória, súradnice/GPS, Google Maps/Places; CUSTOMER serverový quote, explicitné GET overenie a expiresAt; booking neaktívny |
| `/pre-vodicov` | Informácie o pripravovanej vodičskej zóne, bez náborového formulára |
| `/ako-to-funguje` | Plánovaná trasa → cena → výslovné potvrdenie |
| `/prihlasenie` | Heslový login a nakonfigurovaný Google OIDC; po serverovom overení účet, role odkazy a logout |
| `/registracia` | E-mail/heslo/potvrdenie, show/hide, neutrálne 202 a prechod na overenie |
| `/overenie-emailu` | Jeden prístupný 6-miestny code input, paste, resend a manuálny login po 204 |
| `/moje-jazdy`, `/jazdy/:bookingId` | CUSTOMER guard, pripravovaný obsah bez doménových dát |
| `/ucet` | Každý autentifikovaný účet; serverové prihlasovacie metódy, explicitné Google link/unlink s heslom |
| `/vodic`, `/vodic/ponuky`, `/vodic/aktivna-jazda` | DRIVER guard, pripravovaný obsah bez lifecycle ovládania |
| `/admin`, `/admin/dispecing` | ADMIN guard, pripravovaný obsah bez metrík a pracovných dát |
| `*` | 404 s existujúcim návratovým odkazom |

Header má desktop navigáciu a menu v toku dokumentu, `aria-expanded`, Escape s návratom focusu, zatvorenie po navigácii vrátane aktívneho odkazu a reset pri desktop šírke. Route announcer aktualizuje title, fokusuje H1 a oznamuje názov stránky. PUSH začína hore, POP obnovuje uloženú scroll pozíciu danej history položky v aktuálnej aplikácii.

## Komponenty a dizajn

`Wordmark` používa oficiálne SVG bez sloganu a `<picture>` s reverzným variantom pre tmavú OS tému. `ActionLink` zdieľa primárne/sekundárne navigačné akcie, `AvailabilityNotice` statické oznámenie. Header, mobilná navigácia a footer majú sémantické orientačné body. `features/route/` vlastní draft, Google prezentačnú vrstvu a adresný výber.

Pracovný dizajnový smer podľa schválených dokumentov: variabilita **4/10**, pohyb **2/10**, hustota **4/10**; natívne CSS, self-hosted Inter a Inter Display pod SIL OFL 1.1 so systémovým fallbackom. Schválený typografický hero a pravdivý informačný panel majú prednosť pred generickými odporúčaniami na fotografie. Žiadne legacy ani konkurenčné assety.

Všetky vizuálne hodnoty závislé od brandu sú v `shared/styles/tokens.css`:

- Sémantické farby oboch OS tém: background, surface, surface-subtle, text, text-muted, border, divider, accent, on-accent, error, success, focus. Success sa nepoužíva na predstieraný výsledok.
- Päť brand primitív a mapovanie sémantických farieb na petrol/coral/ivory identitu; kontrastné neutrálne surfaces a text pre obe témy.
- Font-body/display, stupnica small/body/lead/h2/h1/display, line-height, váhy, tracking a čitateľná šírka. Logo má vlastný nemenný SVG pomer strán.
- Spacing 1–9: 4, 8, 12, 16, 24, 32, 48, 64, 96 px pri základnom texte.
- Radius control 14 px / panel 16 px, jeden panel shadow pre každú tému.
- Container 1200 px, responzívne gutters, form-max, touch-target 44 px, header minimum 80 px.
- Breakpoint referencie 640/768/1024/1280 px, vrstvy, motion duration/easing, reduced-motion s nulovým trvaním.

Media queries v `layouts.css` opakujú explicitné breakpoint čísla s komentárom, pretože natívne CSS premenné v podmienkach nefungujú. Globálny reset, focus/error stavy a ovládanie sú v `global.css`. Text pri zväčšení môže zalomiť aj dlhé slovo; overflow sa nemaskuje globálnym skrytím.

## HTTP adaptér a session

`apiRequest<T>(path, options)` používa `/api/v1`, cookies `same-origin`, Accept JSON, AbortSignal, no-store a odmieta redirect. Prijíma iba relatívne literal path segments; absolútne URL, lomky k inému originu, dot-segmenty, percent-encoded segmenty a fragmenty odmietne. Hlavičky Authorization/Cookie sa neposielajú z klientského kódu. Pri JSON tele pridá Content-Type, prázdna mutácia ho nepotrebuje.

Cookie unsafe metódy vyžadujú explicitné `{ csrf: { headerName, token } }`; chýbajúci token skončí pred fetch. `AuthSession` dodáva aktuálnu hodnotu pomenovanej JS-readable cookie a overené metadata z backendového CSRF bootstrapu. Adaptér cookies sám nečíta a token neukladá. `expectedStatus` umožňuje auth operáciám vynucovať 204.

`publicAuthRequest` povoľuje iba POST `/auth/register`, `/auth/verify-email` a `/auth/verification/resend` s `credentials: omit`. Cookie helper blokuje mobilné `/auth/*`. Bearer login fallback neexistuje. `ApiError` zachová overený `{status, code, message}` kontrakt s autoritatívnym HTTP statusom; neplatné error telo má neutrálny fallback. `TransportError.kind` odlišuje request/CSRF/network/aborted/protocol. 204 neparsuje JSON; úspešné chybné JSON odmietne. Generický TS typ nie je runtime DTO validácia.

Nad transportom `AuthSession.request` koordinuje obnovu pri 401, raz opakuje iba bezpečné GET/HEAD pre rovnaký overený účet a nikdy neopakuje business mutácie. Žiadny localStorage bearer token, payload logging alebo klientský secret. Auth endpointy používajú priamo transport, aby nevznikla refresh slučka.

Vite dev `/api` proxy smeruje na backend default `http://127.0.0.1:8081`; nemení path ani cookie Domain. Používajte `127.0.0.1` konzistentne. Lokálny HTTP cookie režim zostáva zodpovednosťou existujúceho backend local/test profilu. Reálny cookie transport v I02 bol overený cez izolovaný HTTPS preview/proxy a Secure cookies. Produkcia vyžaduje rovnaký HTTPS origin: `/api/**` na backend a SPA fallback iba pre frontend routy. Vite preview nie je produkčný server a bežný preview nepripája backend API proxy.

I02 implementuje `/web/auth/csrf`, cookie login 204, nový CSRF po rotácii, `/me`, koordinovaný refresh, logout a guards podľa serverových rolí. I03 dopĺňa registráciu a šesťmiestny serverový kód s resend; [kontrakt a lokálny Mailpit postup](../docs/product/web-registration.md). Pravidlá pre account-scoped dáta sú v [I02 zázname](../docs/product/web-authentication.md).

I02.1 pridáva serverový Google OIDC a správu metód bez automatického spájania podľa e-mailu. [Google dokumentácia](../docs/product/google-authentication.md) obsahuje konfiguráciu, bezpečnostné pravidlá aj Console nastavenia. Voliteľné `TAXIDO_DEV_HTTPS_CERT` a `TAXIDO_DEV_HTTPS_KEY` sú cesty k lokálnemu certifikátu/private key pre HTTPS dev server na 127.0.0.1:5173 s rovnakou API proxy. Hodnoty Google client secret patria iba backendu. Bez backendovej konfigurácie Google tlačidlo nevznikne.

## Overenie

Google browser testy používajú výlučne [lokálny API stub](e2e/fixtures/README.md), bez platených požiadaviek. Výsledky nepredstavujú živý Google Maps E2E. Prevádzkový smoke s reálnym kľúčom a Map ID je samostatný krok podľa I05.1 dokumentácie.

I06 štandardná browser sada používa aj syntetický quote DTO stub. Samostatný opt-in `playwright.quotes-real.config.ts` overuje reálny Spring HTTP + PostgreSQL + backend Google Routes HTTP adaptér voči lokálnemu stubu a izolovanej tarife. Vyžaduje explicitný test-only `GoogleRoutesBrowserFixture`; spustenie/cleanup sú v I06 dokumentácii. Ani tento E2E nie je živý Google smoke. Samotné I06 scenáre odmietajú Booking aj reálne Google požiadavky.

I07 prepája quote s vedomým CASH potvrdením, POST `/bookings`, vlastníckym detailom `/jazdy/:bookingId`, foreground GET pollingom a potvrdeným cancel iba zo SEARCHING. Create má stabilný UUID Idempotency-Key, synchrónny guard a minimálny account-bound sessionStorage pending záznam pre reload tej istej karty. Nejasný výsledok vyžaduje explicitné overenie pôvodným kľúčom; POST sa automaticky neopakuje. Historický receipt vždy nasleduje aktuálny GET. Pri logout/zmenenej identite sa recovery aj citlivý detail zneplatnia. I09 už prepája `/moje-jazdy` s hotovým I08 serverovým listom.

[I07 dokumentácia](../docs/product/web-booking-lifecycle.md) a [evidencia](../docs/product/web-booking-evidence/README.md) vysvetľujú kontrakt, polling/backoff, cancel race a hranice. Nová browser sada používa syntetický Booking kontrakt. `TAXIDO_REAL_BOOKINGS_E2E=yes npx playwright test --config playwright.bookings-real.config.ts` (v PowerShell nastavte env samostatne) rozširuje disposable I06 stack o skutočný profil, create/replay, DB dôkaz a cancel. Vyžaduje novú testovú DB a nepoužíva pracovné účty, produkčné ceny, platené Google ani Driver API.

```powershell
npm ci
npm run typecheck
npm run lint
npm run test
npm run build
npm run test:browser
```

Bežná browser sada používa Microsoft Edge (`msedge`) headless, produkčný preview na loopback 4173 a explicitné API mocky. Vyžaduje voľný port a predchádzajúci build. Samostatný opt-in `playwright.real.config.ts` overuje skutočný backend; postup a požadované izolované fixtures sú v I02 zázname. Na inom stroji treba dostupný Edge alebo úmyselne zmeniť Playwright channel.

Unit testy pokrývajú HTTP hranice aj session flow, refresh koordináciu, invalidáciu starých odpovedí a zákaz replay mutácií. Komponentové testy pokrývajú routy, menu, history a title/focus. Browser sada overuje všetkých 15 stránok pri piatich šírkach v oboch témach, 44 px ciele, nulový overflow, 60 axe auditov, menu/keyboard/history a 90 kombinácií 200 % textu/reduced motion; navyše login, chybové stavy a role guards. Brand testy overujú SVG, fonty, kontrast, ikony a manifest.

Aktuálna [I03 evidencia](../docs/product/web-registration-evidence/README.md) obsahuje registráciu/overenie, screenshoty a skutočný browser HTTP/SMTP Mailpit E2E. Štandardná browser sada má explicitné API mocky. Historické [I02.1](../docs/product/web-google-auth-evidence/README.md), [I02](../docs/product/web-auth-evidence/README.md), [brand](../docs/product/web-brand-evidence/README.md) a [foundation](../docs/product/web-foundation-evidence/README.md) výsledky zostávajú zachované. OIDC regresia používa lokálny podpísaný simulátor, nie Google credentials. Edge automatizácia nenahrádza fyzické mobily ani manuálny screen reader audit.

## Historické Git odovzdanie etapy 4B

Implementácia vznikla výlučne v `C:/Users/Sebastián Šatan/source/repos/TAXIDO-WEB` na `feature/web-foundation`, zo začiatkom fetchovaného `origin/main` **1cd67942f2db63e982d9a53d49ffc4909a72a873**. PR #3 bol vtedy OPEN, neskôr sa počas práce zmenil na MERGED. CI commity neboli cherry-picknuté. Pred budúcim PR treba osobitne aktualizovať feature vetvu na finálny main; podľa zadania sa to teraz automaticky nevykonalo.

Päť pôvodných product dokumentov bolo skopírovaných nezmenene a overených SHA-256. Ich historické stop/gate tvrdenia zostávajú zachované; výslovné novšie zadanie povoľuje izolovanú implementáciu pred merge. Finálny stav, hashe a kontrola rozsahu sú v evidence indexe. Bez stagingu, commitu, pushu, PR alebo Issues. Etapa končí foundation; I02 sa automaticky nezačína.

## Integrácia do main

Novšie zadanie už povoľuje commit, aktualizáciu vetvy a frontend PR so samostatným Node 24 CI. Aktuálny integračný postup, záloha dokumentov, opakované kontroly a stop bod pred merge sú v [integračnom zázname](../docs/product/web-foundation-integration.md). Historický odsek vyššie opisuje ukončenie etapy 4B, nie aktuálny stav integrácie. I02 sa ani pri integrácii neimplementuje.
