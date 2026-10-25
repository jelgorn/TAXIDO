# TAXIDO 1.0 – Web design foundation

Dátum: 25. 10. 2026. Etapa 4B. **Stav: návrh pred implementáciou. Git brána zostáva zatvorená: PR #3 je OPEN.** Vznikli iba tento dokument a [web information architecture](web-information-architecture.md), ktorý obsahuje sitemap, routy, wireframy a Git dôkazy. `web/` zostáva placeholder.

## Dizajnový zámer

Čistá spotrebiteľská aplikácia pre slovenské prostredie: jasná hierarchia, pohodlné ovládanie na mobile, pokojné neutrálne plochy a výrazná hlavná akcia. Desktop dostáva vlastnú dvojkolónovú kompozíciu; mobile prirodzený zvislý tok. Pracovné parametre: variabilita 4/10, pohyb 2/10, hustota 4/10. Nepotrebujeme animáciu pri scrollovaní, knižnicu pohybu ani dekoratívnu mapu.

TAXIDO je zatiaľ iba názov. Nižšie uvedené farby, systémové písmo a wordmark sú **dočasný návrh foundation, nie schválený brand**. Nové zadanie výslovne nahrádza vizuálne odporúčania [etapy 4A](legacy-feature-inventory.md); pôvodné reporty sa neprepisujú. Staré assety sa nekopírujú. Zachováva sa technický REST kontrakt a význam používateľských zámerov, nie starý vizuál.

Hero používa typografiu a pravdivý informačný panel podľa wireframu. Finálna fotografia/ilustrácia sa nevyberá v tejto príprave. Nie je potrebné vyrábať logo, reklamný asset alebo falošný screenshot na vyplnenie priestoru. Pri neskoršom schválení vizuálov skontrolovať pôvod, licenciu, alternatívny text, výrezy a výkon.

## Jeden zdroj tokenov

Navrhovaný jediný zdroj vizuálnych hodnôt: `web/src/shared/styles/tokens.css`. Komponenty budú používať sémantické CSS custom properties; žiadne hex hodnoty, font family, tiene alebo brand farby priamo v komponentoch. `global.css` bude obsahovať reset a základné HTML štýly, `layouts.css` responzívne pravidlá. Lokálny feature CSS môže určovať kompozíciu, ale číta spoločné tokeny.

### Farby

| Kategória | CSS token | Svetlá téma | Tmavá téma | Význam |
|---|---|---|---|---|
| color.background | `--color-background` | `#f7f8fa` | `#171a1e` | Pozadie stránky |
| color.surface | `--color-surface` | `#fdfdfd` | `#202429` | Panel/formulárová plocha |
| color.text | `--color-text` | `#202328` | `#f3f4f6` | Primárny text |
| color.textMuted | `--color-text-muted` | `#575d65` | `#b5bcc5` | Sekundárny text, stále čitateľný |
| color.border | `--color-border` | `#737a84` | `#858e99` | Hranica ovládania |
| color.accent | `--color-accent` | `#303942` | `#e1e5ea` | Dočasná neutrálna primárna akcia |
| color.onAccent | `--color-on-accent` | `#fdfdfd` | `#202429` | Text na primárnej akcii |
| color.error | `--color-error` | `#a52a2a` | `#ffabab` | Skutočná chyba, vždy aj slovne |
| color.success | `--color-success` | `#216043` | `#9ad6b5` | Iba potvrdený skutočný výsledok |
| color.focus | `--color-focus` | `#28536b` | `#a7d6f0` | Keyboard focus, nie brand accent |

System preference cez `prefers-color-scheme`; bez ukladania používateľskej témy a bez settings obrazovky v tejto etape. Každá sekcia používa rovnakú tému. Hover/active odlíši podčiarknutie, obrys alebo jemná zmena opacity; stavy nesmú zhoršiť kontrast textu. Disabled polia zostávajú čitateľné, stav vysvetľuje text mimo fieldsetu. Success token sa v produktovom shelli nepoužije na vymyslené objednanie.

Statický výpočet relatívnej sRGB luminancie pre navrhované páry, zaokrúhlený na dve miesta:

