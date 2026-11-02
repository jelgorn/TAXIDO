# Anonymous pricing and availability

Status: WEB-NEXT-03B1-A backend implementation, disabled by default. The original pre-implementation audit below is retained as historical context; the implementation contract and verification record follow it. Frontend work and deployment are excluded.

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

The response expires at the earliest selected tariff expiry or calculatedAt + five seconds, and is discarded if already expired after availability checks. The timestamp is the pricing snapshot time after routing. There is no price guarantee: an authenticated quote recalculates against its own later tariff snapshot. Equal deterministic route and tariff snapshots yield exactly equal central-calculator prices; tariff retirement/replacement can legitimately change a later quote. Booking still requires the authenticated owned quote and existing reconfirmation flow.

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
