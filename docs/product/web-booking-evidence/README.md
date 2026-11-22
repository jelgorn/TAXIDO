# I07 evidencia — Customer Booking lifecycle

Dátum: 26. 10. 2026. Vetva `dev`, východisko `b53aeee`. Autoritatívny kontrakt a prevádzkové hranice sú v [implementačnom zázname](../web-booking-lifecycle.md).

## Overenie

- `npm run typecheck` — PASS.
- `npm run lint` — PASS.
- `npm run test` — **256 PASS**, 12 súborov; z toho 39 nových Booking unit testov. Overené wire DTO, príslušnosť GET ID/quote receipt, CASH body, jediný key header, cancel bez tela, safe errors, minimálna storage schéma, dvojklik, strata odpovede, reload/replay, account invalidácia a CSRF odmietnutie po skoršom nejasnom commite.
- `npm run build` — PASS, produkčný Vite build.
- `npm run test:browser` — **231 PASS**, 3,3 min; z toho 39 Booking scenárov. Finálny beh má 0 zlyhaní a 0 preskočených testov.
- `TAXIDO_REAL_BOOKINGS_E2E=yes` + `playwright.bookings-real.config.ts` — **1 PASS**, 4,9 s vrátane štartu browser servera; skutočný Spring cookie HTTP/PostgreSQL, lokálny Google Routes HTTP stub a syntetická tarifa.
- `git diff --check` — PASS.

Produkčný backend sa nemenil. Úplný Maven verify sa podľa zadania kvôli React implementácii nespúšťal. Samostatný test-only fixture sa prekompiloval pomocou Java 21 javac nad existujúcimi I06 Linux test classes/dependencies. Existujúce backend testy ani migrácie sa nemenili.

## Browser pokrytie

39 Booking scenárov pokrýva explicitnú kontrolu CASH, checkbox a finálny súhlas; presný POST/CSRF; synchrónny dvojklik; stratu odpovede po syntetickom commite, timeout aj reload počas create; rovnaký key/body pri obnove; historický SEARCHING receipt nasledovaný aktuálnym COMPLETED/ASSIGNED GET; quote expiry; známe konflikty a nedostupnosť; chýbajúci/neoveriteľný profil; direct URL/reload a 404; serverové lifecycle stavy; terminálny/unknown/WAITING_PAYMENT stop; hidden/visible; 429/503 backoff, pomalý GET a deadline bez prekrývania; unmount; cancel úspech/409/strata/deadline; logout/account switch počas create aj detail GET; 401 refresh bez automatického business retry; samostatné karty; Google-only CUSTOMER a odmietnuté DRIVER/ADMIN roly.

Štyri UI kombinácie 375/1440 px × light/dark používajú klávesnicu, kontrolu focusu, axe WCAG 2 A/AA a 2.1 AA, nulový horizontálny overflow pri 200 % texte v potvrdení aj detaile. Automatizácia nenahrádza fyzický mobil ani manuálny screen reader audit.

V bežnej sade ide o **syntetické HTTP kontrakty**. Google bootstrap obsluhuje lokálny stub, všetok ostatný externý traffic sa odmieta. Žiadne platené Google požiadavky ani Driver/dispatch API; žiadne predstierané geografické podklady, pohyb vodiča či ETA. Sada I06 zostáva samostatne obmedzená na quote; nový Booking fixture výslovne nahrádza jej zákaz Booking API iba pre I07 testy.

## Reálny lokálny E2E

[Strojovo overené DB/HTTP výsledky](real-results.json):

| Kontrola | Výsledok |
| --- | --- |
| Skutočný CUSTOMER cookie login | úspech |
| Skutočný zákaznícky profil cez UI/API | vytvorený |
| Google Routes adaptér → lokálny HTTP stub | 1000 m, 60 s, syntetická cena 1,23 EUR |
| CASH create a rovnaký idempotentný replay | 201, rovnaké bookingId |
| DB objednávky / receipts | 1 / 1 |
| DB CREATE / CANCEL audit | 1 / 1 |
| DB body trasy | 2 |
| Cancel s nesprávnym CSRF | 403, bez mutácie |
| Cancel a následný aktuálny GET | CANCELLED |
| Replay po cancel | historický SEARCHING, nový GET ponechá CANCELLED |
| Externé / Driver / Admin / dispatch požiadavky z browsera | 0 |

