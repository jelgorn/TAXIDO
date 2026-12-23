# WEB-NEXT-01C — HTTPS, secure cookies and Next reverse proxy

Date: 2026-11-01. Baseline dev `a3cf5b9b9cfa93744f6d723b616b85a84ef7819b`.

## Scope and topology

No VPS, staging, production, DNS, system trust store, production security policy, product UI or API allowlist was changed. Original DRV-QA-01/root instructions/web_old remain outside the checkpoint.

Real topology: Chromium → HTTPS nginx 1.28.3 on 127.0.0.1:8443 → Next.js 16.4.3 production Node 24.22.1 server on loopback 3002 → existing exact API rewrites → Spring Boot 4.1.2 / Java 21.0.10 on loopback 18160 → disposable PostgreSQL 17.11 Testcontainers, Flyway V1–V27. Independent authenticated fixture controls bind loopback 18161; HTTP redirect edge binds loopback 8088. Docker Engine 29.9.2. No existing database/volume was reset or pruned.

The existing WEB-NEXT-01B fixture now supports explicit `TAXIDO_NEXT_AUTH_HTTPS=yes`: development-http=false, secure cookie policy asserted, forwarding strategy framework (matching staging). HTTP fixture mode retains its previous none strategy and HTTP exception. Test-only observation headers on /csrf report effective scheme/host/port/address without any secret. They are not production endpoints or production headers.

Next is built with NEXT_PUBLIC_BACKEND_ENABLED=true and TAXIDO_BACKEND_ORIGIN=http://127.0.0.1:18160. Build-time rewrites and client feature flags must match runtime configuration. Runtime environment changes alone do not replace a correctly configured build.

## TLS validation level

An ephemeral self-signed RSA-2048 certificate has matching IP SAN 127.0.0.1 and two-day validity. OpenSSL from the existing Git installation generates it inside an owner/SYSTEM-only local ACL directory. No public DNS, CA, hosts file or global trust-store changes. Playwright sets ignoreHTTPSErrors only in the dedicated test context: transport encryption and browser Secure/__Host- cookie acceptance are tested; **public PKI chain/trust and production certificate renewal are NOT verified**. The nginx binary is the official nginx.org Windows 1.28.3 distribution, downloaded into private local tooling, never committed. Windows nginx is a local test tool, not the proposed production platform.

## Cookie and proxy assertions

The dedicated browser suite checks:

- HTTPS landing, images/Next assets, client navigation, direct reload, no mixed HTTP requests and an App Router RSC response with nonempty text/x-component payload.
- Production session/refresh names `__Host-TAXIDO_SESSION` and `__Host-TAXIDO_REFRESH`; every original Set-Cookie survives both proxy hops. Secure, HttpOnly, Path=/, SameSite=Lax and no Domain attribute; actual browser host-only storage confirmed.
- `__Host-XSRF-TOKEN` is Secure, same-site/host-only and JS-readable as required; session/refresh are absent from document.cookie and local/session storage.
- Real login 204 and matching account identity; expired access recovers through real refresh 204; session, refresh and CSRF values rotate (values are never printed).
- Real logout 204; old access cookie replay and old refresh credentials both fail with 401 and cannot restore account UI.
- External Forwarded/X-Forwarded-*/X-Real-IP spoofing is overwritten. Actual Spring observation remains https, 127.0.0.1, edge port 8443 and actual loopback client address.
- Canonical 308 HTTP→HTTPS redirect; foreign Origin 403, oversized body 413, invalid Host rejected, missing CSRF 403, no permissive CORS.
- Admin/driver/mobile-auth/GPS/actuator paths remain 404 through Next. There is no broad nginx → Spring /api bypass and no open target parameter.
- Auth responses retain no-store; nginx has proxy_cache off and buffering off, no upstream retry. One invalid login yields exactly one backend POST.
- Sanitized access logs omit request URI/query, headers, bodies and secret values; explicit synthetic code/state markers do not appear. Raw nginx/Next upstream error logs must not be enabled for OAuth traffic.

The existing app has no bespoke long-running Suspense test route; RSC payload completion and buffering-off configuration are covered, not an invented streaming product feature or load benchmark. GPS is not yet exposed by the Next allowlist, so its denial is tested, not live GPS data delivery/caching.

## Runner and reproducibility

`ops/staging/Run-NextHttpsGate.ps1` is an opt-in Windows local runner. Requires Java 21, Maven wrapper, running Docker Linux engine, existing Next dependencies/Chrome, Node 24.15+ (<25), an official native nginx executable and OpenSSL. It refuses occupied fixture/web ports and existing private directories, creates ACL protection before writing secrets, compiles the test-only Spring fixture, waits for readiness, generates the certificate, builds/runs Next, renders the staging nginx template with only local host/ports/private paths, runs nginx -t, and executes the HTTPS suite. Raw logs/keys/browser failure artifacts stay private outside Git.

```powershell
./ops/staging/Run-NextHttpsGate.ps1 -ConfirmIsolated `
  -PrivateDirectory C:\Temp\taxido-https-fresh-run `
  -Node <absolute-path-to-node24.exe> `
  -Nginx <absolute-path-to-official-nginx.exe>
