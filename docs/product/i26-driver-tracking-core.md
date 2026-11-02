# I26-DRV01A — adaptive ride location tracking core

Current activation follow-up: [DRV-I26-02](drv-i26-02-active-ride-activation.md) adds an explicit
debug/UAT-only Activity launcher and sharing UI. Release remains OFF. The core-only activation
limitations below describe the original 31 October checkpoint.

31. 10. 2026. Baseline `dev` / `a2770afc456502b24b689433d894594798672a48`.
DRV-QA-01 working files are outside this delivery. No Customer Android/backend changes,
UI redesign, screenshots, customer renderer or claim of customer-visible live tracking.

I26-INT01 updates normal credential-refresh continuity and verifies the real Android/server path:
see [live integration gate](i26-live-integration-gate.md). The production activation capability remains OFF.

## Architecture and audit

Reviewed [I26 architecture](i26-live-tracking-architecture.md), [HTTP contract](i26-backend-contract.md),
[AD01](driver-location-foundation.md), [MD02](android-driver-shift-service.md),
[Android background rules](android-background-location.md), [MN01](android-driver-navigation.md),
DriverShift/DriverLocationOwner/AndroidLocationSource/DriverLocationService, DriverRepository,
DriverViewModel, TaxidoApplication, DriverNavigationOwner, auth refresh/logout and I21/I22/MD02/MN01 tests.

The smallest extension keeps **one DriverLocationOwner** and **one existing TAXIDO location FGS**.
`TrackingPurpose.DISPATCH` retains AD01; `ACTIVE_RIDE` uses the booking-specific I26 writer.
`RideTrackingCore` runs inside the owner's pipeline; it cannot independently subscribe to GPS.
An application-scoped mutex covers the entire source collection and its child HTTP jobs, including
cancellation cleanup. Replacement account owners use the same gate. Purpose changes cancel the old
pipeline and erase consent/receipts before a replacement can acquire the gate. A non-cooperative late
upload delays the new owner rather than permitting overlapping listeners/uploads.

`RideUploadPolicy` holds one last accepted point for distance comparison, not a GPS history or queue.
Samples/receipts are never persisted or logged. Account, verified DRIVER identity, auth epoch,
credential revision, driver, booking and tracking generation bind callbacks and responses.
Credential revision changes even when refresh preserves account and epoch. An unchanged `/me`
does not rotate this revision. Late responses cannot publish after STOP or A→B handoff.

`DriverRepository.rideLocation` sends exactly four numeric/instant fields to
`PUT /api/v1/drivers/me/bookings/{bookingId}/location`; no Idempotency-Key.
The existing transport requires HTTP 200, JSON and bounded bodies, disables redirects and network
replay, and cancels OkHttp on coroutine cancellation. The three-field receipt is checked for schema,
string instants, microsecond-normalized observedAt correlation, server time ordering and expiry.

## Activation, lifecycle and handoff

**Production ride tracking is disabled.** TaxidoApplication never enables `rideTrackingEnabled`.
No UI button, ACCEPT, FCM, boot or process-restore path calls ride activation.

Future integration contract: `DriverShift.requestRideStart(resumed, explicitRideConsent)` must be
called after a separate informed sharing action in a resumed, permission-granted Activity.
ONLINE, dispatch consent and ACCEPT do not qualify. The capability is constructor-injected only
by tests in this delivery. Preflight verifies `/me`, approved own driver profile and server Active Ride.
An in-memory ticket lasts four seconds; only promotion of the existing DriverLocationService may
consume it through `activate()`. The future Activity must send that service its existing START action,
handle Android start denial and stop on failure. The current dispatch `start()` method does not issue
a ride ticket. There is no production ride start launcher yet.

Handoff: `DISPATCH → cancel source/upload/retry/receipt → ride start ticket → same FGS promotion
with ride notification → ACTIVE_RIDE`. Confirmed ACCEPT still stops MD02 and its FGS, and does not
start I26. ARRIVE/START preserve a specifically activated ride. Existing successful I21/I22 reads
and command receipts reconcile the same driver/booking; absence, different booking, suspension,
COMPLETE or remote ABORT stop tracking. There are no automatic business commands or command replays.

Foreground/background transitions preserve a lawfully started ride FGS. Permission/provider loss,
notification STOP, logout, failed refresh, role/account/epoch changes and service destruction
cancel sampling/upload and erase local receipts. Normal same-identity credential refresh pauses the
pipeline, verifies the original driver/booking and resumes only the existing FGS with a new sample.
It does not create new consent or replay a PUT. START_NOT_STICKY, no background-location grant, no persisted consent,
no recovery worker/receiver/startup bypass and no automatic restart after completion remain intact.

Notification resources describe sharing with the accepted ride's customer, separately from dispatch.
They are selected only after a valid ride ticket; production cannot obtain one in this delivery.
Local STOP cannot undo a committed PUT: the last server point may remain accessible until its
original expiry (default at most 45 seconds). No DELETE/clear API is invented.

