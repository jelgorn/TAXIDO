> TAXIDO-GOPAY-03: New bookings are CARD-only; CASH is rejected by the application and V36. Durable GoPay v3 create/status/bind/capture/void/restricted refund and client recovery are implemented. Transport, worker and checkout defaults remain OFF pending real Sandbox verification and approved public HTTPS callbacks; the owner confirmed Sandbox v3/preauthorization/capture/void capability on 2026-11-14. Historical CASH/DEMO reads and exact receipt replay remain; earlier CASH/demo examples below describe old checkpoints. See the [current lifecycle/API](../docs/architecture/web-payment-intent-lifecycle.md), [Sandbox runner/runbook](../docs/operations/gopay-sandbox.md) and [verification](../docs/STATUS.md#gopay03). No production activation or new synthetic earnings/payouts.


# TAXIDO web

## Password recovery a Customer Android App Links

`/nove-heslo` prijíma fragment reset odkazu, odstraňuje credential z viditeľnej URL a používa
existujúci Spring cookie/CSRF confirm. Legacy query odkazy zostávajú kompatibilné. Nové heslo
má rovnakú UTF-16/NotBlank validáciu ako backend, bez ďalších pravidiel zložitosti.

Pre `/.well-known/assetlinks.json` nastavte mimo Git `TAXIDO_CUSTOMER_RELEASE_SHA256`, prípadne
samostatný opt-in `TAXIDO_CUSTOMER_DEBUG_SHA256`. Každý certifikát je uppercase SHA-256 fingerprint
s dvojbodkami; viac certifikátov oddeľte čiarkou. Bez hodnôt sa publikuje prázdny zoznam.
Hosting HTTPS bez redirectu, backend `TAXIDO_PASSWORD_RESET_PUBLIC_ORIGIN` a Customer
`taxido.auth.linkHost` musia patriť tej istej schválenej doméne. Existujúci sandbox konfigurácie je
`sandbox.taxido.eu`; tento príklad nedokazuje nasadenie ani nevytvára release signing.
[Celý kontrakt](../docs/product/android-customer-authentication.md), [overenie/gates](../docs/STATUS.md#auth-ux-01).

## FULL-APP-E2E-01: Web CARD → native Driver → Customer history

Run from the repository root with Docker Linux, Chrome, Node 24.15+ (<25), and the `TAXIDO_API_37` AVD template:

```powershell
ops/staging/Run-NextHttpsGate.ps1 -ConfirmIsolated -FullAppE2e `
  -PrivateDirectory '<new-ASCII-private-directory>' -Serial emulator-5554 `
  -Node '<absolute-Node24-executable>' -Nginx '<absolute-nginx-executable>'
```

This mode provisions one disposable Spring/PostGIS/Google HTTP fixture runtime for the actual browser and
Driver APK. The browser creates a new owned CARD intent through the existing UI, reloads
and explicitly replays the original request, then reads the controlled authorization and
server-created Booking. The SYSTEM worker and native Driver perform the lifecycle; the
browser reads every state and the final history. ACCEPT response loss, process SIGKILL,
encrypted pending recovery and exact lifecycle replays are included.

An optional `TAXIDO_FULL_APP_PLAN` points to a private absolute JSON file with status
`APPROVED_SIMULATED_ONLY`, an `approvalReference`, an absolute `coverageFile`, two `route`
points (`latitude`/`longitude`), a `tariff` body for the existing admin tariff API and an
`expectedGrossTotal`. Use only explicitly approved values and validity. The existing fixture
validates coverage, creates/activates that tariff through the admin API, then shares the route
with the browser and emulator. The emulator injects a 15-second simulated move before COMPLETE;
the default gate keeps its original route when no plan is supplied. FullApp builds a private
copy of the current web sources to preserve WIP. This is never a physical-device result.
[DRV-DEVICE-04 simulated verification](../docs/STATUS.md#drv-device-04-sim).

The provider and authorization control exist only in backend test classes. Production UI
and checkout validation are unchanged; no hosted GoPay URL is opened. The controlled result
is AUTHORIZED with CAPTURE queued, never real PAID/CAPTURED. CASH, live GoPay, paid Google,
screenshots/video/trace and public deployment remain OFF. The runner owns its emulator,
DB/router and loopback processes; it does not connect to the original financial DB/journals.
[Verification and exact source identity](../docs/STATUS.md#full-app-e2e-01).

## WEB-SEC-01: security patch and isolated HTTPS browser gate

Next.js and eslint-config-next are pinned to **16.4.6**, with React/react-dom unchanged at
19.3.1. The built-in security assessment remains enabled. Use an explicit Node 24.15+ (<25)
binary: the ambient Windows npm.cmd may otherwise select its bundled Node 22.

The existing HTTPS runner has a dedicated read/pricing mode, with screenshots/video/trace OFF:

```powershell
ops/staging/Run-NextHttpsGate.ps1 -ConfirmIsolated -WebSecurity `
  -PrivateDirectory '<new-ASCII-private-directory>' `
  -Node '<absolute-Node24-executable>' -Nginx '<absolute-nginx-executable>'
```

Run from the repository root with Docker Linux and Chrome available.
The runner creates its own PostgreSQL/PostGIS/Mailpit and loopback HTTPS/Next/Spring stack,
with GoPay transport/worker/checkout, live Google and dispatch disabled. It verifies loopback Google Routes
prices/owned quotes, login/cookies/CSRF, imported pre-V36 history/detail, controlled HTTP 503
recovery and three viewport widths. Historical rows are read fixtures, not new CASH rides.
New CASH must return `CASH_NOT_SUPPORTED`; the UI button remains disabled. The preserved V40
financial DB and journals are not opened. See [verification](../docs/STATUS.md#web-sec-01)
and the [proposed CASH-LOCAL-01 scope](../docs/architecture/web-payment-intent-lifecycle.md#web-sec-01-proposed-isolated-cash-workflow-not-activated).

WEB-NEXT-05C is historical evidence for [synthetic CASH/CARD settlement](../docs/architecture/web-customer-full-ride-e2e.md). The old `-DemoPayments` and automated `-AutomaticRide` gates are retired; they are not real PSP E2E.

For current browser contracts, first build with `NEXT_PUBLIC_BACKEND_ENABLED=true` and
`TAXIDO_BACKEND_ORIGIN=http://127.0.0.1:8081`, stop other port 3001 servers, then run
`node node_modules/@playwright/test/cli.js test --config=playwright.spring.config.ts`.
Playwright now starts and stops its own production Next server; do not start one manually.

WEB-PAY-01 adds [persistent internal demo CASH/CARD payments](../docs/architecture/web-demo-payment-system.md).
That runtime capability is now retired. DEMO summaries are historical only; no profile or flag can restore synthetic payment outcomes.

WEB-NEXT-05B2 adds an [explicitly opened active-driver Google map](../docs/architecture/web-active-driver-map.md)
to existing CUSTOMER text tracking. It reuses validated Booking stops/GPS and the same map configuration,
loads only Maps/Marker, and adds no polling. Google remains disabled; REAL_GOOGLE_SMOKE_NOT_RUN.

WEB-NEXT-05B1 adds [map click, draggable points and keyboard selection](../docs/architecture/web-customer-map-selection.md)
to the existing memory-only route editor. Address search/GPS/manual tools and real Spring pricing/CASH
flow are reused. Google configuration stays disabled; REAL_GOOGLE_SMOKE_NOT_RUN. No production map PASS.

WEB-NEXT-05A makes the real backend mandatory for production builds and startup. See the
[current completeness audit and release gates](../docs/architecture/web-production-completeness.md).
Landing text enters the validated route builder; active entry discovers owned server bookings.
Support/recruitment submissions remain unavailable pending real APIs; legal/operator approval is open.
Design preview is explicitly **next dev only**. Its sample route, map and checkout carry contextual preview notices. It cannot be built or
started as a production artifact. Older checkpoint scope/results below remain historical.

WEB-NEXT-04E adds [customer driver location](../docs/architecture/web-driver-location.md) through the existing I26 GET and exact UUID rewrite.
Explicit **Sledovať vodiča** opts into reads at most every 20 seconds within the existing Booking lifecycle; there is no second polling loop.
The text-only view shows verified sample time/accuracy. Expiry, opt-out, logout, hidden view and terminal states erase GPS from memory.
No Google map is loaded, no raw driver coordinates are rendered or persisted, and no production backend/upload policy changes.
Verification: **183/183 unit, 108/108 contract browser, 8/8 preview, 14/14 real HTTPS and 193/193 targeted backend**; typecheck/ESLint and both builds PASS.
Real nginx → Next → Spring → PostgreSQL 17.11 uses actual driver PUT with isolated synthetic samples, not a physical Android upload.
Ten synthetic minutes on the 204 path measured **300 HTTP / 1,710 JDBC** versus 04D **240 / 1,380**; a single owner check + 200 GPS read measured **2 / 15**.
The linked runbook records commands, policy bounds, privacy, independent GPS backoff and NOT RUN limitations. No deployment or paid Google smoke was performed.

WEB-NEXT-04D adds [verified reserved vehicle identification](../docs/architecture/web-booking-assignment.md) to the existing detail polling chain.
The customer sees only backend brand/model/registration/category for matching active assignments; no driver name, ETA or tracking is invented.
Verification: 165/165 unit, 96/96 contract browser, 8/8 preview, 12/12 real HTTPS, 209/209 backend; typecheck/ESLint and both builds PASS.
A ten-minute synthetic active ride measured 240 HTTP requests and 1,380 JDBC executions; see the runbook for boundaries and NOT RUN gates.

WEB-NEXT-04C adds [real customer lists and server discovery](../docs/architecture/web-customer-booking-discovery.md).
Backend /moje-jazdy now shows owned ACTIVE/HISTORY records, explicit 20-item cursor pages and existing UUID details.
Discovery works in an independently authenticated browser without local recovery; it never clears an uncertain 04A intent.
Numeric demo details stay blocked in backend mode. Older checkpoint notes below describe historical scope.
04C verification: typecheck/ESLint and backend/preview production builds PASS; 140/140 unit, 85/85 HTTP contract browser,
8/8 preview, 12/12 real HTTPS discovery/lifecycle, 219/219 backend regressions (181 real Spring/PostgreSQL).
See the discovery runbook for commands, evidence, cross-page consistency limits and NOT RUN gates.

WEB-NEXT-04B adds [real customer Booking detail, foreground polling and confirmed SEARCHING cancellation](../docs/architecture/web-booking-lifecycle.md).
Backend UUID URLs under /moje-jazdy require a fresh owner-scoped CUSTOMER GET and work without the 04A journal.
CASH is a payment method, not proof of payment. Demo history stays gated; preview remains separate.
04B verification: typecheck/ESLint and both production builds PASS; 125/125 unit, 74/74 contract browser,
8/8 preview, 11/11 real HTTPS lifecycle, 273/273 backend (259 real Spring/PostgreSQL).
See the lifecycle runbook for evidence classification, commands, observed test timing instability and NOT RUN gates.

WEB-NEXT-04A adds [real CASH Booking creation and same-tab recovery](../docs/architecture/web-cash-booking-recovery.md).
Backend mode now creates a real Booking only after a separate explicit CASH confirmation of an accepted
owned quote and valid customer profile. It persists a minimal account-scoped recovery record before POST,
keeps the original Idempotency-Key across uncertainty/reload, and shows success only after current GET.
Price acceptance alone still creates no Booking. There is no card payment, live tracking, polling or cancel UI.
04A verification (2026-11-02): typecheck/ESLint and both production builds PASS; **111/111** unit,
**64/64** mocked contract browser, **8/8** preview, **8/8** real CASH HTTPS E2E, plus **6/6** handoff,
**6/6** public and **4/4** auth HTTPS regressions. Backend: **335/335** (271 Spring/PostgreSQL,
50 PostgreSQL SQL integrity, 14 module checks). See the workflow document for commands, recovery limits
and NOT RUN gates; real E2E uses disposable PostgreSQL 17.11 and deterministic routing, never paid Google.
Older checkpoint notes below describe their historical scope.

WEB-NEXT-03B2 adds [memory-only login handoff and authorized PriceQuote verification](../docs/architecture/web-authenticated-quote-handoff.md).
In backend mode, a selected anonymous ride can survive one explicit verified CUSTOMER login. The user
then requests a new quote and explicitly accepts its current price. No Booking/payment/active ride is created.
Older checkpoint descriptions below are historical; the linked B2 contract describes the current flow.

B2 verification (2026-11-02): typecheck/lint PASS, **77/77** unit, **55/55** contract browser,
**8/8** preview browser, **6/6** actual HTTPS/nginx/Next/Spring/PostgreSQL quote handoff,
**6/6** public HTTPS regressions and **4/4** HTTPS auth regressions. Backend security/pricing/booking:
**249/249**, including 200 real Spring/PostgreSQL cases. Backend/preview production builds pass.
The real handoff uses test-only coverage, active database tariffs and deterministic routing with the
actual PriceCalculator; no paid Google calls, production activation, Booking or payment occurs.
See the linked contract for reproduction, ownership/expiry behavior, exact evidence and NOT RUN gates.

Isolated Next.js App Router implementation of the completed TAXIDO MagicPath project `467263758293696512`. The existing `../web`, Spring Boot backend, mobile applications and their pre-existing working-tree changes were not migrated or modified.

## Run locally

Use **Node 24.15.x or later in Node 24**, npm 10 or 11, and Chrome for the browser tests.

```powershell
Set-Location -LiteralPath 'C:\Users\Sebastián Šatan\source\repos\TAXIDO1.0\web'
npm ci
$env:NEXT_PUBLIC_BACKEND_ENABLED='true'
$env:TAXIDO_BACKEND_ORIGIN='http://127.0.0.1:8081' # explicit local Spring origin
npm run dev
```

Open [http://127.0.0.1:3001](http://127.0.0.1:3001). This port is independent of the old Vite application.

For the production server:

```powershell
npm run build
npm run start
```

Do not run dev and start on port 3001 simultaneously. Design preview runs only with `TAXIDO_WEB_PREVIEW=true`, `NEXT_PUBLIC_BACKEND_ENABLED=false` and `npm run dev`. Stop the owned real server before preview tests; never share a running dev/build tree.

## Source of truth and architecture

- `docs/magicpath-revisions.json` pins all 10 completed canvas revisions. Both components in the archive frame are excluded.
- Official MagicPath `get_component_code_context(componentId, revisionId)` supplied the exact editable source into isolated `.reference/<componentId>/` directories. Generated `App.tsx` and entry wrappers were **not** installed over Next.js entry files. `.reference` is temporary local staging and is ignored by Git.
- `docs/export-checksums.json` records the untouched exported files; `docs/assets.json` records public source URLs and SHA-256 hashes. There are 11 unique local assets, including the exact Lato font files and 3D auth illustration.
- `src/app`: server-rendered pages, metadata, root layout and real file-based routes.
- `src/components/design`: shared exported forms, route controls, progress bars, SVG map, illustrations, driver contact and cookie banner. The original layout classes and presentation CSS are retained.
- `src/features/screens`: page-specific JSX extracted from each screen's pinned revision, not a screenshot recreation.
- `src/features/experience`: shared in-memory booking/UI state across App Router navigation. Credentials are never stored in localStorage/sessionStorage.
- `src/components/layout`: shared navigation, server-rendered page headings/footer and cookie integration.
- `src/styles`: source CSS in the export dependency order. The six polished source screens retain their own styles via a zero-specificity scope; older duplicated designs embedded inside other exports do not override the selected completed screens.
- `src/lib/api`: Spring contract types, same-origin cookie/CSRF transport and prepared feature adapters. Next.js contains no replacement backend or separate authentication provider.

Dimensioned images use Next/Image with the original source bytes, styles and proportions; fonts and assets are local. The SVG artwork, colours, spacing, copy and responsive breakpoints come from the export. Framework adaptations include SSR-safe cookie initialization, semantic Next links, strict types, and route-derived auth/legal/booking/detail state.

## Routes

| Screen/state | Route |
|---|---|
| Landing | `/` |
| Route entry / ride selection | `/jazda`, `/jazda/vyber` |
| Confirmation and payment | `/jazda/potvrdenie` |
| Login / registration | `/prihlasenie`, `/registracia` |
| Email verification | `/overenie-emailu` |
| Password reset request / confirmation | `/obnova-hesla`, `/nove-heslo?token=…` |
| Active ride | `/aktivna-jazda` |
| Ride history / illustrative detail | `/moje-jazdy`, `/moje-jazdy/1`, `/moje-jazdy/2`, `/moje-jazdy/3` |
| Account | `/ucet` |
| Driver information | `/pre-vodicov` |
| Help | `/pomoc` |
| Terms / privacy / cookies | `/pravne`, `/pravne/sukromie`, `/pravne/cookies` |

The three detail IDs refer to the **existing illustrative MagicPath records**, not backend booking UUIDs. Invalid detail IDs return 404. Hashes are used only for landing-page section anchors, never application routing. Browser back/forward and nested refresh are supported. Booking state survives client navigation and intentionally resets to the source defaults on full reload; no sensitive booking/contact draft is persisted.

## Backend integration boundaries

`NEXT_PUBLIC_BACKEND_ENABLED=true` and an explicit `TAXIDO_BACKEND_ORIGIN` are required for real dev, build and startup. Missing/false backend mode fails closed. Design-only `next dev` preview requires both `TAXIDO_WEB_PREVIEW=true` and backend=false; its API rewrites are disabled and its UI is visibly labelled. `next build` and `next start` reject that preview opt-in.

To enable verified Spring **authentication** adapters, copy `.env.example` to `.env.local` (without overwriting an existing file), set:

```dotenv
TAXIDO_BACKEND_ORIGIN=http://127.0.0.1:8081
NEXT_PUBLIC_BACKEND_ENABLED=true
```

Restart dev, or rebuild before `npm run start`: `NEXT_PUBLIC_` values are compiled into the client. Only the reviewed literal auth/profile paths and `/api/v1/public/ride-options` in `next.config.ts` are rewritten to Spring; there is no generic API proxy. Cookie flags, names, paths, session issuance, authorization and CSRF enforcement remain owned by Spring; they are not rewritten. Production requires the existing HTTPS/cookie deployment setup. For local HTTP, use the backend's documented `local` profile, loopback bind and `taxido.identity.web.development-http` configuration; this application does not weaken those settings.

| Capability | Implementation/status |
|---|---|
| Password login, current session, refresh, logout | Opt-in real HTTP adapter to `/api/v1/web/auth/*`; verified 204, fresh CSRF metadata/token, validated `/me` identity. Concurrent refresh uses one rotation. Mutations are not automatically retried. |
| Register, verify email, resend | Opt-in HTTP adapter to `/api/v1/auth/register`, `/verify-email`, `/verification/resend`. Verification does not manufacture a logged-in session. Name-to-profile mapping remains pending; registration DTO accepts email/password only. |
| Password reset request/confirm | Opt-in HTTP adapter to `/api/v1/web/auth/password-reset/*`. Confirmation requires the actual email token. |
| Google login | Opt-in capability check and Spring-owned authorization start; no Google credentials or replacement OAuth implementation in Next. Actual provider/callback deployment is not live-verified. |
| Customer profile | Existing account form loads, explicitly creates and updates the real profile with strict DTO/input validation and session/CSRF protection. See [WEB-NEXT-02 evidence](../docs/development/web-next-customer-profile.md). |
| Route selection, Maps and Places | Real mode uses one validated in-memory route draft, explicit manual coordinates/GPS and opt-in Google Maps/Places UI Kit. Provider configuration is disabled by default; see below. |
| Anonymous ride estimates | Real-mode selection explicitly requests `/api/v1/public/ride-options` with omitted credentials. Four typed category outcomes, server-only prices/metrics, expiry and availability semantics are integrated; see WEB-NEXT-03B1-B below. The backend operation remains disabled by default. |
| Authenticated quotes, booking creation/cancel, history, live tracking | Pending UI integration. Verified coordinates or an anonymous estimate do not constitute an offer, reservation or booking. No authenticated quote/booking request is sent by the route editor. |
| Card payment, paid receipts, driver ratings/contact, support delivery, driver onboarding | Source-labelled prototype UI only. Existing booking API accepts `CASH`; this app does not invent card payment endpoints. |
| “Remember me” | Source preview control only. Disabled in Spring mode because existing session durations are server-owned and the login DTO has no remember-me field. |
| Cookies and legal content | Source information banner with local preference persistence and SSR-safe hydration. No analytics added. Legal copy is still the approved prototype copy and requires a deployment-specific content review before public launch. |

Backend sources inspected: `WebIdentityController`, `IdentityController`, `PasswordResetController`, `GoogleAuthenticationController`, `GoogleOidcFlow`, `SecurityConfiguration`, `WebCookiePolicy`, `CustomerController`, `QuoteController`, `BookingController`, and associated product/API documentation. No Java source, backend settings, database or credentials were changed.

## Verification

### Real route selection and Google configuration

With `NEXT_PUBLIC_BACKEND_ENABLED=true`, `/jazda` starts empty. Landing labels remain unverified text. Editing a label or coordinate invalidates that point immediately; swap moves the complete points. Both endpoints must be explicitly selected/validated and numerically distinct after seven-decimal normalization, including valid `0,0`. Manual coordinates use a decimal point and at most seven decimal places. Provider/GPS numbers are range-checked before rounding. The draft lives in the existing ExperienceProvider, survives client back/forward navigation and resets on reload or session generation changes. Nothing is persisted in browser storage or account preferences. Every route change clears the future quote reference.

GPS is one explicit `getCurrentPosition` request per button click, with a 10-second timeout, no cached reading and a maximum accepted accuracy radius of 100 m. Denial, unavailable/timeout and inaccurate readings leave existing valid choices intact. There is no automatic request, watchPosition or background tracking.

`public/map-config.json` is served at `/map-config.json`; its committed default has `enabled:false`. A route screen in real mode fetches it with no-store and omitted credentials. Only a complete explicitly enabled config lazily imports the official `@googlemaps/js-api-loader` 2.1.3 runtime. Required fields:

```json
{"enabled":true,"provider":"google","browserApiKey":"<restricted browser key>","mapId":"<own JavaScript Map ID>","language":"sk","region":"SK"}
```

The placeholders above are documentation, not valid runtime values. Use a browser key restricted to approved website origins/referrers and only Maps JavaScript API, Places UI Kit API and Places API (New), with quotas/billing monitoring. Use a separate project/key for authorized testing. Never add the real key to Git, permit arbitrary referrers, expose a server Google Routes key, or enable an automatic fallback provider. The browser key is public by design; a Next server action does not make it secret. A real hex JavaScript Map ID is required; `DEMO_MAP_ID` is rejected. Deploy the configuration separately from tracked source, keep the provider disabled until approved and reload the page after changing an initialized configuration. See [Google API security guidance](https://developers.google.com/maps/api-security-best-practices) and [official loader](https://github.com/googlemaps/js-api-loader).

The current PlaceAutocompleteElement uses gmp-select with event.placePrediction and fetchFields for id, formattedAddress and location. Input edits invalidate the verified point; revision/request/unmount guards reject delayed results after edits, swap, navigation, timeout and session changes. The widget remains mounted, owns its predictions/attribution, and is not inspected through Shadow DOM. A Places address label remains distinct from a raw map/GPS/manual point.

The renderer derives labelled A/B draggable markers from the draft, supports pickup/destination clicks and keyboard-center selection, fits server-provided Google geometry and disposes owned resources on unmount. Raw map points are not reverse-geocoded into invented addresses. Expanded-map selection stages a point until confirmation and supports Escape/cancel with focus return. The desktop layout keeps a compact form beside a large map; below 1024 px the form comes first. Advanced coordinates and one-shot GPS remain under “Ďalšie možnosti”. “Zobraziť jazdy” explicitly navigates and requests one estimate; errors/expiry require explicit retry. Category selection hands off through PendingRide, login, an owned quote and price acceptance. New bookings remain CARD/PaymentIntent-only and require the existing private GoPay capability; historical CASH is read-only. No provider or checkout is enabled by these presentation changes.

`tests/backend-contract/route.spec.ts` uses a deterministic Google public-API fixture, blocks unexpected external calls and asserts no quote/booking POST. This verifies integration behavior, not real Google renderer/data/billing access. The original WEB-NEXT-03A checkpoint below did not run live Google. Newer opt-in Demo Key evidence is recorded separately in [WEB-MAP-REVIEW-01](../docs/STATUS.md#web-map-review-01) and [WEB UX/UI refactor](../docs/STATUS.md#web-ux01); none authorizes paid APIs or production activation.

WEB-NEXT-03A verification on 2026-11-01, Node 24.22.1:

| Check | Result |
|---|---|
| Typecheck, ESLint, preview/backend production builds | PASS |
| Unit tests, including route draft/config/Places/GPS | PASS 33/33 |
| Preview browser regressions | PASS 8/8 |
| Mocked route/provider browser scenarios | PASS 14/14 |
| Existing mocked auth/profile and real HTTP proxy fixture | PASS 9/9 |
| Existing real Spring/PostgreSQL auth/profile scenarios | PASS 8/8 |
| Existing local HTTPS nginx/Next/Spring gate and nginx syntax | PASS 4/4 |
| Authorized live Google smoke | NOT RUN |

All selected Playwright configurations disable screenshots, video and traces. Initial route-test selector ambiguity was corrected by targeting the form alert rather than Next's route announcer. The isolated live fixture initially required starting Docker Desktop; its disposable database was then created fresh. No existing database or production configuration was changed.

### Commands and existing regressions

```powershell
npm run typecheck
npm run lint
npm test
npm run build
npm run test:browser
```

Browser tests target the default **preview** build at port 3001 and use Chrome. They cover 20 URLs at desktop/mobile dimensions, navigation/history, booking controls, validation, dialogs, cookie persistence, driver contact, receipt download, help/account/driver forms and accessibility basics. Screenshots, videos and traces are disabled in accordance with the repository policy.

Opt-in Spring contract browser tests use explicit intercepted responses, not real accounts or a database. Against a build compiled with `NEXT_PUBLIC_BACKEND_ENABLED=true`, run:

```powershell
npx playwright test --config=playwright.spring.config.ts
```

Stop the real server and run `node node_modules/@playwright/test/cli.js test --config=playwright.config.ts` for explicit dev-only preview tests; do not build a preview production artifact. Real Spring/profile and local HTTPS regressions use the isolated fixtures described in [WEB-NEXT-02](../docs/development/web-next-customer-profile.md), [live auth](../docs/development/web-next-live-auth-e2e.md) and [HTTPS gate](../docs/development/web-next-https-deployment-gate.md). Historical baseline results remain in `docs/verification.md`; real Google access is a separate smoke test.

To reproduce source comparisons locally, leave the exact export staging in `.reference`, run `node scripts/reference-server.cjs` on port 4174 alongside the preview build, then `node scripts/compare-browser.cjs` and `node scripts/compare-states.cjs`. If staging is absent after a clone, retrieve the pinned sources using the official MagicPath plugin first. These scripts compare DOM geometry and computed styles; they do not create screenshots or constitute user visual approval.

### Production visual regression and review gallery

Use Node 24, Python 3 and installed Chrome. From `web/`, stop other Next servers on port 3001 and build once with these PowerShell settings:

```powershell
$env:NEXT_TELEMETRY_DISABLED = '1'
$env:NEXT_PUBLIC_BACKEND_ENABLED = 'true'
$env:NEXT_PUBLIC_CUSTOMER_SSE_ENABLED = 'false'
$env:NEXT_PUBLIC_CUSTOMER_TRACKING_SSE_ENABLED = 'false'
$env:NEXT_PUBLIC_LOCAL_DEMO = 'false'
$env:TAXIDO_WEB_PREVIEW = 'false'
$env:TAXIDO_BACKEND_ORIGIN = 'http://127.0.0.1:8081'
npm run build
node node_modules/@playwright/test/cli.js test -c playwright.spring.config.ts --grep '@visual-critical'
```

The critical checks exercise real sign-in, category selection and checkout components, using isolated HTTP fixtures. Axe, focus, selected-card colors, category art geometry, current-step semantics and overflow checks run before approval. After approval, the same tests compare five reference PNGs with Playwright. Candidates use a fixed clock, Slovak locale, Europe/Bratislava timezone, DPR 1, local fonts, reduced motion and consecutive matching paints. Comparisons use Playwright's standard per-pixel threshold, zero extra differing-pixel allowance, and no masks. Captures apply `.dark` explicitly. The web has no user theme switch, and web palette testing is independent of Google basemap styling.

Run the extended audit and produce a portable ZIP in one command. Use fresh output directory names for each run. Include `--history <capture-root>` when the original local WEB-COLOR-01 evidence directories are available.

```powershell
python scripts/visual-gallery.py capture "$env:TEMP/taxido-visual-raw" "$env:TEMP/taxido-visual-gallery"
Start-Process "$env:TEMP/taxido-visual-gallery/review.html"
```

To repackage an existing capture without reopening the app, use `python scripts/visual-gallery.py export <raw-dir> <new-gallery-dir> [--history <capture-root>] [--summary <sanitized-json>]`. Use `--previous <gallery-dir>` with either command to preserve archived images and compare captures from the same route, theme, viewport and mode. Both commands validate the ZIP by extracting it to a new directory and opening its `review.html` in Chrome. The gallery manifest records source and fixture trees. The inventory includes every customer page, the custom 404, and the two non-customer endpoints. The audit varies viewport and state by risk. Full browser contracts and preview tests provide behavioral coverage for scenarios without individual images. The gallery describes original live evidence while retaining Google basemap and Places images in the original local gallery.

| Screen group | Gallery captures | Companion coverage |
|---|---|---|
| Landing, navigation, consent, help, legal, driver information and 404 | Desktop/mobile entries, expanded mobile navigation and expanded consent | `production-pages.spec.ts`, `ui.spec.ts` |
| Authentication and account | Sign-in focus and rejection, registration, verification, recovery entry, invalid reset entry, account loading/profile/settings | `auth.spec.ts`, `profile.spec.ts`, isolated `live-auth` and opt-in `auth-ux` |
| Booking, pricing and maps | Provider off/failure, Places loading and selection, expanded map, selected and keyboard-focused categories, checkout and payment states | `route.spec.ts`, `ride-options.spec.ts`, `booking-create.spec.ts`, `handoff.spec.ts` cover additional attribution, expiry, retry, GPS and payment recovery paths |
| Rides and tracking | Empty and ended sessions, populated history, ride states, cancellation confirmation, simulated tracking and rating panel | `booking-list.spec.ts`, `booking-detail.spec.ts`, `ride-detail-*.spec.ts` cover additional outages, stale reads and recovery. The illustrative receipt and trip composer belong to preview. |

Responsive capture profiles are 320×640, 375×667, 390×700–844, 430×740–844, 768×900, 1024×768, 1280×720–900, 1440×950 and 1920×1080. The suite pairs light and forced `.dark` on category and checkout examples and includes forced `.dark` account/settings. Existing tests also exercise additional dimensions, contrast pairs, hover and pressed states, reduced visibility, wrapping, and intentional inner scroll containers. Automated axe is scoped to the exercised views. Real Google renderer behavior, an exhaustive state/theme/viewport cross-product, native device testing and manual WCAG certification remain separate.

#### Owner approval and future changes

1. Review the current candidate gallery, including all five references in `candidate-baseline/`, and record explicit owner approval against the source tree. Historical comparisons are context and may use different fixtures and viewports. Store them with the gallery.
2. Generate the five candidates on the target runner platform using the recorded Chrome major version and bundled fonts. Use Ubuntu 24.04 for the CI baseline. Copy the five approved PNGs into `web/tests/visual-baselines/linux/` and save `candidate.json` there as `approval.json`. Set `"status": "Approved"` and record approver, date and the approval reference in a non-empty `decision` string. For optional local comparisons, use the matching `win32/` or `darwin/` directory and capture on that platform.
3. Rerun the critical command with capture disabled. Review and version the PNGs and approval metadata together. A registered reference must exist and match. Repeat the candidate and approval procedure for intentional changes, keeping previous reference versions in Git history.
4. On a CI mismatch, download the UI failure artifact and inspect actual, expected and diff PNGs alongside the report and checkout SHA. Reproduce on the baseline platform. Fix unintended changes in the source. For intended changes, run the extended capture to generate a new candidate while the approved references remain in place. Capture mode runs the behavioral checks and writes candidates without comparing or updating the approved references. Ordinary CI always uses comparison mode. Full galleries, candidate PNGs, raw runs and failure artifacts stay outside Git and the production bundle.

The audit blocks unmatched API and external browser requests. Map scenarios use the existing deterministic SDK test double. The isolated `NextAuthBrowserFixture` gate can verify real Next/Spring/PostGIS integration separately with providers off. Use the existing [local backend procedure](../docs/development/web-next-live-auth-e2e.md) and [historical live Google evidence](../docs/STATUS.md#živý-beh-po-výnimke-vlastníka) for their respective environments. A historical harness defect counted `GetPlaceWidgetMetadata` as a Place Details operation. A future authorized live harness should distinguish it from `GetPlace`, verify the classification with offline cases, and keep the original provider limits.

### WEB-NEXT-03B1-B — anonymous ride options

Implemented against backend checkpoint `29ef991f2d7f962a6a27f6b1b9680a743d08ab92`. The implemented contract remains authoritative in [anonymous pricing and availability](../docs/architecture/anonymous-pricing-and-availability.md). No backend source, feature flag, Google configuration, credentials or deployment was changed.

In real mode, the existing route form first navigates to selection after both coordinates are explicitly verified. **Vypočítať cenu** sends one user-initiated request; **Obnoviť odhad ceny** is also explicit. Editing, expiry, network errors and rate limits never trigger automatic retries. The request contains only pickup/dropoff/stops coordinates. The existing editor has two endpoints and sends `stops: []`; the typed adapter validates up to eight optional intermediate stops, including finite/range/seven-decimal and consecutive-distinct-point policies. No new stop editor was added.

`src/lib/api/ride-options.ts` is an independent fetch adapter with `credentials: omit`, `redirect: error`, `cache: no-store`, an abort signal and a 30-second timeout. It never enters SpringClient's session, CSRF, refresh or mutation queue. The only added Next rewrite is the exact public endpoint. Request projection drops labels, IDs and internal hints. Response validation requires four unique backend categories, positive representable two-decimal EUR prices or consistent UNPRICED/null fields, verified bounded route metrics, valid timestamps with at most 120 seconds of validity (updated in 03B1-C), known availability states and `acceptanceGuaranteed: false`. Malformed success responses fail closed. Server messages, private properties and network details are not displayed.

RidePicker retains the existing components, layout, CSS and artwork. Its real-mode category map is Economy → ECONOMY, Business → BUSINESS, First Class → FIRST_CLASS, XXL → XX7. First Class reuses existing illustrative artwork; no actual driver, vehicle identity or capacity is claimed. Only validated server prices and route metrics are displayed. Route duration is explicitly labelled as travel time, never driver-arrival ETA. Availability states have separate labels; reserved CANDIDATE_DETECTED describes an observation with no acceptance guarantee and is not evidence of current backend worker health. Price and availability are exposed as accessible card descriptions, with loading/error/expiry announcements. UNPRICED cards cannot be selected.

`src/features/route/ride-options.ts` owns the in-memory request generation, abort controller, expiry timer and explicit category selection. ExperienceProvider scopes that state to the route revision, pathname, session generation/status and account identity. Scope mismatches are masked during render; cleanup and session notifications abort and erase old state. Responses are discarded even if transport ignores abort. Expiry clears prices and selection, and selection/handoff check freshness again at action time. Client validity is capped by both expiresAt and the server-issued validity interval; no route/price data is added to browser storage, URLs or logs. Existing provider/GPS route revision policies remain unchanged.

There is no default category selection in real mode. A fresh priced category must be selected before the existing login handoff (or account navigation if already signed in). Navigation/session changes erase that estimate and selection; login does not resume a booking or retain a binding fare. Confirmation/payment remains blocked, including direct URL navigation. No authenticated quote, booking, dispatch, reservation or payment call is made. A future authenticated quote must be recalculated and any changed price explicitly reconfirmed. The UI states that neither an estimate nor driver availability guarantees acceptance or reservation.

The backend's public operation is still disabled by default. A 503 PUBLIC_ESTIMATES_DISABLED is displayed explicitly. Coverage/route rejection (422), rate exhaustion (429), validation/protocol errors (400/405/413/415), other 503 failures, malformed responses and network failures have safe states without demo-price fallback. The separately labelled preview mode remains unchanged.

Verification on 2026-11-02, Node **24.22.1**:

| Gate | Result / evidence |
| --- | --- |
| Typecheck / ESLint | PASS; `npm run typecheck`, `npm run lint` |
| Unit tests | PASS **41/41**; `npm test` (33 existing + 8 public-adapter/lifecycle tests) |
| Backend-mode production build | PASS; `NEXT_PUBLIC_BACKEND_ENABLED=true npm run build` (PowerShell uses `$env:NEXT_PUBLIC_BACKEND_ENABLED='true'`) |
| Backend-contract Chrome browser suite | PASS **40/40**; 17 public scenarios plus 23 existing auth/profile/route/proxy regressions |
| Default preview production build | PASS; `NEXT_PUBLIC_BACKEND_ENABLED=false npm run build` |
| Preview Chrome browser regressions | PASS **8/8**; routes, responsive geometry, controls, hydration and accessibility |
| Real Spring/PostgreSQL public pricing, live auth/profile and HTTPS suites in this checkpoint | NOT RUN; no live-backend evidence claimed |
| Paid Google smoke / production deployment | NOT RUN |

The browser contract suite uses deterministic intercepted API responses and a real loopback HTTP server through the actual Next rewrite. Both verify cookie/Authorization/CSRF omission. Fixture prices and metrics deliberately differ from preview values so preview fallback cannot satisfy assertions. Tests cover all four categories, UNPRICED/empty results, unknown/reserved availability, explicit login selection, disabled/rate/protocol/coverage/network failures, expiry, delayed responses after editing/navigation/logout/account switch, and no automatic auth recovery on public 401. Mobile card geometry and scoped Axe checks pass. This is not a Spring/PostgreSQL or real Google test.

Run against the backend-mode production server at 127.0.0.1:3001:

```sh
node node_modules/@playwright/test/cli.js test --config=playwright.spring.config.ts --output=../backend/target/public-web-final-artifacts
```

Then stop that server, rebuild preview mode, and run:

```sh
node node_modules/@playwright/test/cli.js test --config=playwright.config.ts --output=../backend/target/public-web-preview-artifacts
```

Use the project's required Node 24 runtime. All selected browser configurations keep screenshots, video and tracing off. Logs/output are ignored under `backend/target/public-web-*`. An initial browser invocation produced no test output while logs were open inside Playwright's cleanup directory; it was stopped and rerun with the separate output directories above. The initial completed contract run had 37 passes and two test failures (an ambiguous multi-card locator and an inconsistent rate-limit fixture); both were corrected, and the complete final suite passed. No gate was relaxed. Pre-existing generated next-env.d.ts changes and unrelated working-tree modifications were preserved and excluded from the checkpoint.

### WEB-NEXT-03B1-C — configurable lifetime and actual Spring E2E

Baseline `f73652e56e724c25fbc41278517fff62483e43d6`. Current anonymous price validity defaults to **90 seconds**, configured only on Spring with `TAXIDO_PUBLIC_ESTIMATES_TTL=PT90S` (`taxido.pricing.public.ttl`). Values must be positive, at most 120 seconds and use microsecond precision; invalid configuration fails startup. This variable does not enable the public feature. Every response is capped by the earliest selected tariff expiry, including a shorter remaining tariff lifetime. Authenticated quote TTL, provider limits, disable switch, authorization and CSRF policy are unchanged.

The runtime adapter accepts server lifetimes up to 120 seconds; it does not enforce a five-second limit or manufacture a local 90-second price. RideEstimates already derives its deadline from expiresAt and the server-issued interval and therefore needed no implementation change. Existing route/session/navigation/request-generation guards, action-time expiry checks and manual refresh are preserved. No request is triggered automatically by expiry. The existing two-point route editor, MagicPath layout, CSS and artwork are unchanged.

**Availability is a snapshot, not a 90-second promise.** Real-mode cards now say “Pri výpočte” and the explanation distinguishes price validity from availability. All states remain typed and unchanged; reserved CANDIDATE_DETECTED is presented as a historical candidate observation without current availability confirmation. The backend still never emits that positive state without authoritative readiness support. There is no new availability cache, monitoring service, driver reservation, login-handoff implementation, authenticated quote, booking or payment behavior.

Actual live verification uses `playwright.public-rides.config.ts` and `tests/public-rides-live/ride-options.spec.ts` against the explicit isolated public mode of NextAuthBrowserFixture. Requests pass through real HTTPS nginx → production Next exact rewrite → Spring Boot → PostgreSQL **17.11**, with a deterministic routing provider and test clock. No public API response is intercepted. The fixture seeds supported database tariffs; the actual PriceCalculator and regional SQL selection produce 18.45/24.60/36.90/49.20 EUR for its 10 km route. These are test prices, not production tariffs or frontend fallback values.

Run `ops/staging/Run-NextHttpsGate.ps1 -ConfirmIsolated -PublicRideOptions -PrivateDirectory <new-ASCII-protected-directory> -Node <absolute-Node24-path> -Nginx <absolute-nginx-path>` from the repository root. The same runner without `-PublicRideOptions` executes the existing HTTPS auth gate separately. Detailed commands, isolation, evidence and operational boundaries are in the [architecture document](../docs/architecture/anonymous-pricing-and-availability.md#web-next-03b1-c--price-lifetime-and-real-e2e-2026-11-02).

Final C results on 2026-11-02:

| Check | Result |
| --- | --- |
| Real public Next/Spring/PostgreSQL browser E2E | **6/6 PASS**; four actual category prices, 90-second TTL, two-second tariff cap, manual refresh, stale response, credentials omission, no business writes and security rejections |
| Existing real HTTPS/nginx auth E2E | **4/4 PASS**; real secure cookies/refresh/logout/CSRF/forwarding, separate pricing-disabled fixture |
| nginx -t | **PASS** in both live gates |
| Targeted backend tests | **249/249 PASS**; 200 real Spring HTTP/PostgreSQL cases + 49 unit/mock/source cases |
| Frontend unit / typecheck / ESLint | **42/42 PASS**, typecheck and lint PASS on Node 24.22.1 |
| Contract browser regressions | **40/40 PASS**, mock API/provider + HTTP fixture, not Spring |
| Preview browser regressions | **8/8 PASS** |
| Production builds | **PASS** in backend and preview modes |

Browser time is advanced deterministically to test 90-second expiry; a server test clock verifies actual tariff-expiry SQL selection. Controls/ready credentials are private and loopback-only; admission limits remain enabled, with no counter reset or bypass. Logs/output for ordinary checks are ignored under backend/target/public-ttl-*; live runner artifacts stay outside Git in protected directories. Screenshots, videos and traces are off. The generated next-env.d.ts user changes and all unrelated working-tree changes remain excluded.

No production activation or paid Google smoke was performed. The public live fixture uses the required forwarding strategy **none**; the separate existing HTTPS auth fixture uses **framework**, with public pricing disabled. The current staging framework-forwarding setup is still rejected when public pricing is enabled. An approved combined production client-address/proxy boundary, single-instance/edge quota verification, public PKI/deployment checks and trustworthy dispatch-worker health remain release blockers. Full backend verify, separate HTTP live-auth/profile and mobile suites were not rerun in this checkpoint. No advance to WEB-NEXT-03B2.
