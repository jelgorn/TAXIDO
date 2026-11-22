# WEB-NEXT-03B2 — ride intent, login and authorized PriceQuote

Baseline: `96e951f8ccf00b1da2f14d31c7e603a158aa1c54`, branch dev.
This checkpoint implements anonymous selection → explicit login → explicit customer quote →
explicit frontend acceptance. It creates no Booking, payment, offer or reservation.

## Memory-only handoff

ExperienceProvider owns one PendingRide store using the existing external-store convention.
PendingRideIntent contains a random intent id, RouteDraft revision, validated pickup/dropoff,
ordered supported stops (maximum eight), backend category and original anonymous gross price/expiry
for comparison. AccountId/generation are bound only to a verified CUSTOMER session. The existing
route editor remains two-point; no stops editor is invented, but adapter/intent validation supports stops.

There is no route, quote or acceptance persistence in localStorage, sessionStorage, cookies or URL.
Full reload removes the intent. Explicit cancellation also resets RouteDraft. Editing immediately
clears the intent and aborts its request. Leaving the allowed login/confirmation path clears the intent;
Back/Forward cannot recover an old quote. Direct confirmation without account-bound context is blocked.

Anonymous continuation requires explicit category selection from a currently valid public estimate.
It creates an unbound intent and navigates to the fixed login route. Register, verify and password-reset
screens can retain that pending login in memory. Registration/verification do not authenticate or
create a quote. A Google redirect/full reload may safely discard the intent; capability validation
and the existing fixed return path remain, with no untrusted returnTo URL or new persistence.

Only the form's explicit PendingRide.login call authorizes the **next exact session generation**
to preserve RouteDraft. The normal WebSession login must finish cookie authentication, renewed CSRF
and verified `/me`; CUSTOMER is required. Only then is the intent bound to accountId/generation and
confirmation opened. Failed or DRIVER-only login clears the intent without navigating to confirmation.
Failure from an older login cannot clear a newer intent. Existing authenticated CUSTOMERs go directly
to confirmation; no extra account-screen/login detour is required.

WebSession itself is unchanged. Logout, multi-tab changed/logout, account switch, refresh and all
unexpected session transitions erase intent, quote and acceptance and retain RouteDraft reset protection.
Even same-account refresh deliberately requires a new selection; the login exception is not a general
generation exemption. Normal account login still follows the account flow. BroadcastChannel,
navigator.locks, refresh coordination and actual cookie-owner verification remain active.

## API contract and ownership

The sole added Next rewrite is exact `/api/v1/quotes`; no wildcard, quote-id, Booking or admin rewrite
is added. Only **Overiť aktuálnu cenu** triggers the existing HTTP POST:

```json
{
  "pickup":{"latitude":48.1,"longitude":17.1},
  "dropoff":{"latitude":48.2,"longitude":17.2},
  "stops":[],
  "serviceType":"TAXI",
  "vehicleCategory":"ECONOMY"
}
```

Coordinates are test inputs, not approved Bratislava coverage. The four supported backend categories
remain ECONOMY, BUSINESS, FIRST_CLASS and XX7. No client price, owner, provider, tariff or vehicle id is sent.

The adapter reuses SpringClient.ownedMutation: same-origin HttpOnly cookies, server CSRF metadata,
X-XSRF-TOKEN and redirect:error. Inside the existing login/logout/refresh lock, `/me` verifies the actual
cookie owner and CUSTOMER role; generation is rechecked after CSRF and response, and again after JSON
decoding. No Authorization header, authentication scheme or automatic mutation replay is introduced.
The separate public adapter still uses credentials:omit and never enters this authenticated path.

The expected response is the existing HTTP 201 PriceQuote. Runtime validation checks quote UUID, owner,
exact route/ordered stops, category/TAXI, supported active tariff metadata, finite positive bounded route
metrics, EUR, positive cent-precision gross, net/VAT consistency and increasing createdAt/expiresAt
(within the existing backend maximum of one day). It projects only needed fields; financial tariff
snapshots and provider/geographic metadata are not rendered. It never calculates prices from routing.

The request is single-flight. Changed intent/session/route/navigation aborts and invalidates it; late
responses are discarded even if fetch ignores abort. A current valid quote disables recalculation until
expiry or route change, and a double-click cannot retry a fast failure. No POST runs on mount, login
completion or expiry.
No automatic POST retry or session-refresh/replay occurs after timeout/401. An uncertain response can
leave an unused server quote; another explicit calculation may create another quote/routing request.
Validation, authorization, tariff, coverage, routing, budget and network failures cannot become acceptance.

## UI and price confirmation

