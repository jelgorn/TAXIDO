# WEB-NEXT-05B1 — Customer map selection

2026-11-03, dev, baseline 635f12ea25503a8d9194584676c54fc80bb5c38b.
Delivery SHA: `git log -1 --format=%H -- docs/architecture/web-customer-map-selection.md`.
**REAL_GOOGLE_SMOKE_NOT_RUN. No final production Google PASS or activation.**

## Audit and flow

Reviewed root/web AGENTS.md, dirty Git state, WEB-NEXT-03A in web/README.md,
anonymous pricing and authenticated quote/handoff architecture, and WEB-NEXT-05A completeness.
Inspected TaxidoLanding, RideScreen, RouteTools/RouteDraft, GoogleRouteMap, PlaceSearch,
useGoogleMaps/loader/config, RidePicker/RideEstimates, QuoteCheckout and Spring public route/options
contract. Existing GPS/manual/Places adapters are retained; no second map SDK, endpoint or draft.

Previously the real editor offered a map displaying already-selected markers and explicit Places,
GPS and coordinate tools. Now users choose Nástup/Cieľ on the map, click coordinates, move a draggable
marker, or pan with the keyboard and explicitly select the map center. Prominent existing Places
search actions remain available separately for each endpoint. Clear removes an endpoint; swap moves
its entire context. On mobile/tablet up to 768 px the map precedes the existing form panel; desktop
keeps the existing split view. Manual coordinates stay collapsed as an advanced fallback. Existing
Lato, #664B68 palette, components, App Router and backend remain unchanged.

Landing text remains an unverified intent. Places returns a genuine selected place ID and the existing
location-only request validates its coordinates. A map point receives the truthful label
Bod vybraný na mape, with coordinates and an explicit warning that no postal address was verified.
No street/building name, road polyline, driver position, distance-based price or ETA is fabricated.
No provider error falls back to the demo map. Committed map-config.json remains disabled.

## Contracts and lifecycle

RouteDraft adds mapTarget (pickup/dest), map source, explicit target/clear actions. Selection still
uses the existing finite/range/seven-decimal coordinate validation and global revision. Selecting a
target cancels a pending search and invalidates its revision without discarding existing points.
Text edits clear old coordinates; clear removes text/input/source/context; swap retains complete
point objects. Equal endpoints cannot become a valid route. Reload/account changes retain the
existing reset policy; no coordinates or place details are stored on disk, in URLs or diagnostics.

Map uses one existing MapsLibrary.Map per mounted editor, one click listener and the existing
AdvancedMarkerElement instances. Native gmpDraggable + gmp-dragend commits a validated point only
at drop; revision-bound callbacks reject old generations. A keyboard-accessible center button is
available after map readiness. Selected target uses aria-pressed, live status, 44 px controls and
source-specific confirmation. Resize/point fitting is presentation only. Cleanup removes click,
marker DOM events, SDK listeners, timers, markers and ResizeObserver. A map readiness timeout
fails closed; a late idle event cannot authorize a selection after timeout. Marker capability/auth
failures retain truthful error messages and the manual/GPS alternatives.

Places UI Kit remains BasicPlaceAutocompleteElement: explicit open per endpoint, widget-managed
prediction UI/attribution, gmp-select/place.id and gmp-error. The existing Place.fetchFields requests
only location, disables duplicate selections and applies its 10-second deadline/disposal/revision
guards. Changing map target, point text, swap, clear, navigation or account invalidates old results.
No custom scraping of widget Shadow DOM, extra text prediction loop or reverse geocoding is added.

Valid endpoints proceed to the existing four-category RidePicker (ECONOMY, BUSINESS, FIRST_CLASS,
XX7). Only explicit calculation calls Spring POST /api/v1/public/ride-options. Prices/availability,
route metrics and coverage remain server-authoritative. Authenticated quote recalculation,
explicit acceptance, profile checks and separate CASH Booking confirmation remain unchanged.
Map gestures cannot issue Booking POST, routing, Matrix or driver ETA requests.

## Provider, billing and release boundaries

