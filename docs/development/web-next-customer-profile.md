# WEB-NEXT-02 — Real customer profile integration

2026-11-01. Baseline: `dev` at `009e9ef79a6ae7fbb90782add86b93ed56d029f2`, origin `https://github.com/jelgorn/TAXIDO.git`.

## Existing UI and implementation

The existing `AccountScreen` is connected to Spring. Its account grid, side menu, personal/contact/settings/logout tabs, avatar/identity block, form grid, field labels, inputs, select, toggles, buttons and status/feedback classes are reused. No CSS, fonts, layout components, assets or responsive rules were changed. Email is read-only and comes from the authenticated identity. Language uses the existing settings select. Notification/marketing toggles explicitly state that they are a preview and are never included in profile requests.

`CustomerProfileStore` owns a single draft in screen memory across the account tabs. Leaving the screen discards the draft; returning reloads the server profile. It is never stored in localStorage/sessionStorage or a server singleton. Preview mode keeps the existing prototype submit behavior and makes no Spring requests. Backend failures never substitute demonstration data.

Read root/web AGENTS.md and the installed Next.js 16.4.3 guides for rewrites and client components. Used existing Node 24.22.1, Java 21, Spring Boot 4.1.2 and PostgreSQL 17.11. No package/version/lockfile changes.

## Exact backend contract

Verified against `CustomerController`, `CustomerService`, `CustomerProfile`, `CustomerExceptionHandler`, `CustomerIntegrationTest`, `SecurityConfiguration` and the existing cookie/CSRF transport.

| Method/path | Contract |
|---|---|
| GET `/api/v1/customers/me` | 200 profile; 404 with `CUSTOMER_NOT_FOUND` when no profile exists; GET has no creation side effect. |
| POST `/api/v1/customers/me` | Complete create request; 201 on creation, Location points to the same path; 200 returns an already-existing profile without overwriting it. |
| PATCH `/api/v1/customers/me` | Only provided editable fields change; 200 returns the profile. Empty/unchanged PATCH is a backend no-op. Explicit JSON null is rejected; omitted properties remain unchanged. |

All three methods require CUSTOMER, authenticated ownership and an active customer account. DRIVER-only access is 403. Cookie-authenticated POST/PATCH require Spring CSRF. Successful responses and customer-controller errors carry `Cache-Control: no-store`. No Spring security, CORS, DTO, migration or production backend behavior changed.

Response fields are exactly `customerId`, `accountId`, `firstName`, `lastName`, `phoneNumber`, `preferredLanguage`, `createdAt`, `updatedAt`. IDs are UUIDs; timestamps are Java Instant UTC strings, including fractional seconds. Email/roles are identity fields and are not part of this DTO. The response adapter validates required types, UUID shape, names, phone, language and valid UTC calendar timestamps, projects only these eight fields and requires `profile.accountId` to equal the requesting authenticated account ID.

Input is limited to the four editable fields. Names are required, nonblank, at most 100 UTF-16 code units, with no Unicode Cc control characters. Names/phone are stripped with Java Character.isWhitespace semantics to match Spring String.strip. Phone matches `\+[1-9][0-9]{6,14}`. Language is explicitly `sk` or `en`; Spring defaults an omitted/null create language to `en`, while the existing Slovak UI supplies its explicit selection. PATCH computes differences against the last validated profile, omits unchanged fields and sends no explicit null. A form with no changes sends no mutation.

## Transport and lifecycle

The Next rewrite allowlist adds only the literal `/api/v1/customers/me`. There is no generic API proxy or new admin/driver/mobile endpoint. Existing `SpringClient` uses same-origin cookies, no-store fetches, the existing CSRF bootstrap/header, and bounded request timeouts combined with screen cancellation. No bearer credentials are introduced.

Safe reads use `WebSession.get`, including its single coordinated refresh/retry. A retry returning profile 404/403 or a profile service outage no longer incorrectly overwrites a freshly verified identity with a global session failure. A repeated 401 still expires the session. A refresh that resolves to a different account cannot replay the old private GET under that account.