Test použil novú disposable PostgreSQL 17.11 DB a testové identity; nepoužil pracovnú DB, bežné účty, Google credentials ani produkčné ceny. Konkrétny test fixture a jeho DB boli po teste odstránené. Loopback porty 18086/4174 boli uvoľnené. Žiadny produkčný cookie guard sa neuvoľnil. Trace/video sú vypnuté; raw fixture logy a bootstrap metadata zostávajú iba v ignored `backend/target` a nie sú súčasťou commitu.

Tento výsledok je **lokálny integračný E2E so stubom Google Routes**, nie živý Google alebo produkčný dispatch E2E.

## Screenshoty

Všetky kontakty, body a ceny na obrázkoch sú testové. Syntetická mapa je výslovne označený lokálny stub. Historické obrázky predchádzajúcich etáp sa po regresnom generovaní obnovili nezmenené; I07 pridáva iba túto novú evidence zložku.

| Rozmer/téma | CASH potvrdenie (syntetický kontrakt) | Detail (syntetický kontrakt) | Detail (reálny Spring, Routes stub) |
| --- | --- | --- | --- |
| Mobile light | [375 light](confirm-375-light.png) | [375 light](detail-375-light.png) | [375 light](real-spring-detail-375-light.png) |
| Mobile dark | [375 dark](confirm-375-dark.png) | [375 dark](detail-375-dark.png) | [375 dark](real-spring-detail-375-dark.png) |
| Desktop light | [1440 light](confirm-1440-light.png) | [1440 light](detail-1440-light.png) | [1440 light](real-spring-detail-1440-light.png) |
| Desktop dark | [1440 dark](confirm-1440-dark.png) | [1440 dark](detail-1440-dark.png) | [1440 dark](real-spring-detail-1440-dark.png) |

Vizuálne skontrolované mobilné dark a desktop light rozloženie; automatický axe/reflow audit pokrýva všetky štyri kombinácie.

## Zmenené súbory

- `web/src/features/booking/api.ts`, `recovery.ts`, `BookingProvider.tsx`, `CashConfirmation.tsx`, `BookingDetailPage.tsx`, `booking.css` — kontrakt, minimálna obnova, potvrdenie, detail, polling a cancel.
- `web/src/features/booking/api.test.ts`, `recovery.test.ts` — unit ochrany.
- `web/src/features/quote/QuotePanel.tsx`, `web/src/pages/RideShellPage.tsx`, `web/src/app/router.tsx` — prepojenie existujúceho quote a CUSTOMER route.
- `web/e2e/helpers/bookings.ts`, `web/e2e/bookings.spec.ts` — syntetická browser evidencia.
- `web/e2e-real/bookings.spec.ts`, `web/playwright.bookings-real.config.ts`, `web/tsconfig.json` — opt-in lokálny integračný E2E.
- `backend/src/test/java/eu/taxido/backend/GoogleRoutesBrowserFixture.java` — iba ID disposable DB kontajnera/názov DB pre read-only testové assertions, bez DB hesla v metadata.
- `docs/product/web-booking-lifecycle.md`, `docs/product/frontend-mvp-roadmap.md`, `web/README.md` a táto evidencia vrátane 12 PNG a `real-results.json`.

## Otvorené body

I08 owner-scoped história a obnova po strate karty/logoutu; produkčné Google/coverage/tariff/HTTPS vstupy; manuálne mobily a čítačky obrazovky. Automatický dispatch, online platby, Driver GPS/ETA/auto a customer cancel po ASSIGNED sú mimo I07. Nevznikol automatický OSRM ani MapLibre fallback. Žiadny nový worktree, PR ani GitHub Actions run.