Backend confirmation reuses the MagicPath panels, layout classes and vehicle artwork. It shows the
original anonymous amount/deadline only for comparison, selected category, verified new gross price
and expiry. Expiration of the captured anonymous estimate during login does not authorize charging it;
the user must request a fresh authenticated quote. Only server-issued data supplies road metrics/prices.
Route duration is explicitly not driver arrival ETA; no availability or reservation is guaranteed.

Changed prices are called out. Changed **and unchanged** quotes require explicit
**Odsúhlasiť aktuálnu cenu**. Acceptance is frontend state tied to quote/intent/account generation, with
the message “Cenu ste odsúhlasili. Jazda zatiaľ nie je objednaná.” No HTTP mutation or active-ride navigation
occurs. Backend confirmation has no card/payment action; cash is only the planned later payment method.
Headings/steps say price verification; preview behavior and active/history backend guards remain.

Expiry is checked at response, timer, focus/visibility and acceptance. A backwards browser wall-clock
change cannot extend the bounded timer. Expiry removes the usable quote/acceptance and offers manual
recalculation. The anonymous TTL remains 90 seconds (maximum 120, capped by tariff validity).
Authorized quotes retain the existing server TTL (default five minutes), immutable snapshot and
expiresAt. Tariff changes between anonymous estimate and quote legitimately produce a different amount.

## Test isolation and operations

Unit/intercepted API browser fixtures are distinguished from real backend evidence. The real gate uses
a production Next build → exact rewrite → local HTTPS/nginx → Spring Boot → disposable PostgreSQL 17.11,
real CUSTOMER credentials, secure cookies, real active DB tariffs and PriceCalculator. Routing is a
deterministic 10 km/600 s fixture using the actual PilotCoverage parser and explicitly test-only cells.
No API response is intercepted in this gate and no Google internet/billing is used.

Private loopback controls use a random key and fresh ACL-protected directory. They can retire/replace
a test tariff, advance the fixture clock, delay a real response or inject a routing failure. Between
handoff test cases the fixture identity_rate_limit table is reset for independent login scenarios,
as in existing integration tests. Public admission budgets stay enabled and are never reset.
Production limits are unchanged. Screenshots/video/traces are off; credentials/certificates stay outside Git.
Backend modifications are confined to test fixtures/resources, not production services or schema.

From repository root, with Node 24.22.1, Java 21, Docker Desktop and nginx 1.28.3:

```powershell
.\ops\staging\Run-NextHttpsGate.ps1 -ConfirmIsolated -PublicRideOptions -RideHandoff -PrivateDirectory C:/Temp/taxido-b2-handoff-final -Node <absolute-Node24-path> -Nginx <absolute-nginx-path>
.\ops\staging\Run-NextHttpsGate.ps1 -ConfirmIsolated -PublicRideOptions -PrivateDirectory C:/Temp/taxido-b2-public-final -Node <absolute-Node24-path> -Nginx <absolute-nginx-path>
.\ops\staging\Run-NextHttpsGate.ps1 -ConfirmIsolated -PrivateDirectory C:/Temp/taxido-b2-auth-final -Node <absolute-Node24-path> -Nginx <absolute-nginx-path>
```

Directories must be new. Flags do not deploy to staging/production. The public fixture retains forwarding
strategy none; the separate pricing-disabled auth regression retains framework forwarding.

From backend/:

```powershell
.\mvnw.cmd -B -ntp '-DargLine=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-public-ttl-java' '-Dtest=PublicRideOptionsServiceTest,PublicDriverAvailabilityTest,PublicRideOptionsFilterTest,PricingIntegrationTest,WebAuthenticationIntegrationTest,RefreshSessionIntegrationTest,BookingCreationIntegrationTest,ModuleBoundaryTest' test
```

From web/ on Node 24: `npm run typecheck`, `npm run lint`, `npm test`, `npm run build`.
Contract browser tests use a NEXT_PUBLIC_BACKEND_ENABLED=true build with TAXIDO_BACKEND_ORIGIN=http://127.0.0.1:8081,
Next on 3001 and `node node_modules/@playwright/test/cli.js test --config=playwright.spring.config.ts`.
Preview uses a separate NEXT_PUBLIC_BACKEND_ENABLED=false build and
`node node_modules/@playwright/test/cli.js test --config=playwright.config.ts`. Stop the owned server
before switching builds.

## Executed verification — 2026-11-02

