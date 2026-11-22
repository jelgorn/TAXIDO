# I19 — Zmenené súbory

| Súbor | Účel |
|---|---|
| `backend/src/test/java/eu/taxido/backend/CustomerDispatchDriverHttpLifecycleIntegrationTest.java` | Gate A: celý HTTP lifecycle, security, replay, SQL a simultánny ACCEPT race |
| `backend/src/test/java/eu/taxido/backend/FullRideTestEnvironment.java` | Nový disposable PostgreSQL/Mailpit/routing/Spring, iba prvý ADMIN offline, ostatné cez HTTP |
| `backend/src/test/java/eu/taxido/backend/FullRideBrowserFixture.java` | Opt-in standalone Gate B fixture a loopback hops |
| `web/e2e-real/full-ride.spec.ts` | Tri reálne browser scenáre a sanitizované SQL/security výsledky |
| `web/e2e-real/full-ride-server.mjs` | Production build static server a pevný localhost API proxy |
| `web/e2e-real/full-ride-fixture.sh` | Spustenie fixture v existujúcom Linux runneri |
| `web/e2e-real/full-ride-verify.sh` | Focused/úplný Maven gate, uchovanie ignored reportov a exit code |
| `web/playwright.full-ride-real.config.ts` | Explicitný opt-in, serial Edge suite, vypnuté citlivé artefakty |
| `web/.gitignore` | Nové lokálne výsledky mimo Gitu |
| `web/eslint.config.js` | Runtime výsledky mimo lintovania |
| `web/tsconfig.json` | Typecheck nového Playwright configu |
| `docs/product/full-ride-integration.md` | Audit, kontrakty, izolácia, product hranice |
| `docs/product/full-ride-evidence/README.md` | Výsledky, diagnostika, runbook a cleanup |
| `docs/product/full-ride-evidence/real-results.json` | Skutočný sanitizovaný Gate B záznam |
| `docs/product/full-ride-evidence/gate-results.json` | Súhrn skutočne vykonaných povinných gates |
| `docs/product/full-ride-evidence/changed-files.md` | Tento zoznam |
| `docs/product/frontend-mvp-roadmap.md` | Aktuálny I19 stav a postup na dev |
| `docs/product/frontend-api-gap-analysis.md` | Aktuálna hranica integračného dôkazu |

Žiadna zmena produkčného Java/React kódu, endpointu, migrácie alebo závislosti. Historické testy a evidencia I03–I18 zostávajú zachované.
