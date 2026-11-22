# WEB-NEXT-05C — Customer ride with automatic dispatch

Verified 2026-11-03, branch `dev`, baseline/tested production source
`9838d4b70d77cabcf4535016c7c9d404cdf7309c`. The delivery commit contains this
document and its scoped fixture/UI changes; resolve its SHA with
`git log -1 --format=%H -- docs/architecture/web-customer-full-ride-e2e.md`.

## Audit and changes

AD01/AD02/AD03, Booking lifecycle and WEB-PAY-01A already implement the required
production behavior. No second matching system, migration or production dispatch
change was needed. In particular, AD03 is **not CASH-only**: its owning Booking
discovery relation includes CASH and CARD with durable authorization. The earlier
CASH-only description in the original AD03 document predates WEB-PAY-01.

The missing evidence was the combined customer-web/automatic-worker/Driver-HTTP
journey. Previous HTTPS demo payment tests created an ADMIN offer and invoked
lifecycle services through private test controls. Those tests remain useful
payment regressions, but do not prove automatic dispatch or the Driver HTTP boundary.

This change extends the existing HTTPS gate with explicit `-AutomaticRide`:

- Reuses `NextAuthBrowserFixture`, disposable PostgreSQL, existing pricing fixture
  and `MatrixHttpStub`; starts the real scheduled AD03 worker, expiration and
  reconciliation. No test invokes `process`, `evaluate` or ADMIN offer creation.
- Uses a running clock in this opt-in fixture so GPS, worker leases, provider
  deadlines and DB time agree. Existing fixed-clock gates retain their behavior.
- Bootstraps synthetic approved driver/vehicle and ADMIN credentials in the
  disposable fixture. Driver and settlement operations then use normal login and
  authorized HTTP endpoints, without seeded bearer sessions for these operations.
- Adds read-only PostgreSQL evidence of lifecycle, payment, offer creation actors
  and settlement count. Fixture classes remain outside the production JAR.
- Names the existing payment summary “Prehľad jazdy a platby (DEMO)” when the
  server confirms DEMO mode. There is no second financial summary or invoice UI.
- Lets Playwright own the contract-test production server and its teardown, using the
  existing synthetic HTTP proxy fixture on port 8081.

Pre-existing Android test/script changes, `AGENTS.md`, generated `web/next-env.d.ts`,
`docs/design/drv-qa01-driver-review.md` and untracked `web_old/` are outside this commit.

## Data flow and authority

1. CUSTOMER signs into the existing Next web over HTTPS, creates/loads the real
   profile, chooses pickup/dropoff/category and explicitly accepts a server quote.
   This gate uses synthetic coordinates and server routing fixtures; quote pricing,
   ownership, tariffs and persistence are real Spring/PostgreSQL.
2. CASH explicitly posts `/api/v1/bookings`. CARD posts `/api/v1/payment-intents`:
   server authorization must succeed before the atomic Booking/payment binding.
   REJECTED/UNKNOWN intents have no Booking and cannot enter discovery.
3. `AutomaticDispatchWorker` discovers the SEARCHING Booking through
   `AutomaticDispatchCoordination` / `AutomaticDispatchRepository` /
   `BookingDispatchDiscovery`. A future search deadline and payment readiness are
   required. Claims retain Booking locks, generation fencing and DB leases.
4. `GeographicDriverDiscovery` uses existing approved/online/account/fleet/vehicle,
   category, free capacity and fresh GPS predicates. AD02 obtains road ETA through
   the configured Matrix contract outside the business transaction. This test
   contract returns synthetic durations, not measured road/traffic quality.
5. Existing hardened SYSTEM offer creation rechecks eligibility, capacity, GPS,
   payment and claim ownership under business locks; offer/audit/workflow commit
   together. OFFERED leaves the Booking SEARCHING and reserves no accepted capacity.
6. Driver uses `GET /drivers/me/offers`, `POST .../{offerId}/accept`, then
   `POST /drivers/me/bookings/{bookingId}/arrive`, `/start`, `/complete`, all under
   `/api/v1`. This is the API consumed by Driver Android; no Driver web app is added.
7. Customer detail reads server ASSIGNED → ARRIVED → IN_PROGRESS → COMPLETED,
   actual reserved vehicle and existing owner-scoped GPS. The gate also uploads
   ride GPS through the real Driver API and verifies the customer tracking result.
8. Driver COMPLETE records completion and releases capacity; it does not settle
   payment. The real ADMIN `POST /api/v1/admin/demo-payments/{bookingId}/settle`
   explicitly records the simulated result with its idempotency key. DRIVER is denied.
9. Existing customer payment GET, history and UUID detail reload PostgreSQL state.
   The test checks the original quote's amount/currency/category/tariff against final
   detail, completion and settlement timestamps, then history/detail after a new login.

Discovery's `PaymentDispatchEligibility` exposes persisted authorization only.
Locked Booking readiness additionally calls `PaymentService.dispatchAuthorized`:
CASH is eligible; CARD requires authorization **and** an enabled isolated demo
policy. DB receipt/intent/assignment constraints independently protect the binding.
Discovery is not permission to assign, and an unbound intent is never a Booking.