| Gate | Result | Evidence |
|---|---|---|
| TypeScript / ESLint | PASS / PASS | `npm run typecheck`, `npm run lint`; Node 24.22.1 |
| Frontend unit tests | **77/77 PASS** | `npm test`; 42 prior + 35 new cases; no live Spring |
| Backend security/pricing/booking regressions | **249/249 PASS**, 0 failures/errors/skips | Maven command above; 200 real Spring/PostgreSQL cases + 49 unit/mock/source cases |
| Contract browser regressions | **55/55 PASS** | `playwright.spring.config.ts`; intercepted API/provider and loopback HTTP fixture, not Spring E2E |
| Preview browser regressions | **8/8 PASS** | `playwright.config.ts`; existing preview navigation, design, accessibility and zero backend integration |
| Real quote handoff HTTPS E2E | **6/6 PASS** | `C:/Temp/taxido-b2-handoff-final-v3`; actual nginx/Next/Spring/PostgreSQL 17.11, deterministic routing |
| Existing public HTTPS E2E | **6/6 PASS** | `C:/Temp/taxido-b2-public-final`; actual public prices, 90 s TTL, tariff cap, credentials omission, stale response, no business writes |
| Existing auth HTTPS E2E | **4/4 PASS** | `C:/Temp/taxido-b2-auth-final`; real cookie login/refresh/logout, CSRF, forwarding/origin/allowlist regressions |
| Production builds | PASS | Backend-mode origins 18160 and 8081, plus separate preview-mode `npm run build` |
| nginx syntax | PASS | Each real HTTPS gate validates its rendered configuration |
| Scoped diff check | PASS | Unrelated working-tree modifications excluded |

The 200 backend Spring/PostgreSQL cases are PricingIntegrationTest (90), BookingCreationIntegrationTest
(49), WebAuthenticationIntegrationTest (30), RefreshSessionIntegrationTest (31). The remaining 49 are
PublicRideOptionsServiceTest (6), PublicDriverAvailabilityTest (2), PublicRideOptionsFilterTest (27),
ModuleBoundaryTest (14). Browser E2E runs are separate, not part of the 249 count. Repeated runs are not
added to test totals. Ordinary logs and browser results remain ignored under backend/target/b2-*.

The real handoff verifies an anonymous route/category, expired original estimate during login, genuine
CUSTOMER cookie login, exact owned POST quote, real PriceCalculator result and explicit acceptance.
A fixture tariff replacement changes 18.45 EUR to 24.60 EUR; both are real server-calculated **fixture**
amounts, not commercial pilot prices. Quote expiry is tested with browser/server clock advancement and
manual recalculation to a new quoteId. Delayed real responses are discarded after Back/Forward/reload;
failed login and DRIVER-only login cannot bind a ride; cross-tab logout erases the quote. CSRF and
anonymous mutations remain rejected, routing failure is not replayed, and a double-click yields only
one authenticated quote operation. Quote creation increments pricing_quote as intended, while Booking,
dispatch_offer and capacity reservation counts remain unchanged. Routing observes no DB transaction.

Contract fixtures additionally test malformed/wrong-owner/expired quote data, network errors,
401/403/409/422/429/503, unchanged-price acceptance, registration/verification return to login, account
switches and mobile checkout overflow/accessibility. Unit tests cover all four quote categories,
ordered stops, monetary/timestamp/owner/route/category validation, session exceptions and stale login/
quote completion, bounded timers and no mutation replay. Early fixture selector/async-wait/login-budget
issues and one transient Windows generated-file build error were resolved before final gates; no
production policy or required assertion was relaxed.

Changed application files: ExperienceProvider; new pending-ride store and quotes adapter; AuthScreen,
ConfirmScreen, RideScreen; AuthPanel, Checkout, RidePicker, BookingSteps; TaxidoFrame, PageHeading;
confirmation page metadata; exact Next rewrite. Test changes: new quote/intent unit suites and complete
quote fixture, new handoff contract/live suites and Playwright config, adjusted existing public/route
regressions, NextAuthBrowserFixture/PublicRideOptionsBrowserFixture and test-only coverage resource;
isolated HTTPS runner switch. Documentation: this file and web README. No dependencies were added.

NOT RUN: full backend verify, separate HTTP live-auth/profile suite, mobile suites, real email/Google
OAuth/provider billing smoke, public PKI, production deployment and topology/quota acceptance.
Full reload/Google redirect and unexpected refresh deliberately discard the memory-only intent.
An uncertain POST may leave an unused quote; it never creates a Booking. **Verdict: COMPLETE for B2's
isolated functional scope, not a production launch.**

Bratislava coverage/region approval, commercial tariff approval, combined production proxy/client-address
and quota/single-instance gates, public PKI, Google configuration and trustworthy dispatch readiness remain
operational blockers. Production public pricing stays disabled by default. No BookingService, pricing
algorithm, production PilotCoverage, dispatch, Android, payment gateway or DB migration changes occur.
No automatic advance to WEB-NEXT-04 is performed.
