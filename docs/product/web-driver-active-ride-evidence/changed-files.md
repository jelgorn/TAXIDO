# I18 — zmenené súbory

Produkčná zmena je iba vo web DRIVER feature a routeri. Zdieľaný pending/command lock zachováva I17; nový fulfillment parser, contact hook a obrazovka rozširujú aktívnu jazdu. Shared read hook ponechá pri dočasnej chybe jasne neaktuálnu poslednú hodnotu a pri strate oprávnenia ju odstráni.

Backend pribúda iba test-only izolovaný browser fixture. Unit/RTL, explicitné mock scenáre a skutočný Spring/PostgreSQL/browser majú samostatné dôkazy. I17 browser placeholder assertion/fixture sú prispôsobené I18; pôvodné bezpečnostné assertions a parser contract tests zostávajú. Ignory chránia nový real test output.

Dokumentácia zahŕňa kontrakty, roadmap/API gap, výsledky, runbook a 16 syntetických reálnych screenshotov. Historické dôkazy sa nemenia. Žiadne runtime artefakty, credentials, logy, SQL dumps, produkčné Java zmeny alebo migrácie.

Presný zoznam:

- `backend/src/test/java/eu/taxido/backend/DriverActiveRideBrowserFixture.java`
- `docs/product/frontend-api-gap-analysis.md`
- `docs/product/frontend-mvp-roadmap.md`
- `docs/product/web-driver-active-ride-evidence/changed-files.md`
- `docs/product/web-driver-active-ride-evidence/README.md`
- `docs/product/web-driver-active-ride-evidence/real-arrived-1440-dark.png`
- `docs/product/web-driver-active-ride-evidence/real-arrived-1440-light.png`
- `docs/product/web-driver-active-ride-evidence/real-arrived-375-dark.png`
- `docs/product/web-driver-active-ride-evidence/real-arrived-375-light.png`
- `docs/product/web-driver-active-ride-evidence/real-assigned-1440-dark.png`
- `docs/product/web-driver-active-ride-evidence/real-assigned-1440-light.png`
- `docs/product/web-driver-active-ride-evidence/real-assigned-375-dark.png`
- `docs/product/web-driver-active-ride-evidence/real-assigned-375-light.png`
- `docs/product/web-driver-active-ride-evidence/real-completed-1440-dark.png`
- `docs/product/web-driver-active-ride-evidence/real-completed-1440-light.png`
- `docs/product/web-driver-active-ride-evidence/real-completed-375-dark.png`
- `docs/product/web-driver-active-ride-evidence/real-completed-375-light.png`
- `docs/product/web-driver-active-ride-evidence/real-in-progress-1440-dark.png`
- `docs/product/web-driver-active-ride-evidence/real-in-progress-1440-light.png`
- `docs/product/web-driver-active-ride-evidence/real-in-progress-375-dark.png`
- `docs/product/web-driver-active-ride-evidence/real-in-progress-375-light.png`
- `docs/product/web-driver-active-ride-evidence/real-results.json`
- `docs/product/web-driver-active-ride.md`
- `web/.gitignore`
- `web/e2e-real/active-ride-fixture.sh`
- `web/e2e-real/active-ride-server.mjs`
- `web/e2e-real/active-ride.spec.ts`
- `web/e2e/active-ride.spec.ts`
- `web/e2e/driver.spec.ts`
- `web/e2e/helpers/active-ride.ts`
- `web/e2e/helpers/driver.ts`
- `web/eslint.config.js`
- `web/playwright.active-ride-real.config.ts`
- `web/src/app/router.tsx`
- `web/src/features/driver/contact.test.tsx`
- `web/src/features/driver/driver.css`
- `web/src/features/driver/DriverActivePage.tsx`
- `web/src/features/driver/DriverDashboardPage.tsx`
- `web/src/features/driver/DriverWorkspace.tsx`
- `web/src/features/driver/fulfillment.test.ts`
- `web/src/features/driver/fulfillment.ts`
- `web/src/features/driver/lifecycle-commands.test.tsx`
- `web/src/features/driver/pending.ts`
- `web/src/features/driver/useDriverCommands.ts`
- `web/src/features/driver/useDriverContact.ts`
- `web/src/features/driver/useDriverRead.test.tsx`
- `web/src/features/driver/useDriverRead.ts`
