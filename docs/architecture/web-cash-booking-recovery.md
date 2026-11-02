# WEB-NEXT-04A — CASH Booking creation and recovery

Baseline: `71b37e4ef2c49a0de1f2a807e5d22b0a90461b34`, dev. This checkpoint connects the
existing accepted PriceQuote to the existing Booking API. No BookingService, production pricing,
database schema, dispatch, Android, card gateway or geographic coverage changes are introduced.

## Explicit creation

The B2 price acceptance remains a separate, non-mutating frontend action. Only **Vytvoriť objednávku ·
CASH** starts creation. BookingCreation requires the current verified CUSTOMER, the same accepted
quote owner and a still-valid quote. It reads the existing customer profile through customerApi before
allocating a key. Missing/invalid profile cannot create a Booking. The UI links to the existing account
profile flow; navigation discards the memory-only quote as before, so the customer explicitly selects
the route and obtains/accepts a new quote afterwards. No alternate profile editor or login scheme exists.

For a valid profile, the client computes the financial binding, generates one crypto.randomUUID(),
writes the recovery record to sessionStorage and verifies its exact read-back **before** POST. Storage
failure blocks POST. Single-flight state is entered before asynchronous profile work, and the button
also rejects the second click of a double-click. There is no automatic create/replay retry.

The exact request is:

```http
POST /api/v1/bookings
Content-Type: application/json
Idempotency-Key: <original generated UUID>
X-XSRF-TOKEN: <server-issued token>

{"quoteId":"<accepted quote UUID>","paymentMethod":"CASH"}
```

No price, route, provider, driver, vehicle, account, customer or status field is sent. SpringClient's
existing cookie transport, session lock, actual `/me` owner check, CUSTOMER role and CSRF checks remain.
The only client extension is a validated optional Idempotency-Key, permitted exclusively for POST
`/api/v1/bookings` and constrained to the backend's 16–128 ASCII `[A-Za-z0-9_-]` contract. It is not a
generic caller-controlled header map. Initial creation also checks acceptance/expiry at the mutation
boundary; backend locking and quote expiry remain authoritative.

Next adds only collection `/api/v1/bookings` and a detail path whose single parameter must match a UUID.
There is no `/api/**` wildcard and no cancel, dispatch or administrative rewrite. Query strings for
the existing scope/limit/cursor contract pass through the collection rewrite to server validation.

## Response and displayed result

The existing HTTP 201 BookingView contains bookingId, customerId, quoteId, status, CASH, createdAt,
optional arrivedAt/startedAt/completedAt/abortedAt, contact, price and ordered stops. The runtime adapter
checks UUIDs, supported status/category, EUR, cent-precision net/VAT/gross consistency, bounded valid
coordinates and contiguous PICKUP/VIA/DROPOFF stops (2–10), and lifecycle timestamp order/presence.
Contact schema is validated but projected away; it is not stored in client recovery or displayed here.

The accepted quote is bound to returned quoteId, customerId, tariff id, category, currency and all three
monetary totals. A SHA-256 digest of those financial identifiers/cents supports this validation after
reload without persisting the quote or route. The digest is a consistency check, **not** an authorization
credential or a replacement pricing algorithm. Every result still requires current server ownership.

Receipt validation alone does not show confirmation. The client records its known bookingId, then GETs
the current detail and validates it before displaying success. This also applies to idempotent replay:
the historical receipt may say SEARCHING while the current GET says CANCELLED. Only the GET status is
displayed. The UI shows bookingId, status as of that GET, server gross price and CASH. SEARCHING expressly
does not prove an active dispatch worker or assigned driver. No driver name, plate, ETA or GPS is invented.
There is no polling, cancellation UI or redirect to the old MagicPath active-ride simulation.

## Recovery record and retention

Storage key: `taxido.booking-recovery.v1`, with at most four account slots in the current tab.
Each live record contains only:

- accountId, customerId and quoteId;
- original random idempotencyKey and paymentMethod=CASH;
- client createdAt, state=pending/known and financial digest;
- bookingId only when obtained from a validated server response.

