# WEB-NEXT-04E — Customer driver location, text-only

Baseline: 37d26e8a58cd95671938b755d3adb40312978529, dev.

## Contract and policy audit

Read I26 backend/customer/driver documentation, RideLocationController/Service/Policy,
DriverLocationPolicy, the 04D detail/assignment chain and map configuration.
Only GET /api/v1/bookings/{UUID}/driver-location is exposed through a new exact Next rewrite.
Production I26 services, upload policy, tables, authorization and dispatch are unchanged.

200 contains latitude, longitude, accuracyMeters, observedAt, expiresAt. 204 has no body and means
no usable sample; it is never converted to a synthetic origin point. A real authorized 0,0 sample
remains valid. 401/403 clear private detail; 404/409 clear location and let the existing Booking cycle
reconcile status. Other failures mean "not verified", never "driver disconnected".

I26 defaults remain freshness 45 seconds, future skew 2 seconds, max accuracy 100 m, upload interval
10 seconds and retention 5 minutes. Expiry is min(observedAt,receivedAt)+freshness, decided by backend.
The frontend checks numeric finite coordinate ranges without rounding, positive finite accuracy,
valid UTC instants/order and unexpired expiresAt. Defensive envelope bounds match the backend's
allowed configuration maxima (accuracy 10,000 m, freshness 120 s, future skew 5 s), not a competing
hardcoded default accuracy/freshness policy. Browser clock reliability is required for UTC expiry;
uncertain/future/expired data fails closed. Backend remains authoritative for sample/source eligibility.

SpringClient.get gained a default-false, exact-driver-location-path-only 200/204 read variant.
WebSession forwards it through its existing at-most-one safe GET refresh retry. All other adapters
still require 200 JSON. Cookies, no-store, redirect:error, combined AbortSignal and 15-second request
timeout remain. Malformed 200/null is rejected, not treated as 204. Actual cookie CUSTOMER owner is rechecked before a location read. Context UUID,
generation, current assignment and request revision bind the response; the DTO intentionally contains
no driver/reservation IDs and is not an atomic snapshot with the preceding reads.

## One lifecycle owner and privacy

Tracking starts only via "Sledovať vodiča", after a valid active assignment. The existing ten-second
Booking -> assignment chain offers at most one location read every 20 seconds, including 204/errors.
There is no extra GPS polling loop, immediate 204 retry or location-only background worker. One flight
serializes all reads. Toggle-off aborts only the GPS request, clears its memory and keeps ordinary
Booking/assignment polling available. Session changes reset tracking consent and erase location;
return from a hidden view refreshes lifecycle before another eligible location read. New Booking
components start with tracking disabled. Last-read admission time prevents rapid toggle retries.

GPS failures use independent 20/40/80/120-second bounded backoff and honor Retry-After across toggles.
After five GPS failures, an explicit off/on is required; the admission deadline still applies.
Healthy Booking/assignment reads continue on their ten-second lifecycle despite GPS failure.
There is no separate retry timer or paid provider call.

One cancellable expiry timeout only removes an already-read sample; it never issues HTTP. Expiry
also gets checked during normal lifecycle work. Hide/unmount/logout/session/assignment identity changes,
invalid assignment, errors and terminal states remove the point. Old replies cannot republish it.
Assignment must match Booking status/category before location is read; driver/vehicle binding changes
invalidate cached location. A completed Booking disables tracking and never calls location again.

Read-only results are kept only in the mounted model. No GPS is put in URLs, cookies, browser storage,
analytics, logs or test reports. The UI deliberately renders only sample time and accuracy, never raw
coordinate values. Existing Booking route stops are separate data, not a representation of driver GPS.
Snapshots/traces/videos remain disabled for real E2E. Tests assert flags/status/timestamps rather than
dumping coordinate payloads. No historical point array, prediction, polyline, driver ETA or address exists.

## Map decision

public/map-config.json is disabled. Existing RouteMap is a demo SVG and is never used for GPS.
This checkpoint implements complete text-only tracking and no optional Google map renderer.
It never loads Maps, Marker, Places, Routes, Matrix or new credentials. Google calls for this feature
are zero; Google Maps JS is not represented as free. No production flag/config is enabled.

## Measured cost

04D baseline (reproduced): 60 lifecycle cycles / ten synthetic minutes = 240 Spring HTTP requests,
1,380 runtime JDBC executions.
04E tracking enabled, no uploaded sample (204 path): same 60 cycles = 300 HTTP, 1,710 JDBC executions.
Difference: 60 HTTP and 330 JDBC executions. Thirty admitted GPS reads add owner /me + location GET.
These are real Spring/PostgreSQL operations under virtual browser time. They are not battery, latency,
production billing or full ten-minute wall-clock measurements. SQL instrumentation counts runtime JDBC
execute calls, excludes private control/migration connections and transaction protocol traffic, and
never records SQL text/bindings/coordinates. The 200 path additionally validates the real source session;
the 204 measurement is not claimed as its worst-case cost or a production load forecast.
A separately measured successful owner /me + location 200 read used 2 HTTP requests and 15 JDBC
executions. It is a single-read measurement, not a ten-minute 200-path extrapolation.