Official sources checked on 2026-11-03:
- [Basic Places UI Kit](https://developers.google.com/maps/documentation/javascript/places-ui-kit/basic-autocomplete): place-ID selection and the separate UI Kit session billing model.
- [Draggable advanced markers](https://developers.google.com/maps/documentation/javascript/advanced-markers/draggable-markers): gmpDraggable, gmp-dragend and keyboard interaction.
- [EEA guidance](https://developers.google.com/maps/comms/eea/places): the UI Kit distinction does not waive the applicable project agreement or approval of exported Place Details use.
- [API key security](https://developers.google.com/maps/api-security-best-practices): application/referrer and API restrictions, separate keys and monitoring.

Do not hide or cover native map/Places attribution. Controls are outside the map canvas, not overlays
on its attribution area. Map initialization may incur a Maps load on each editor mount/navigation;
the loader cache does not make new map instances free. Opening/using Places creates provider-managed
sessions; field fetching is a separate operation subject to the configured agreement/SKUs. No numeric
cost or free-quota claim is made. No paid geocoding per drag, Routes, Matrix, pricing-per-pan or
unrequested Places session is introduced. Explicit GPS remains one getCurrentPosition, not tracking.

Enable only a separately approved deployed map-config.json with restricted browser key, own valid
JavaScript Map ID, language sk and region SK. Existing schema rejects malformed keys/IDs; runtime
auth/capability failures fail safely. Syntax validation cannot certify a real key's permissions.
Never place the server Routes key in browser config. Operator must verify enabled APIs, EEA/project
terms, actual referrer URLs (including test origin), approved quotas and billing alerts before smoke.
No authorized enabled test-project configuration or billing approval was supplied; the committed
public configuration is disabled, so no paid live provider test was attempted. No credentials were
added to Git. A genuine Google PASS requires a separate bounded live test of both searches, map,
marker/keyboard edits and attribution/error behavior on the actual restricted project/origin.

## Verification

| Gate | Result | Local evidence under .cache/web-next-05b1 |
| --- | --- | --- |
| TypeScript | PASS | final-typecheck.log |
| ESLint, zero warnings | PASS | final-lint.log |
| Node unit tests | 187/187 PASS | final-unit.log |
| Real-mode production build | PASS | final-build.log |
| Browser/backend/provider contracts, including WEB-NEXT-04/05A | 118/118 PASS | contract-final.log |
| Preview browser regressions | 8/8 PASS | preview.log |
| Real HTTPS Booking/lifecycle and map-to-backend bridge | 17/17 PASS | https-map-bridge.log |
| Real HTTPS auth/login quote handoff | 6/6 PASS | https-handoff.log |
| Real HTTPS public Spring prices | 6/6 PASS | https-public.log |
| Authorized live Google smoke | NOT RUN | REAL_GOOGLE_SMOKE_NOT_RUN |

The 118 browser cases include 390/768/1440 map controls and scoped Axe/keyboard checks.
The 29 real HTTPS scenarios use Spring/PostgreSQL, including one mocked-SDK map-to-backend bridge.
The earlier 16-case Booking run was repeated as the 17-case suite and is not counted twice.
Preview emits existing asset aspect-ratio/LCP warnings; all eight preview assertions pass.

The Google browser fixture intercepts SDK loading and implements the documented event/property
contracts using synthetic points. It is not Google geographic/rendering/billing evidence. New cases
exercise map click, marker drop, keyboard center, clear, destination Places selection, all four
category choices, no implicit price/Booking POST and 390/768/1440 geometry + scoped Axe. Existing
cases exercise pickup Places, GPS, swap, stale/double replies, auth failure, quotas, invalid config,
provider failures, Back/Forward and listener disposal. A new timeout test rejects a late Place result
following a target change. Unit tests cover map labels/context, stale revisions, clear and equal points.

An additional bridge test uses only a synthetic Google SDK/config while actual selected coordinates
flow into real Spring price, authenticated quote and explicit CASH Booking calls. It asserts no
Booking exists before explicit confirmation. This is real backend evidence with a mocked map source,
not a live Google selection.

Existing HTTPS gates use real nginx → Next → Spring → disposable PostgreSQL 17.11, actual quotes,
profile/session/Booking REST and test-only deterministic routing. They do not validate Google. No
Spring main, security, SQL, payment contract, Android or coverage change is included.

Reproduce with Node 24, Chrome, JDK 21 and Docker using the existing ASCII checkout workaround:
`npm run typecheck`, `npm run lint`, `npm test`, backend=true build with explicit loopback upstream,
then playwright.spring.config.ts against the owned real-mode server. Stop that server before existing
Run-NextHttpsGate.ps1 runs separately with -BookingLifecycle, -PublicRideOptions -RideHandoff,
and -PublicRideOptions. Each invocation requires -ConfirmIsolated, a new -PrivateDirectory,
and explicit -Node/-Nginx paths.
Run dev-only preview via playwright.config.ts separately. Logs stay ignored under .cache/web-next-05b1;
TLS fixtures/certificates use protected C:/Temp/taxido-05b1-* directories, self-signed test PKI only.
No screenshots/traces/videos of private data are retained. Original next-env bytes are restored.

## Changed files and verdict

- web/src/features/route/draft.ts
- web/src/features/route/GoogleRouteMap.tsx
- web/src/features/route/RouteTools.tsx
- web/src/features/screens/RideScreen.tsx
- web/src/styles/RouteProvider.css
- web/tests/fixtures/google-provider.js
- web/tests/booking-create-live/create.spec.ts
- web/tests/route-draft.test.ts
- web/tests/backend-contract/route.spec.ts
- web/README.md
- docs/architecture/web-customer-map-selection.md

**Technical checkpoint PASS; final production Google PASS withheld.** Production map configuration remains OFF. Live Google/provider/terms/billing,
public-CA deployment and existing operator/legal/operational gates remain open. Android, production
load, real Google quota exhaustion and deployment are not tested here. Unrelated AGENTS.md, Android
QA work, DRV-QA-01, web_old and original next-env changes are preserved. No automatic 05B2 work.
