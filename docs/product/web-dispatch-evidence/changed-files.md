# I16 — presný zoznam súborov a účel

Všetky cesty sú relatívne ku koreňu repozitára. Historické generované screenshoty iných etáp sa do zmeny nezaraďujú.

| Súbor | Účel |
|---|---|
| `web/src/features/dispatch/api.ts` | Overené DTO, parsre, HTTP volania a bezpečné diagnostické texty |
| `web/src/features/dispatch/pending.ts` | Prísne account-scoped recovery metadata v sessionStorage |
| `web/src/features/dispatch/useDispatchPage.ts` | Rušenie a bounded cursor traversal pre queue/candidates |
| `web/src/features/dispatch/DispatchConsolePage.tsx` | ADMIN konzola a invalidácia obsahu/snapshotov |
| `web/src/features/dispatch/QueuePanel.tsx` | Queue, výber, refresh a kopírovanie UUID |
| `web/src/features/dispatch/CandidatePanel.tsx` | Candidate snapshot, stránkovanie a vedomý výber |
| `web/src/features/dispatch/OfferConfirmation.tsx` | Potvrdenie ponuky, receipt a same-pair reconciliation |
| `web/src/features/dispatch/RecoveryPanel.tsx` | Recovery čítanie známeho UUID |
| `web/src/features/dispatch/AbortConfirmation.tsx` | Osobitné potvrdenie abortu a stable-key recovery |
| `web/src/features/dispatch/dispatch.css` | Existujúce tokeny, light/dark a responzívne panely |
| `web/src/features/dispatch/api.test.ts` | Kontrakty API a pending storage |
| `web/src/features/dispatch/commands.test.tsx` | RTL potvrdenia, response loss, immutable intent, storage a unmount |
| `web/src/features/dispatch/useDispatchPage.test.tsx` | RTL hook testy stránkovania, konfliktov a súbehov |
| `web/src/app/router.tsx` | Existujúca ADMIN routa používa konzolu |
| `web/src/shared/api/http.ts` | Malý callback pre úspešný wire HTTP status |
| `web/src/shared/api/http.test.ts` | Regresia status callbacku a zachovania DTO |
| `web/src/shared/ui/SiteHeader.tsx` | ADMIN-only desktop navigácia |
| `web/src/shared/ui/MobileNavigation.tsx` | ADMIN-only mobilná navigácia |
| `web/src/test/navigation.test.tsx` | Nový heading a presná read hranica I16 |
| `web/e2e/dispatch.spec.ts` | 21 explicitných mock browser scenárov |
| `web/e2e/helpers/dispatch.ts` | Jasne označený syntetický mock backend |
| `web/e2e/helpers/auth.ts` | Existujúca auth fixture povoľuje iba presný ADMIN queue read |
| `web/e2e/foundation.spec.ts` | Zachovanie read-only assertions s novým autorizovaným zoznamom |
| `web/e2e-real/dispatch.spec.ts` | 4 skutočné Spring/PostgreSQL/browser scenáre a SQL invariants |
| `web/e2e-real/dispatch-server.mjs` | Izolovaný static server a presná loopback API proxy |
| `web/e2e-real/dispatch-fixture.sh` | Reprodukovateľný Linux test-compile/classpath/fixture štart |
| `web/playwright.dispatch-real.config.ts` | Explicitný opt-in, izolované porty a vypnuté citlivé traces |
| `web/tsconfig.json` | Typecheck novej real Playwright konfigurácie |
| `backend/src/test/java/eu/taxido/backend/DispatchConsoleBrowserFixture.java` | Disposable PostgreSQL 17, identity bootstrap, local routing stub a reálny Spring |
| `docs/product/frontend-mvp-roadmap.md` | Stav I16 a produktové rozhodnutie o automatickom cieľovom dispatchi |
| `docs/product/web-dispatch-console.md` | Architektúra, kontrakty, recovery, security a limity |
| `docs/product/web-dispatch-evidence/README.md` | Skutočné výsledky, runbook a negatívne dôkazy |
| `docs/product/web-dispatch-evidence/changed-files.md` | Tento presný zoznam a účely |
| `docs/product/web-dispatch-evidence/real-results.json` | Sanitizované machine-readable reálne výsledky |
| `docs/product/web-dispatch-evidence/real-1440-light.png` | Reálny syntetický desktop light |
| `docs/product/web-dispatch-evidence/real-1440-dark.png` | Reálny syntetický desktop dark |
| `docs/product/web-dispatch-evidence/real-375-light.png` | Reálny syntetický mobil light |
| `docs/product/web-dispatch-evidence/real-375-dark.png` | Reálny syntetický mobil dark |
