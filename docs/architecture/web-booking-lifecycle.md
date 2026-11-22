# WEB-NEXT-04B — Customer Booking detail and cancellation

Baseline: 78d72bd03a31b56842deeaca7ede6f399a44a32d, dev.

## Scope and contract

Existing /moje-jazdy/[rideId] accepts a Booking UUID in backend mode. Numeric preview IDs retain the
existing preview screen; backend history/active demo screens remain gated. The creation result links
to the canonical UUID URL. Direct access/reload requires a current CUSTOMER session and owner-scoped
GET /api/v1/bookings/{id}; no memory quote or recovery journal is required. Login never trusts UUID as
authorization. After login the user can reopen the original URL. Foreign/missing details share the
same unavailable UI. No production backend services or database schema are changed.

bookingApi reuses the existing strict BookingView validator. Only server ID, status, gross EUR,
category, CASH, creation/lifecycle times and number of ordered route points are displayed. Without
address names or verified geometry no addresses, map or route shape are invented. Contact data remains
projected away. Driver identity, vehicle, plate, rating, arrival ETA, GPS and tax receipts are absent.

| Server status | Customer meaning |
| --- | --- |
| SEARCHING | Objednávka prijatá; vodič zatiaľ nepriradený |
| ASSIGNED | Vodič bol priradený |
| ARRIVED | Vodič dorazil |
| IN_PROGRESS | Jazda prebieha |
| COMPLETED | Jazda dokončená |
| CANCELLED | Objednávka zrušená |
| EXPIRED | Objednávke vypršal čas na pridelenie |
| ABORTED | Jazda bola ukončená prevádzkovým zásahom |
| WAITING_PAYMENT | Unsupported CASH state; stop and contact support |

SEARCHING does not attest worker health. ASSIGNED does not provide driver personal data. CASH denotes
payment method, never proof of payment. WAITING_PAYMENT starts no card flow.

## Polling and isolation

One mounted BookingDetail owns one GET flight and one timer. The default delay is 10 seconds after
settlement, not a fixed overlapping interval. The existing API transport also bounds HTTP attempts
to 15 seconds. Polling runs only on the visible mounted detail and current verified CUSTOMER session.
Hiding/navigating/unmounting aborts and invalidates old results. Generation/account changes erase
private RAM immediately. Re-entry refreshes active states; focus refresh is throttled to ten seconds
since the last success. A still-settling aborted request blocks another flight.

COMPLETED, CANCELLED, EXPIRED, ABORTED and unsupported WAITING_PAYMENT stop automatic reads. Failures
mark prior data stale and retain its last successful read timestamp. 401/403/404 clear private data
and stop automatic reads. Temporary failures back off 10/20/40/80/120 seconds, stopping after five
consecutive errors. Retry-After seconds/date, if supplied, is a minimum delay, also for manual reads.
A Retry-After beyond the timer range stops automatic scheduling rather than wrapping into immediate
retry. Manual refresh can recover once that delay has elapsed. Focus/visibility never trigger mutation.
No background service, dispatch evaluation, paid routing or new dependency is introduced.

## Cancel reconciliation

Only a fresh, idle SEARCHING result offers a separate confirmation. Dismissal sends nothing. Confirm
uses ownedMutation POST /api/v1/bookings/{uuid}/cancel with {}, current owner, cookies and CSRF.
The exact cancel rewrite is the only additional proxy path. No Idempotency-Key is added.
There is no automatic POST retry and no optimistic CANCELLED. Success, 409, network error or lost
receipt all lead to current GET. Failure of reconciliation retains explicit cancel uncertainty and a
stale result; it never reports success. A current ASSIGNED/ARRIVED/IN_PROGRESS removes the cancel action.
Only authoritative GET CANCELLED confirms cancellation. Backend transactions/state machine decide races.

04A create uncertainty remains distinct: unknown Booking ID still requires BookingCreation discovery.
Its journal, key and immutable receipt are unchanged. A confirmed ID can be viewed without the journal.

## Verification runbook

From web/ using Node 24.22.1:
- npm run typecheck
- npm run lint
- npm test
- NEXT_PUBLIC_BACKEND_ENABLED=true, TAXIDO_BACKEND_ORIGIN=http://127.0.0.1:8081: npm run build
- Start owned production Next on 3001; node node_modules/@playwright/test/cli.js test --config=playwright.spring.config.ts
- Stop that server; NEXT_PUBLIC_BACKEND_ENABLED=false: npm run build
- node node_modules/@playwright/test/cli.js test --config=playwright.config.ts

