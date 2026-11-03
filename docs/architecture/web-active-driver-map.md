# WEB-NEXT-05B2 — Active customer driver map

Date: 2026-11-03. Branch dev. Baseline a70a59e309bb564c59646c2fc5ccaf7ff9d2aebb.
Final delivery SHA: `git log -1 --format=%H -- docs/architecture/web-active-driver-map.md`.
This command resolves the commit containing this report without a self-referential hash.
**REAL_GOOGLE_SMOKE_NOT_RUN. Provider configuration stays OFF; no production Google PASS.**

## Audit and data flow

Read root/web AGENTS.md, WEB-NEXT-04D/04E, 05A and 05B1 documentation, bundled Next use-client
guidance, BookingDetailScreen/booking-detail, Booking/assignment/location adapters, shared Maps
loader/config, map renderer and their fixtures. Unrelated AGENTS.md, Android QA, DRV-QA-01,
web_old and original next-env.d.ts changes are preserved and excluded.

The existing CUSTOMER chain remains Booking owner /me + Booking GET, assignment owner /me +
assignment GET, and an admitted location owner /me + driver-location GET. Tracking still requires
explicit Sledovať vodiča. Inside it, Zobraziť vodiča na mape opens the optional external map.
Closing the map does not disable text tracking; Vypnúť sledovanie clears both. No endpoint,
rewrite, Spring implementation, DTO, table, polling timer or extra owner check is introduced.

The map consumes only validated Booking stops and DriverLocation from the existing model.
Stops are PICKUP/VIA/DROPOFF, never the previous route draft. DriverLocation retains finite
coordinate ranges, positive bounded accuracy, UTC observedAt/expiresAt and expiry validation.
Actual Spring still decides CUSTOMER ownership, assignment and source-session eligibility.
Timestamp, accuracy, Booking status and reserved vehicle remain in the existing text detail.
Markers have descriptive titles; no name, plate, contact, Booking ID or account ID is sent as
marker content. No road polyline, address inference, trajectory, animation, ETA or prediction exists.

## Lifecycle, freshness and camera

DriverTrackingMap owns map visibility separately from model tracking consent. TrackingProvider
mounts only after explicit open and calls existing useGoogleMaps(false). The new boolean suppresses
Places loading; the route editor keeps its default Maps/Marker/Places behavior. Both use the same
validated map-config.json and googleLibrary loader/options/cache. No second provider configuration.

TrackingCanvas owns one MapsLibrary.Map for its mounted runtime, independent of Booking/assignment
object identities. Normal refresh temporarily sets assignment:null; it passes empty stops/null GPS
to the existing canvas rather than unmounting it. Inconsistent/stale/hidden/error states therefore
hide sensitive markers. The current driver marker is updated in place and its position is cleared
when unusable. A 204, GPS failure, assignment binding change or local expiry removes the point.
No map code starts a GPS GET or expiry timer. Existing model expiry removes data without HTTP;
presentation additionally checks expiresAt before rendering or explicit recentering.

Terminal Booking status removes the map immediately, before any new GPS read. Tracking off,
navigation/unmount, logout/account/session-generation change remove the owner. Session generation
and Booking identity key the map visibility component; delayed model/loader responses cannot revive
a former map. Hidden tabs keep the map instance but remove markers and stop existing polling;
foreground verifies the lifecycle before showing any point. Consent and visibility are memory-only.

The initial valid set is fitted once. GPS updates, Booking refresh and container resize never refit
the camera, so manual pan/zoom is retained. Vycentrovať vodiča explicitly centers the current unexpired
sample. Native keyboard shortcuts, zoom/pan and cooperative mobile gestures are enabled. Controls
sit outside the canvas/attribution. Shared Lato/palette/buttons/panels remain, with 44 px hit areas,
360 px mobile and 440 px desktop canvases. No custom high-frequency motion is added.

Cleanup removes timers, Maps listeners, marker map/position references and owned DOM. Constructor,
SDK/auth/capability/deadline failures show an unavailable message while retaining the authoritative
Booking/text detail. Failed readiness cannot be cleared by a late idle event. The SDK has no generic
application quota-error callback; bootstrap denial/auth failure/readiness timeout fail safely, and
operator diagnostics distinguish the actual provider cause. No claim that a GPS error means an
offline driver is introduced. Disabled/invalid config never creates a map or demo replacement.