Loading, missing profile, ready/editing, saving, saved, invalid input, denied access, backend error and uncertain mutation outcomes are distinct states. Only a genuine `404 CUSTOMER_NOT_FOUND` offers explicit creation. Required details can be completed across the existing personal/contact tabs; incomplete drafts cannot create a profile. A valid server response confirms create/update. A duplicate POST returning an existing profile displays that returned profile, following Spring semantics.

Mutations run inside the same browser/session lock as login/logout/refresh. They check local generation/account/role, verify the actual cookie owner through `/web/auth/me`, bootstrap CSRF and check ownership again immediately before sending. They check the binding after the response headers and after parsing its body. POST/PATCH are never automatically replayed, including after 401/403 or a network failure.

If a write acknowledgement is lost, malformed, or fails with a network/server error, the store revalidates through a safe GET. It shows confirmed success only if that validated profile contains the submitted changes. A different server result is shown with an explicit unconfirmed-write message. If revalidation also fails, another save is blocked until an explicit reload. No failure is treated as proof of rollback.

## Session isolation

The store subscribes to the existing session owner. Refresh, logout, cross-tab invalidation, account switch and screen unmount abort outstanding work and erase confirmed profile and draft. Each completion must still match its original generation, account and abort controller. A new authenticated generation reloads; old GET/PATCH/body-stream responses cannot populate its form. Multiple Save events are blocked synchronously while saving. Browser reload reconstructs state from the cookie session and a new GET. The existing BroadcastChannel and Web Locks coordination are reused.

Refreshing the session intentionally discards unsaved profile edits and revalidates. There is no durable personal-data draft. Notification/marketing selections remain an explicitly labelled transient preview.

## Verification results

| Check | Result |
|---|---|
| TypeScript `tsc --noEmit` | PASS |
| ESLint, max warnings 0 | PASS |
| Node unit tests | PASS 26/26 |
| Preview browser regressions, production preview build | PASS 7/7 |
| Mocked auth HTTP browser contracts | PASS 2/2 |
| Real HTTP fixture through Next proxy (separate from Spring) | PASS 1/1 |
| Mocked profile browser scenarios | PASS 6/6 |
| Production builds, preview and backend-enabled | PASS |
| Spring CustomerIntegrationTest | PASS 51/51 |
| Spring WebAuthenticationIntegrationTest | PASS 30/30 |
| Spring RefreshSessionIntegrationTest | PASS 31/31 |
| Real Spring live-auth regressions | PASS 7/7 |
| Real Spring profile scenario | PASS 1/1, all checks below |
| Existing HTTPS nginx/Next/Spring regression gate | PASS 4/4, nginx syntax PASS |

Unit coverage includes strict/missing/malformed DTO fields and timestamps; input/normalization; empty and changed-only PATCH; incomplete creation; genuine missing-profile handling including after refresh; duplicate Save; stale GET/PATCH; A → logout → B; refresh during GET; different-account GET retry rejection; backend/authorization errors; CSRF/account guards; uncertain committed/uncommitted/offline outcomes; and invalidation while a response body is arriving. Browser tests cover the real existing controls, both tabs and language, read-only email, transient settings, reload/history, profile 401 recovery, stale GET/PATCH, account mismatch/switch, DRIVER, CSRF, outage, lost mutation acknowledgement and preview/backend isolation.

Initial verification found one test-only TypeScript header-map inference issue, a wrong logo accessible-name locator, and a test navigation race. The test now waits for the home URL before going back. An initial build encountered concurrent dev-server access to generated next-env.d.ts; stopping that workspace dev server resolved it. Assertions were preserved. No screenshot, video or trace was produced. Original generated next-env.d.ts content is preserved outside this commit along with all unrelated working-tree changes.

## Live Spring profile gate

