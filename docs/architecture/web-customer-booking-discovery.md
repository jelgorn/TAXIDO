# WEB-NEXT-04C — Customer Booking discovery

Baseline: 216a6a340a44c850443ee18dc1d643b29bd3a7c6, dev.

## Implemented flow

Backend /moje-jazdy renders CustomerBookingScreen, with "Aktuálne jazdy" and "História jázd".
The original RidesScreen preview remains a separate component. Only the exact collection page is
unblocked in TaxidoFrame; numeric demo details and the old active-ride simulation remain gated.
Cards contain only the server's status, createdAt, vehicleCategory, gross EUR, CASH and a UUID detail
link. No route names, addresses, distances, driver/vehicle data, scheduled rides, paid labels or tax
receipts are invented. The backend heading no longer promises scheduled rides/receipts or displays
a fictitious list location. Existing typography, colors, buttons and ride-card styling are reused,
with a narrow responsive grid override. Preview markup and navigation are preserved.

Each link opens the existing 04B owner-scoped BookingDetailScreen. Its back link returns to the real
collection. Opening/reopening a list starts a fresh ACTIVE first page. Returning from detail therefore
cannot leave a changed Booking permanently in its old scope. Users explicitly select HISTORY again;
there is no persistent tab or page cache. Unmount/re-entry invalidates the mounted list model.

## API and validation

Existing GET /api/v1/bookings?scope=ACTIVE|HISTORY&limit=20[&cursor=opaque-nextCursor] is reused.
There are no new rewrites, CORS rules, production endpoints, database migrations, service mutations
or dependencies. bookingApi.list keeps default limit=50 for the existing 04A bounded discovery,
and accepts an explicit integer 1..50; the UI always supplies 20. It retains strict BookingListPage
validation and additionally rejects responses larger than the requested limit and statuses outside
the requested scope:
- ACTIVE: SEARCHING, ASSIGNED, ARRIVED, IN_PROGRESS.
- HISTORY: COMPLETED, CANCELLED, EXPIRED, ABORTED.
- WAITING_PAYMENT is excluded from both.

The authoritative DTO is unchanged. List projection contains no contact, GPS or tariff snapshots.
GET remains cookie-authenticated, cache:no-store, redirect:error and subject to the existing bounded
transport timeout. Each page checks the cookie's actual CUSTOMER owner using /me and validates the
current generation/account again before publishing. Spring still authorizes every read; IDs/cursors
never authorize access. Existing server Cache-Control:no-store is preserved.

## List model and pagination

CustomerBookingList owns only the selected scope's items, nextCursor, last-success timestamp,
request controller, revision, in-flight flag, consumed cursor set and transient backoff state.
Tab changes invalidate rather than share data/cursors. Account/session changes abort and erase
private results/cursors immediately. Late responses from older scopes, sessions or unmounted views
cannot publish. One settling flight blocks another; the latest pending invalidation can start only
after it settles. No list state is written to localStorage/sessionStorage, URLs or logs.

The initial request uses cursor=null. "Načítať ďalšie" uses only the returned opaque nextCursor;
the client never decodes or constructs it, uses OFFSET or prefetches future pages. Null ends the
current traversal. Consumed/repeating cursors cannot trigger a loop. Across pages, Map keyed by
bookingId deduplicates while preserving server order. Equal createdAt timestamps are not re-sorted
or rounded client-side; PostgreSQL owns created_at DESC,id DESC and cursor generation.

There is no global snapshot across pages. Status transitions and new records may move between
scopes/pages during traversal. The UI explains that manual refresh obtains a new first page;
refresh replaces rather than appends results. A failed refresh leaves old results explicitly stale,
and disables continuation until a fresh traversal is established. A successful empty response alone
shows the corresponding empty state; an unavailable read never claims the list is empty.

## Reads, recovery and account isolation

Reads occur on opening, tab selection, explicit refresh/next page, visible re-entry and focus when
the last success is at least 30 seconds old. There is no list polling timer and no automatic network
retry. The 04B detail keeps its own ten-second polling independently. Hidden views abort reads.

Temporary failures retain explicitly stale data and the last-success timestamp. Manual retries
wait 10/20/40/80/120 seconds, respecting a larger Retry-After (seconds/date) from the transport.
Same-account session refresh preserves throttling. If a session refresh interrupts an in-flight
list read, private data is cleared and a conservative backoff prevents a list/refresh/list loop.
An expired/revoked/forbidden session cannot leave old rows visible. 401/403/404 clear rows/cursors;
the current session UI or list error explains the denied/unavailable state. A different verified
account starts with empty state and its own read context.

The new list never invokes Booking creation/cancel, routing, dispatch evaluation, payments or
04A recovery reconciliation. Finding a matching quoteId is not a proof sufficient to clear an
uncertain create. Journal keys, financial bindings and create receipt remain untouched. A valid
journal is not required to read list/detail. This is the server-based recovery path for an independently
authenticated browser/device; no client route, quote, original tab or cache is transferred.

## Verification runbook