Real HTTPS from repo root (fresh private directory, no existing listeners):
    .\ops\staging\Run-NextHttpsGate.ps1 -ConfirmIsolated -BookingLifecycle -PrivateDirectory C:/Temp/taxido-04b-lifecycle -Node <absolute Node24 executable> -Nginx C:/Temp/taxido-next-https/nginx-1.28.3/nginx.exe

The explicit test-only switch enables manual dispatch offers only inside a disposable Spring fixture.
The private authenticated loopback controls seed test identity/session data, onboard/approve a test
driver and ECONOMY vehicle through real services, and call real DispatchService offer/accept/arrive/
start/complete methods with verified fixture principals. No status is assigned directly in SQL.
Customer cancel is the real cookie/CSRF HTTP operation through nginx/Next. The driver operations are
fixture service calls, not a driver browser/mobile UI. No automatic dispatch or production flag changes.

From backend/:
    .\mvnw.cmd -B -ntp '-DargLine=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-public-ttl-java' '-Dtest=BookingCreationIntegrationTest,BookingStateIntegrationTest,DispatchAcceptanceIntegrationTest,BookingFulfillmentIntegrationTest,WebAuthenticationIntegrationTest,RefreshSessionIntegrationTest,ModuleBoundaryTest' test

No production/staging deployment, paid Google, public CA TLS, mobile UI, live GPS, commercial tariff/
coverage activation, full history or 04C work is included.


## Evidence and limits

The full 04A UI creation path is exercised before detail/cancel. Additional driver/race cases seed an
owned quote and CASH booking through real HTTP APIs and fresh CSRF metadata, independently of the
anonymous paid-operation budget and of any recovery journal. This is test preparation, not a new UI
or product bypass. A BUSINESS fixture vehicle initially failed against the actual Comfort=ECONOMY
category; it was corrected to ECONOMY. Reusing a pre-quote CSRF token in preparation was correctly
rejected 403; preparation now reuses the existing fresh-token helper. No authorization/assertion was
relaxed. No business status is fabricated.

Backend regression: 273/273 PASS, zero skipped: BookingCreation 49, BookingState 43,
DispatchAcceptance 74, BookingFulfillment 32, WebAuthentication 30, RefreshSession 31, ModuleBoundary 14.
259 run real Spring/PostgreSQL; 14 are source/module checks. Driver actions in HTTPS evidence are
authorized service calls inside the isolated fixture, not a driver browser or Android test.
Local ignored backend evidence: backend/target/04b-backend.log.

Each normal cycle consists of the existing actual-owner /me check and one Booking GET (about six
cycles/minute for a visible active detail, plus explicit manual actions). Reads do not call RoutingProvider,
reserve capacity, create offers or evaluate dispatch. Same-account session refresh preserves failure/
Retry-After throttling even while clearing private RAM; switching to a different verified account resets
that account context. A successful GET resets failure backoff.

Final verification (2026-11-02):
| Gate | Result | Evidence |
| --- | --- | --- |
| Unit | 125/125 PASS | 04b-unit.log, source/transport fixtures |
| Contract browser | 74/74 PASS | 04b-contract-final.log, HTTP fixtures; proxy uses local HTTP fixture on 8081 |
| Preview browser | 8/8 PASS | 04b-preview.log |
| Actual HTTPS lifecycle | 11/11 PASS, no skipped | 04b-final.log, private C:/Temp/taxido-04b-final |
| Backend | 273/273 PASS, no skipped | 04b-backend.log; classification above |
| Production builds | backend/preview PASS | 04b-contract-build.log, 04b-preview-build.log |
| Typecheck / ESLint | PASS / PASS | 04b-typecheck.log, 04b-lint.log |

All local log names above are under ignored backend/target/. The private HTTPS directory also contains
the production build/fixture logs. HTTPS uses an isolated self-signed test certificate, not public PKI.
The initial contract invocation used the HTTPS build's 18160 origin, so the proxy fixture expecting
8081 failed. Rebuilding with the documented 8081 contract origin fixed that configuration. One existing
handoff 422 scenario then timed out before selecting a route; isolated and full subsequent runs passed
unchanged. This observed browser timing instability is retained as a limitation, not hidden via retries
or relaxed assertions. The final full suite ran without configured retries.

NOT RUN: production/staging smoke or deployment, paid Google, public-CA TLS, real DB-engine crash/
restore, driver browser/mobile UI, GPS/ETA, card payments, history UI and 04C. Operational dispatch,
approved coverage/tariffs and other production release gates are unchanged.