`tests/live-auth/profile.spec.ts` runs through the production Next proxy against the existing opt-in `NextAuthBrowserFixture`. The only fixture change adds two dedicated synthetic CUSTOMER accounts, avoiding existing auth rate-limit interference. Each fixture creates a fresh UUID-named PostgreSQL Testcontainer database, applies V1–V27, uses existing runtime/migration roles and seeds BCrypt credentials. No staging/production or existing database is reset or touched.

| Real check | Result |
|---|---|
| Login with synthetic CUSTOMER credentials | PASS |
| GET 404 before creation, missing-profile UI | PASS |
| Explicit create from both form tabs, POST 201 | PASS |
| New GET confirms persisted normalized fields/account ID/no-store | PASS |
| Browser reload restores server profile | PASS |
| Personal/contact PATCH 200, only changed fields | PASS |
| New GET confirms persisted changes and unchanged identity/creation time | PASS |
| Duplicate create POST 200 does not overwrite existing data | PASS |
| Missing and invalid CSRF rejected for POST and PATCH | PASS |
| Logout, anonymous GET 401, other-tab profile removed | PASS |
| Login as another CUSTOMER, own GET 404 and empty form in both tabs | PASS |
| DRIVER-only cookie session denied by real Spring with 403 | PASS |

No interception is installed in the live suite. Fault/reliability scenarios outside this profile lifecycle are separately identified as unit/mocked HTTP tests; existing live auth tests also exercise actual Spring expiry, cross-tab switching, delayed identity, outage and uncertain logout. HTTPS regressions use the existing isolated runner, ephemeral self-signed certificate and production Secure/__Host- cookies; this is local TLS/cookie validation, not public PKI certification.

## Reproduction

Use the protected private-directory and fresh-fixture setup documented in [web-next-live-auth-e2e.md](web-next-live-auth-e2e.md). Compile the fixture with the Maven wrapper, launch it in explicit `TAXIDO_NEXT_AUTH_FIXTURE=yes` mode, and wait for its ready file. Keep credentials/logs/results outside Git with owner/SYSTEM-only ACLs. On this Windows host use the existing ASCII Java Unix-domain temp directory. Use fresh fixtures for full live-suite reruns because normal rate limits remain active.

From `web/`, with Node 24.15+ (<25) first on PATH:

```powershell
npm run typecheck
npm run lint
npm test
# Build false / production server 3001, then:
npm run test:browser
# Build true, backend origin http://127.0.0.1:8081 / server 3001, then:
node node_modules/@playwright/test/cli.js test --config playwright.spring.config.ts
# Build true, backend origin http://127.0.0.1:18160 / server 3002, then:
node node_modules/@playwright/test/cli.js test --config playwright.live-auth.config.ts
```

Build with the correct `NEXT_PUBLIC_BACKEND_ENABLED` and `TAXIDO_BACKEND_ORIGIN` before starting each server. Stop the previous server before rebuilding; do not share the dev/build tree. Screenshots/video/traces are disabled in every selected Playwright configuration. The live config requires `TAXIDO_NEXT_AUTH_PRIVATE` and `TAXIDO_NEXT_AUTH_READY`. Stop the disposable fixture using its authenticated `/stop` control and stop the task's Next process after testing.

From `backend/`, run the relevant regression classes:

```powershell
./mvnw.cmd -q '-Dtest=CustomerIntegrationTest,WebAuthenticationIntegrationTest,RefreshSessionIntegrationTest' test
```

The existing `ops/staging/Run-NextHttpsGate.ps1` reproduces the additional HTTPS regression with local Node/nginx/OpenSSL binaries and a fresh protected private directory. No public deployment is part of any of these checks.

## Remaining integration work

No open WEB-NEXT-02 lifecycle integration task remains. Notification/marketing persistence still has no backend contract and is intentionally not implemented. Booking, prices, maps, payments, driver/admin workspaces, Android changes, migrations and public staging deployment remain outside scope. Real Google OAuth and public PKI/domain/Linux deployment gates retain their separately documented status; they are NOT RUN by this feature task.