Use Node 24.22.1 (Java 21, Docker Linux engine, nginx 1.28.3 for HTTPS).
From web/:
- npm run typecheck
- npm run lint
- npm test
- NEXT_PUBLIC_BACKEND_ENABLED=true and TAXIDO_BACKEND_ORIGIN=http://127.0.0.1:8081: npm run build
- Start owned production Next on 3001; node node_modules/@playwright/test/cli.js test --config=playwright.spring.config.ts
- Stop the owned server; NEXT_PUBLIC_BACKEND_ENABLED=false: npm run build
- node node_modules/@playwright/test/cli.js test --config=playwright.config.ts

Contract browser includes a local HTTP proxy fixture on 8081; do not reuse the HTTPS runner's
18160-origin build for that suite. Production builds must run serially against the shared .next.

From backend/:
    .\mvnw.cmd -B -ntp '-DargLine=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-public-ttl-java' '-Dtest=BookingListIntegrationTest,BookingListQueryTest,BookingCreationIntegrationTest,BookingStateIntegrationTest,WebAuthenticationIntegrationTest,RefreshSessionIntegrationTest,ModuleBoundaryTest' test

From repository root, using a fresh protected private directory:
    .\ops\staging\Run-NextHttpsGate.ps1 -ConfirmIsolated -BookingLifecycle -PrivateDirectory C:/Temp/taxido-04c-final -Node <absolute-Node24-executable> -Nginx C:/Temp/taxido-next-https/nginx-1.28.3/nginx.exe

The existing isolated runner now also exercises list discovery. Test-only BookingListBrowserFixture
creates 21 SEARCHING and 21 CANCELLED bookings using actual QuoteService/BookingService, four active
fixture tariff categories, verified deterministic routing and the existing synthetic coverage.
The fixed fixture clock yields equal microsecond createdAt values for keyset ties; no booking status
is written directly in SQL. All provider calls stay outside DB transactions as enforced by the routing
fixture. Existing authorized driver service controls prove completion moves to HISTORY; real customer
HTTP cancel proves the other migration. This enables no production/staging pricing or dispatch.

The HTTPS suite signs in with a fresh independent browser context/cookie jar and no recovery journal,
then pages both real scopes, opens/reloads detail/list, switches to owner B and logs out in another tab.
This proves independent browser state, not physical-device hardware testing. Row/receipt counts remain
unchanged during list navigation, and immutable booking/quote snapshot equality is checked in PostgreSQL.
Screenshots/video/traces remain disabled for real fixture flows; private logs/certificates stay outside Git.

Backend regression classification: 219 PASS, zero skipped. Real Spring/PostgreSQL: BookingCreation 49,
BookingList 28, BookingState 43, WebAuthentication 30, RefreshSession 31 (181 total). BookingListQuery
24 and ModuleBoundary 14 are unit/source checks. Existing integration coverage includes limit 20/50,
55 tied timestamps, owner/cursor isolation, revoked/disabled/DRIVER accounts, store failures and bounded
read-only SQL. No real Google provider or production database is used.

## Final evidence — 2026-11-02

| Gate | Result | Classification |
| --- | --- | --- |
| Typecheck / ESLint | PASS / PASS | npm run typecheck; npm run lint, zero warnings |
| Frontend unit | 140/140 PASS | Node model/transport fixtures |
| Contract browser | 85/85 PASS | HTTP fixtures, production Next, Chrome; includes mobile/axe |
| Preview browser | 8/8 PASS | Existing demo browser regressions |
| Actual HTTPS discovery/lifecycle | 12/12 PASS, zero skipped | nginx -> Next -> Spring -> PostgreSQL 17.11 |
| Backend regression | 219/219 PASS, zero skipped | 181 real Spring/PostgreSQL + 38 unit/source |
| Production builds | backend / preview PASS | NEXT_PUBLIC_BACKEND_ENABLED=true / false |

Ignored local logs: backend/target/04c-unit.log, 04c-contract-final.log, 04c-preview.log,
04c-final.log, 04c-backend.log, 04c-typecheck.log, 04c-lint.log, 04c-contract-build.log,
04c-preview-build.log. Real HTTPS build/fixture evidence is also under C:/Temp/taxido-04c-final.

An initial new 401 contract fixture incorrectly returned auth identity JSON for the refresh endpoint;
it therefore exercised unavailable-session UI rather than the intended expiry assertion. The fixture
now models actual CSRF/refresh/expiry contracts. A separate inconsistent-401 scenario verifies bounded
recovery, and a model guard prevents refresh-triggered immediate list loops. No assertion/time limit
was weakened. The previously observed 04B handoff timing instability did not reproduce in the final
full contract run. No retries are configured in that suite.

NOT RUN: full repository-wide backend suite (the named focused regressions ran), physical multi-device
hardware tests, live production/staging smoke/deployment, paid Google, public-CA verification and real
DB-engine crash/restore. Independent browser contexts/cookie jars are the multi-device contract evidence.
Cross-page lifecycle drift remains intrinsic to this keyset API; refresh starts a new traversal.
No automatic progression beyond 04C or production activation is included.