```

Stop development processes first: do not share web/.next between dev and production build. The finally block gracefully quits its nginx instance, asks its Spring fixture to stop, waits for its own JVM/container cleanup and stops only its own Next process; it restores process environment. Private artifacts are retained for review, never staged. Use a new directory and fresh database per run. On this Windows host an ASCII JVM Unix-domain temp directory is necessary; the runner scopes it to the protected private directory.

## Staging changes and process model

Historical `nginx.conf.example` stays available and is labelled Vite-only. Its root/try_files/index.html fallback, static-only deployment and generic API shortcut are invalid for the canonical App Router app. In `nginx-next.conf.example`, pages and the existing web APIs use Next's reviewed rewrites. RT-INGRESS adds a same-origin route to Spring for exact Customer realtime GETs. [Realtime ingress and staging checks](../architecture/adr-005-transactional-realtime.md#staging-ingress-pre-rt-ingress).

The new `taxido-next.service.example` is a reviewed Linux process template, not an installed service. It runs Node 24 next start bound to 127.0.0.1:3001, with an already-built release, matching backend origin, SIGTERM shutdown and a 30-second stop window. Existing backend service remains on loopback 8081; existing application-staging.properties keeps development-http=false and framework forwarding. Trust forwarding only from the local Next process behind the sanitizing edge; an untrusted local user/process is outside that boundary. No external client can reach either origin directly; firewall/listener verification remains mandatory on the target host.

Use a dedicated unprivileged web service identity, immutable release directories and an owner-writable .next/cache directory. Build on the target Linux architecture with reviewed lockfile dependencies; do not copy Windows native modules to Linux. Provision Node 24 and build with the same public flag/backend origin, run type/lint/unit/browser gates, check BUILD_ID, run nginx -t, start the private Node service, check loopback landing status, then check HTTPS/auth through nginx. Existing backend preflight covers backend secrets/DB/provider safety, not Next deployment readiness.

Keep deployment environment files separate. Server secrets never use NEXT_PUBLIC_; Node needs no DB/Google client secret. Keys and backend environment remain outside releases with least privilege. Disable raw request/debug error logging that can expose OAuth queries; sanitized edge method/status/timing metrics remain available. No HSTS preload/includeSubDomains; HSTS activation requires a separate domain decision.

Rollback uses retained immutable releases and the previously approved Next build/service configuration; switch web-current and restart Node with matching build/env, validate nginx syntax before any deliberate reload. Do not mutate DB schema or replace canonical Next with the Vite SPA as an automatic rollback. No live symlink, service, nginx or DB change was performed here.

Use ordinary next start: standalone output was assessed but is unnecessary for this working deployment. Introducing tracing/copy rules adds no benefit to this gate. Node heap template is 512 MiB; sharp/native allocations and Spring/OS/PostgreSQL require additional host RAM. Actual concurrent load, memory sizing, Linux service hardening and production rolling/multi-instance deployment are still release checks, not proven by this local browser suite.

## Google readiness

**LIVE_GOOGLE_OAUTH_NOT_RUN**: no authorized provider credentials/accounts were supplied or enabled. Disabled capability returns enabled=false and the UI fails safely. No synthetic OIDC PASS is claimed here.

Source audit: GoogleOidcConfiguration requires HTTPS (except explicitly enabled local HTTP policy) and exact `/api/v1/web/auth/google/callback`, rejecting URI credentials/query/fragment. Public deployment must register its actually approved HTTPS origin and this exact callback; loopback test origin is not a public callback proposal. GoogleOidcFlow retains PKCE, state correlation, hashed browser-binding transactions, bounded internal return paths and distinct LOGIN/LINK transactions. Linking requires current identity and password reauthentication; Next currently exposes only capability/login/authorize/callback, not link/unlink/methods. These protections were not changed. Real provider consent, PKI, token exchange, callback routing and account-link UI remain separate gates.

## Validation and open release gates

**HTTPS_NEXT_SPRING_E2E_PASS** — final full runner completed and cleaned up; all five dedicated listening ports closed and the credential ready file removed. No screenshots, videos or traces were generated.

| Check | Final result |
|---|---|
| HTTPS → nginx → Next → real Spring/PostgreSQL browser gate | 4/4 PASS |
| nginx -t using rendered Next staging configuration | PASS |
| Certificate IP SAN check | PASS |
| Spring WebAuthenticationIntegrationTest | 30/30 PASS |
| Spring RefreshSessionIntegrationTest | 31/31 PASS |
| Existing auth contract browser tests | MOCK_HTTP_PASS 2/2 |
| Existing real HTTP proxy fixture test | PROXY_FIXTURE_PASS 1/1 |
| Existing preview browser regressions | 6/6 PASS |
| Unit tests | 13/13 PASS |
| Typecheck, ESLint and production builds | PASS |
| Existing staging preflight tests | 21/21 PASS |
| Real Google OAuth | LIVE_GOOGLE_OAUTH_NOT_RUN |

Initial runner attempts found a test image-element TypeScript type error and a missing native-nginx temp parent directory; these were corrected without changing UI or weakening security assertions. The final complete run includes RSC, spoofed forwarding, logging, invalid Host, missing CSRF and cookie replay checks. Private certificates/results remain only in the ACL-protected local fixture directory, outside Git.

Still open: public PKI/renewal, approved public domain, real Google OAuth, Linux target service execution/firewall, host capacity/load, and explicitly approved staging deployment. No production-readiness or deployment approval is implied.

References: [installed-version-compatible self-hosting guidance](https://nextjs.org/docs/app/guides/self-hosting), [official nginx Windows distribution](https://nginx.org/en/docs/windows.html). Installed Next docs under node_modules/next/dist/docs were also reviewed.