There are no credentials, contacts, phone numbers, addresses, coordinates, full quote/booking snapshots
or plaintext price in storage. The schema, size (8 KiB maximum), UUIDs, dates, states and allowed fields
are validated. Retention is **24 hours**, checked on access; expired live identifiers/key are replaced
by an account-scoped expired marker. Malformed storage becomes a non-personal blocked marker. These
small markers remain until tab closure or resolved cleanup so expiry/corruption never becomes a false
"no operation" after reload. The browser cannot guarantee physical deletion while a tab is suspended.
Unresolved slots are not evicted to admit a fifth account; allocation fails closed.

Logout, session-generation changes and account switching abort requests and erase private RAM state.
Minimal recovery metadata remains inert, separated by account, until expiry/tab closure. Only a newly
verified CUSTOMER session for its original account can load or use it. This preserves the original key
across reauthentication while granting no access to another account. List/detail reads check the actual
cookie owner and generation, and their validated result must match the original customer/financial binding.
No stored record itself authorizes an API operation.

After a confirmed fresh GET, **Začať nový samostatný výber jazdy** is an explicit different intent: it
removes that account's resolved record and resets PendingRide/RouteDraft. It does not cancel the old
Booking. An unresolved record cannot be discarded by ordinary navigation or replaced by a new key.

## Read-first recovery and explicit replay

On reload, the verified account sees recovery, never cached success; no POST runs automatically.
After a failed/uncertain create acknowledgement the client first attempts bounded read-only discovery.
If bookingId is known it uses GET `/api/v1/bookings/{id}`. Otherwise it searches ACTIVE then HISTORY,
with `limit=50`, at most three cursor pages per scope (300 items total), stops on a matching quoteId,
and loads the current detail. Repeated/invalid cursors, malformed data, 404/403, timeouts and exhausted
discovery remain uncertain. Even an exhausted empty scan is not proof of absence: requests and lifecycle
transitions can race, and the scan is intentionally bounded. Reads never reserve capacity or invoke routing.

The user can explicitly recheck via GET or explicitly repeat the **original** CASH confirmation. Replay
uses the same stored quoteId/key/payload, including after quote expiry: only the backend can decide
whether the earlier transaction completed. No replacement key or new quote is generated for this retry.
A historical HTTP 201 replay receipt is always followed by current GET validation. A changed payload
with the same key is still server 409 IDEMPOTENCY_CONFLICT. No backend idempotency or immutable snapshot
rules are modified; DB UNIQUE quote_id remains the final duplicate protection.

Uncertainty is explicit and blocks a replacement create. Expired/corrupt/unavailable recovery data may
require support/manual server reconciliation; the UI does not pretend the old Booking never existed.
Manual clearing of browser data, tab closure, power-loss durability and another device are outside the
same-tab sessionStorage guarantee. A lost create response can leave a real Booking; it is never treated
as a failed transaction merely because the quote later expires.

## Isolated verification

The new runner option is test-only:

```powershell
.\ops\staging\Run-NextHttpsGate.ps1 -ConfirmIsolated -PublicRideOptions -BookingCreation `
  -PrivateDirectory C:/Temp/taxido-04a-booking-final -Node <absolute-Node24-path> -Nginx <absolute-nginx-path>
