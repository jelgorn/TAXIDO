# DRV-I26-02 — Android Active Ride activation and Customer Web gate

DEMO-03 uses the same explicit `-Ptaxido.uat.rideTracking=true` build property in **both**
Android projects. Use the existing debug application IDs with the isolated fixture and the
Driver shift consent shown during ONLINE setup. Debug defaults OFF and release hardcodes OFF.
For the controlled two-APK CARD scenario, start the existing `AndroidCrossAppFixture`
with its I25-C and D1 opt-ins plus `TAXIDO_DEMO03_TRACKING=yes`. Pass `--tracking` and
`--disposable-emulators` to `mobile/customer-android/scripts/run_cust03_cross_app.py`
with private scratch paths and both APK output roots. For the expiry scenario the runner adds a
platform test GPS provider on its disposable Driver emulator and pauses the injected samples.
It removes the provider and restores shell mock-location AppOps during cleanup.
The production location source, FGS and backend retain their normal checks.
[Results and identities](../STATUS.md#demo-03).

Current follow-up: [DRV-LOCATION-UX-01](android-driver-shift-service.md#nadväznosť-drv-location-ux-01-2026-11-07)
consolidates the dispatch/ride setup into one explicit shift with optional customer sharing.
The separate per-booking start UI below describes the historical checkpoint; release activation
remains OFF. Current verification belongs to [STATUS](../STATUS.md#drv-location-ux01).

2. 11. 2026. Branch `dev`, baseline `02e0d16420be42a158b31effcd81ed91939a3daf`.
Delivery SHA: use `git log -1 --format=%H -- docs/product/i26-driver-tracking-core.md
- docs/product/i26-live-integration-gate.md
- docs/product/drv-i26-02-active-ride-activation.md`.
Production capability remains **OFF**. Physical Android UAT is **NOT RUN**.

## Scope and activation

Reviewed root AGENTS.md, dirty working tree, I26 architecture/contract/driver core/live gate,
DRV-QA-01 and WEB-NEXT-04E. Existing QA screenshot guards/report, run_drv02c_device.py, AGENTS.md,
web/next-env.d.ts and web_old are outside this commit. No new API, schema, GPS listener, service,
worker, dependency, map renderer, Customer Android change or production deployment.

A deliberate Gradle project property enables only the isolated debug application:

```powershell
# JDK 21, installed Android SDK 37; retain this host's ASCII checkout/cache workaround if needed.
.\mobile\driver-android\gradlew.bat -p .\mobile\driver-android '-Ptaxido.uat.rideTracking=true' :app:assembleDebug :app:assembleDebugAndroidTest
```

Only the exact value `true` enables `BuildConfig.RIDE_TRACKING_ENABLED` in debug. Omission means
false. Release hardcodes false even with that property. Application also requires BuildConfig.DEBUG.
There is no runtime/deep-link/push setting or persisted opt-in. Capability creates no consent and
starts no GPS. Configure the existing `taxido.debug.baseUrl` in ignored local.properties for an
isolated backend only. Keep release HTTPS/certificate validation unchanged. Debug APK uses the
existing `.debug` application ID and Android Debug signature; apksigner verification passed.

In the existing ActiveRideScreen, an approved driver with a freshly verified accepted booking
presses **Zdieľať polohu počas jazdy**. Missing permission opens the existing permission request;
granting it never starts tracking. The driver must press START again after returning. The panel
explains the customer audience, separate consent, server acknowledgement/unavailability, network
interruption, STOP and the original server expiry after STOP. Existing Taxido components and scrolling
are reused. ONLINE and ACCEPT do not consent or activate tracking.

## START/STOP and FGS ownership

DriverWorkspace captures the displayed Booking ID and calls `DriverLocationService.startRide()`
from the explicit button coroutine. It checks the resumed Activity and platform location availability,
then calls `requestRideStart(resumed, explicitRideConsent, bookingId)`. Safe preflight verifies identity,
approved own profile and server Active Ride. The response must match the booking consented to.
One in-memory pending booking serializes preflight; duplicate START cannot replace a ticket.
STOP, terminal observation, account/session changes, Activity backgrounding or permission/provider
loss invalidate or reject an outstanding start. A changed server booking requires another user action.

A STARTING ticket expires after four monotonic seconds. `activate()` checks the deadline itself;
a delayed watchdog cannot extend it. `startRide()` promotes through the same private launcher as
dispatch, without calling dispatch `requestStart()` or overwriting ACTIVE_RIDE purpose. Existing
DriverLocationService re-promotes its single notification and consumes the ticket once. Existing
DriverLocationOwner and application pipeline mutex serialize source cancellation, upload cleanup,
dispatch-to-ride and account handoffs. No second listener/HTTP upload owner is introduced.

App STOP and the immutable notification STOP cancel the same owner, source and in-flight upload,
and erase local consent/receipt. COMPLETE/ABORT observations, logout, account/role changes, permission
loss and service destruction stop the pipeline. START_NOT_STICKY/process recreation cannot restore a
ticket. Last committed server data may remain readable until its original expiry after local STOP;
no remote DELETE or immediate-erasure promise is invented.

Normal verified same-account credential refresh retains only the already-started FGS, pauses sampling,
clears the receipt and revalidates the original driver/booking before a new sample can upload. No old
sample replay, mutation retry or new consent is added. Authentication, Spring authorization, release
transport, background-location permissions and persistence policies are unchanged.

## Tests and reproducible gates

| Gate | Result |
| --- | --- |
| Full Android JVM suite | 197 PASS, 0 failures/errors/skips |
| Opt-in debug, androidTest and release APK assembly | PASS |
| Debug lint | PASS, 0 errors / 3 existing version/icon warnings |
| Generated default debug capability / opt-in / release | false / true / false |
| Debug APK signature | PASS, existing Android Debug signer |
| API 37 RideSharingUiDeviceTest + RideTrackingDeviceTest | runner OK (6 tests); 5 ordinary cases plus host-kill opt-in assumption |
| Actual runtime FINE + COARSE revoke during live test FGS | PASS, interrupted preparation followed by 1 passing no-restart test |
| Actual live Spring FGS SIGKILL | PASS, new process has no ticket/FGS/replayed PUT |
| Spring/PostgreSQL focused suite | 72 PASS, 0 fail/error/skip |
| Web unit suite | 183 PASS |
| Backend-enabled Next production build | PASS |
| Android Compose START → live I26 → same-Booking Next UI | PASS, actual 204 → 200 → newer 200 → STOP/46 s/204 → COMPLETE/409, 119.590 s |
| Physical Android / battery / hardware CPU | NOT RUN / NOT MEASURED |

New JVM regressions cover binding consent to the displayed booking, duplicate/concurrent starts,
monotonic ticket expiry and STOP/background/permission/provider/terminal/booking changes during
preflight. Existing tests retain network/backoff, refresh, account switch, phases/terminal, no unsafe
replay and one listener/flight coverage. Compose tests exercise explicit START/STOP, pending state,
missing permissions, stale ride, network interruption and truthful receipt rendering/clearing.
The existing FGS notification assertion now waits within its existing deadline for asynchronous
notification publication rather than racing NotificationManager.

Focused backend command, in backend/:

```powershell
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Android'
$env:TAXIDO_D1_TECH='yes'
.\mvnw.cmd -B -ntp '-Dtest=RideTrackingLiveIntegrationTest,RideLocationIntegrationTest,RideLocationPolicyTest,ModuleBoundaryTest' test
.\mvnw.cmd -B -ntp test-compile dependency:build-classpath '-Dmdep.outputFile=target/i26-int01-classpath.txt'
```

Start test-classpath `eu.taxido.backend.AndroidRideTrackingFixture` from backend/ with
`TAXIDO_I26_INT01=yes` and `TAXIDO_D1_TECH=yes`, as in the existing
[i26-live-integration-gate.md](i26-live-integration-gate.md) runbook. It provisions disposable
PostgreSQL **17.11** and real REST identities/bookings/offers. The fixture controls bind only loopback
18130/18131 and require their private key. No direct SQL business-status mutation is used. Its ignored
private fixture file now includes the actual customer login email for the browser peer.

Use Node 24.15+ and installed web dependencies/Chrome. Build and start one owned Next instance with
`NEXT_PUBLIC_BACKEND_ENABLED=true` and `TAXIDO_BACKEND_ORIGIN=http://127.0.0.1:18130`, on loopback 3001.
Do not run another Next build/dev server against the same .next tree. The new peer is a test script,
not a public fixture-control endpoint or application feature.

```powershell
.\mobile\driver-android\scripts\Run-RideTrackingIntegrationGate.ps1 -FixtureFile .\.cache\i26-int01\device-fixture.json -SkipBuild -CustomerWeb -Node <absolute-Node24-executable>
# Separately, after completion; never run both instrumentation scenarios concurrently:
.\mobile\driver-android\scripts\Run-RideTrackingIntegrationGate.ps1 -FixtureFile .\.cache\i26-int01\device-fixture.json -SkipBuild -ProcessDeath
```

For repeated ordinary bridge runs, use a fresh fixture because its scenario asserts exact business
command counts. The host runner clears only the isolated debug app, transfers credentials through
stdin to test-private storage and removes that file afterward. The browser uses real cookie CUSTOMER
login and the same Booking ID published privately by Android. It explicitly clicks Sledovať vodiča,
asserts pre-upload 204, actual sample time and 5 m synthetic accuracy, a newer Android upload, real
expiry after 46 wall-clock seconds following STOP, and GPS removal/409 after real COMPLETE. Android
uses the real Compose sharing button, Activity launcher, FGS, HTTP adapter, auth refresh and REST
business commands. Only its source and in-memory session fixture/shift are test-injected. This is
emulator integration evidence, not real GNSS or a full physical DriverWorkspace acceptance run.

The bridge uses the existing fixture's loopback development-HTTP mode; no release transport setting
changes. Public PKI, physical-device secure connectivity and production deployment are not claimed.
Screenshots, tracing/video and coordinate/token/contact logging are disabled. Reports contain only
aggregate counters, response classes, timestamps and boolean assertions.

## Measured costs

Final same-booking Android/Next run (synthetic GPS source, real Android HTTP + Spring/PostgreSQL):
10 sample callbacks; 6 application PUT attempts; server accepted 5 (including one deliberately lost
200 response), one 401, and 4 delivered Android receipts. One network failure/backoff and one verified
refresh; no unsafe replay. 24 Android auth-adapter HTTP calls, including preflight/shared auth reads;
maximum 1 source listener and 1 flight, 3 source activations/deactivations (including refresh and the
second booking). First measured FGS interval approximately 66.081 s; total source-active time 66.179 s.
The 119.590 s whole test includes the 46-second STOP/expiry wait with no further Android PUT.

After the fixture's budget reset before the first sample, the combined scenario counted **128 Spring
HTTP / 1,229 runtime SQL executions**, including browser lifecycle/auth, authorization/duplicate/order/
rate-limit probes, fixture verification reads and business operations. This is not a tracking-only
budget. Observed response classes include 200/204/401/404/409/429. Backend source-session/database
integrity checks passed; tracking provider calls remained zero. A separate earlier 77.836 s bridge
also verified COMPLETE while a server sample was still fresh; the final extended bridge additionally
proves expiry after STOP. Existing unit tests cover stale/expired/malformed responses and web logout.

Ignored evidence: .cache/i26-int01/drv-i26-02-build-verified.log, drv-i26-02-expiry-test-build.log,
drv-i26-02-device-final.log, drv-i26-02-cross-platform-final.log, customer-web-results.log,
android-results.json, process-death-results.json, drv-i26-02-revoke-recovery.log and
backend/target/drv-i26-02-tests.log. Application debug/release DEX scans confirmed that TrackingHarness,
LiveRideTrackingDeviceTest and RideSharingUiDeviceTest descriptors are absent.

Focused live server load regression: 20 accepted rides, 20 PUT + 20 GET, all 200; 700 runtime SQL
executions (440 write + 260 read), 227 ms local burst, zero tracking provider calls. These are local
Windows/Docker numbers, not production p95/p99 or battery measurements. Provisioning is real REST.

The unchanged deterministic 30-minute JVM model asserts 360 synthetic callbacks, 90 PUT / 90 HTTP,
270 skips, zero failures and maximum one listener/flight. It excludes initial preflight and ordinary
application reads and is not a 30-minute physical measurement. No hardware energy/CPU aggregate was
measured. No GPS coordinates, tokens, phone numbers or customer contacts are retained in this report.

Initial gates exposed missing test imports and a browser-peer selector mismatch; both were corrected.
An initial lint FIR failure and asynchronous notification race were followed by the passing final
build/lint and explicit publication wait. Acceptance deadlines and backend security were not relaxed.

## Changed files and verdict

Production/build changes:

- mobile/driver-android/app/build.gradle.kts
- mobile/driver-android/app/src/main/java/eu/taxido/mobile/app/TaxidoApplication.kt
- mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/DriverShift.kt
- mobile/driver-android/app/src/main/java/eu/taxido/mobile/core/location/DriverLocationService.kt
- mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverScreen.kt
- mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/ride/ActiveRideScreen.kt

Tests, fixtures, runners and documentation:

- backend/src/test/java/eu/taxido/backend/AndroidRideTrackingFixture.java
- mobile/driver-android/app/src/test/java/eu/taxido/mobile/RideTrackingTest.kt
- mobile/driver-android/app/src/test/java/eu/taxido/mobile/RideTrackingSessionTest.kt
- mobile/driver-android/app/src/androidTest/java/eu/taxido/mobile/RideTrackingDeviceTest.kt
- mobile/driver-android/app/src/androidTest/java/eu/taxido/mobile/LiveRideTrackingDeviceTest.kt
- mobile/driver-android/app/src/androidTest/java/eu/taxido/mobile/RideSharingUiDeviceTest.kt
- mobile/driver-android/scripts/Run-RideTrackingIntegrationGate.ps1
- mobile/driver-android/scripts/i26-customer-web-gate.mjs
- docs/product/i26-driver-tracking-core.md
- docs/product/i26-live-integration-gate.md
- docs/product/drv-i26-02-active-ride-activation.md

**COMPLETE for the requested controlled debug/UAT integration; physical UAT remains NOT RUN.** Production activation remains blocked pending physical Android UAT, real GNSS,
OEM/Doze/network/lock-screen and hardware battery/CPU evidence, plus existing visual/privacy approval.
No physical device was present in the initial adb inventory; the only subsequent device is an API 37
emulator. Existing browser UTC-clock and non-atomic lifecycle-read limits remain. Full repository tests,
real Google Maps/Navigation smoke, production load, public-CA transport and deployment were not run.
No automatic next stage is authorized or started.
