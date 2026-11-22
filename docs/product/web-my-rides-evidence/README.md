# I09 evidencia — Moje jazdy a cross-device recovery

26. 10. 2026, `dev`, základ `8126137`. [Implementácia a presné hranice](../web-my-rides.md). Táto evidencia neprepisuje historické I07/I08 reporty.

## Kontroly

- `npm run typecheck` — PASS.
- `npm run lint` — PASS.
- `npm run test` — **289 PASS**, 13 súborov; 33 nových list API testov.
- `npm run build` — PASS, produkčný Vite build, bez nových závislostí.
- Finálny `npm run test:browser` — **262 PASS**, 3,6 min, 0 zlyhaní a 0 preskočení.
- Samostatný reálny Spring/PostgreSQL/browser E2E — **1 PASS**, 8,3 s spolu; scenár 6,7 s.

Unit kontroly validujú celý I08 envelope, presných osem polí, všetky scope statusy, kalendárny UTC čas, kladnú finite cenu, EUR/CASH, UUID/kategóriu, empty/null cursor, bounded stránky, chýbajúce/extra polia, default limit 20, opaque cursor transport a 400/401/403/503 bez echo serverových správ.

31 nových **mock** Playwright scenárov pokrýva loading/empty/error, ACTIVE/HISTORY, viac aktívnych aj všetky terminálne stavy, presné GET query bez ownera, pagination/dedup/server order/dvojklik, opakovaný/chybný cursor, fresh-first refresh, 503 retry pokračovania, out-of-order/abort, 15 s timeout/network/DTO, revoke/403 odstránenie oboch scope, logout/account/generation invalidáciu, detail/cancel/return, Google-only a odmietnuté DRIVER/ADMIN/anonymous. Existujúce I07 unit/browser scenáre zostávajú súčasťou celej sady.

I07 pending scenár dokazuje: po strate odpovede create zostane pôvodný key/body v recovery; prázdny list pending nezmaže; nájdenie zhodného quoteId samo pending nezmaže; až úspešný GET detail vykoná pôvodné `reconciled`. Žiadny nový POST ani key nevznikne. `recovery.ts` sa nemenil.

Foundation/navigation/auth fixtures boli aktualizované pre teraz oprávnený GET `/bookings?scope=ACTIVE&limit=20`. Foundation na ostatných routách naďalej odmieta business traffic; v celom prechode očakáva presne jeden list GET. Zoznam nefetchuje detail pre každú kartu a nevykonáva mutácie. Všetok externý traffic sa blokuje, Google bootstrap je iba existujúci lokálny stub.

## Cross-device: mock a skutočný test

**Mock:** Dva izolované browser contexts. A má syntetické serverové objednávky; B začína bez sessionStorage/localStorage, prihlási sa do rovnakého účtu, prejde 22 položiek cez dve stránky, otvorí aktuálny detail a obnoví serverový stav. Mock je výslovne označený v názve testu a nie je vydávaný za skutočný backend.

**Skutočný lokálny E2E:** [real-results.json](real-results.json), `web/e2e-real/my-rides.spec.ts`, opt-in `TAXIDO_REAL_RIDES_E2E=yes`, `playwright.rides-real.config.ts`:

| Dôkaz | Výsledok |
| --- | --- |
| A: skutočný CUSTOMER login/profil/quote/CASH create | 2 nové serverové objednávky |
| A: skutočné odhlásenie | úspech |
| B: nový browser context, pôvodné storage | 0 položiek, žiadne lokálne bookingId/cursor |
| B: nový login toho istého účtu a GET ACTIVE | 2 objednávky v serverovom poradí |
| Automatický detail fan-out | 0; detail až po kliknutí |
| B: skutočný GET detail a detail cancel | aktuálny SEARCHING → CANCELLED |
| B: nový ACTIVE / HISTORY | 1 / 1 |
| Create/mutácie zo samotného listu | 0 |
| B: storage po celom flow | 0 položiek |
| Externé / Driver / Admin / dispatch browser volania | 0 |