| Pár | Svetlá | Tmavá |
|---|---|---|
| Primárny text / surface | 15,49 : 1 | 14,18 : 1 |
| Sekundárny text / surface | 6,54 : 1 | 8,15 : 1 |
| Text CTA / accent | 11,54 : 1 | 12,33 : 1 |
| Border / surface | 4,26 : 1 | 4,70 : 1 |
| Focus / surface | 8,13 : 1 | 10,05 : 1 |
| Error / surface | 6,96 : 1 | 8,67 : 1 |
| Success / surface | 7,32 : 1 | 9,41 : 1 |

Ide o overenie konkrétnych navrhnutých farebných párov, nie o audit hotovej aplikácie. V implementácii skontrolovať aj pozadie stránky, hover/disabled stavy, focus okolo CTA a skutočnú kombináciu tém. Cieľ: text aspoň 4,5 : 1, veľký text a relevantné netextové hranice/focus aspoň 3 : 1.

### Typografia, priestor a pohyb

| Kategória | Navrhované hodnoty v `tokens.css` | Použitie |
|---|---|---|
| typography.family | `--font-body: system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif`; `--font-display: var(--font-body)` | Neutrálny OS font; žiadny brand font alebo externý font request |
| typography.size | `--text-small: .875rem`; `--text-body: 1rem`; `--text-lead: 1.125rem`; `--text-h2: clamp(1.75rem, 3vw, 2.5rem)`; `--text-h1: clamp(2.25rem, 4.8vw, 4.5rem)` | Čitateľný mobile a desktop, bez fixných zalomení |
| typography.line | `--line-body: 1.6`; `--line-heading: 1.1`; `--weight-body: 400`; `--weight-strong: 650` | Odseky a nadpisy |
| typography.measure | `--measure-body: 62ch`; `--measure-heading: 15ch` | Max. šírka čítania, prirodzené zalamovanie |
| spacing | `--space-1: .25rem`; `--space-2: .5rem`; `--space-3: .75rem`; `--space-4: 1rem`; `--space-5: 1.5rem`; `--space-6: 2rem`; `--space-7: 3rem`; `--space-8: 4rem`; `--space-9: 6rem` | Spoločná rytmika |
| radii | `--radius-control: .5rem`; `--radius-panel: 1rem` | Malé ovládanie a väčšie panely |
| shadows | Svetlá `--shadow-panel: 0 .5rem 1.5rem rgb(32 35 40 / .06)`; tmavá `0 .5rem 1.5rem rgb(0 0 0 / .18)` | Najviac významný panel; bez glow a glass |
| layout/container | `--container-max: 75rem`; `--container-gutter: clamp(1rem, 3vw, 2.5rem)`; `--form-max: 30rem`; `--touch-target: 2.75rem`; `--header-min: 4.5rem` | 1200 px obsah, aspoň 16 px okraje a 44 px ovládanie |
| breakpoints | `--breakpoint-sm: 640px`; `--breakpoint-md: 768px`; `--breakpoint-lg: 1024px`; `--breakpoint-xl: 1280px` | Referenčné hodnoty, mechanika nižšie |
| motion | `--motion-fast: 120ms`; `--motion-base: 180ms`; `--motion-easing: ease-out` | Iba feedback hover/focus; pod reduced motion obe trvania `0ms` |
| layers | `--layer-base: 0`; `--layer-navigation: 10`; `--layer-skip-link: 20` | Žiadne náhodné vysoké z-index |

CSS custom properties nemožno použiť priamo v media query podmienkach. V `layouts.css` budú preto explicitné `@media (min-width: 768px)` a `@media (min-width: 1024px)` s odkazom na centrálny zoznam. Nevytvárať JS breakpoint engine alebo build plugin iba kvôli tejto duplicite. Breakpointy nie sú brand hodnoty; paleta, typografia, radii a tiene zostávajú plne centralizované.

### Použitie a rebranding

Navrhované súbory, ktoré pri implementácii vytvoria jasné miesta výmeny:

1. `shared/styles/tokens.css`: paleta oboch tém, fonty, váhy, radii, tiene, motion. Nové schválené hodnoty sa menia tu, bez prefarbovania jednotlivých stránok.
2. `shared/ui/Wordmark.tsx`: obyčajný text TAXIDO a home odkaz. Žiadny vymyslený symbol, žltý badge alebo vytvorené logo. Neskôr sem vložiť schválený asset s rozmermi a prístupným názvom, aby sa nemenila geometria headera.
3. `web/public/`: až po schválení sem vložiť logo/favicon. V foundation odstrániť prípadný Vite/React favicon zo scaffoldingu a nemať vlastný symbol; `index.html` bude budúcim miestom favicon/manifest metadát. Nepridávať neexistujúci odkaz na ikonu.
4. `shared/styles/global.css`: neskôr lokálny `@font-face` s `font-display: swap`, iba ak je font schválený a licencovaný; rodinu stále vyberá token. Foundation nemá font download.

