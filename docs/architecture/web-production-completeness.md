# WEB-NEXT-05A — production web completeness

Date: 2026-11-02. Branch dev. Baseline: 3ab290a01eab5196404b6ad3ea74018af5d32207.
Delivery SHA: `git log -1 --format=%H -- docs/architecture/web-production-completeness.md`.

## Audit scope and matrix

Inspected root/web AGENTS.md, Git status, all 18 App Router page entry points, layout/404,
all screen/design/layout components, ExperienceProvider, route/quote/profile/session/list/detail/
assignment/location/recovery owners, Next configuration, browser fixtures and current Spring controllers.
Read the bundled Next 16.4.3 config/environment guides before changing configuration. Existing
MagicPath layout, CSS system, artwork and App Router remain. No new dependency, Android change,
Spring main change, SQL migration or dispatch/geographic change is part of this checkpoint.

In this matrix, Current implementation describes the audited baseline. DONE refers to the concrete
UI correction or retained API behavior. OPEN means the underlying function/release dependency is
still incomplete. Test fixtures are not production APIs.

| Page | Element | Current implementation | Real API | Problem | Proposed correction | Status |
| --- | --- | --- | --- | --- | --- | --- |
| / | Route card / demo CTA | Local text, demo route button and prototype disclaimer | Route draft then public ride-options | Wrong product description and illustrative suggestions in real mode | Carry text in memory to /jazda, remove demo CTA/suggestions in real mode; require real points | DONE |
| / | FAQ / overview / headers / footer | Says no actual Booking; implies driver name/arrival; always login links | Existing account, booking list/detail | Stale or unsupported claims | Explain quote → explicit CASH, server status/vehicle, optional available location; account link when signed in; real active-entry link | DONE |
| /jazda | Point selection | Existing real manual/GPS/Places tools; text is unverified | Optional Google Places / device GPS | Landing was misleading; Google may be unconfigured | Preserve revision-bound selection, finite/range checks and manual/GPS alternatives; text never geocodes itself | DONE; Google live configuration OPEN |
| /jazda/vyber | Categories / price / availability | Real four-category estimate branch; preview prices in separate branch | POST /api/v1/public/ride-options | Preview could be built by default | Production requires backend, no estimate fallback; disabled/unavailable prices remain explicit | DONE; tariff/coverage/provider operation OPEN |
| /jazda/potvrdenie | Quote / CASH creation / recovery | Real owner quote acceptance, separate Booking POST, idempotency recovery | POST /quotes; POST/GET /bookings | Card/3DS prototype must stay unreachable in production | Retain 03/04 flow and explicit CASH-only wording; preserve uncertain result journal | DONE |
| /prihlasenie | Login / Google / remember option | Real session adapters; unsupported remember checkbox disabled | /web/auth/login, me, refresh, logout, google | Inert remember choice | Replace real-mode choice with server-session explanation; no fake Google success | DONE; Google provider rollout OPEN |
| /registracia | Registration fields / legal acknowledgement | Backend accepts email/password; UI also collected unused name and unstored legal checkbox | /auth/register | Extra field and unrecorded apparent legal consent | Collect profile separately; show truthful pending-legal information, not a persisted-consent claim | DONE UI; legal consent/version contract OPEN |
| /overenie-emailu | Verify / resend | Real six-digit verification with bounded errors | /auth/verify-email; /auth/verification/resend | Preview accepts arbitrary code only in design branch | Retain real adapter and never invent authenticated session | DONE; mail delivery operation OPEN |
| /obnova-hesla | Reset request | Real generic anti-enumeration response | /web/auth/password-reset/request | Preview flow must not be publicly shipped | Retain actual request and server error handling | DONE; mail operation OPEN |
| /nove-heslo | New password | Real confirmation with email token | /web/auth/password-reset/confirm | Must not simulate password change | Retain real token request and confirmation; production cannot enter preview | DONE |
| /ucet | Personal/contact profile | Real GET/POST/PATCH profile | /customers/me | No fake profile save allowed | Preserve exact server DTO, validation, identity ownership and uncertain-write handling | DONE |
| /ucet | Settings | Language saved, notification/news checkboxes not saved | PATCH /customers/me preferredLanguage | Save appeared to cover unpersisted options; language label implied translation | Remove unsupported real-mode controls; label preferred language and explain Slovak UI; save actual language only | DONE UI; notification preferences/translation not implemented |
| /aktivna-jazda | Discovery / navigation | Old TripProgress simulator blocked by generic frame message | GET /bookings?scope=ACTIVE | No real entry flow despite working discovery/detail | Reuse CustomerBookingScreen and existing list owner; 0 empty, 1 complete-page result redirects, multiple/partial page offers real choice | DONE |
| /moje-jazdy | Active/history list | Real CUSTOMER scopes and opaque 20-item pagination | GET /bookings | Must not resolve uncertain create or show demo history | Preserve owner/session generation, pagination, bounded retry and no extra polling | DONE |
| /moje-jazdy/[UUID] | Detail / cancellation | Real state lifecycle; explicit SEARCHING cancel | GET /bookings/{id}; POST /cancel | Preserve 04A/B protections | Retain server state, no optimistic success or automatic business mutation | DONE |
| /moje-jazdy/[UUID] | Driver identification | Real reserved vehicle brand/model/registration/category | GET /assignment | Driver name/contact/ETA API absent | Show only verified vehicle; unsupported identity/ETA stay unavailable | DONE; additional driver identity outside this checkpoint |
| /moje-jazdy/[UUID] | Driver location | Explicit text-only I26 read, timestamp/accuracy, expiry | GET /driver-location | No invented marker or stale sample | Preserve 04E opt-in, 204/error/expiry/logout/terminal clearing and existing request owner | DONE; map renderer excluded |
| /moje-jazdy/1, /2, /3 | Numeric preview detail | Allowed route but frame blocked real rendering | None for numeric IDs | Legacy route could appear valid in real app | Return 404 in backend mode; keep numeric design records only in explicit dev preview | DONE |
| /pre-vodicov | Recruitment | Form set local driverSent; no network request | No public interest contract; authenticated driver onboarding is a different workflow | No request was submitted | Remove real-mode collection/submit action; truthful unavailable information and information anchor | DONE guard; function OPEN 05C |
| /pomoc | FAQ / support | Prototype answers and local fake submission; demo ride in select | No support request contract | User cannot actually contact support | Real FAQ, own-booking navigation, no collecting/submit form; state missing support/contact clearly | DONE guard; function OPEN 05B |
| /pravne | Terms | Says no actual orders; prototype text | Existing actual booking behavior | False technical claims and no approved legal document | Factual CASH/Booking description; operator/business/legal approval visibly pending | DONE factual correction; legal OPEN 05D |
| /pravne/sukromie | Privacy | Says no accounts/submissions and MagicPath hosting | Existing account/profile/booking/I26 processing | Inaccurate processing description | Describe actual processing; leave operator, purposes/legal bases, recipients and retention for approval | DONE factual correction; legal OPEN 05D |
| /pravne/cookies | Storage disclosure | Only local banner, external MagicPath hosting claim | Session/CSRF cookies; recovery journal | Omits real technical state and wrong hosting claim | Explain server cookies, localStorage banner and sessionStorage recovery; no fabricated analytics toggles | DONE factual correction; deployment review OPEN |
| Shared header/footer | Links and account state | Active footer led to blocked simulator; landing login always shown | Existing owned discovery/auth | Broken user journey | Real active entry and actual account destinations; all internal links/anchors checked | DONE |
| Shared runtime | Errors/loading/empty | Safe 03/04 data owners, but preview default in config | Existing bounded real API clients | Bad production config could ship prototype | Require backend=true and explicit origin for build/start; no automatic demo fallback; dev-only labelled preview with no API rewrites | DONE |
| 404 | Unknown routes | Existing not-found page | None | Numeric demo URLs must be invalid too | Keep genuine 404 and working home link | DONE |
| Design-only components | TripProgress, DriverContact/Rating, RouteMap, old Checkout/history | Static example driver/ratings/prices/receipt and local state | No corresponding real mutation API | Unacceptable if publicly shipped as app state | Reachable only with explicit next dev preview; production artifact cannot be built from preview config | DONE guard; no live equivalents claimed |

