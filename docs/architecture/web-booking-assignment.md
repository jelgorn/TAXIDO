# WEB-NEXT-04D — Reserved vehicle identification

Baseline dc23690da0ca9d72f3fe6f7ca4b14a9f5ff8af8e, dev.

GET /api/v1/bookings/{UUID}/assignment reuses BookingFulfillmentReads. It returns bookingId,
status, driverId, and vehicle {vehicleId, registrationNumber, brand, model, category}. Only CUSTOMER
ownership with an active reservation, accepted receipt and confirmed assignment can read it.
Supported statuses are ASSIGNED, ARRIVED, IN_PROGRESS. Terminal/pre-assignment/foreign bookings
return safe unavailable results (404). The existing controller retains Cache-Control:no-store.
No production backend service, DTO, schema, role, provider or dispatch behavior changes.

The typed adapter checks every UUID, requested bookingId, active status equal to the current Booking
read, category equal to the verified Booking category, normalized plate (5..10 ASCII letters/digits),
nonempty bounded control-free vehicle brand/model, and actual CUSTOMER cookie ownership.
Unknown fields are projected away. Only an exact UUID assignment rewrite is added. No ADMIN/DRIVER
read proxy, wildcard, browser storage or logs containing vehicle identifiers are introduced.

BookingDetail keeps one flight and its original ten-second foreground timer. Each cycle reads Booking,
then (only for a supported active state) reads assignment serially through the same controller/session
generation guard. The model revalidates the returned projection before publishing. Each new cycle,
visibility/session change and any failure clears the previous vehicle. A terminal Booking clears it
immediately and never requests assignment. No second timer or background polling exists.

The two reads are not an atomic shared snapshot. A mismatch never advances/rewinds Booking status:
it clears vehicle data and relies on the next bounded lifecycle cycle. Assignment 404/invalid data/
timeout/temporary failures keep the last Booking status explicitly stale with unavailable vehicle
wording; they do not assert "no driver". 401/403 clear private detail. Retry-After and existing backoff
remain effective; no immediate retry loop or mutation is added. Maximum five consecutive failed cycles
stop automatic timer scheduling. The UI displays brand, model, registration and category only after
validation, without driver personal data, photo, rating, ETA, map or payment claims.

## Measured synthetic cost

The real HTTPS fixture executes 60 settled cycles with browser time advanced by 10,000 ms each.
Server/database are real; routing/coverage/tariffs and driver identity are isolated fixtures.
Measurement begins after confirmed ASSIGNED and excludes setup/explicit probe reads.
Observed: 240 Spring HTTP requests and 1,380 JDBC execute calls in ten synthetic minutes.
Per cycle: Booking owner /me + Booking GET + assignment owner /me + assignment GET (4 HTTP);
23 application JDBC executions on average. No paid routing/ETA is invoked by these reads.
The counter wraps only the fixture runtime DataSource and counts execute/executeQuery/update/batch
invocations, not SQL text, bindings, transaction-control protocol traffic or the independent control
DataSource. This is not a measurement of production wall-clock load, battery, Google cost or query
latency. No per-vehicle metric labels or plate logs exist. Test-only wrapper/classes are excluded from
production artifacts. The browser emits only aggregate cycles/http/sql evidence.

## Reproduction

From web/ on Node 24.22.1:
npm run typecheck
npm run lint
npm test
NEXT_PUBLIC_BACKEND_ENABLED=true, TAXIDO_BACKEND_ORIGIN=http://127.0.0.1:8081: npm run build
Start owned Next on 3001; node node_modules/@playwright/test/cli.js test --config=playwright.spring.config.ts
Stop Next; NEXT_PUBLIC_BACKEND_ENABLED=false: npm run build
node node_modules/@playwright/test/cli.js test --config=playwright.config.ts

From backend/ on Java 21, Docker Linux:
.\mvnw.cmd -B -ntp '-DargLine=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-public-ttl-java' '-Dtest=BookingFulfillmentIntegrationTest,DispatchAcceptanceIntegrationTest,BookingListIntegrationTest,WebAuthenticationIntegrationTest,RefreshSessionIntegrationTest,ModuleBoundaryTest' test

From repo root, fresh private directory:
.\ops\staging\Run-NextHttpsGate.ps1 -ConfirmIsolated -BookingLifecycle -PrivateDirectory C:/Temp/taxido-04d-final -Node <absolute-Node24-executable> -Nginx C:/Temp/taxido-next-https/nginx-1.28.3/nginx.exe

The HTTPS gate is nginx -> production Next -> Spring -> disposable PostgreSQL 17.11, using a self-signed
test certificate. Existing driver controls call actual authorized onboarding/approval/offer/accept/
arrive/start/complete services; no accepted receipt, reservation or status is fabricated in SQL.
Driver Android/Web UI is not exercised. A separate CUSTOMER B context probes the active foreign
assignment, and completed assignment is unavailable to A. 04A creation, 04B lifecycle/cancel and 04C
discovery regressions share the suite. Production/staging data, deployment flags and Google credentials
remain untouched. Independent browser fixtures are distinguished from these actual Spring/PG reads.

NOT RUN: paid Google, production/staging smoke/deployment, driver Android/Web UI, physical-device
battery/network measurements, public-CA TLS and full repository-wide backend suite. Cross-read races
remain a server contract limitation; only a matching last-confirmed pair is displayed.

## Final evidence (2026-11-02)

| Gate | Result | Evidence class |
| --- | --- | --- |
| Typecheck / ESLint | PASS / PASS | npm scripts |
| Unit | 165/165 PASS | Model/DTO/transport fixtures |
| Contract browser | 96/96 PASS | HTTP fixtures; includes real 15-second transport timeout |
| Preview | 8/8 PASS | Existing demo browser regressions |
| HTTPS/nginx | 12/12 PASS, zero skipped | Real Spring/PostgreSQL 17.11, final isolated fixture |
| Backend | 209/209 PASS, zero skipped | 195 Spring/PostgreSQL; 14 module/source |
| Production builds | backend / preview PASS | Separate true/false builds |

Backend classes: BookingFulfillmentIntegrationTest 32, DispatchAcceptanceIntegrationTest 74,
BookingListIntegrationTest 28, WebAuthenticationIntegrationTest 30, RefreshSessionIntegrationTest 31,
ModuleBoundaryTest 14. Private final fixture directory: C:/Temp/taxido-04d-final.
Ignored local logs under backend/target/: 04d-final.log, 04d-backend.log, 04d-contract-final.log,
04d-preview.log, 04d-unit.log, 04d-typecheck.log, 04d-lint.log, 04d-build.log, 04d-preview-build.log.

The final real run again measured 240 HTTP / 1,380 JDBC executions for 60 cycles. It verifies actual
reserved vehicle identification for A during ASSIGNED/ARRIVED/IN_PROGRESS, active foreign assignment
404 for B, pre-assignment/terminal 404, and removal after COMPLETED. Driver actions are backend
business-service fixture calls, not Driver Android/Web UI evidence.

Initial browser failures exposed fixture timing assumptions: the old lifecycle assertion advanced
virtual time after Booking status but before the new assignment read completed; it now waits for the
existing flow's completion. The old list backoff assertion sampled its request count while refresh
was still pending; it now waits for the actual error response. Neither assertion was removed, and
timeouts were not increased. The 401 fixture now models session revocation. An interrupted session
refresh cannot restart an immediate detail/assignment loop. The explicit timeout case holds transport
beyond its 15-second deadline and waits on completion using the existing default browser wait limit.
The final full suite passes without configured retries. No production behavior was changed to satisfy
fixture timing. No automatic progression to another checkpoint or deployment is included.