Ikony nie sú nutné na základnú textovú navigáciu. Ak ich neskorší tok potrebuje, zvoliť jednu overenú licencovanú rodinu; žiadne kopírovanie legacy alebo konkurencie. Nemení sa kvôli tomu obsahový ani API model.

Po rebrandingu zopakovať kontrast, 320 px/200 % text zoom, focus, obe témy, šírku wordmarku a kontrolu assetov. Brand approval a technická pripravenosť sú dve samostatné podmienky; toto nie je schválenie vizuálnej identity.

## Frontend architektúra po uvoľnení Git brány

```text
web/
  package.json
  package-lock.json
  index.html
  vite.config.ts
  tsconfig.json
  eslint.config.js
  README.md
  public/                         # bez legacy/final brand assetov
  src/
    app/
      main.tsx                    # React root
      router.tsx                  # jeden React Router strom
      RouteAnnouncer.tsx          # document title a focus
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
      UnavailablePage.tsx         # auth a chránené shells s konkrétnym obsahom
      NotFoundPage.tsx
    features/
      ride/
        RideRoutePlaceholder.tsx
        MapPlaceholder.tsx
    shared/
      api/
        http.ts
        http.test.ts
      ui/
        Wordmark.tsx
        SiteHeader.tsx
        MobileNavigation.tsx
        SiteFooter.tsx
        Container.tsx
        ActionLink.tsx
        AvailabilityNotice.tsx
      styles/
        tokens.css
        global.css
        layouts.css
    test/
      setup.ts
      navigation.test.tsx
```

Toto je návrh, nie zoznam vytvorených súborov. Malé prezentačné bloky môžu zostať priamo v stránke; netreba vytvoriť komponent pre každý odstavec. Feature folders vznikajú iba pri skutočnom obsahu. `features/auth` a jeho koordinátor patria do I02; `quote`, `booking`, `driver`, `dispatch` sa teraz nevytvárajú ako prázdne frameworky.

React + TypeScript + Vite + React Router v deklaratívnom režime; natívny Fetch API. Lokálny stav iba menu. Bez Redux, CRUD generátora, BFF, service/repository vrstiev ku každej route, druhého booking automatu, mapovej knižnice a animačného runtime.

TanStack Query v foundation nepridávať: statické stránky nemajú serverový stav. Zaviesť podľa reálnej potreby pri dátových features, s account-scoped cache a jej vyčistením pri logout/zmene identity. Toto spresňuje širší plán 4A, ktorý Query odporúčal pre neskoršiu integráciu.

### Závislosti a lockfile workflow

Presné verzie zatiaľ nie sú vybrané ani overené; nevznikol `package.json` alebo lockfile. Pred implementáciou po merge overiť aktuálne oficiálne release dokumentácie a npm metadata (`engines`, `peerDependencies`) pre React/React DOM, React Router, Vite/React plugin, TypeScript, ESLint/TypeScript ESLint a test runner. Neuvádzať náhodnú kombináciu ako kompatibilnú.

Zvoliť podporované Node LTS z prieniku engine požiadaviek, zaznamenať Node/npm verzie a kompatibilnú maticu do `web/README.md`. Produkčné minimum: React, React DOM, React Router. Vývojové nástroje: TypeScript a typy React/DOM/Node, Vite a React plugin, ESLint s relevantnými hooks pravidlami; Vitest, Testing Library a DOM prostredie podľa overených peer požiadaviek. Žiadne nepoužité UI alebo query dependencies.

Pri prvom vytvorení manifestu použiť konkrétne overené verzie (`npm install --save-exact`, obdobne pre dev dependencies), jeden npm `package-lock.json` a overiť `npm ls` bez invalid peer dependency. Potom overiť čistú reprodukovateľnú inštaláciu `npm ci`. Pri ďalšej práci používať `npm ci`, nie mazanie lockfile alebo zmes npm/yarn/pnpm. `npm install` patrí iba k úmyselnej zmene manifestu/lockfile. Žiadne `--force` alebo `--legacy-peer-deps` na zakrytie konfliktu. Teraz sa inštalácia nespúšťa, pretože používateľ podmienil implementačnú vetvu merge PR #3.