## Customer behavior

Existing bounded, single-flight foreground detail polling and manual refresh remain
unchanged. SEARCHING promises no arrival; ASSIGNED displays only verified vehicle
data; ARRIVED/IN_PROGRESS/COMPLETED use server reads. Terminal states stop polling.
Account/session generations clear private results; hidden tabs pause reads.

History links to the existing ride detail for the server completion timestamp and
original price snapshot. Its existing payment summary shows CASH/CARD, factual
payment status, amount, DEMO explanation and settlement time when present. Completion
never implies payment success. Payment refresh remains explicit, without a new timer.
No PDF, Invoice API, tax receipt, download button or client-simulated transition is added.

## Isolated reproduction

Requires JDK 21, Node 24.15+ (<25), Docker, Chrome, local nginx and OpenSSL.
Use a NEW private ASCII directory outside the repository; the runner applies private
ACLs and retains logs/certificates there. Do not copy production credentials or use
a shared/production database. The fixture creates and destroys its own PostgreSQL 17.11.

```powershell
./ops/staging/Run-NextHttpsGate.ps1 -ConfirmIsolated -AutomaticRide `
  -PrivateDirectory C:/Temp/taxido-web-next-05c-auto-1 `
  -Node '<absolute Node 24 node.exe>' `
  -Nginx C:/Temp/taxido-next-https/nginx-1.28.3/nginx.exe
