# WEB-NEXT-01 — Next.js baseline and authentication

Date: 2026-11-01. Canonical UI: web/, Next 16.4.3 App Router, React 19.3.1, TypeScript 5.9.3.

## Recovery and Git scope

Before: dev at f7629e1f304dc804de78b4a409ae956383aac6a5, matching remote; 13 modified, 204 deleted and 34 untracked status entries (directories aggregate files). No staged changes.
Independent protected backup: sibling TAXIDO-backup-WEB-NEXT-01-20261101-174205, 493 files with SHA-256 manifest and readback verification. Includes both web source trees, ignored .reference, root configuration and uncommitted DRV-QA-01 files; excludes reproducible dependencies/build caches. No backup contents are published.
Legacy reference: archive/web-vite-before-next-01 at f7629e1. All original Vite sources and tests remain recoverable there; see web/docs/legacy-test-inventory.md (96 test/harness/config paths). New tests do not replace historical coverage. web_old is a simplified landing plus archived tests, not a complete old app.
UI baseline commit: 8cd29fe. It intentionally replaces the tracked Vite app with reviewed existing local Next sources and assets. No old UI copied into Next. Existing source whitespace retained.
Unrelated root AGENTS.md and DRV-QA-01/mobile changes are excluded from both commits. web_old remains untracked.

## Existing UI and boundaries

Reused AuthPanel, AuthScreen, AccountScreen, ExperienceProvider, SiteHeader and TaxidoFrame. No styles, typography, illustration or landing changed. app/ supplies routes/layout; components/design is the authoritative MagicPath export; features/screens adapts UI; lib/api owns HTTP/contracts/session.
Backend mode is explicit: NEXT_PUBLIC_BACKEND_ENABLED=true at build/dev startup. Default preview remains a clearly labelled demo. Backend mode never trusts demo logged state. Account identity/roles come only from validated /me. Profile forms/settings remain explicitly non-persistent previews; booking/history/active confirmation screens are gated as unintegrated in backend mode. Driver page remains marketing; no driver/admin workspace implemented. Customer rides navigation requires server-authorized CUSTOMER identity.

## Spring and proxy

Existing Spring WebIdentityController, WebCookiePolicy, SecurityConfiguration and historical auth contracts inspected. Login/refresh/logout use POST with bootstrapped X-XSRF-TOKEN, expect 204; identity uses GET /me. Bootstrap CSRF again after login/refresh. Register/verification/reset/Google existing adapters retained.
Proxy allowlist: exact csrf/login/me/refresh/logout; password-reset request/confirm; Google capability/login/authorize/callback; registration/verify-email/resend. No generic /api forwarding, mobile bearer endpoint, admin or business API exposure. Prepared profile/quote/read adapters remain disconnected until a later reviewed allowlist extension.
Configured backend origin cannot include credentials, path, query or fragment. Same-origin cookie forwarding uses Next external rewrites without cookie rewriting. Auth requests use no-store, same-origin credentials, redirect:error and a 15-second transport timeout. No credentials in browser storage; no server-side shared identity cache, Next JWT authority or CORS/backend changes.
Production requires HTTPS, host-only __Host- cookies with Secure, HttpOnly session/refresh, SameSite=Lax and Path=/. HTTP dev cookies require Spring local/test-only profiles and loopback binding. OAuth public callback/origin and HTTPS cookie acceptance still require deployment verification. No server key enters client code.

## Session lifecycle

One WebSession wraps the existing SpringClient. States: loading, anonymous, authenticated, refreshing, expired, unavailable, logging-out. Login success requires validated /me. Reload restores from Spring; 401 restoration has one coordinated refresh. Session-owned GET supports one refresh/retry; no unsafe mutation replay.
Generations discard stale login/restore/private-read results. Logout invalidates identity immediately, clears in-memory customer UI state and broadcasts invalidation. Uncertain logout stays blocked until explicit logout retry or login, never automatic restoration in that page lifetime. Cross-tab BroadcastChannel carries only changed/logout signals; focus revalidates through bounded refresh. Browser reload performs server reconciliation, including after uncertain logout.
Existing serialized transport/Web Locks protects auth cookie mutations across tabs where supported. Stale queued refresh is rejected before sending. No fallback cross-tab credential lock is claimed when Web Locks is unavailable. Spring remains the role/business authority.

## Verification

Portable existing Node 24.22.1 used; global Node unchanged; no dependencies installed or versions/lockfile changed during auth work.
Baseline: typecheck, lint, 7 unit tests, build, 6 preview browser tests PASS.
Auth: 13 unit tests PASS (including stale restore/logout, account switch, revoked refresh, coordinated refresh, outage, uncertain logout, cross-tab invalidation, delayed private reads and bounded GET retries); 3 backend-contract browser tests PASS on backend-enabled production build. Two intercept HTTP responses; the third uses a real loopback HTTP fixture through the actual Next proxy and checks multiple Set-Cookie headers, HttpOnly/SameSite/Path, reload, CSRF refresh, cross-tab logout, unauthenticated /me and admin proxy denial. These are NOT live Spring tests. Preview regression suite preserved. Screenshots, video and traces off.
LIVE_SPRING_E2E_NOT_RUN: no backend listening on 8081; Docker Linux daemon unavailable. No production/staging database started, migrated or reset. Live invalid credentials/revocation, identity/account switching, HTTPS Secure cookies and OAuth deployment remain unverified against Spring.

## Next task

Start an explicitly isolated Spring/PostgreSQL fixture using existing Java 21 test tooling, then run real auth/browser cases with synthetic accounts: CSRF rotation, multiple cookies, login/me/reload/refresh/logout, revocation, outage, account switch and cross-tab invalidation. Do not call fixture PASS a Spring PASS. Then integrate customer profile before maps/quotes/CASH booking, retaining server idempotency and recovery rules.