```

Use a new ASCII private directory, Node 24.22.1, Java 21, Docker Desktop Linux engine and nginx 1.28.3.
It starts actual HTTPS/nginx → production Next exact rewrites → Spring Boot → disposable PostgreSQL 17.11.
Routing, coverage and active tariffs are the existing isolated deterministic fixtures; PriceCalculator,
profile creation, login, Booking transactions, list/detail and idempotency are real. Private loopback
controls require a random key in the ACL-protected fixture directory. Fault injection loses a successful
201 response only **after** the real transaction commits, and can temporarily fail reads. A controlled
state transition uses the real BookingService with a real existing fixture CUSTOMER session, solely to
prove historical receipt versus current GET behavior. No cancel endpoint/UI is added to the web.

Counters verify Booking/stops/audit/idempotency cardinalities, permanent quote uniqueness and exact
booking quote_snapshot equality with the persisted pricing_quote snapshot. No real Google traffic or
production/staging database is used. Screenshots, traces and videos remain disabled. Credentials and
test certificates stay outside Git; ready files and owned processes/containers are cleaned by the runner.

Backend regression command from backend/:

```powershell
.\mvnw.cmd -B -ntp '-DargLine=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-public-ttl-java' '-Dtest=BookingCreationIntegrationTest,BookingListIntegrationTest,BookingStateIntegrationTest,BookingReceiptIntegrityIntegrationTest,PricingIntegrationTest,WebAuthenticationIntegrationTest,RefreshSessionIntegrationTest,ModuleBoundaryTest' test
```

Frontend commands from web/ on Node 24: `npm run typecheck`, `npm run lint`, `npm test`, `npm run build`.
Backend-mode contract browser tests require NEXT_PUBLIC_BACKEND_ENABLED=true, rewrite origin
http://127.0.0.1:8081, Next on 3001 and `node node_modules/@playwright/test/cli.js test --config=playwright.spring.config.ts`.
Preview requires a separate NEXT_PUBLIC_BACKEND_ENABLED=false build and
`node node_modules/@playwright/test/cli.js test --config=playwright.config.ts`. Stop the owned server
before switching builds. Existing HTTPS handoff/public/auth regressions use the same runner with
`-RideHandoff -PublicRideOptions`, `-PublicRideOptions`, and neither switch respectively.

No progress to 04B or production rollout is included. Approved Bratislava coverage, commercial tariff
approval, combined proxy/client-address and quota/topology gates, public PKI and dispatch readiness remain
operational release conditions. Anonymous production pricing stays disabled by default.

### Executed evidence — 2026-11-02

| Gate | Result | Evidence / distinction |
| --- | --- | --- |
| Frontend unit | 111/111 PASS | Node fixtures; no live backend |
| Typecheck / ESLint | PASS / PASS | `npm run typecheck`; `npm run lint`, zero warnings |
| Contract browser | 64/64 PASS | Chrome, production backend-mode Next, mocked HTTP contracts |
| Preview browser | 8/8 PASS | Preview fixtures; no live backend |
| Production builds | backend / preview PASS | `NEXT_PUBLIC_BACKEND_ENABLED=true` and `false` |
| CASH HTTPS E2E | 8/8 PASS | `C:/Temp/taxido-04a-booking-final`, real Spring/PostgreSQL 17.11 |
| Existing handoff HTTPS | 6/6 PASS | `C:/Temp/taxido-04a-handoff`, real Spring/PostgreSQL |
| Existing public HTTPS | 6/6 PASS | `C:/Temp/taxido-04a-public`, real Spring/PostgreSQL |
| Existing auth HTTPS | 4/4 PASS | `C:/Temp/taxido-04a-auth`, real Spring/PostgreSQL |
| Backend regression | 335/335 PASS, zero skipped | 271 Spring/PostgreSQL, 50 PostgreSQL SQL integrity, 14 source/module checks |

Backend counts by class: BookingCreationIntegrationTest 49, BookingListIntegrationTest 28,
BookingStateIntegrationTest 43, BookingReceiptIntegrityIntegrationTest 50, PricingIntegrationTest 90,
WebAuthenticationIntegrationTest 30, RefreshSessionIntegrationTest 31, ModuleBoundaryTest 14.
The 50 receipt integrity cases exercise real PostgreSQL constraints/privileges without a Spring context.
Database error coverage injects repository failures inside real PostgreSQL-backed Booking transactions
and verifies rollback; it does not kill the database engine. Routing failure is also covered by the
existing real handoff gate. HTTPS uses a self-signed isolated certificate with browser test trust.

Local ignored logs: `backend/target/04a-backend.log`, `04a-unit.log`, `04a-contract-browser.log`,
`04a-booking-final.log`, `04a-handoff.log`, `04a-public.log`, `04a-auth.log`. Preview evidence is
`04a-preview-build.log` and `04a-preview-browser.log`; typecheck/ESLint logs are `04a-typecheck.log`
and `04a-lint.log`. Private directories contain the associated build and fixture logs.
The first attempt was blocked by stopped Docker;
a transient Windows generated Next type-file read failed on another attempt, and a fixture save-button
selector was corrected before the successful gate. No failing assertion was disabled or weakened.

NOT RUN: paid Google calls, production/staging smoke or deployment, public-CA TLS verification,
real database-engine crash/restore, multi-device recovery and 04B polling/cancel/tracking. Existing
production feature flags, tariff lifecycle and coverage remain unchanged.