## Implementation and ownership

Production `next build` and `next start` require both NEXT_PUBLIC_BACKEND_ENABLED=true and an explicit
TAXIDO_BACKEND_ORIGIN. The same upstream must be configured at build and startup; Next rewrites are build configuration,
so changing the upstream requires a reviewed rebuild. Origin must remain an HTTP(S) origin without embedded credentials, path,
query or fragment; no implicit production localhost fallback. Preview requires backend=false plus
TAXIDO_WEB_PREVIEW=true and the development-server phase. It is rejected by both production phases.
Preview has a visible notice and no Next API rewrites. CI supplies a deliberate real backend origin.
No secret belongs in NEXT_PUBLIC variables. `.env.example` documents real mode, not a preview default.

Example local real-mode setup (production deployment additionally requires reviewed HTTPS edge,
cookies and actual operational configuration):

```powershell
$env:NEXT_PUBLIC_BACKEND_ENABLED='true'
$env:TAXIDO_BACKEND_ORIGIN='http://127.0.0.1:8081'
npm run build
npm run start
```

Preview browser tests own their dev server, explicitly set the two preview flags and refuse to reuse
an existing server. They must run after the real server has stopped; never share a concurrently
mutated build tree. Production browser tests run against the separately built real-mode application.
Public pages have no fixture endpoints. Test fixtures are only Playwright interception or existing
isolated test-classpath Spring/PG infrastructure.