## Verification runbook

Node 24.22.1, Java 21, Docker Linux engine, nginx 1.28.3.
From web/: npm run typecheck; npm run lint; npm test.
Backend build: NEXT_PUBLIC_BACKEND_ENABLED=true, TAXIDO_BACKEND_ORIGIN=http://127.0.0.1:8081, npm run build.
Start owned Next on 3001; node node_modules/@playwright/test/cli.js test --config=playwright.spring.config.ts
Stop Next; build with NEXT_PUBLIC_BACKEND_ENABLED=false, then
node node_modules/@playwright/test/cli.js test --config=playwright.config.ts.
Builds/servers must not share a concurrently mutated .next directory.

From backend/:
    .\mvnw.cmd -B -ntp '-DargLine=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-public-ttl-java' '-Dtest=RideLocationPolicyTest,RideLocationIntegrationTest,RideTrackingLiveIntegrationTest,BookingFulfillmentIntegrationTest,BookingListIntegrationTest,WebAuthenticationIntegrationTest,RefreshSessionIntegrationTest,ModuleBoundaryTest' test

Real HTTPS from root, new protected private directory:
    .\ops\staging\Run-NextHttpsGate.ps1 -ConfirmIsolated -BookingLifecycle -PrivateDirectory <new-protected-directory> -Node <absolute-Node24-executable> -Nginx C:/Temp/taxido-next-https/nginx-1.28.3/nginx.exe

TrackingBrowserFixture uses the existing approved/accepted test driver and sends a real bearer-authenticated
HTTP PUT to I26 on the isolated Spring loopback listener. It never writes GPS or Booking status via SQL.
Driver capacity cleanup uses real admin abort only in the disposable fixture. The driver PUT has a
fresh real source session and timestamp; distinct uploads honor the actual ten-second server interval.
The expiry test waits 46 real seconds and verifies actual server 204, not only a mocked browser clock.
Synthetic points stay in request bodies/controlled memory, never URLs/logged payloads. No Driver Android
or Driver Web UI is exercised. Existing 04A/B/C/D regression scenarios remain in the same HTTPS suite.

Cross-read races cannot be made atomic by a client. Unavailable/invalid location is cleared immediately
and current Booking is reconciled by the bounded lifecycle. Browser UTC clock skew and per-page
pagination/tracking snapshots are practical limits. No deployment/Google smoke is included.

## Final results (2026-11-02)

| Gate | Result and evidence class |
| --- | --- |
| `npm run typecheck`; `npm run lint` | PASS, zero ESLint warnings |
| `npm test` | 183/183 PASS; deterministic unit/transport/model fixtures |
| Backend-mode and preview `npm run build` | Both PASS, production builds |
| `playwright.spring.config.ts` | 108/108 PASS; intercepted contracts/loopback proxy fixtures, not Spring/PostgreSQL |
| `playwright.config.ts` | 8/8 PASS; existing preview browser regressions |
| HTTPS BookingLifecycle gate | 14/14 PASS; real nginx/Next/Spring/PostgreSQL 17.11, existing 04A/B/C/D plus I26 tracking |
| Targeted Maven command above | 193/193 PASS, zero skipped; 177 Spring/PostgreSQL cases and 16 unit/source checks |

Final live evidence: protected `C:/Temp/taxido-04e-final`; aggregate stdout retained under ignored
`backend/target/04e-final-evidence.log`. Ordinary final logs are `04e-contract-final.log`,
`04e-unit-final.log`, `04e-backend.log`, `04e-build.log`, `04e-preview-build.log`, `04e-preview.log`
under backend/target. The HTTPS gate includes nginx configuration validation and uses a self-signed
test certificate, not verified public PKI. No GPS screenshots, trace or video are retained.

The real flow verifies accepted assignment, pre-upload 204, actual driver PUT and newer changed sample,
foreign-owner 404, ARRIVED/IN_PROGRESS, terminal cleanup, server expiry after 46 real seconds and load.
Contract/unit fixtures additionally exercise malformed payloads, refresh, 401/403/404/409/429/503,
network/deadline failure, Retry-After, account/Booking changes, cross-tab logout, opt-out while pending,
hidden/foreground state, late replies, replacement assignment and expiry without HTTP. A 503 fixture
models unavailable storage; no real database outage is injected into the HTTPS runner.

An initial test-fixture compile error and browser clock mismatch were corrected before final passing
runs. No acceptance threshold or timeout was relaxed. Unrelated working-tree edits, including the
original next-env.d.ts bytes, are preserved and excluded from the checkpoint.

NOT RUN: physical Driver Android GPS, hardware accuracy/battery, real Google smoke, deployment,
public-CA TLS, production load/billing and the full repository backend suite. Test-only driver upload
is not evidence of a physical mobile integration. Browser clock skew and non-atomic lifecycle reads
remain operational limitations; this checkpoint adds no new backend tracking or infrastructure.