Použitá bola nová disposable PostgreSQL 17.11 DB v nezmenenom existujúcom GoogleRoutesBrowserFixture, lokálny Google Routes HTTP stub a syntetická tarifa/identity. Žiadna pracovná DB, bežný účet ani platený Google. Cookie guard zostáva strict local/test/loopback; žiadna backendová production zmena. Toto nie je živý Google ani produkčný dispatch E2E. Fixture runner aj jeho DB boli po úspechu odstránené.

Pri prvom reálnom testovacom behu bol zlý navigačný krok: `/ucet` obsahuje metódy prihlásenia, odhlásenie patrí existujúcemu prehľadu `/prihlasenie`. Opravil sa iba test a zopakoval nad čerstvou DB; nemenila sa autentifikácia ani produkčný backend.

Na prípravu existujúceho helpera sa vykonalo iba Java 21 `test-compile dependency:build-classpath`, BUILD SUCCESS. Úplný Maven verify sa neopakoval, pretože sa nemenili backendové production zdroje ani migrácie. Historických 1520 I08 testov sa neprezentuje ako nový I09 backend beh.

## Screenshoty a accessibility

| Téma/rozmer | Aktívne, mock | História, mock | Aktívne na zariadení B, skutočný Spring/Routes stub |
| --- | --- | --- | --- |
| 375 light | [mobile light](active-375-light.png) | [mobile light](history-375-light.png) | [real mobile light](real-active-375-light.png) |
| 375 dark | [mobile dark](active-375-dark.png) | [mobile dark](history-375-dark.png) | [real mobile dark](real-active-375-dark.png) |
| 1440 light | [desktop light](active-1440-light.png) | [desktop light](history-1440-light.png) | [real desktop light](real-active-1440-light.png) |
| 1440 dark | [desktop dark](active-1440-dark.png) | [desktop dark](history-1440-dark.png) | [real desktop dark](real-active-1440-dark.png) |

Snímky obsahujú iba syntetické testové údaje/ceny. Šesť kombinácií 320/375/1440 × light/dark overuje oba scope, keyboard/focus tabov, axe WCAG 2 A/AA a 2.1 AA, a 200 % text bez horizontálneho overflow. Vizuálne skontrolované mobile dark a desktop light rozloženie. Automatizácia nenahrádza fyzické zariadenia ani manuálny screen reader audit.

## Zmenené súbory

- `web/src/features/booking/BookingListPage.tsx`, `list-api.ts`, `list.css`, `list-api.test.ts` — serverový list, lokálne scope stavy, validácia a kontroly.
- `web/src/features/booking/BookingProvider.tsx`, `BookingDetailPage.tsx` — aktuálny pending text/link a návrat na zoznam; pôvodná reconciliácia zachovaná.
- `web/src/app/router.tsx`, `web/src/shared/ui/SiteHeader.tsx`, `MobileNavigation.tsx`, `web/src/pages/HomePage.tsx` — skutočná route a overená CUSTOMER navigácia/home odkaz.
- `web/e2e/helpers/rides.ts`, `web/e2e/my-rides.spec.ts`, `web/e2e-real/my-rides.spec.ts`, `web/playwright.rides-real.config.ts`, `web/tsconfig.json` — explicitné mocky a samostatný reálny cross-device E2E.
- `web/src/test/navigation.test.tsx`, `web/e2e/foundation.spec.ts`, `authentication.spec.ts` — aktualizované oprávnené list čítanie namiesto placeholdera, zachované ostatné guardy.
- `docs/product/web-my-rides.md`, táto evidencia vrátane 12 PNG a real-results.json, `docs/product/frontend-mvp-roadmap.md`, `web/README.md` — dokumentácia a odovzdanie.

## Otvorené obmedzenia

Žiadne totalCount, globálny snapshot ani automatický list polling/server push. Refresh začína prvou stránkou; pri zmene session generation sa zahodí aj výber záložky. Nové aktívne položky sa objavia po refreshi, ďalšie stránky po kliknutí. Produkčné routing/coverage/tariff/HTTPS vstupy a manuálne mobily/čítačky zostávajú samostatnou prevádzkovou prácou.

Historické I07/I08 dokumenty a predošlé screenshoty zostali zachované. Nepribudol backend endpoint, migrácia, Driver tracking, dispatch, platba, Google Maps/Routes zmena, MapLibre ani automatický OSRM fallback. Bez nového worktree, PR alebo GitHub Actions runu.