## HTTP hranica: návrh minimálneho adaptera

**Adapter zatiaľ nie je implementovaný ani unit-testovaný.** Návrh je overený proti lokálnym `ApiError`, `WebIdentityController`, `WebCookiePolicy`, `WebAuthenticationConfiguration` a popisu [API/CSRF kontraktu](frontend-api-gap-analysis.md). Existujúci error record má presne `status`, `code`, `message`; žiadne predpokladané `fieldErrors`, `correlationId` alebo Problem Details z historického návrhu.

| Oblasť | Foundation adapter po merge |
|---|---|
| URL | Pevný relatívny prefix `/api/v1`; prijíma len API relatívne cesty, odmieta absolútny URL/protocol-relative vstup a únik mimo prefixu |
| Origin | Same-origin; žiadny browser konfigurovateľný produkčný API host alebo credentials |
| Cookie transport | Predvolené `credentials: 'same-origin'`, bez Authorization hlavičky a bez prístupu k session/refresh cookies |
| Public-auth výnimka | Explicitný transport iba pre register/verify-email na `/api/v1/auth/register` a `/api/v1/auth/verify-email`, `credentials: 'omit'`; žiadny bearer login fallback |
| CSRF | Cookie unsafe request musí mať explicitne odovzdaný aktuálny CSRF header; bez neho skončí lokálnou transportnou chybou pred fetch. CSRF lifecycle dodá I02 |
| Request body | JSON iba pri tele, `Accept: application/json`; zbytočný Content-Type sa neposiela pri GET alebo prázdnej mutácii |
| Prázdna odpoveď | 204 sa neparsuje ako JSON; podpora neskoršieho login/logout bez tela |
| API chyba | HTTP status je autoritatívny; zachovať overené `code`/`message` z kontraktu v `ApiError`. Nevalidné/HTML/prázdne error telo má bezpečný transportný fallback |
| Chybný úspešný JSON | Protokolová chyba, nie úspešný objekt s vymyslenými predvolenými hodnotami |
| Network/cancel | Rozlíšiť sieťové zlyhanie a abort; prijať `AbortSignal`; testovať aj abort po timeoute riadenom callerom |
| Retry/auth | Žiadny automatický retry, refresh, redirect na login alebo opakovaný POST v transportnej vrstve |
| Dáta a logging | Žiadne tokens v localStorage/sessionStorage/URL, browser secrets, payload logging alebo klientská cenotvorba |

Adapter držať malý: `ApiError`, minimálny request helper a explicitné transportné voľby; nevytvárať generický API klient pre všetky domény. TypeScript generický typ nie je runtime validátor response. Konkrétne DTO a parsovanie pridávať až s reálnym konzumentom a overeným backend kontraktom.

Vite bude proxyovať `/api` na lokálny backend s explicitným loopback hostom podľa jeho lokálnej konfigurácie; konkrétny port overiť v konfigurácii pred zapísaním. Používať konzistentne napr. `127.0.0.1`, nie striedať ho s `localhost`. Zachovať Path a host-only cookies bez Domain rewrite. Backend local HTTP režim ponechať výhradne existujúcemu local/test profilu a loopback bindu. Produkcia potrebuje HTTPS reverse proxy: `/api/**` na backend a SPA fallback iba pre frontend cesty, nie HTML pre chyby API. Netreba meniť CORS alebo backend CI.

Foundation stránky adapter pri renderovaní nevolajú; nevyrábajú CSRF bootstrap, identitu ani falošnú kontrolu dostupnosti backendu. HTTP test fixtures sú označené syntetické dáta iba v testoch a nikdy sa neimportujú do produktového UI.

## Pripravenosť na I02

Po implementácii foundation bude pripravený router, samostatné layouty, prihlasovací shell a transportná hranica. Dnes je pripravená ich špecifikácia; cookie login ešte nie je spustiteľný.

I02 musí pridať:

1. GET `/api/v1/web/auth/csrf`; použiť vrátené `headerName` a `cookieName`, čítať iba pomenovanú JS-readable CSRF cookie. Metadata nie sú samotný token.
2. POST `/api/v1/web/auth/login` s cookies a CSRF; očakávať 204 a HttpOnly session/refresh cookies, nie access token v JSON. Po login nová CSRF generácia a GET `/me`.
3. Jediný koordinovaný refresh pri súbežných 401: čerstvý CSRF → POST `/refresh` → nový CSRF → overené `/me`. Neopakovať automaticky neisté business mutácie. Pri zlyhaní vyčistiť účet/cache a zobraziť login.
4. POST `/logout` s CSRF, serverová revokácia a vyčistenie cache/draftov; následne nový CSRF pred ďalším loginom. Žiadny token v JS storage alebo Authorization.
5. Guards podľa serverového `/me`, žiadny default CUSTOMER/DRIVER/ADMIN, oddelený session loading/error/unauthenticated stav. Privilegované dáta sa nenačítajú pred potvrdením oprávnenia.
6. Skutočný browser test cookie transportu, rotácie, CSRF chyby, refresh race a zmeny účtu. Mocks nenahradia HttpOnly/SameSite/Secure overenie. Public registrácia a email verification zostávajú I03 s `credentials: 'omit'`.

## Responzivita a prístupnosť: implementačný checklist

| Šírka | Očakávané rozloženie a kontrola |
|---|---|
| 320 px | Min. 16 px okraje, menu a CTA sa zmestia, text sa zalamuje, `/jazda` jedna kolóna, bez horizontálneho scrollu |
| 375 px | Dotykové ovládanie aspoň 44 px, rozbalené menu v toku, žiadne prekrývanie hero |
| 768 px | Kompaktná navigácia, flexibilný hero, stále jednokolónový ride shell |
| 1024 px | Plná navigácia v jednom riadku; hero a `/jazda` dve rozumné kolóny |
| 1440 px | Obsah max. 1200 px, primerané okraje a max. šírky textu; žiadne roztiahnuté odseky |

Mechanika: `box-sizing: border-box`, grid deti `min-width: 0`, flexibilné stĺpce cez `minmax(0, 1fr)`, polia `width: 100%`, žiadne `100vw` kontajnery s paddingom alebo pevná výška textových blokov. Overflow opraviť v príčine, nezakrývať globálnym `overflow-x: hidden`. Dlhý obsah nesmie rozbiť shell.

Keyboard: skip link, Tab/Shift+Tab, Enter/Space pre menu, Escape zatvorenie, focus po navigácii a viditeľné `:focus-visible` (3 px outline, 3 px offset). Linky sú linky, skutočné operácie sú buttony. Disabled stav vysvetliť aj mimo neaktívneho ovládania. Nepoužiť `aria-live` na statické oznámenie „pripravujeme“; route announcer má krátky `polite` text.

Pri text zoom 200 % zostane čitateľný obsah a navigácia sa môže prepnúť na mobilný variant. Formulárové labels, legend, pomocný text a error text majú programové asociácie. Farebný status musí mať slovný význam. Rešpektovať reduced motion, žiadny shimmer alebo automatický pohyb. Ak sa neskôr objaví async obsah, rozlíšiť loading, pravý empty výsledok, API chybu a offline/stale stav podľa operácie; pri focus/reconnect netvrdiť, že staré dáta sú živé.

## Overovanie po implementácii

Plánované skripty v budúcom `package.json`: `typecheck`, `lint`, `test`, `build`, prípadne `test:browser` pri dostupnej browser automatizácii. Ich názvy sú návrh, teraz nejde o existujúce spustiteľné príkazy.

