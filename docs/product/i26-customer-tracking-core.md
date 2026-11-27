# I26-CUST01 — Customer Android tracking read core

31 October 2026. Baseline: `dev` / `dd3655534fc9fef190c0fd500b1c6b1004dc3dfe`.
Production activation is **OFF**. At the original I26-CUST01 checkpoint there was no tracking renderer, marker, new screen or visual change.

CUST-UI-02 (2026-11-24, `22cc021` + local WIP) added the Customer map renderer with activation OFF. DEMO-03 connects that renderer and reader in explicitly opted-in debug/UAT builds. [CUST-UI-02 checkpoint](../STATUS.md#cust-ui-02), [DEMO-03 verification](../STATUS.md#demo-03).
At the original I26-CUST01 checkpoint, the uncommitted DRV-QA-01 files were excluded and no screenshots were generated. CUST-UI-02 has its own PREVIEW evidence and source identity in STATUS.

## Audit and ownership

Reviewed [I26-BE01 API](i26-backend-contract.md), [architecture](i26-live-tracking-architecture.md),
[I26-DRV01A](i26-driver-tracking-core.md), [I26-INT01](i26-live-integration-gate.md), RideViewModel,
Booking DTO/parser, BookingCommands/Request, AuthRepository, MobileHttpApi, RideScreen,
CustomerNavigation/MainActivity and CUST-03/I25 lifecycle, create/cancel/recovery tests and runners.

RideViewModel remains the only foreground Booking read-loop owner. Its successful detail/Assignment
cycle offers one sequential tick to CustomerTrackingCore; that core has no polling loop or lifecycle
observer. The original approximately five-second delay, Booking backoff and cancellation flow remain.
Tracking latency can lengthen a cycle; it never increases the existing read frequency. A separate
cancellable delay only removes an expired in-memory point, including when a subsequent HTTP is slow.
Assignment failure does not invent location data; the dedicated endpoint independently authorizes GPS.

## HTTP and strict schema

`BookingRequest.DriverLocation(UUID)` selects only
`GET /api/v1/bookings/{bookingId}/driver-location` using existing CUSTOMER bearer authorization.
There is no caller-provided URL, credential/header override, idempotency key or mutation. Existing
Booking DTOs and BookingJson are unchanged. The adapter retains bounded bodies, no cookies, redirects,
logging or connection retry. Its tracking-specific interceptor prevents OkHttp's implicit replay of
a GET on `503 Retry-After: 0`.

| Result | Core behavior |
|---|---|
| 200 | Parse and publish a fresh validated snapshot |
| 204 | Immediately clear; only validated 204 is represented by an empty adapter result |
| Empty 200 / invalid JSON/schema | PROTOCOL; clear and stop this selection |
| 401 | Clear on REFRESHING; existing AuthRepository rotates/revalidates once; no immediate tracking replay |
| 403 | Clear and stop; no invented logout or separate session mechanism |
| 404 / 409 | Clear and stop this selection |
| 429 / 503 / network | Clear; retry only at an eligible foreground tick after bounded 15/30/60-second backoff |
| Other protocol/authorization failures | Clear and stop |

DriverLocationJson requires exactly latitude, longitude, accuracyMeters, observedAt and expiresAt,
including duplicate-member rejection. Numbers must be JSON numeric, finite and within latitude
[-90,90], longitude [-180,180], accuracy (0,100] metres. Genuine 0,0 is accepted. Timestamps must be
instant strings: age strictly below 45 seconds, future skew at most two seconds, expiry after now
and observedAt, and no later than observedAt + 45 seconds. These conservative client ceilings match
the default backend policy; a more permissive backend configuration does not relax them automatically.

## Activation, stop conditions and session refresh

The Customer debug build accepts the exact Gradle opt-in `-Ptaxido.uat.rideTracking=true`.
`MainActivity` requires both `BuildConfig.DEBUG` and `RIDE_TRACKING_ENABLED` when constructing
`RideViewModel`. Default debug and every release build have the capability OFF. The app uses the existing
`show(ACTIVE, concreteBookingId, resumed)` interface. A successful current Booking detail must confirm
ASSIGNED, ARRIVED or IN_PROGRESS before a tick is eligible. SEARCHING, WAITING_PAYMENT, UNKNOWN and
all terminal states send no tracking GET. Lists and HISTORY never qualify.

Points are bound to Booking ID and session epoch in the presentation state. The existing detail screen
shows waiting, confirmed, stale, expired, unavailable or connection failure. At the Driver's existing
30 s stationary heartbeat age, a still-valid point is labeled stale and dimmed. At authoritative expiry
the marker disappears. The state uses the existing expiry job and the map updates to observed points
without interpolating motion. The renderer stays usable with Google OFF and omits the map in that case.

Leaving the detail/backgrounding, switching Booking/account, loss of CUSTOMER session, failed Booking
read, manual refresh, terminal confirmation, 204 or expiry removes the publishable point. No old
coordinate is exposed as live during a temporary failure. Reopening a stopped selection permits a
new authorized attempt, still respecting the monotonic request gate.

Existing AuthRepository epoch/identity checks remain. SessionState now exposes its existing internal
revision, so even a fast refresh whose REFRESHING emission is conflated invalidates old responses.
The existing RideViewModel session collector clears GPS and cancels the read on refresh. Only the
tracking-triggered one-use refresh critical section completes under NonCancellable, retaining existing
HTTP timeouts and epoch checks; a cancelled caller cannot publish or immediately replay the GET.
Other safe GET and business mutation recovery behavior is preserved. A same-account, same-epoch
foreground selection can continue after revalidation and another confirmed Booking detail. Failed
refresh, role/account/epoch changes clear selection. Relogin/process death cannot restore it.

One mutex spans an entire tracking flight, including a cancelled non-cooperative response. New
selection ticks cannot overlap that flight. Generation, session revision, epoch, selected Booking,
CUSTOMER role and coroutine cancellation are checked before publication. Old A responses cannot enter B.
Attempt spacing remains at least 15 seconds even across selection changes or refresh. Temporary error
delays are measured from failure completion and capped at 60 seconds; success/204 resets the error count.
Retries remain conditional on an actively resumed detail, with no offline queue or background retry.

## Freshness and privacy

GPS exists only in the core StateFlow and the bounded current HTTP body. No Room, DataStore,
SharedPreferences, SavedStateHandle, files, analytics or location history is introduced. Snapshot
toString is redacted. The test-only fixture files carry synthetic login/control credentials, never GPS.

Android elapsedRealtime includes deep sleep. A server expiry is converted to a monotonic deadline,
charged for request latency and capped at 45 seconds from request start. A conservative wall anchor
advances with elapsed time and only moves forward when wall time jumps ahead. Rolling the local wall
clock back cannot renew a repeated point. Clock skew can hide a valid server point; it cannot extend
its life. The scoped map consumes only the current in-memory reading and removes the marker when its
point becomes null. A valid response that expires in flight stays unrendered and the next eligible
poll can recover with a new point.

## Measured request budgets and SQL estimates

Deterministic JVM virtual-time scenarios exercise the actual RideViewModel loop over [0,1800 s),
including the initial detail/Assignment/tracking tick and excluding the endpoint at exactly 1800 s.
They are not live 30-minute soak or battery measurements. Login + initial /me occur before measurement
(two additional HTTP calls if included); tests assert no further /me, refresh or other auth work.

| 30-minute scenario | Tracking GET | Detail GET | Assignment GET | Auth/refresh in interval | Total HTTP |
|---|---:|---:|---:|---:|---:|
| Default OFF | 0 | 360 | 360 | 0 | 720 |
| Enabled, successful/empty responses | 120 | 360 | 360 | 0 | 840 |
| Enabled, tracking network outage; Booking reads healthy | 32 | 360 | 360 | 0 | 752 |

Healthy fixture: 60 changed, 30 unchanged and 30 empty GPS responses; zero network failures/backoffs.
Outage fixture: 32 network failures/backoff decisions, zero published points; attempt times start
0/15/45/105 seconds and then increase by 60 seconds. Separate mixed 429/503/network tests assert
15/30/60 spacing and recovery bounds. Tracking adds 120 requests (16.7%) to the existing 720-request
active-detail budget. No claim is made that the unchanged five-second shared polling is optimal.

No extra Assignment or periodic /me calls are added. Normal tracking-induced refresh costs the failed
GET + refresh POST + /me, then the existing foreground Booking revalidation; the next GPS GET waits
for its budget. Existing Booking/Assignment auth recovery can add their original bounded safe replays.
Count those requests when planning a scenario with refresh rather than adding an unmeasured constant.

I26-BE01/I26-INT01's prior fresh owner GET ceiling of 13 SQL executions gives a conservative **1560
additional SQL executions / 120 tracking GET**. This is a capacity estimate, not a new 30-minute SQL
measurement; it excludes the existing Booking/Assignment/auth SQL. Empty/denied responses have different
costs. No Google Routes/Matrix/Geocoding/Navigation calls or paid tracking provider are used by the core.

## Verification and reproduction

- Complete Customer JVM suite: **176 PASS**, including **20 focused tracking tests** and unchanged
  CUST-03 booking/create/cancel/unknown-result/GET-recovery regressions.
- Screenshot-free API 37 emulator: **6 PASS**: CustomerTrackingDeviceTest (3), SecureStorageDeviceTest
  (2), BookingConfirmationDeviceTest#unreadableAndLostKeyIntentsRemainRecoveryBlockers (1).
- Real Customer Android / Spring Boot / PostgreSQL 17.11 / Flyway V1–V27 / taxido_app integration:
  **1 PASS**. Real bearer login and ownership, 204, fresh 200 with 0,0, background removal,
  ARRIVED/IN_PROGRESS authoritative reads, terminal 409 and foreign CUSTOMER 404. This is distinct
  from MockWebServer transport tests and fake AuthApi lifecycle tests.
- Debug, release and instrumentation APK assembly: PASS. Lint: zero errors, three pre-existing
  version/icon warnings. git diff --check: PASS.

The live fixture extends existing I22/I26 test infrastructure only. Registration/provisioning,
quote/booking, offer/ACCEPT, driver upload and transitions all use real production REST APIs against
a disposable database. No business SQL insert or backend-main authorization change is used. The
synthetic upload is driven by fixture HTTP, not a Customer GPS writer or Driver APK. Routing stubs
serve only provisioning. SQL counter output includes fixture control/provisioning and security
probes; it is not the Customer-only combined 30-minute budget. Owner 200 GET still costs 13 SQL.

Use JDK 21, SDK 37 and the documented ASCII Gradle/NIO workaround from I26-DRV01A. From the repo:

```powershell
$env:GRADLE_USER_HOME='C:\Android\Gradle\user-home'
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Android'
T:\mobile\customer-android\gradlew.bat -p T:\mobile\customer-android '-Pkotlin.incremental=false' :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintDebug
adb install -r T:\mobile\customer-android\app\build\outputs\apk\debug\app-debug.apk
adb install -r T:\mobile\customer-android\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
adb shell am instrument -w -e class 'eu.taxido.customer.CustomerTrackingDeviceTest,eu.taxido.customer.SecureStorageDeviceTest,eu.taxido.customer.BookingConfirmationDeviceTest#unreadableAndLostKeyIntentsRemainRecoveryBlockers' eu.taxido.customer.debug.test/androidx.test.runner.AndroidJUnitRunner
```

For the real fixture, from backend/ run Maven test-compile dependency:build-classpath with
`-Dmdep.outputFile=target/i26-cust01-classpath.txt`, then run the test-classpath main
`eu.taxido.backend.AndroidCustomerTrackingFixture`, with TAXIDO_D1_TECH=yes and TAXIDO_I26_CUST01=yes,
using an ASCII checkout/.m2 classpath alias on Windows. Docker Desktop must be running. Wait for
ISOLATED_I26_CUST01_READY; do not print the private .cache/i26-cust01/device-fixture.json credentials.
From the repo run:

```powershell
.\mobile\customer-android\scripts\Run-CustomerTrackingIntegrationGate.ps1 -FixtureFile .cache/i26-cust01/device-fixture.json
```

The runner transfers fixture credentials over stdin to test-private storage, removes them afterward
and writes aggregate results under ignored .cache/i26-cust01/. Shut down the fixture through its
authenticated `/shutdown` control endpoint. JVM XML, lint and APKs remain under ignored app/build/;
other local run logs use .cache/i26-cust01-*. No screenshot manifest is produced.

## Open gates

Production Figma activation/renderer, signed-release HTTPS/proxy/privacy review, physical battery,
OEM/Doze/network/clock behavior and a long real-device soak remain open. The current live Customer
gate does not simulate refresh/revocation faults; focused JVM tests cover Customer refresh continuity,
held/failed refresh, conflated state and late results, while I26-INT01 documents the prior real Driver
refresh gate. No physical energy claim is made.

Legacy visual CUST-03 and broader UI runners contain unconditional screenshot capture and were not
run or weakened. A separate opt-in capture change is proposed, preserving every existing UI/layout/
accessibility assertion. Existing visual approval remains **PENDING** until explicit user approval.
