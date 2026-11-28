# Anonymous pricing and availability

Status: WEB-NEXT-03B1-C configurable price validity and real Next/Spring/PostgreSQL verification; the public feature remains disabled by default. Earlier audit/checkpoint evidence is retained below; the current TTL policy and C verification supersede the earlier five-second limit. Deployment remains excluded.

FINOPS-01B keeps the public admission gate and reserves one Google Routes unit per HTTP attempt
from the durable non-owned allocation shared with demo geometry. One route still feeds four
categories. Only the authenticated quote entry point can spend the owned reserve.
[Implementation and activation](../FEATURE_MATRIX.md#finops-01b) · [Verification](../STATUS.md#finops-01b)

## Checkpoint and audited boundaries

WEB-NEXT-03A is checkpointed separately at `ae8ead1e162fc67aeef76922b7db62e4027dc9b7` on dev. Typecheck, ESLint and 33 unit tests were rerun successfully before the checkpoint. Its preceding browser/provider/live/HTTPS evidence remains in web/README.md; those suites were not rerun during this audit. Unrelated AGENTS.md, DRV-QA-01, generated next-env.d.ts and web_old changes are excluded from the checkpoint.

QuoteService.create requires an authenticated active CUSTOMER, routes outside a database transaction using Propagation.NEVER, validates VerifiedRoute.validFor, locks the active tariff and account in a short transaction, invokes PriceCalculator and persists an owner-bound PriceQuote. BookingService.create requires a customer profile, an owned unexpired quote and an idempotency key. These contracts must remain unchanged. Anonymous discovery must not call QuoteService.create, BookingService or AutomaticDispatchEvaluation.

PriceCalculator owns the existing km/minimum/outside-municipality/VAT rules. RoutingProvider owns trusted route metrics and geography. PilotCoverage validates approved conservative cells; client labels and Google Places names do not determine tariff regions. PricingRepository.activeTariff selects active EUR/TAXI tariffs with regional precedence and FOR SHARE locking. Public calculation must use a short writable transaction for that lock, not a read-only PostgreSQL transaction, and must not hold it during routing.

DriverDispatchDiscovery.eligibleRelationSql is the owning-module policy for active verified DRIVER accounts, approved online drivers, active approved category vehicles, current assignments and compatible active fleets. DispatchDiscoveryRepository.availableRelationSql adds active capacity-reservation exclusions. DriverLocationDiscovery.freshRelationSql uses DriverLocationPolicy freshness, future skew and accuracy. GeographicDriverDiscovery currently accepts a Booking-owned DispatchPickup and excludes historical booking offers: public discovery must not manufacture a booking UUID to reuse that signature.

## Proposed public contract

Reserve exactly POST `/api/v1/public/ride-options`; no generic public API allowlist. Input contains only pickup, dropoff and optional stops (maximum eight), using the existing decimal/range and consecutive-distinct-point rules. Reject unknown properties rather than silently accepting price, account, tariff, vehicle, driver, provider URL or ETA hints. Bound raw request bytes before JSON parsing, including chunked bodies.

Return a public projection with calculatedAt, expiresAt, verified route distanceMeters/durationSeconds, and one result for each of ECONOMY, BUSINESS, FIRST_CLASS and XX7. A priced result contains EUR gross estimate from PriceCalculator; it contains no tariff snapshot, quote ID, driver/vehicle/fleet IDs, counts, coordinates or contacts. A future authenticated quote must be recalculated before booking and explicitly reconfirmed if its price changes. All responses, including errors and rate limits, require no-store.

Proposed state precedence: missing supported regional pricing maps to UNPRICED, disabled operational dispatch gates to SERVICE_NOT_READY, no fresh eligible nearby candidate to NO_NEARBY_DRIVER, valid candidate snapshot to REQUESTABLE, and discovery failure to AVAILABILITY_UNKNOWN. REQUESTABLE means only an eligible candidate was observed, not acceptance, reservation or guaranteed fulfilment. NOT_OFFERED requires an explicit offering policy; absence of a tariff alone must not invent that policy. Final DTO/state names remain subject to implementation and tests.

## Smallest safe implementation

1. Add a public estimate application service that invokes the configured RoutingProvider once, validates its result and reuses PriceCalculator for four category tariffs. Do not persist PriceQuote or introduce nullable/artificial ownership. No pricing-formula extraction is necessary because PriceCalculator is already shared and pure.
2. Add a Dispatch-owned aggregate read method composed from the existing available/fresh relations. Reuse the bounded geographic calculation without the booking-specific offer exclusion. Return only existence/freshness-bound validity to the public service. Do not run Route Matrix, rank drivers publicly, reserve capacity or create offers.
3. Require offers enabled, automatic evaluation enabled, orchestration worker enabled and a configured ETA provider before representing dispatch as requestable. Configuration flags do not prove worker health; until a trustworthy readiness signal is established, report uncertainty rather than claiming live operational health.
4. Add a dedicated exact-path security chain before cookie/bearer chains. Permit only the intended POST, avoid identity filters and session creation for this read-only public operation, and reject Cookie/Authorization headers at that boundary. Scope CSRF exemption only to this isolated chain. Existing quote/booking/customer chains retain their CSRF and role checks. Frontend fetch uses credentials:omit and redirect:error; it must not use the authenticated mutation/refresh queue.
5. Add a separate public request budget before routing so anonymous traffic cannot consume the entire shared Google pricing reserve. Keep provider attempt budgets, timeouts and concurrency enforced by the existing adapter. Add public bounded admission, a failure circuit and fixed-cardinality outcome counters; do not log raw paths containing route data, payloads, IP addresses or coordinates.
6. Reuse RidePicker with an explicit four-category label/enum map. Request estimates only on explicit action for a valid route, not on keystrokes. Keep estimate results in ExperienceProvider, bound to route revision and deadline. Abort/discard old results after edits, swap, session invalidation, navigation or newer requests. Require explicit category selection before login handoff; never issue booking/payment commands.

## Abuse, retention and operational review

Public budgets must include a process-wide hard cap, bounded concurrent requests and bounded/expiring per-client rate state. Never trust arbitrary forwarded IP headers. Deployment must define the trusted edge/client-address boundary and enforce an aggregate cap across instances; Origin, Referer and CORS are not rate limits. Exhaustion must fail before a paid provider call. A successful request may include provider retries already bounded by adapter policy, so budget tests must count actual attempts as well as public requests.

Prefer in-flight duplicate suppression and a very short in-memory snapshot over persistent route caching. Bound entry count and validity by tariff expiry, GPS freshness and estimate TTL. Never retain anonymous precise routes indefinitely. No raw coordinates or client identifiers belong in metric tags. Cached readiness cannot outlive the underlying GPS snapshot and cannot turn a provider/discovery failure into positive availability. Anonymous lookup permits inference even without exact counts; strict global/per-client limits and an operational disable switch remain necessary.

## Verification still required

NOT RUN for WEB-NEXT-03B1: unit tests; Spring/PostgreSQL public endpoint integration; public/authenticated price parity; cookie/bearer/CSRF isolation; quote and booking security regressions; invalid/oversized/unknown-field input; missing coverage/tariffs; all category outcomes; stale GPS/capacity/fleet/driver eligibility; dispatch readiness; circuit/rate/concurrency/provider budgets; no business writes; no private DTO data; frontend stale revision/expiry/category/login flow; browser and HTTPS regressions after implementation.

Paid provider smoke: NOT RUN. No authorized credentials/budget were supplied or activated. Deterministic routing fixtures must be used for verification. No screenshot, video or trace is required or permitted.

The public feature remains unavailable. Future booking, authenticated requote/reconfirmation, dispatch health signalling and payment integration are separate gates. No 03B1 implementation commit or deployment is claimed.

## WEB-NEXT-03B1-A implementation (2026-11-02)

The preceding sections describe the original audit, not the final implementation status. This section supersedes proposed behavior where different. No frontend, mobile, payment, dispatch command or database schema changes are needed.

### HTTP contract

Exactly `POST /api/v1/public/ride-options`, `Content-Type: application/json`, with no query parameters, Cookie, Authorization, URL session ID or X-XSRF-TOKEN. Input is a JSON object containing only:

```json
{"pickup":{"latitude":48.1,"longitude":17.1},"dropoff":{"latitude":48.2,"longitude":17.2},"stops":[]}
```

The coordinates above illustrate shape, not approved coverage or a price. Pickup/dropoff are required. Stops may be omitted/null or contain up to eight non-null points. Each point contains only latitude/longitude; existing RouteRequest range, seven-decimal precision and consecutive-distinct policies apply. Unknown properties, trailing JSON, malformed input and non-finite coordinates fail before routing. Raw bodies are limited to 4096 bytes; reading at most 4097 bytes enforces this for chunked requests too. Compressed bodies are rejected. Paid provider coverage checks remain authoritative for every waypoint; there is no distance or price fallback.

The explicitly typed success schema is:

```text
Result {
  calculatedAt: ISO-8601 instant,
  expiresAt: ISO-8601 instant,
  route: { distanceMeters: decimal, durationSeconds: decimal },
  categories: [Option(ECONOMY), Option(BUSINESS), Option(FIRST_CLASS), Option(XX7)],
  acceptanceGuaranteed: false
}
Option {
  category: ECONOMY | BUSINESS | FIRST_CLASS | XX7,
  grossTotal: decimal | null,
  currency: "EUR" | null,
  availability: UNPRICED | SERVICE_NOT_READY | NO_NEARBY_DRIVER
                | CANDIDATE_DETECTED | AVAILABILITY_UNKNOWN
}
```

One verified route supplies all four prices. PriceCalculator supplies gross EUR totals with unchanged minimum, municipality, outside-rate and VAT rules. Null price/currency means no supported payable tariff. No quote, account, booking, route record, reservation, offer or payment is written. Responses expose no tariff snapshot, provider, identifiers, driver counts, GPS, ETA or contacts.

All public responses and errors use `Cache-Control: no-store`. Error shape: `{status: integer, code: string, message: string}`. Stable boundary codes include 400 INVALID_REQUEST/PUBLIC_CREDENTIALS_REJECTED, 405 METHOD_NOT_ALLOWED, 413 REQUEST_TOO_LARGE, 415 UNSUPPORTED_MEDIA_TYPE, 429 PUBLIC_BUDGET_EXHAUSTED, 503 PUBLIC_ESTIMATES_DISABLED/PUBLIC_ESTIMATES_UNAVAILABLE/ESTIMATE_UNAVAILABLE/PRICING_UNAVAILABLE. Existing trusted-adapter codes remain applicable, including 422 ROUTING_OUTSIDE_COVERAGE/ROUTE_NOT_FOUND, 429 ROUTING_RATE_LIMITED/ROUTING_BUSY and 503 ROUTING_UNAVAILABLE/ROUTING_TIMEOUT/ROUTING_INVALID. Missing tariff is a successful per-category UNPRICED outcome, not an invented offering policy.

### Security and transaction boundaries

Security chain order 0 matches this exact servlet path, before unchanged cookie (1) and bearer (2) chains. Only POST is allowed. The chain disables identity filters, CSRF, request caching and session persistence for this isolated read operation. Credential-bearing requests are rejected before admission. Authenticated quotes/bookings, roles, cookie login and mutation CSRF retain their existing chains. No generic public wildcard is permitted. Public callers must use credentials omission.

`estimate` uses Propagation.NEVER: routing and availability orchestration cannot inherit a caller transaction. Routing runs once outside transactions. Tariffs use the existing activeTariff regional-before-global EUR/TAXI selector and FOR SHARE locks in one writable REPEATABLE_READ transaction, bounded by a two-second transaction timeout, 100 ms local lock timeout and 500 ms statement timeout. SHARE locks are compatible with authenticated quote tariff reads; public requests never lock customer accounts, quotes or bookings. Writers may briefly wait on these bounded reads. A retirement race may fail closed with PRICING_UNAVAILABLE (including PostgreSQL serialization failure); no retry holds pricing locks or repeats routing.

The response expires at the earliest selected tariff expiry or calculatedAt + configured public TTL. `taxido.pricing.public.ttl` / `TAXIDO_PUBLIC_ESTIMATES_TTL` defaults to `PT90S`; it must be positive, use microsecond precision and be at most `PT120S`, otherwise application startup fails. A response already expired after availability checks is discarded. The timestamp is the pricing snapshot time after routing. TTL bounds only the estimate, not availability, reservations or a guaranteed fare: an authenticated quote recalculates against its own later tariff snapshot. Equal deterministic route and tariff snapshots yield exactly equal central-calculator prices; tariff retirement/replacement can legitimately change a later quote. Booking still requires the authenticated owned quote and existing reconfirmation flow. Authenticated quote TTL and transaction timeouts are unchanged.

### Availability semantics

Dispatch implements the pricing-owned PublicAvailability application port, preserving existing dependency boundaries. Its booking-free SQL projects only existence from the authoritative operational eligibility and capacity relations joined to the owning GPS freshness/accuracy relation. The aerial-radius predicate includes accuracy, supports periodic longitude and uses the largest configured dispatch radius (at most 20 km). There is no manufactured Booking ID, booking offer exclusion, Matrix request, driver ranking or reservation. Each query has a one-second timeout in a separate read-only transaction.

Precedence: UNPRICED skips discovery; any disabled offers/automatic evaluation/worker/ETA-provider gate gives SERVICE_NOT_READY. With enabled gates, no fresh eligible candidate gives NO_NEARBY_DRIVER. A candidate gives AVAILABILITY_UNKNOWN because configuration is not worker-health evidence. Discovery failures also give AVAILABILITY_UNKNOWN. CANDIDATE_DETECTED is a reserved typed state for a future trustworthy readiness contract and is never emitted by this implementation. Even that state would mean observation only, never acceptance or guaranteed fulfilment. Availability is a transient observation, not a promise valid throughout the estimate lifetime. No positive state is cached or synthesized. No monitoring subsystem or operational health claim was added.

### Admission, privacy and deployment restriction

Public estimates default off: `TAXIDO_PUBLIC_ESTIMATES_ENABLED=false`. Enabling requires `TAXIDO_PUBLIC_ESTIMATES_VERIFIED_INSTANCE_COUNT=1`; other counts fail startup. This value is an operator assertion after verifying the deployment, not automatic replica discovery. **Operation is supported only with one running backend instance, no overlapping rolling replicas, and edge/provider aggregate quota enforcement during restarts.** Multi-replica operation is prohibited until shared admission exists. No Redis infrastructure exists in this implementation and none was added. This checkpoint does not enable the endpoint in deployment or claim that production topology was verified.

Defaults/hard configurable bounds: rolling aggregate 10 requests/minute (1–10), client 3/minute (1–aggregate), concurrent 1 (1–2), no queue. Variables: TAXIDO_PUBLIC_ESTIMATES_REQUESTS_PER_MINUTE, TAXIDO_PUBLIC_ESTIMATES_CLIENT_REQUESTS_PER_MINUTE, TAXIDO_PUBLIC_ESTIMATES_MAX_CONCURRENT. Admission occurs before body parsing/routing; malformed admitted requests consume budget. Client state expires after one minute and cannot exceed the aggregate window budget in cardinality. Idle entries are pruned on the next admission; memory remains bounded while idle. Three completed 5xx failures open a 30-second circuit. Budget exhaustion never calls routing; no automatic public retry is introduced.

Client identity is the direct socket peer (`getRemoteAddr`), never a caller Forwarded/X-Forwarded-For value, Origin, Referer or CORS. Enabling rejects a forward-headers-strategy other than `none`, and requires a nonzero authenticated Google pricing reserve. The trusted reverse proxy must strip forwarding headers, enforce edge limits/timeouts, and keep one backend instance. Behind the proxy all callers intentionally share its peer-IP budget: safe but restrictive. Supporting distinct real client addresses requires an explicit trusted-edge design, not blindly enabling forwarded headers. Do not install a request-wrapping address filter that bypasses this restriction.

Existing Google/OSRM adapters retain response/connect deadlines, no redirect fallback, bounded response size, adapter concurrency and at most one retry (two actual attempts per operation). Google publicRoute charges each actual attempt to the shared non-reserved pool, preserving authenticated pricing reserve. Each batch of ten admitted requests can incur at most twenty actual attempts; adapter/shared quotas may stop earlier. Retries can cross admission-window boundaries and remain subject to the adapter/shared attempt caps. Public and Matrix traffic share the non-reserved pool. The process limiter resets on restart; Google project quotas and edge budgets must bound restart/deployment costs. OSRM uses its existing bounded adapter; DISABLED routing fails safely. There is no route cache, duplicate suppression, persistence, payload logging or client/coordinate metric tagging. Transient peer addresses are retained only in the bounded in-memory limiter.

### Verification record

Deterministic tests use synthetic tariffs, fixture routes, disposable PostgreSQL 17.11 and loopback HTTP Google/OSRM stubs. Stub verification is not real Google verification. Native Windows HTTP tests encounter the previously documented JDK NIO loopback failure; Linux Maven/Testcontainers is the verification environment. Final commands/counts and verdict are recorded below.

Reproduction from the repository root (Docker Desktop Linux engine, existing Maven cache; no live provider credentials):

```powershell
$taxidoRepo = (Get-Location).Path
$taxidoM2 = Join-Path $env:USERPROFILE '.m2'
docker run --rm --env TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal `
  --mount type=bind,source=/var/run/docker.sock,target=/var/run/docker.sock `
  --mount "type=bind,source=$taxidoRepo,target=/workspace" `
  --mount type=volume,target=/workspace/backend/target `
  --mount "type=bind,source=$taxidoM2,target=/root/.m2" `
  --workdir /workspace/backend maven:3.9.9-eclipse-temurin-21 sh mvnw -B -ntp verify
```

The focused Maven command, under the same container setup, is:

```sh
sh mvnw -B -ntp -Dtest=PublicRideOptionsFilterTest,PublicRideOptionsServiceTest,PublicEstimateAdmissionTest,PublicDriverAvailabilityTest,PricingIntegrationTest,GeographicDriverDiscoveryIntegrationTest,DispatchAcceptanceIntegrationTest,GoogleRoutesRoutingTest,ModuleBoundaryTest test
```

Run these gates serially. The execution wrappers used here only redirected output and copied Surefire reports from anonymous target volumes to ignored `backend/target`; they did not skip tests, modify the application, or change Maven arguments.

Changed production files (Java paths relative to `backend/src/main/java/eu/taxido/backend/`):

```text
configuration/SecurityConfiguration.java
dispatch/application/PublicDriverAvailability.java
dispatch/repository/DispatchDiscoveryRepository.java
pricing/api/PricingExceptionHandler.java
pricing/api/PublicRideOptionsController.java
pricing/api/PublicRideOptionsFilter.java
pricing/application/PublicAvailability.java
pricing/application/PublicEstimateAdmission.java
pricing/application/PublicRideOptionsService.java
pricing/domain/RoutingProvider.java
pricing/infrastructure/GoogleRoutesRoutingProvider.java
pricing/repository/PricingRepository.java
backend/src/main/resources/application.yaml
```

Changed tests are the nine classes in the focused command except ModuleBoundaryTest, which is unchanged and rerun as a regression gate. This architecture document is the remaining changed file. No new dependency, migration, UI or mobile application change is included. The pre-existing AGENTS.md, DRV-QA-01, next-env.d.ts, web_old and other unrelated work remain excluded.

Final verification on 2026-11-02:

| Gate | Tests | Failures | Errors | Skipped | Result |
| --- | ---: | ---: | ---: | ---: | --- |
| Linux `sh mvnw -B -ntp verify` (70 classes, executable JAR built) | 2015 | 0 | 0 | 0 | PASS |
| Final serial focused command above, current source | 283 | 0 | 0 | 0 | PASS |
| Earlier Linux focused run (six classes) | 197 | 0 | 0 | 0 | PASS |
| Earlier focused run overlapping verify | 282 | 0 | 1 | 0 | Superseded by serial PASS |
| Native Windows focused attempt | 130 | 0 | 87 | 0 | Environment failure; superseded by Linux PASS |

The full run began before the final public-only query rejection, monotonic-clock correction and additional tests; the final serial focused gate compiles and verifies the final source. Counts above are separate runs, not unique-test totals. The overlapping focused run encountered one existing DispatchAcceptanceIntegrationTest fixture connection refusal through host.docker.internal before the test body; all 74 acceptance tests subsequently passed both in verify and the final serial run. The native attempt used `.\mvnw.cmd -q -Dtest=PublicRideOptionsFilterTest,PublicRideOptionsServiceTest,PricingIntegrationTest,ModuleBoundaryTest test`; Tomcat failed to establish a Windows NIO loopback connection. No application security or test invariant was relaxed to bypass either failure.

Final focused evidence:

| Class | Count | Verification boundary |
| --- | ---: | --- |
| PublicRideOptionsFilterTest | 27 | Mock servlet: validation, body bounds, query/hint rejection, admission failure |
| PublicRideOptionsServiceTest | 5 | Mock repository/provider/transactions: expiry, missing/unsupported tariffs, all categories, safe unknown |
| PublicEstimateAdmissionTest | 3 | Deterministic monotonic time, rolling expiry, circuit, eight concurrent callers |
| PublicDriverAvailabilityTest | 2 | Mock eligibility projection: disabled-gate precedence and readiness uncertainty |
| PricingIntegrationTest | 90 | Real Spring HTTP/PostgreSQL; fixture routing; public/authenticated parity, later tariff changes, no writes, raw chunked HTTP, credentials, lock contention |
| GeographicDriverDiscoveryIntegrationTest | 13 | Real PostgreSQL SQL fixtures; freshness, eligibility, fleet restrictions and booking-free aggregate |
| DispatchAcceptanceIntegrationTest | 74 | Real Spring HTTP/PostgreSQL; loopback OSRM; active capacity exclusion and existing acceptance regressions |
| GoogleRoutesRoutingTest | 55 | Actual loopback HTTP attempts, retries, provider budgets/reserve, timeouts and concurrency; no Google billing |
| ModuleBoundaryTest | 14 | Source dependency and SQL ownership regression checks |

The full verify additionally passed all 30 WebAuthenticationIntegrationTest cases and cross-module quote, booking, identity, lifecycle, runtime-permission and dispatch regressions. Logs/XML remain ignored under `backend/target/public-verify*` and `backend/target/public-final-serial*`; no secrets or route artifacts were committed. `git diff --check` passed for the scoped changes.

Backend verdict: COMPLETE for this disabled-by-default checkpoint. NOT RUN: real Google paid-provider smoke, production topology/proxy/quota verification, deployment, frontend/browser/HTTPS and mobile application suites. The latter are outside this backend checkpoint. Single-instance admission and absent worker-health evidence remain explicit operational limitations; enabling production or positive live availability requires separate evidence. Do not advance to WEB-NEXT-03B1-B automatically.

## WEB-NEXT-03B1-C — price lifetime and real E2E (2026-11-02)

Baseline: `f73652e56e724c25fbc41278517fff62483e43d6` on dev. This checkpoint replaces the five-second price policy from A/B. No login-handoff implementation, booking, payment, new monitoring, infrastructure service, dependency or migration is added.

### Current lifetime and availability contract

Public TTL is server-controlled: `min(calculatedAt + taxido.pricing.public.ttl, every selected tariff.validUntil)`, default 90 seconds, hard maximum 120 seconds. Even a two-second remaining tariff validity shortens the whole four-category response. No client TTL hint is accepted. Response JSON fields and availability states remain unchanged. The frontend runtime validator accepts a positive server-issued lifetime up to 120 seconds; it does not assume the default. The existing RideEstimates deadline already uses the minimum of absolute expiresAt and the server-issued interval, with action-time freshness checks, timer expiry and request/scope invalidation. Unit coverage includes 2, 90 and 120 seconds and rejection above the maximum.

Price validity is **not** a driver-availability TTL. Dispatch still returns only a transient observation; disabled gates yield SERVICE_NOT_READY, eligible candidates without trustworthy worker health remain AVAILABILITY_UNKNOWN, and CANDIDATE_DETECTED remains reserved and never emitted by the current backend. No health proof, capacity reservation or availability cache is added. Each real-mode card explicitly prefixes availability with “Pri výpočte”; the adjacent copy says the validity period applies only to price. A historical observation must not be presented as current readiness for 90 seconds. No price, ETA or availability is synthesized, and expiry never invokes routing, authenticated quoting or booking. Refresh remains manual; any future binding quote must be recalculated and price changes reconfirmed.

### Actual live fixture, isolation and proxy boundary

`NextAuthBrowserFixture` gains explicit test-only `TAXIDO_NEXT_PUBLIC_RIDES=yes` support. Its additional PublicRideOptionsBrowserFixture configuration supplies a deterministic in-process RoutingProvider, a controllable Clock and supported tariff fixtures. The actual Spring controller, security filters, PublicRideOptionsService, PriceCalculator, transaction manager, PricingRepository and PostgreSQL 17.11 execute normally. Global rates 1/2/3/4 EUR net/km, minimum 6 and VAT 23%, plus the authoritative regional ECONOMY rate 1.5, produce gross prices **18.45 / 24.60 / 36.90 / 49.20 EUR** for the verified 10,000 m route. These are isolated test tariffs, not approved production tariffs or client fallback prices.

The fixture creates a fresh disposable PostgreSQL database and migrates V1–V27. Spring uses taxido_app; administrative seeding/controls remain private and test-only. Controls are keyed on loopback 18161, excluded from Next's allowlist and supplied only to the Node test runner through an ACL-protected ready file. They can create a near-expiry tariff, advance the test clock and delay/release a real serialized Spring response. They do not substitute HTTP response bodies or loosen application authorization. Test route calls assert absence of a DB transaction. Supported admission remains active: 10 aggregate requests/minute, test per-peer limit 10, concurrency 1; the suite fits within the budget without resetting or bypassing it.

Live public topology: Chrome → test HTTPS nginx 127.0.0.1:8443 → Next production server 127.0.0.1:3002 → exact `/api/v1/public/ride-options` rewrite → Spring 127.0.0.1:18160 → PostgreSQL 17.11. One scenario also exercises HTTP directly through Next. No Playwright API interception, mock pricing response or paid provider call is used. Browser time is advanced deterministically to verify UI expiry; the Spring test clock advances to verify actual SQL tariff validity/fallback. A delayed-response filter buffers the actual Spring result after the pricing transaction has completed, then releases it after the route is edited.

The public fixture keeps forwarding strategy **none**, as required by the existing public security boundary, and asserts secure cookie configuration for the HTTPS edge. The existing four-test HTTPS authentication regression runs separately with public pricing disabled and its established **framework** forwarding mode. Both gates run the unchanged nginx staging template, validated with nginx -t. This is not proof that public pricing can be enabled in the current framework-forwarding staging configuration: that configuration remains explicitly rejected. No security boundary is weakened to make a test pass.

The runner uses test-only self-signed TLS with IP SAN 127.0.0.1 and a dedicated browser ignoreHTTPSErrors setting. Public CA trust, certificate renewal, deployment firewall/host sizing, edge quota enforcement and approved production topology remain unverified. Public operation remains disabled by default and restricted to a verified single instance; positive dispatch readiness remains blocked on trustworthy worker-health evidence.

### Reproduction and verification

Use existing Node 24.22.1, Java 21, Docker Desktop Linux engine and the local nginx 1.28.3 binary. Run serially against new protected ASCII directories outside the repo:

```powershell
.\ops\staging\Run-NextHttpsGate.ps1 -ConfirmIsolated -PublicRideOptions `
  -PrivateDirectory C:/Temp/taxido-public-pricing-c02 -Node <absolute-Node24-path> -Nginx <absolute-nginx-path>
.\ops\staging\Run-NextHttpsGate.ps1 -ConfirmIsolated `
  -PrivateDirectory C:/Temp/taxido-public-pricing-auth-c01 -Node <absolute-Node24-path> -Nginx <absolute-nginx-path>
```

Directory names above identify the executed runs and must be fresh when reproducing. The public switch compiles test fixtures, builds Next with backend mode enabled and rewrite origin 18160, runs playwright.public-rides.config.ts, then closes only its own nginx/Next/Spring/PostgreSQL and removes the credential-ready file. Screenshots, video and traces remain disabled. Protected logs/certificates remain outside Git for local review.

The backend regression command from backend/ is:

```powershell
.\mvnw.cmd -B -ntp '-DargLine=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-public-ttl-java' '-Dtest=PublicRideOptionsServiceTest,PublicDriverAvailabilityTest,PublicRideOptionsFilterTest,PricingIntegrationTest,WebAuthenticationIntegrationTest,RefreshSessionIntegrationTest,BookingCreationIntegrationTest,ModuleBoundaryTest' test
```

The private ASCII Java temporary directory avoids the previously documented Windows NIO path issue; no global JVM setting changes.

Final C verification:

| Gate | Result | Evidence boundary |
| --- | --- | --- |
| Public live browser gate, public-pricing-c02 | **6/6 PASS** | Actual HTTPS/nginx/Next/Spring/PostgreSQL 17.11; also HTTP Next and direct Spring security negatives; deterministic routing and clock, no intercepted API responses |
| Original HTTPS auth gate, public-pricing-auth-c01 | **4/4 PASS** | Actual nginx/Next/Spring/PostgreSQL; Secure cookies, refresh, logout, CSRF/origin/forwarding protections; pricing disabled |
| nginx syntax validation | **PASS in both gates** | Rendered existing template, nginx 1.28.3 |
| Backend focused Maven command above | **249/249 PASS**, 0 failures/errors/skips | 200 real Spring HTTP/PostgreSQL integration cases; 49 unit/mock/source checks |
| Frontend unit tests | **42/42 PASS** | Node 24.22.1; `npm test` |
| Frontend typecheck / lint | **PASS** | `npm run typecheck`, `npm run lint` |
| Backend-mode and preview Next production builds | **PASS** | Real-gate origin 18160, contract-fixture origin 8081; no persisted environment changes |
| Contract browser regressions | **40/40 PASS** | Mock API/provider and loopback HTTP fixture; not real Spring/PostgreSQL |
| Preview browser regressions | **8/8 PASS** | Existing design, navigation, geometry and accessibility; no Spring |

The 200 real backend integration cases are PricingIntegrationTest (90), BookingCreationIntegrationTest (49), WebAuthenticationIntegrationTest (30) and RefreshSessionIntegrationTest (31). The remaining backend checks are PublicRideOptionsServiceTest (6), PublicDriverAvailabilityTest (2), PublicRideOptionsFilterTest (27) and ModuleBoundaryTest (14). The live browser gates are additional runs, not part of that 249 count. The initial public live run c01 also passed 6/6; c02 reran the final snapshot copy/accessibility assertion. One initial TypeScript check found a test-fixture header union typing error; it was corrected before the live gates. No production security boundary, hard aggregate/concurrency budget, provider limit or test assertion was relaxed; the fixture explicitly uses the supported per-peer limit of 10.

Public live assertions verify all four actual prices, regional precedence, default 90-second lifetime, no credential headers reaching Spring despite browser cookies, no Set-Cookie on estimates, no private fields, and no new quote/booking/offer/capacity/customer/account records from estimates. Malformed JSON, forbidden tariff hints, unsupported coverage, query parameters, credentials, raw-size/media/method errors and protected Quotes/Bookings are rejected. Browser-clock advancement proves price survives 31 seconds then expires at 90 with no routing call. A real regional tariff expires after two seconds; manual refresh after advancing the server clock selects the valid global tariff and produces its actual different price. A delayed real response cannot restore the edited route. Routing transaction observations remain zero. The fixture's own tariff/account seeding is separate from these no-write assertions.

For the contract browser regressions, build with NEXT_PUBLIC_BACKEND_ENABLED=true and TAXIDO_BACKEND_ORIGIN=http://127.0.0.1:8081, start Next on 3001, then run `node node_modules/@playwright/test/cli.js test --config=playwright.spring.config.ts --output=../backend/target/public-ttl-contract-final-artifacts`. Stop the server before rebuilding preview mode (NEXT_PUBLIC_BACKEND_ENABLED=false) and running `node node_modules/@playwright/test/cli.js test --config=playwright.config.ts --output=../backend/target/public-ttl-preview-artifacts`. Ordinary gate logs remain ignored under backend/target/public-ttl-*; live credentials/certificates and browser results remain in the protected external directories. All live fixtures closed their own listeners and deleted ready files.

Changed files: PublicRideOptionsService, application.yaml, PublicRideOptionsServiceTest, PricingIntegrationTest, NextAuthBrowserFixture, new PublicRideOptionsBrowserFixture, frontend API adapter, RidePicker, frontend TTL/unit/contract fixtures, new public-rides-live spec/config, Run-NextHttpsGate.ps1, this document and web README. RideEstimates' generic deadline implementation required no code change. Unrelated local instructions, DRV-QA-01, generated next-env.d.ts and web_old changes are preserved and excluded.

**Verdict: COMPLETE for WEB-NEXT-03B1-C.** NOT RUN: full backend verify, separate existing HTTP live-auth/profile suite, mobile suites, paid Google/provider smoke, public PKI and production deployment/topology/quota checks. Production public activation remains blocked on an approved forwarding/client-address boundary, verified single-instance/edge quotas and deployment evidence; positive dispatch availability additionally requires trustworthy worker health. No progress into WEB-NEXT-03B2 or production activation is authorized or performed.