## External data, billing and release blockers

Application GPS remains only in the mounted model and current marker/camera references. There is
no localStorage/sessionStorage/URL/analytics/error-log GPS write and no location history array.
Existing session/CSRF cookies and recovery storage are unchanged. Test recordings remain disabled.

Opening a map exposes current stop/driver coordinates to Google Maps JavaScript through marker
positions, bounds and camera operations, plus the displayed region and normal SDK network metadata
(such as IP/referrer/browser key). Coordinates must not be described as staying private merely because
marker drawing happens in JavaScript. The SDK/network transfer and provider-side retention were not
audited with a live project. Treat displayed coordinates as shared with the external provider.
The UI discloses this before opening. It does not constitute an approved legal basis for the driver's
location disclosure. Operator must approve applicable terms, driver/customer notices, lawful basis,
recipient/retention arrangements and deployment privacy policy before activation.

Official references checked for this checkpoint:

- [Loader libraries](https://developers.google.com/maps/documentation/javascript/load-maps-js-api): explicit library imports.
- [Map reference](https://developers.google.com/maps/documentation/javascript/reference/map): camera/keyboard/gesture behavior.
- [Advanced markers](https://developers.google.com/maps/documentation/javascript/reference/advanced-markers): position/map/title lifecycle.
- [Usage and billing](https://developers.google.com/maps/documentation/javascript/usage-and-billing): map loads can incur Dynamic Maps charges; no free-use or numeric price assumption.
- [Provider errors](https://developers.google.com/maps/documentation/javascript/error-messages): actual auth/quota/deployment diagnostics.
- [EEA terms](https://cloud.google.com/terms/maps-platform/eea): external data collection and location/privacy obligations require project-specific review, including restrictions on providing personal data.
- [API security](https://developers.google.com/maps/api-security-best-practices): browser API/referrer restrictions and separate server keys.

Map construction occurs once per conscious opening, not once per refresh. Closing and opening again
may incur another map load even when the loader is cached. No Places, Routes, Directions, Matrix or
paid geocoding is requested by tracking. No synthetic Google charge is calculated.

The committed map-config.json remains enabled=false. No authorized restricted project or approved
billing limits were supplied, so no live Google call was attempted. Release still needs an approved
Map ID/browser key, enabled APIs, actual origin/referrer restrictions, quotas/billing alerts, privacy
approval and a bounded live smoke of renderer, attribution, keyboard/mobile/resize and failure states.
Fixture tests cannot establish real geographic rendering, provider permissions, billing or live PASS.

## Tests and measurements

| Gate | Result | Ignored evidence under .cache/web-next-05b2 |
| --- | --- | --- |
| Typecheck | PASS | typecheck.log |
| ESLint with zero warnings | PASS | lint.log |
| Unit tests | 187/187 PASS | unit.log |
| Real-mode production build | PASS | final-build.log |
| Full browser contracts, including 04D/04E/05A/05B1 | 135/135 PASS | contract-final.log |
| Focused new map cases | 17/17 PASS, included in 135 | map-focused.log |
| Preview browser regressions | 8/8 PASS | preview.log |
| Real HTTPS Booking/lifecycle/map presentation | 17/17 PASS | https-booking-final.log |
| Real HTTPS login/quote handoff | 6/6 PASS | https-handoff.log |
| Real HTTPS public prices | 6/6 PASS | https-public.log |
| Authorized live Google provider smoke | NOT RUN | REAL_GOOGLE_SMOKE_NOT_RUN |

The 29 HTTPS cases use real Spring/PostgreSQL; Google SDK/config interception is explicitly
simulated. Initial fixture startup stopped because Docker was not running; starting the engine
allowed the final isolated run. Browser fixture clock steps were synchronized with settled reads
and map creation before the final passing run; no product timeout or assertion threshold was relaxed.
Preview retains existing asset aspect-ratio/LCP warnings. Fixture-only layout screenshots at
390/768/1440 were produced; 390/1440 controls were visually inspected. These are not Google renderer
or private GPS screenshots. No actual Google network payload, map rendering or billing was verified.

| Real Spring/PostgreSQL measurement with simulated Google SDK | Result |
| --- | --- |
| 60 settled foreground cycles / ten synthetic browser minutes, 204 GPS | 1 map initialization, 0 polling remounts, 30 actual GPS GET, 300 HTTP, 1,710 JDBC executions |
| Explicit close/reopen after those cycles | Second map initialization; no new tracking loop |
| Hidden tab for 60 synthetic seconds, map retained | 0 GPS GET, 0 HTTP, 0 JDBC executions; map initialization count stays 2 |
| Foreground after hide | Existing lifecycle resumes; same second map instance |
| Detail reload then conscious tracking/map reopen with fresh GPS | Fresh page starts at 1 map; same instance through new GPS and terminal cleanup |
| Separate successful 200 location owner/read probe | 2 HTTP, 15 JDBC executions |

The existing 04D non-tracking baseline remains 240 HTTP / 1,380 JDBC executions for 60 cycles.
The map adds zero HTTP/JDBC to the existing 04E 204 tracking measurement. The 200 probe is a single
read, not a production forecast or 60-cycle 200 extrapolation. Exact map counters are fixture calls,
not provider billing records. The 390/768/1440 browser cases independently assert the same stable
one-map/60-cycle behavior, unchanged camera until explicit recenter, and 30 admitted GPS reads.

The browser fixture covers explicit opt-in/open/close/reopen, Maps/Marker-only imports, normal pending
reads, 60 lifecycle cycles at each of 390/768/1440, ASSIGNED/ARRIVED/IN_PROGRESS, marker update,
assignment replacement, 204 before/after a sample, exact expiry without HTTP, terminal cleanup,
session/account/logout with delayed GPS, hidden/foreground, invalid/OFF config, bootstrap/quota-style
denial, auth/capability/constructor/readiness failure, resize, keyboard recenter and scoped Axe.
Existing 04D/04E/05A/05B1 contracts retain foreign CUSTOMER, malformed DTO, deadlines and regression
coverage. Quota-style denial is a simulated SDK bootstrap failure, not actual Google quota exhaustion.

The real HTTPS gate is nginx -> production Next -> Spring -> disposable PostgreSQL 17.11 with
real owner/assignment/GPS reads and bearer-authenticated test driver PUT. Google alone is an SDK
fixture. No coordinates or private payloads are printed. Real GPS expiry still waits 46 wall-clock
seconds and checks a bodyless server 204. Measurement counters cover runtime JDBC execute calls,
not transaction protocol traffic or private control/migration connections. Virtual browser minutes
are not production wall-clock load, latency, mobile battery or Google billing measurements.

Reproduce using Node 24, JDK 21, Chrome, Docker and the existing ASCII checkout workaround:
`npm run typecheck`, `npm run lint`, `npm test`, real-mode `npm run build` with explicit upstream,
owned Next on 3001 and playwright.spring.config.ts. Stop Next before separate Run-NextHttpsGate.ps1
invocations with -BookingLifecycle, -PublicRideOptions -RideHandoff, and -PublicRideOptions; provide
-ConfirmIsolated, new protected -PrivateDirectory, and absolute -Node/-Nginx paths. Run preview
playwright.config.ts separately via its own dev server. Do not concurrently mutate .next.
Evidence logs stay ignored in .cache/web-next-05b2. Test TLS is self-signed, not public-CA evidence.

## Scope and verdict

Changed files: web/src/features/booking/DriverTrackingMap.tsx,
web/src/features/booking/BookingDetailScreen.tsx, web/src/features/route/useGoogleMaps.ts,
web/src/styles/RouteProvider.css, web/tests/fixtures/google-provider.js,
web/tests/backend-contract/booking-detail.spec.ts, web/tests/booking-create-live/create.spec.ts,
web/README.md and this document. booking-detail.ts and all main backend code remain unchanged.

**Technical checkpoint PASS; final production Google PASS withheld.** Existing non-atomic Booking/assignment/location reads and client UTC clock skew
remain limits; mismatches fail closed. Physical driver hardware, production load, actual Google
quota exhaustion, public-CA/deployment and final privacy/provider approval are not verified here.
No automatic activation, deployment, Android work or next-stage work is included.