Landing labels are React text, not executable HTML, URL state, persisted addresses or coordinates.
The existing route reducer invalidates selected coordinates on text edits. Route readiness, estimates,
quotes and Booking creation remain behind the actual point/quote/session/profile validation. Removing
the real-mode datalist also changes its input role from demo combobox to ordinary textbox; the
corresponding route test now checks that real contract.

Active entry shares the existing CustomerBookingList: one read owner, ownership checked through
current CUSTOMER session, no new polling or mutation. Automatic replace occurs only for a fresh,
non-busy ACTIVE result containing one booking and no next cursor. A one-item partial page does not
prove uniqueness. Multiple results retain real detail links and pagination. Session changes, hidden
views, late replies, errors and stale results preserve the existing invalidation policy. Discovery does
not erase or replay an uncertain CASH create. Only explicit lifecycle buttons can request cancellation.

The original MagicPath components, artwork and CSS remain. Two small text-color corrections in the
existing journey-step/auth stylesheets fix 3.72:1 and 3.22:1 contrast failures on white backgrounds; no new
styling system or redesign is added. Unsupported fields/actions are removed from real-mode rendering,
not replaced with dummy saves or submissions. Existing stored preferredLanguage remains functional;
it is explicitly a preference, not a claim that the whole UI is translated.

Registration's unused name field and unstored consent checkbox are absent in real mode. The existing
server request remains email/password. The UI links to clearly unapproved legal information; this is
not a replacement legal-consent contract or approval to launch. Any required document-version
acknowledgement must be designed and approved in 05D rather than pretending a local checkbox is a
server record. The existing preview controls remain available solely for design review.

## Open functions and proposed minimum APIs — not implemented

There is no public support/contact or recruitment-interest controller. `/drivers/me` and driver
administration/onboarding require authenticated driver-specific contracts; fleet membership/admin
operations likewise cannot be reused as public lead collection. No public email relay is introduced.
Removing a misleading submit action closes the UI honesty defect, not the missing function.

### WEB-NEXT-05B: real support requests

Proposed `POST /api/v1/support/requests`, current verified CUSTOMER cookie session and existing CSRF
policy. Body: optional owned bookingId, topic enum GENERAL/TRIP/LOST_ITEM, message 1–2000 characters.
Do not accept email, phone, arbitrary recipients, files or additional contact fields; use verified
account context. Enforce ownership when bookingId is present. Reject unknown fields and oversized
bodies, apply bounded per-account/IP quotas and idempotency for a repeated explicit send.

Proposed 202 receipt `{requestId,status:"RECEIVED"}` only after durable acceptance; never claim
human delivery/resolution from browser state. Initial backend triage can avoid email entirely.
Operator must approve purpose, retention, access and the support process/contact before enabling.
Wire the existing visual panel only after this contract exists. Test real persistence, denied/foreign
booking, quotas, CSRF, duplicate send, lost acknowledgement and truthful error/recovery states.

### WEB-NEXT-05C: real driver/fleet interest

Proposed `POST /api/v1/cooperation-interests`, existing verified account + CSRF. Minimal body:
`{type:"DRIVER"|"FLEET"}`; account email comes from the verified session, not an arbitrary recipient
field. Do not collect names, phone, licences, vehicle documents or company documents at this stage.
Do not grant DRIVER/fleet permissions or invoke onboarding from this endpoint. Require a separate
approved contact purpose and operator triage process. Proposed one unresolved interest per account,
bounded per-account/IP admission and durable idempotent acknowledgement; no automatic unbounded email.

Only after purpose/retention/access and backend persistence are approved should the actual interest
CTA be enabled. Test real acceptance, deduplication, quotas, account switch and network uncertainty.
Anonymous visitors can view information; a public unauthenticated submission API is not assumed.

### WEB-NEXT-05D: operator/legal and release configuration