1. Overiť kompatibilitu závislostí a Node/npm, vytvoriť lockfile cez npm install a potvrdiť reprodukovateľné npm ci.
2. `npm run typecheck`, `npm run lint`, `npm run test -- --run`, `npm run build`.
3. Adapter unit testy: prefix a zakázané URL, cookie vs omit credentials, zákaz bearer, chýbajúci/platný CSRF, JSON a 204; 400/401/403/404/409/422/429/503 kontrakt; HTML/chybné JSON/network/AbortSignal; presne jeden fetch bez automatického retry a bez úniku credentialov.
4. Router/navigation testy: všetky uvedené routy, neznáma route 404, hlavná CTA → `/jazda` bez úspechu alebo fetch; priame neverejné URL zobrazia iba unavailable shell. Mobilné menu open/close/Escape/odkaz, `aria-expanded`, aktuálny odkaz, title/focus po navigácii, back/forward. Žiadne auth/delivery mapové requesty.
5. Skutočný browser render všetkých verejných stránok a priamych skeleton URL pri 320/375/768/1024/1440 px. Zaznamenať viewport, URL a `scrollWidth <= clientWidth`, nielen screenshot. Skontrolovať menu, dotykové ciele, focus, 200 % text, obe témy a reduced motion. Pri dostupnosti accessibility toolu skontrolovať aj sémantiku/kontrast. Lighthouse až na reálnom builde; nevyhlasovať namerané CWV z odhadu.
6. Uložiť screenshoty skutočnej homepage a `/jazda` aspoň 375/1440 px do `docs/product/web-foundation-evidence/` s indexom: viewport, cesta, téma, dátum, prehliadač a obmedzenia overenia. Ak browser nie je dostupný, túto kontrolu označiť nespustenú; Vite build nie je render dôkaz.

Backend Java, kontrakty, Flyway V1–V20, PostgreSQL, Android a backend GitHub Actions sa nemenia. Maven verify neopakovať bez príslušnej backend zmeny. Predošlých **1 354 úspešných backend testov je historický baseline, nie nový výsledok etapy 4B**.

## Aktuálny výsledok prípravy a odovzdanie

| Oblasť | Skutočný stav tejto práce |
|---|---|
| Štruktúra a routy | Navrhnuté v oboch UX dokumentoch; router nevytvorený |
| Desktop/mobile | Textové wireframy a presné breakpoint pravidlá; bez renderu |
| Komponenty | Inventár a zodpovednosti navrhnuté; žiadne React komponenty vytvorené |
| Tokeny | Dočasná neutrálna paleta a ostatné kategórie navrhnuté; konkrétne páry kontrastu vypočítané |
| Logo/brand | Definované miesta budúcej výmeny; finálne assety nevytvorené |
| HTTP adapter | Overený backend kontrakt a špecifikácia; adapter neimplementovaný |
| npm install/ci, typecheck, lint, unit/routing testy, build | Nespustené; implementačná Git brána nie je splnená |
| Browser smoke/screenshots | Nevytvorené; neexistuje React aplikácia na overenie |
| Backend verify | Neopakovaný; historický baseline sa nevydáva za nový beh |
| Git | Iba dva nové dokumenty; bez branch switch/create, staging, commit, push, merge alebo PR |
| I02 | Návrh kontraktov pripravený; závisí od dokončenia implementácie foundation po merge |

Existujúce necommitnuté reporty sa zachovávajú. Vstupné SHA-256 pre kontrolu nezmeneného obsahu:

| Súbor | SHA-256 |
|---|---|
| `frontend-api-gap-analysis.md` | `112711f44bae34b68e51b66850c43569fc8831e66433de578c7047dafb684927` |
| `frontend-mvp-roadmap.md` | `c53dc2fb8956c5751ccbac2d33e437711086984f16ea4fc4e0aee9c7e1b28a1c` |
| `legacy-feature-inventory.md` | `f408c86163df208afa521c6a553ff412f60a733f8cd2d552d8e9027bdcea1975` |

Kontrola bezpečnej prípravy prešla: oba nové dokumenty majú uzavreté code fences, konzistentné Markdown tabuľky, platné lokálne odkazy a čistý UTF-8 obsah bez trailing whitespace. Vypočítané kontrastné pomery sú uvedené pri tokenoch. SHA-256 všetkých troch pôvodných reportov sa zhoduje so vstupom. `git diff --check` a kontrola nezmenených tracked súborov prešli; untracked dokumenty boli kontrolované samostatne. Working tree má päť untracked reportov (tri pôvodné, dva nové), branch zostáva `ci/backend-validation` a `web/` obsahuje iba pôvodný `.gitkeep`. Záverečné GitHub overenie stále uvádza PR #3 ako `OPEN`, bez merge commitu. Nie je to runtime overenie frontend aplikácie.

**Stop bod:** bezpečná UX príprava je ukončená. Celá etapa Web Foundation ešte nie je implementovaná; blocker je výslovná podmienka merge PR #3. Po jej odstránení pokračovať iba foundation podľa týchto dokumentov a po overení sa zastaviť. Neotvárať automaticky I02, registráciu, mapy, booking, dispatch ani Android; nič automaticky necommitovať/nepushovať a nevytvárať PR.