## Policy, retries and HTTP budget

Defaults are experimental settings, not measured SLAs:

| Constraint | Policy |
|---|---|
| Moving | 15-second target; displacement at least max(25 m, sum of both accuracy radii) |
| Stationary | 30-second heartbeat, requiring a newly measured usable sample |
| Server minimum | At least 10 seconds between attempts; successful responses also reserve a further 10 seconds |
| Sample | Existing conservative MD02 validation: finite/ranges, accuracy ≤100 m, monotonic age <20 s, wall/elapsed agreement ≤2 s |
| Receipt | Server timestamps, conservative monotonic expiry capped at 45 s from request start |
| Concurrency | One upload; samples arriving during a flight/backoff are dropped |
| Queue/history | None; no old sample retry or persisted location |

Heartbeat never republishes an old coordinate. Jitter within accuracy bounds cannot trigger a
moving upload. A delayed response cannot cause an immediate second write before the server interval.
Wall-clock changes cannot extend receipt life. New listener generations reject measurements from
before activation; network recovery requires a safe read and then another new measurement.

Network/503 and 429 use 10/20/40/60-second backoff, at most five consecutive failed attempts before
STOP. A fresh sample is required for every attempt. 401/403 and protocol/permission failures stop.
404/409 perform one read-only Active Ride revalidation; absence/different booking or failed
revalidation stops. The original PUT and business mutations are never replayed. Existing auth may
rotate credentials after 401; I26-INT01 permits verified continuity of the already-started ride FGS.

Healthy tracking adds no polling loop: initial preflight is three GETs; moving adds about four PUTs
per minute, stationary about two. Each authorized PUT renews a 45-second server authority lease.
Existing authoritative foreground reads also renew it. If a long sample gap/outage expires it,
the next eligible sample triggers **one** safe Active Ride GET and is discarded; upload waits for
a subsequent sample. There is one shared pipeline watchdog, not an Active Ride or Session HTTP timer.
Without samples there are no periodic tracking HTTP requests. The transport's existing safe auth
recovery is counted, including refresh and `/me`; tracking adds no independent credential loop.

`TrackingCounters` provides in-memory sample, accepted/rejected, stationary/throttled/invalid,
network failure/backoff, source activation/deactivation and HTTP-per-active-minute aggregates.
The auth HTTP counter counts actual AuthRepository adapter invocations, including existing application
reads and auth recovery while measured; it includes shared polling rather than pretending that work
is free. Direct push/SDK transports are outside this counter. Preflight requests remain in the aggregate.
Read rate after STOP to include the complete monotonic active duration. No GPS/PII labels, disk
per-sample logs, paid provider calls or telemetry transport are added.

AndroidLocationSource remains the same 5-second platform source, with the existing GPS/network
providers and one listener object. Navigation's existing engine contract exposes progress/arrival,
not reusable raw location. A passive platform provider alone cannot guarantee fresh heartbeat fixes
when another app/SDK is not producing them. Consequently this cut does not add a second passive
subscription or change Navigation SDK initialization, guidance, routing requests or billing.
Navigation reuse and sampling savings require a separate measured provider integration.

## Verification and evidence

JVM: `RideTrackingTest`, `RideTrackingHttpTest` plus the complete existing driver unit suite.
Coverage includes default-off/explicit consent, serial dispatch/ride and account-owner handoff,
STOP, jitter/distance/10/15/30-second boundaries, invalid/stale/duplicate samples, latency,
receipt expiry, single-flight, late callbacks, booking/account changes, phases/terminal absence,
401/403/404/409/429/503/network recovery, bounded retries, unchanged `/me` vs credential refresh,
and no business replay. A deterministic 30-minute moving/stationary scenario reports counts.

`src/trackingTest` is included only in JVM and androidTest source sets. The Android harness injects
synthetic source/API/clock through constructors and replaces the Application's private currentShift
only via reflection inside the test APK. Neither fixture nor injection switch is in the release APK.
Device coverage promotes the real existing FGS from a resumed Activity, checks truthful notification,
background/resume, immutable notification STOP and fresh-instance no-ticket behavior. Additional
on-device pipeline scenarios exercise HTTP failures, account/booking changes, phases and permission
loss. A host-controlled opt-in test holds a live ride FGS for SIGKILL, followed by no-restart assertions.
These synthetic tests do not prove live I26 backend integration or real GPS accuracy.

Actual execution on 31. 10. 2026:

| Check | Result |
|---|---|
| Complete driver JVM suite | 191 tests, 25 classes, zero failures; 18 new I26 tests |
| Debug / release / androidTest APK builds | PASS |
| Debug lint | PASS, 0 errors; 3 existing tool-version/icon warnings |
| I26 API 37 device class | 3 ordinary cases PASS; opt-in host-kill preparation excluded from ordinary run (runner reports `OK (4 tests)`) |
| Real FGS background/resume and notification STOP | PASS, one dispatch PUT + two ride PUTs, maximum one listener/flight |
| Active ride FGS SIGKILL → replacement process | PASS; no ticket, tracking or location notification after restart |
| Active ride FGS actual FINE + COARSE revoke → replacement process | PASS; no automatic restart |
| Existing MN01UiDeviceSuite (I21/I22/MD02/MN01 UI, permissions, storage) | 23 tests PASS on API 37, screenshots disabled |
| Test fixture descriptors in debug/release application DEX | Absent (test APK only) |
| Live Spring/I26, live full I21/I22/MD02 fixture suites | NOT RUN in this delivery; mock HTTP and synthetic device harness are not live backend evidence |
| Physical phone / battery | No physical device attached; BATTERY_NOT_MEASURED |

Thirty-minute deterministic scenario (15 minutes moving, 15 minutes stationary/jitter, five-second
synthetic samples): **360 callbacks, 90 actual PUTs, 270 skipped samples, 90 HTTP calls, approximately
3 requests/minute, 0 failures, maximum 1 listener and 1 flight**. There is one source activation and
one deactivation. The core-only scenario starts after preflight; a full explicit start adds three
healthy preflight GETs (93 tracking-related requests total), plus existing application polling if
visible. For each separate NETWORK and 503 scenario: 7 PUTs + 6 recovery GETs, 6 failures,
5 backoffs and bounded STOP. These counts are asserted in JVM tests, not battery measurements.

Reproduce with JDK 21 and the repository's existing SDK/toolchain. On this Windows profile use the
existing ASCII cache/path workaround, without committing host configuration:

```powershell
subst T: (Get-Location).Path # only if T: is not already mapped
$env:GRADLE_USER_HOME='C:\Android\Gradle\user-home'
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Android'
T:\mobile\driver-android\gradlew.bat -p T:\mobile\driver-android '-Pkotlin.incremental=false' :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintDebug
adb -s emulator-5554 install -r T:\mobile\driver-android\app\build\outputs\apk\debug\app-debug.apk
adb -s emulator-5554 install -r T:\mobile\driver-android\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -e class eu.taxido.mobile.RideTrackingDeviceTest eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner
```

For actual process-loss/revoke checks, run `RideTrackingDeviceTest#holdActiveTrackingForHostKill`
with runner flag `i26ProcessKill=yes`. Wait for private `no_backup/i26-kill-ready` = READY and verify
`DriverLocationService` is foreground via dumpsys. SIGKILL that target process via run-as, or revoke
both location permissions. Then run `RideTrackingDeviceTest#afterActualProcessDeathNoTrackingTicketOrService`
in a new process. Preparation is intentionally interrupted by the host; its runner termination is
expected, while the post-restart assertion must pass. Run instrumentation phases sequentially.
The unchanged MN01UiDeviceSuite requires a clean debug app and a synthetic emulator geo feed for its
existing real-platform location test. Leave `captureScreenshots` unset.
That screenshot-free UI run uses the preserved, uncommitted DRV-QA-01 opt-in guards in this working
tree. They are deliberately excluded from this commit. On a clean checkout, land that QA change
separately before running legacy UI suites that otherwise capture images.

## Physical/live gates and Figma handoff

**BATTERY_NOT_MEASURED.** Only an emulator is available. Callback/request reductions do not prove
low power use. Physical/OEM/Doze/tunnel/background permission behavior, live HTTPS I26 receipts,
server-driven revocation/ABORT, privacy/Play review and final consent copy remain release gates.
Existing UI visual approval remains PENDING. No screenshots were generated.

Controlled physical energy protocol: record model/API/OEM/build and environment; use synthetic
test accounts/routes only; compare equal-duration idle, dispatch, ride stationary, moving and
navigation-plus-ride scenarios with the same permissions, screen/lock, network and GNSS conditions.
Reset `adb shell dumpsys batterystats --reset` before each run, unplug power for measurement,
capture `adb shell dumpsys batterystats --charged` afterward and use an Android Studio System Trace
or Perfetto power trace where the device exposes rails. Record GPS usage time, radio activity,
source/listener counts and actual HTTP aggregates alongside energy, repeat runs and report variance.
Keep traces private: system tooling may contain unrelated device/app data. Emulator power estimates
cannot close this gate. Do not change navigation billing or add provider calls to obtain counters.

Figma integration must approve the separate sharing explanation, permissions/denial/STOP behavior,
notification wording and any acknowledgement that the last point can remain until expiry. Then add
a narrowly scoped visible Activity launcher around the existing ticket/promotion contract, enable
the capability deliberately, and run live/physical/privacy gates before release. This core alone
does not mean a customer can see live tracking.