Approve operator identity and verified support/recruitment channels, actual service availability,
contract/pricing/storno/complaints rules, privacy purposes/legal bases, recipients, retention and
rights process. Specify any required legal-document version acknowledgement and real server record.
Approve factual marketing claims and geographic/operating information; Bratislava branding is not a
promise of route coverage. No binding legal text is invented in this checkpoint.

Audit actual cookies/storage and providers in the final deployment. Existing auth session/CSRF,
profile and CASH journal policies remain owned by the backend/client contracts. Google login needs
real provider/OIDC callback and domain configuration; optional Google Places/maps need approved
Cloud/billing/domain-restricted configuration. Existing validated manual/GPS selection remains usable
when Places is disabled. Real routing/pricing requires approved coverage, tariffs and provider setup;
backend-disabled estimates fail explicitly. No Google geocoding or production availability is simulated.

Require public-CA HTTPS, reviewed nginx allowlist/security headers/cookies, protected upstream, mail
sender/delivery, observability without credentials/coordinates/contacts, backups/retention, load checks
and operating runbooks before public launch. The self-signed isolated HTTPS gate is not public PKI.
Do not deploy a preview dev server or treat a technical test result as legal/operational approval.
CASH remains the only payment method. Cards, 3DS, refunds and tax receipts remain outside this MVP.

## Verification and evidence

| Gate | Result / evidence class |
| --- | --- |
| Typecheck | PASS, final `npm run typecheck` |
| ESLint | PASS, zero warnings |
| Unit suite | 186/186 PASS, including production-phase/config rejection tests |
| Full browser contract suite | 114/114 PASS; intercepted DTO/session fixtures and a real loopback proxy fixture, not Spring E2E |
| Public/route focused checks | 20/20 PASS; all 17 static paths, valid internal links/anchors, 375/1440 layout and main-scoped Axe with zero violations; authenticated active entry also checked at 375 |
| Explicit dev-only preview regressions | 8/8 PASS; no preview production build or reused server |
| Real HTTPS CASH/Booking/lifecycle/discovery/I26 | 16/16 PASS, including 2 new active-entry/public-page cases |
| Real HTTPS quote/login handoff (03B2) | 6/6 PASS |
| Real HTTPS public pricing (03B1) | 6/6 PASS |
| Real HTTPS authentication/edge/cookies | 4/4 PASS |
| Real HTTPS total | 32/32 PASS, nginx → Next → Spring → PostgreSQL 17.11 |
| Actual negative production builds | PASS: preview requested; required origin missing; both reject before creating a deployable preview |
| Actual negative production startup | PASS: preview requested and backend disabled each reject startup |
| Latest real-mode production build | PASS, explicit backend=true and loopback upstream; no default demo configuration |
| Latest built-artifact public smoke | 6/6 PASS, production-pages suite rerun after final dev-only copy/indicator edits |

The actual HTTPS gate includes server ownership, CASH creation/idempotency/lost acknowledgements,
profile creation/save, foreign-owner denial, assigned vehicle, cancellation races, terminal cleanup,
explicit I26 reads/new samples and real wall-clock GPS expiry. Ordinary contract tests additionally
cover account changes, pending replies, hidden views, malformed DTOs, outages and bounded retries.
Existing measured regression budgets stayed unchanged: 60 assignment cycles = 240 HTTP / 1,380 SQL;
60 empty-location cycles = 300 HTTP / 1,710 SQL; one owner check + 200 sample read = 2 HTTP / 15 SQL.
Those virtual-browser-time budgets are actual Spring/SQL counts, not production latency/load SLAs.

Evidence is ignored under `.cache/web-next-05a/`: typecheck-delivery.log, lint-delivery.log,
unit-delivery.log, build-delivery.log, contract-final.log, public-route-final.log, public-delivery.log, preview-final.log,
negative-preview-build.log, negative-missing-origin.log and negative-start-*.log. HTTPS aggregate
logs are https-booking.log, https-handoff.log, https-public.log and https-auth.log. Protected runtime
logs/certificates are in C:/Temp/taxido-05a-{booking,handoff,public,auth}-final, created with the existing
restricted ACL runner. These are self-signed test certificates, not public-CA verification.

Initial checks found two real contrast defects (fixed), a stale combobox selector (updated to the
real text input contract), and the Next dev indicator intercepting the bottom-left cookie button.
The documented devIndicators=false setting removes that dev-only badge; compiler/runtime errors
remain visible. Final preview passes without force-clicks, timeout relaxations or hidden failures.
Development-only Next image size/LCP advisories remain; no unrelated image/design refactor was added.

