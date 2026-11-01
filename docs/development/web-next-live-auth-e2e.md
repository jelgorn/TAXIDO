# WEB-NEXT-01B — Real Spring authentication gate

2026-11-01. Baseline: dev `ce5345ae3635e4c51c278e5d4cf63987d463eb25`.

## Results

- **LIVE_SPRING_E2E_PASS**: 7 Chromium scenarios against real Next → Spring → PostgreSQL. No route interception.
- **MOCK_HTTP_PASS**: 2 existing intercepted auth contract tests.
- **PROXY_FIXTURE_PASS**: 1 existing real HTTP fixture/proxy test, separate from Spring.
- Spring: WebAuthenticationIntegrationTest **30/30**, RefreshSessionIntegrationTest **31/31**, no failures/errors/skips.
- Typecheck, ESLint, 13 unit tests and production builds PASS. Existing preview browser suite **6/6 PASS** on a standalone production preview server.
- No production frontend/backend source change was necessary. UI and security policy unchanged.

## Environment

Docker Desktop was stopped. Ordinary Desktop startup restored desktop-linux without global configuration changes. Engine 29.9.2; Temurin Java 21.0.10; Maven wrapper 3.9.12; portable Node 24.22.1; npm 10.9.0; Chrome/Chromium 156.0.8078.76 via Playwright.

Actual Spring Boot 4.1.2 and PostgreSQL 17.11 (`postgres:17.11-alpine`) through existing Testcontainers dependencies. Flyway migrated V1–V27; runner asserts V27. Fresh UUID database each run; original bootstrap privileges; migration via taxido_migration; Spring runtime via taxido_app. The runner never resets a database. Existing Spring tests manage their own disposable fixture rows; no production/staging database, existing volume or prune was used.

Spring profiles local,test, existing development-http cookie exception, loopback only. Ports: Spring 18160, independent authenticated test controls 18161, Next 3002; PostgreSQL maps to a random loopback port. Browser hostname always 127.0.0.1. Existing Next rewrites are the only browser auth proxy.

Next build used NEXT_PUBLIC_BACKEND_ENABLED=true and TAXIDO_BACKEND_ORIGIN=http://127.0.0.1:18160. The fixture is test-only and opt-in, checks a fresh protected ready path, bounds runtime to 30 minutes, supports graceful stop and closes its own Spring/container. Random passwords are stored only in an ACL-protected ready file outside Git; seed data contains BCrypt hashes, never pre-issued sessions. Separate synthetic users avoid unchanged login rate limits. Private logs/results remain outside Git.

## Real scenarios

| Scenario | Result |
|---|---|
| AUTH-01 CSRF metadata, readable CSRF cookie, no-store, anonymous /me 401, no false account UI | PASS |
| AUTH-02 login 204, both HttpOnly cookies, Path=/, SameSite=Lax, CSRF rotation, matching UUID/CUSTOMER | PASS |
| AUTH-03 reload restoration, no session/refresh credentials in document.cookie or browser storage | PASS |
| AUTH-04 controlled access expiry, simultaneous two-tab reload, serialized refresh, rotated CSRF, revoked refresh 401 | PASS |
| AUTH-05 logout, /me 401, original session cookie replay also 401, delayed identity cannot resurrect after other-tab logout | PASS |
| AUTH-06 invalid password only one POST, missing/invalid CSRF 403, foreign session 401, DRIVER/customer mismatch 403 from Spring, forbidden proxy paths 404 | PASS |
| AUTH-07 account switch across tabs, role-aware navigation, real Spring stop/restart, uncertain logout acknowledgement without automatic replay | PASS |

Observed lifecycle: loading → anonymous; login → authenticated; expired access/reload → refresh → authenticated; revoked family → anonymous; outage → unavailable → reload → authenticated; logout removes authority immediately; uncertain acknowledgement leaves identity hidden.

Delayed-response support buffers a real Spring /me result in a test-only servlet filter while another tab logs out. Uncertain logout executes real revocation, then replaces the successful acknowledgement with HTTP 503. This is an injected ambiguous HTTP outcome, not physical packet-loss coverage. Backend outage closes/restarts the real Spring context against the same disposable DB. Test controls do not bypass production authentication.

## Findings

No production auth defect reproduced. Corrections were limited to test infrastructure:

- Windows Java Unix-domain temporary socket creation failed with the default path. A protected ASCII temp directory and JVM-only `jdk.net.unixdomain.tmpdir` resolved runner/Tomcat startup. No global Java configuration changed.
- Reusing one account hit Spring's actual five-login/email limit. Dedicated outage/uncertain users fixed isolation; no limits disabled or tables cleared.
- Throwing after logout retained HTTP 204, so the initial fault filter did not simulate uncertainty. Explicit post-revocation 503 corrected the fixture; all seven scenarios then passed on a fresh container.
- Initial Spring execution had 61 startup errors from the Windows socket issue; rerun passed 61/61.
- Initial preview run against the long-lived dev process while production outputs were rebuilt timed out in cookie UI. Final verification uses a standalone production preview server; assertions were not weakened.

## Reproduction

Prerequisites: Java 21, Node 24.15+ (<25), running desktop-linux Docker and installed Chrome. Do not run dev and production builds concurrently in the same web/.next tree.

Create an owner/SYSTEM-only ACL-protected private directory outside Git, plus protected ASCII Java temp directory `C:/Temp/taxido-next-auth-java`. Set TAXIDO_NEXT_AUTH_PRIVATE to the private directory and TAXIDO_NEXT_AUTH_READY to a fresh ready.json within it. Never print ready.json or commit logs/results.

From backend/:

```powershell
.\mvnw.cmd -q -DskipTests test-compile dependency:build-classpath '-Dmdep.outputFile=target/next-auth-classpath.txt'
$env:TAXIDO_NEXT_AUTH_FIXTURE='yes'
$taskClasspath='target/test-classes;target/classes;'+(Get-Content target/next-auth-classpath.txt -Raw).Trim()
java '-Djdk.net.unixdomain.tmpdir=C:\Temp\taxido-next-auth-java' -cp $taskClasspath eu.taxido.backend.NextAuthBrowserFixture
```

Wait for NEXT_AUTH_REAL_SPRING_READY. In another terminal, from web/ using Node 24:

```powershell
$env:NEXT_PUBLIC_BACKEND_ENABLED='true'
$env:TAXIDO_BACKEND_ORIGIN='http://127.0.0.1:18160'
npm run build
node node_modules/next/dist/bin/next start --hostname 127.0.0.1 --port 3002
```

In a third terminal with both protected path variables set:

```powershell
node node_modules/@playwright/test/cli.js test --config playwright.live-auth.config.ts
```

Use a fresh fixture per complete suite: rate counters remain active. POST fixture /stop with X-Fixture-Key read privately from ready.json performs graceful cleanup. Stop Next 3002 separately. On this Windows host, Spring regressions use JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-next-auth-java and `mvnw.cmd -q -Dtest=WebAuthenticationIntegrationTest,RefreshSessionIntegrationTest test`.

Screenshots/video/traces disabled. Live failure artifacts use the protected private outputDir. This report contains no passwords or cookie/token/CSRF values.

## Remaining deployment gates

HTTP development cookies intentionally use Secure=false. Production HTTPS Secure/__Host- cookie acceptance, public origin/reverse proxy settings and real OAuth provider/callback remain separate gates. No physical packet-loss or unsupported-browser Web Locks fallback claim. Next: HTTPS/OAuth deployment gate, then customer profile integration.