```

`-AutomaticRide` implies demo payments, lifecycle and public pricing fixtures.
It requires explicit HTTPS/demo opt-ins before starting the automatic fixture.
Runtime is `demo,test`, demo payment flag enabled, offers TTL 2 minutes, automatic
enabled + worker enabled, 200 ms worker/expiration/reconciliation polls, 200 ms–2 s
retry backoff and a 5 minute search deadline. The endpoint is the dynamically bound
127.0.0.1 Matrix stub with `isolated-test=true` and a nonfunctional synthetic key.
Existing default ETA/lease/response-window/capacity/budget protections are retained.
The runner restores environment and stops only its own services on exit.

Production AD03 and demo payments remain default OFF. No provider secret, production
config, deployment, Google activation or fictitious ETA fallback is introduced.
Pricing routing and Matrix are synthetic; neither contacts Google. TLS uses a
self-signed test certificate, not public PKI verification.

## Actual HTTPS evidence

**REAL_SPRING_E2E: PASS. SIMULATED_GOOGLE_MATRIX: PASS.**
HTTPS nginx → Next → real Spring → PostgreSQL 17.11: **2/2 PASS**.
The driver/admin API contexts call loopback Spring directly with normally issued
bearer tokens; the customer browser and all customer mutations use the HTTPS chain.

| Method | Real Booking UUID | Completed at (UTC) | Settled at (UTC) |
| --- | --- | --- | --- |
| CASH | `96836672-2693-404b-91d5-d56fa8f78695` | `2026-11-03T15:20:11.097Z` | `2026-11-03T15:20:11.274Z` |
| CARD | `3c2865a7-bf5d-4d6a-aac4-ad0f044d54b1` | `2026-11-03T15:20:17.710Z` | `2026-11-03T15:20:17.841Z` |

Each row ended `COMPLETED` / `DEMO_SUCCEEDED`, with exactly **1 offer, 1 SYSTEM
creation audit, 0 ADMIN creations and 1 SETTLE event**, even after ACCEPT and settlement
replays. Before ADMIN settlement, CASH remained UNSETTLED and CARD DEMO_AUTHORIZED,
with null settled_at and a real completed_at. Matrix received one call per ride
(cumulative 1 then 2). Reload and a fresh login read the same persisted results.
The disposable DB was removed after verification, not retained as a demo deployment.

Local evidence: `.cache/web-next-05c/https-auto-1.log`; protected build/Spring/nginx
logs in `C:/Temp/taxido-web-next-05c-auto-1`; per-ride
`automatic-ride-evidence.json` under its `booking-create-browser-results/`.
These generated files and credentials are not committed.

## Regression gates and recovery

Backend reports are from
real PostgreSQL/Testcontainers, not an in-memory replacement. V1–V30 migrations,
V28 payment receipts, V29 intent binding and V30 retention/grants are exercised.

| Gate | Result |
| --- | --- |
| Backend targeted unit/integration/AD02/AD03/payment/location/lifecycle | 718/718 PASS, 24 classes, zero skipped |
| Next typecheck / zero-warning lint / production build | PASS |
| Next unit | 200/200 PASS |
| Browser contracts, production build | 143/143 PASS |
| HTTPS automatic CASH + CARD | 2/2 PASS |
| Existing HTTPS demo payment/intent regressions | 4/4 PASS |

The separate default `-DemoPayments` run verifies CASH/CARD persistence plus
REJECTED/UNKNOWN intent recovery with the original lifecycle-service controls.
It proves compatibility of the shared fixture's nonautomatic mode, not automatic
dispatch; only the two `-AutomaticRide` journeys are the combined worker/Driver-HTTP
evidence. Logs: `.cache/web-next-05c/https-payments.log` and protected
`C:/Temp/taxido-web-next-05c-payments-1/`. Final static checks are
`typecheck-delivery.log` / `lint-delivery.log`; aggregate backend results are
`backend-results.json` under `.cache/web-next-05c/`.

The first backend run had 503 passes and 4 second-JVM startup failures: Java's
Windows Unix-domain socket temp path contained non-ASCII characters. This happened
before business assertions. The repeat sets inherited
`JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-next-auth-java` for
Maven and child JVMs; all four multi-JVM cases then passed. No timeout, constraint,
migration checksum, assertion or production code was weakened.

An initial browser-contract attempt used `next dev`: development remounts affected
map ownership and registration timing (133 passed, 10 failed). The runner was
corrected to own `next start` against a production build, matching these contracts'
existing verification target. The final production run supersedes that attempt;
test assertions were retained. The first production run had one simulated Places
navigation timeout (142 passed); its isolated repeat passed, followed by a complete
143/143 successful production run without code or timeout changes. Logs retain both
attempts (`contracts-final.log`, `contracts-route-repeat.log`,
`contracts-production-repeat.log`). Existing preview asset aspect-ratio/LCP warnings
are outside this change; the transient Places test timing remains a test-suite caveat.

| Required failure/recovery | Verification |
| --- | --- |
| No available driver / OFFLINE | HTTPS automatic journey starts OFFLINE, remains SEARCHING with no offer; DriverLocation operational eligibility tests exclude OFFLINE candidates |
| Stale GPS / wrong category / invalid vehicle or fleet | DriverLocationIntegrationTest; AD02 changed eligibility/GPS and locked writer races |
| DECLINE / expired offer | AutomaticOrchestrationIntegrationTest sequential decline/accept and physical offer expiry; multi-JVM scheduler decline continues to another driver |
| Two drivers ACCEPT concurrently | DispatchAcceptanceIntegrationTest: exactly one winner/reservation, competitor revoked |
| Two workers, stale lease, restart, crash during offer creation | AD03 concurrent claims, precommit rollback, lease-at-commit rejection and actual multi-JVM fencing/crash/recovery/budget tests |
| Lost ACCEPT response | Real HTTP ACCEPT replay in both HTTPS journeys; DispatchAcceptance socket-loss/concurrent retry regressions |
| Customer cancellation / expired Booking | AutomaticOrchestration cancellation and BookingState expiration/race regressions |
| CARD REJECTED/UNKNOWN, authorization/binding recovery | BookingCreationIntegrationTest: no Booking, no dispatch, explicit reconciliation, no second authorization, expiry/logout/concurrent replay and V29/V30 integrity |
| Authorized CARD discovery | New scheduled-worker HTTPS CARD journey; no ADMIN offer or direct evaluator call |
| COMPLETED before/after settlement | Both HTTPS journeys assert unsettled/authorized before ADMIN, then DEMO_SUCCEEDED; DRIVER settlement denied |
| Logout / account switch | Customer browser contracts and payment-intent/session unit tests; new-session persisted history in both HTTPS journeys |
| Duplicate Booking/offer/settlement | Unique DB binding/receipts, concurrency regressions and per-ride SQL audit/count assertions |

Backend reproduction from `backend/` (the two recorded batches cover this selection):

```powershell
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-next-auth-java'
./mvnw.cmd '-Dtest=Automatic*Test,GoogleRouteMatrixEtaTest,DriverLocation*Test,RideLocation*Test,BookingStateIntegrationTest,BookingCreationIntegrationTest,BookingReceiptIntegrityIntegrationTest,RuntimeLeastPrivilegeIntegrationTest,RideCompletionIntegrationTest,DispatchAcceptanceIntegrationTest,BookingFulfillmentIntegrationTest,BookingListIntegrationTest,DemoPaymentPolicyTest,PaymentStatusTest,ModuleBoundaryTest,EtaProviderGuardTest' test
```

Web checks: `npm run typecheck`, `npm run lint`, `npm test`,
backend-enabled `npm run build`, and
`node node_modules/@playwright/test/cli.js test --config=playwright.spring.config.ts`.
Build with backend origin `http://127.0.0.1:8081` before browser contracts. Playwright
owns its fixture-facing Next production server; stop other 3001 servers first.
Do not run dev/build/HTTPS gates concurrently against the same `.next` directory.

## Production boundary

**DRIVER_ANDROID_HARDWARE_NOT_RUN. LIVE_GOOGLE_NOT_RUN.**
The HTTP client verifies Driver Android's backend contract, not physical Android,
background notification delivery, screen-off behavior or GPS hardware. Simulated
Matrix verifies workflow integration, not real ETA ranking quality or traffic.
Production requires restricted live Google keys, coverage/quota/cost approval,
real-device delivery/GPS gates and an explicit AD03 rollout. Real PSP integration,
SCA/webhooks, void/refund/reconciliation and fiscal/accounting approvals remain
separate work. ADMIN dispatch remains recovery only. No production deployment,
mobile screens, new GPS system, invoice/PDF/eKasa or real money movement is included.