Use Node 24.22.1, installed Chrome, JDK 21 and Docker Linux engine. On this Windows host the Next
production build uses the existing ASCII checkout alias to avoid a reproducible non-ASCII-path
`next-env.d.ts` generation failure. The original unrelated next-env bytes are restored after checks.
No screenshot, video or browser trace containing real session/Booking data is captured.

```powershell
npm run typecheck
npm run lint
npm test
# Owned backend-mode Next on 127.0.0.1:3001:
node node_modules/@playwright/test/cli.js test --config=playwright.spring.config.ts
# Stop it before the real isolated gate, from repo root:
.\ops\staging\Run-NextHttpsGate.ps1 -ConfirmIsolated -BookingLifecycle -PrivateDirectory <new-private-ASCII-directory> -Node <Node24> -Nginx <nginx-executable>
# After that runner has stopped its services, from web/:
node node_modules/@playwright/test/cli.js test --config=playwright.config.ts
```

Browser contract fixtures are intercepted/loopback HTTP adapters, not Spring E2E. The real HTTPS
runner uses nginx → Next → Spring → disposable PostgreSQL 17.11, real cookie/CSRF REST operations,
existing lifecycle controls and deterministic test routing. No production database or external paid
routing provider is used. New discovery cases verify zero/one/multiple actual owned bookings and
no automatic business mutation; existing 03/04 suites preserve quote/Booking/assignment/I26 behavior.
The public-page audit covers all static pages, internal links/anchors, desktop 1440 and mobile 375,
absence of fictional results, real-mode no-submit forms and scoped Axe accessibility. Existing suites
cover authenticated mobile pages and full quote/profile/Booking CTAs. Contract and real tests are
reported separately. No mock browser result is classified as a real backend integration.

### CTA coverage

| Declared action | Evidence |
| --- | --- |
| Landing route submission, text-only rejection, point validation / swap / explicit GPS / Places | production-pages.spec.ts, route.spec.ts; real public/quote suites |
| Price calculation, category choice, login handoff, quote recalculation / acceptance / cancellation | ride-options.spec.ts, handoff.spec.ts; real 03 suites |
| Register / verify / resend / reset / Google availability / login / logout | auth.spec.ts, session.test.ts; real auth/handoff suites |
| Personal/contact profile create / save / reload / preferred-language save | profile.spec.ts, customer-profile.test.ts; real profile/CASH suite |
| Active selection, list tabs / refresh / pagination / details / back | production-pages.spec.ts, booking-list.spec.ts; real zero/one/multiple discovery |
| Explicit CASH create / original-intent recovery / retry / new intent | booking-create.spec.ts, booking-create.test.ts; real CASH suite |
| Explicit SEARCHING cancel and read-only refresh | booking-detail.spec.ts; real lifecycle/race suite |
| Explicit GPS opt-in / off / expiry / terminal / logout cleanup | booking-detail.spec.ts, driver-location.test.ts; real I26 suite |
| Recruitment information anchor, own-booking help link and FAQ search | production-pages.spec.ts; real HTTPS public-page check |
| Legal navigation and cookie information / acknowledgement | production-pages.spec.ts, preview ui.spec.ts |
| Shared internal links / hash targets / 404 | full static-page inventory plus actual page navigation at 375 and 1440 |
| Unsupported support/recruitment sends, notification/news save, numeric demo detail, card/receipt actions | absent or 404 in real mode; production-pages.spec.ts and existing 04 assertions |

## Delivery and verdicts

- **TECHNICAL_PASS: YES** — the 05A honesty, navigation and configuration changes are implemented and tested.
- **WEB_MVP_COMPLETE: NO** — support/contact submission and driver/fleet interest are not implemented; their real APIs and operator workflows remain 05B/05C dependencies. Unsupported preferences and additional driver identity/contact functions are explicitly unavailable.
- **PRODUCTION_READY: NO** — operator/legal approval, public-CA/deployment/security review, actual production mail/provider/coverage/tariff configuration and operating gates remain open. Technical tests do not approve public launch.

Not run: deployment/public PKI, live paid Google/OIDC smoke, production capacity/soak, complete monorepo
backend suites or Android/hardware tests. This is a web checkpoint; no Android UAT is claimed or needed
to classify its browser/HTTP evidence. The next checkpoints above are proposals, not work started.

Unrelated working changes in root AGENTS.md, Android QA tests/runner, DRV-QA-01 report, web_old and
the original generated next-env file are preserved and excluded. Scope is the web implementation,
its configuration/CI/tests and this audit/runbook. No Android, Spring main/security/BookingService,
SQL schema, dispatch or coverage expansion is included. No production deployment or automatic next
checkpoint is performed.
