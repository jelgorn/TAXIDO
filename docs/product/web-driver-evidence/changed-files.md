# I17 — presný zoznam súborov a účel

Cesty sú relatívne ku koreňu repozitára. Historické I16 dôkazy, cudzie screenshoty, credentials, logy a build output sa nemenia ani neodovzdávajú.

| Súbor | Účel |
|---|---|
| `web/src/features/driver/api.ts` | Overené DTO, runtime parsre a existujúce DRIVER HTTP operácie |
| `web/src/features/driver/pending.ts` | Striktne parsovaný account-scoped command recovery hint |
| `web/src/features/driver/useDriverRead.ts` | Single-flight GET, freshness, polling, visibility/reconnect a backoff |
| `web/src/features/driver/useDriverCommands.ts` | Immutable intent, single-flight mutácie a read/retry reconciliation |
| `web/src/features/driver/DriverWorkspace.tsx` | Lokálny DRIVER kontext, vnútorná navigácia a výsledok/pending panel |
| `web/src/features/driver/DriverDashboardPage.tsx` | Profil, presence, vozidlo, assignmenty a read-only active ride/I18 hranica |
| `web/src/features/driver/DriverOffersPage.tsx` | Page/size ponuky, aktuálny detail a explicitné accept/decline potvrdenie |
| `web/src/features/driver/driver.css` | Existujúce tokeny, light/dark a responzívne panely |
| `web/src/features/driver/api.test.ts` | DTO/HTTP/storage kontrakty a negatívne prípady |
| `web/src/features/driver/useDriverRead.test.tsx` | RTL polling, visibility, backoff, stale/unmount/authorization testy |
| `web/src/features/driver/commands.test.tsx` | RTL single-flight, identity, response loss, replay, storage a session testy |
| `web/src/test/driver-fixtures.ts` | Zdieľané syntetické DTO iba pre testy |
| `web/src/test/navigation.test.tsx` | Nové DRIVER headings a presne povolená read traffic hranica |
| `web/src/app/router.tsx` | DriverWorkspace a tri existujúce vodičské routy pod pôvodným guardom |
| `web/src/shared/ui/SiteHeader.tsx` | DRIVER-only desktop navigácia |
| `web/src/shared/ui/MobileNavigation.tsx` | DRIVER-only mobilná navigácia |
| `web/e2e/driver.spec.ts` | 20 explicitných mock backend browser scenárov |
| `web/e2e/helpers/driver.ts` | Syntetický DRIVER mock backend bez tvrdenia o Spring integrácii |
| `web/e2e/helpers/auth.ts` | Presné prázdne DRIVER kontrakty pre existujúce auth/guard fixtures |
| `web/e2e/foundation.spec.ts` | Nové presné read modely a keyboard traversal podľa skutočnej navigácie |
| `web/e2e-real/driver.spec.ts` | Reálny cookie DRIVER UI accept/decline/response loss a SQL invariants |
| `web/e2e-real/driver-server.mjs` | Izolovaný static server a presná loopback proxy |
| `web/e2e-real/driver-fixture.sh` | Reprodukovateľný Linux fixture compile/start s vlastným target |
| `web/playwright.driver-real.config.ts` | Explicitný opt-in, izolované porty/output, vypnuté citlivé traces |
| `web/tsconfig.json` | Typecheck novej real konfigurácie |
| `web/eslint.config.js` | Ignorovanie nového generovaného real test output |
| `web/.gitignore` | Vylúčenie nového real test output zo zdrojov |
| `backend/src/test/java/eu/taxido/backend/DriverWebBrowserFixture.java` | Disposable PostgreSQL 17, syntetické identity, lokálny routing stub a reálny Spring |
| `docs/product/frontend-mvp-roadmap.md` | Dokončenie I17, gate a zachovanie I18/automatického dispatch scope |
| `docs/product/frontend-api-gap-analysis.md` | Aktuálne pokrytie DRIVER frontend API a zostávajúce hranice |
| `docs/product/web-driver-offers.md` | Architektúra, kontrakty, polling, security, retry a limity |
| `docs/product/web-driver-evidence/README.md` | Skutočné výsledky, izolácia, negatívne dôkazy a runbook |
| `docs/product/web-driver-evidence/changed-files.md` | Tento presný zoznam a účely |
| `docs/product/web-driver-evidence/real-results.json` | Sanitizované reálne invariants bez credentials |
| `docs/product/web-driver-evidence/real-dashboard-1440-light.png` | Reálny syntetický desktop dashboard light |
| `docs/product/web-driver-evidence/real-dashboard-1440-dark.png` | Reálny syntetický desktop dashboard dark |
| `docs/product/web-driver-evidence/real-dashboard-375-light.png` | Reálny syntetický mobil dashboard light |
| `docs/product/web-driver-evidence/real-dashboard-375-dark.png` | Reálny syntetický mobil dashboard dark |
| `docs/product/web-driver-evidence/real-offers-1440-light.png` | Reálny syntetický desktop offers/detail light |
| `docs/product/web-driver-evidence/real-offers-1440-dark.png` | Reálny syntetický desktop offers/detail dark |
| `docs/product/web-driver-evidence/real-offers-375-light.png` | Reálny syntetický mobil offers/detail light |
| `docs/product/web-driver-evidence/real-offers-375-dark.png` | Reálny syntetický mobil offers/detail dark |
