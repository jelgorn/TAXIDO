> **Historický checkpoint DRV-01:** nový Driver Android shell, Login a stavový Home na DS-01/C2/Lato; serverová presence, GPS/FGS a pôvodné ponuky/I22/MN01 zachované. [Shell](docs/design/drv01-driver-shell.md), [Home](docs/design/drv01-driver-home.md), [mapová hranica](docs/design/drv01-map-sdk-boundary.md), [testy a screenshoty checkpointu](docs/design/drv01-evidence/README.md). DRV-02 prezentácia v tomto checkpointe čaká; **VISUAL_APPROVAL_PENDING**, **LIVE_GOOGLE_BLOCKED**, D2B/D2-LIVE BLOCKED, fyzický TalkBack/OEM NOT RUN.

> **CUST-03 / I25:** CASH create a šifrované durable recovery, ACTIVE/detail/assignment/cancel/HISTORY a skutočný Android↔Android AD03 lifecycle.
> Samostatné [A/B/C gates a aktuálne výsledky](docs/design/cust03-evidence/README.md). **VISUAL_APPROVAL_PENDING**, fyzický TalkBack/OEM OPEN, D2B/D2-LIVE BLOCKED; KMP/iOS ON HOLD.

# TAXIDO 1.0

[Canonical documentation index](docs/README.md) · [Current verification and gates](docs/STATUS.md) · [Feature matrix](docs/FEATURE_MATRIX.md) · [Documentation governance](docs/GOVERNANCE.md).
This README retains historical checkpoint notes; their results do not verify the current working tree.
P1–P5 and the V41 Full-App test repair are locally committed; current revision-scoped verification and remaining gates are in [STATUS — CLEANUP-15](docs/STATUS.md#cleanup-15).

**CUST-AP01:** All implemented Customer Android screens now use C2/Lato: authentication, registration, verification, password recovery, profile onboarding/detail/edit, Home and route/quote. Account/Profile legacy layouts and wrapper are removed. See [Account](docs/design/cust-ap01-account-experience.md), [Profile](docs/design/cust-ap01-profile-experience.md), [security/navigation](docs/design/cust-ap01-security-navigation.md), [references](docs/design/cust-ap01-reference-comparison.md) and [current gates](docs/design/cust-ap01-evidence/README.md). **VISUAL_APPROVAL_PENDING**; physical accessibility open, CUST-03/I25 implementované v samostatných A/B/C gates, D2B/D2-LIVE BLOCKED, KMP/iOS ON HOLD.

The historical D1 checkpoint integrates the then-current CUSTOMER React web and DRIVER Android app against one real
Spring/PostgreSQL stack with automatic AD03 dispatch. See the [D1 runbook](docs/product/d1-integrated-demo.md),
[checkpoint readiness](docs/product/d1-readiness-assessment.md) and [live/pilot gates](docs/product/d1-pilot-gates.md).
D1-TECH uses explicit local provider contracts; it does not approve D1-LIVE or commercial operation.
Its launcher needs review after the Next.js migration; see [known documentation and tooling gaps](docs/STATUS.md#dlh).

The historical DS-01-A checkpoint adds an isolated C2/Lato token and Button/Surface foundation for React and both
Android apps. CUST-01 replaces Customer shell/Home and CUST-02 replaces route/category/quote; CUST-AP01 replaces authentication/profile; web and Driver await their own screen rebuilds.
See the [token architecture](docs/design/ds01-token-architecture.md),
[component contracts](docs/design/ds01-component-contracts.md) and
[actual verification evidence](docs/design/ds01-evidence/README.md).
I25 technical implementation and Android cross-app evidence are available; D2B/D2-LIVE remain BLOCKED; KMP/iOS remain ON HOLD.

TAXIDO is a monorepo with one Spring modular monolith, a Next.js customer web and two independent
Android apps. Spring owns authentication, authorization, pricing and ride/payment lifecycle decisions;
clients own presentation and local recovery. The initial Git checkpoint did not reconstruct earlier development history.

The implemented backend uses Java 21, Spring Boot 4.1.2, Maven and PostgreSQL 17. Flyway migrations
V1–V41 define the versioned schema and runtime permissions; deployed migration state requires separate verification.
New bookings require verified CARD payment through the durable GoPay lifecycle; historical CASH/DEMO reads remain.
GoPay transport, worker and checkout default OFF. Automatic dispatch and explicit Driver ride actions are implemented;
manual ADMIN offer/abort endpoints from earlier checkpoints are retired. See the [feature matrix](docs/FEATURE_MATRIX.md)
and [payment lifecycle](docs/architecture/web-payment-intent-lifecycle.md). This is not approval for production taxi operations.

## Repository layout

| Directory | Current purpose |
|---|---|
| `backend/` | Implemented Spring Boot application, Maven wrapper, migrations and tests |
| `web/` | Next.js/React/TypeScript customer web; cookie/CSRF auth and explicit Spring proxy paths |
| `mobile/driver-android/` | **Driver Android** Kotlin/Compose I20–I22, MD01 push, MD02 shift and MN01 Google navigation adapter |
| `mobile/customer-android/` | **Customer Android** auth/profile, route/quotes and I25 booking/history/recovery; current capability/activation details are in the [feature matrix](docs/FEATURE_MATRIX.md) |
| `infra/` | Infrastructure placeholder; existing local Compose files are in `backend/` |
| `docs/` | Architecture, migration, stabilization audits and demo instructions |

This is one monorepo. The legacy TAXIDO implementation is outside this tree and is not used by the
backend build. Some historical documents reference external legacy files or ignored local test
evidence; those references are context, not dependencies supplied by this repository.

## Local development and verification

Prerequisites: JDK 21, Docker Desktop with the Linux engine, and PowerShell 7 for the demo launcher.
The Maven wrapper obtains Maven 3.9.12. First use requires access to dependencies and container images.

From `backend/`:

```powershell
.\mvnw.cmd -B -ntp verify
.\demo\Run-Demo.ps1
```

On Windows, apply the documented JDK socket-directory workaround if needed; see the
[backend README](backend/README.md), Windows socket section. The demo launcher applies that
process-local workaround automatically and uses fresh disposable PostgreSQL/Mailpit containers.
It does not read the persistent `.env` file.

For persistent local PostgreSQL, separate migration/runtime credentials, V20 role preparation,
Mailpit and offline first-ADMIN provisioning, follow the [backend README](backend/README.md).
Configuration examples contain empty secrets; supply generated values locally. Never use the
migration or provisioning principal as the application's runtime datasource.

## Historical verification and boundaries

Current revision-scoped results and uncommitted-work limits are maintained in [STATUS](docs/STATUS.md#overenie).

The full local Maven verify on 25 October 2026 passed **1,354 tests**, with no failures, errors or
skipped tests. The synthetic demo passed from an empty PostgreSQL database, including real HTTP
registration, SMTP verification, booking, acceptance, arrival, start, completion, capacity reuse and
ADMIN abort. A packaged-JAR smoke check also passed. These are recorded local results, not CI status
or a production readiness claim; see the [demo readiness report](docs/migration/backend-demo-readiness.md).

The paragraph above records the original 25 October baseline. Subsequent work added real HTTP driver
presence/offers/lifecycle, the React client, foreground driver location, pickup ETA and default-off
automatic dispatch orchestration. These capabilities have separate evidence and operational gates;
they do not approve a production pilot. CASH does not imply PAID. Those historical checkpoints used isolated demo
CASH/CARD processing. The current [payment intent lifecycle](docs/architecture/web-payment-intent-lifecycle.md) implements
GoPay integration; its default-off activation and revision-scoped verification are separate from those demo results.
MD01 adds an opt-in mobile push transport; physical background delivery remains an independent pilot gate.

Android I20–I22 now implement secure bearer auth, driver profile/vehicle/presence, opt-in foreground GPS,
automatic AD03 dispatch offers, explicit accept/decline and ARRIVE/START/COMPLETE with durable
post-commit response-loss recovery. The dedicated Android emulator/Spring/PostgreSQL gate verifies
the full automatic ride workflow; physical GPS, background notifications, OEM behavior and production
provider/signing gates remain unverified. MD01 adds default-off FID push delivery, secure device registration,
transactional outbox V26 and notification-to-owner-GET reconciliation; live Firebase delivery remains a separate gate.
See [MD01 delivery](docs/product/mobile-push-delivery.md), [device registration](docs/product/mobile-device-registration.md),
[operations](docs/product/mobile-push-operations.md), [evidence](docs/product/mobile-push-evidence/README.md),
[I22 implementation](docs/product/android-driver-active-ride.md)
and [I22 evidence](docs/product/android-driver-active-ride-evidence/README.md).

The following MD02 description records its original checkpoint; the current shift lifecycle is maintained in
the [driver shift contract](docs/product/android-driver-shift-service.md) and the Driver working tree.
MD02 adds a user-started location foreground service with an ongoing notification, one shared GPS owner,
bounded server/session revalidation and explicit stop. It can continue while the screen is locked;
server GPS expiry remains authoritative. ACCEPT ends dispatch location sharing, and process death or COMPLETE
never restarts it automatically. No background-location permission, new production endpoint or migration is added.
See [driver shift](docs/product/android-driver-shift-service.md), [Android/Play policy](docs/product/android-background-location.md),
[availability operations](docs/product/android-driver-availability-operations.md) and
[measured gates and remaining limits](docs/product/android-background-location-evidence/README.md).

MN01 integrates Google Navigation SDK **8.0.0** into this Driver APK behind a narrow navigation boundary.
The active-ride UI supports explicit PICKUP and VIA → DROPOFF navigation; the server still exclusively
confirms ARRIVE/START/COMPLETE. Empty variant-specific navigation keys show NOT_CONFIGURED and preserve
the existing ride workflow. Navigation stops when the app is hidden; locked-screen audio is a separate gate.
Android/Spring tests use an explicit test-only fake adapter. **Live Google initialization, route calculation
and turn-by-turn guidance remain unverified** until a staging project, restricted key, billing and opt-in
smoke are approved. See [driver navigation](docs/product/android-driver-navigation.md),
[Google configuration](docs/product/google-navigation-integration.md),
[provider boundary](docs/product/navigation-provider-boundary.md) and
[MN01 evidence](docs/product/android-navigation-evidence/README.md).

**Mobile product priority (updated 28 October 2026):** Complete **two separate Android apps first**:
the existing Driver Android (`mobile/driver-android/`) and a new Customer Android (`mobile/customer-android/`).
Both use the same Java/Spring REST API, with separate app IDs, session stores, roles and distribution.
**KMP and all iOS work are ON HOLD** until the Android apps and their real-device/live-provider/release
readiness gates are complete; do not add KMP modules or downgrade AGP for iOS.
I23 implements Customer Android authentication/profile; I24 adds maps/route/quote;
I25 booking/status/history/cancel/recovery and Android cross-app E2E are implemented. A-READY requires the separate physical/live/release gates. D2B remains independently
BLOCKED pending approved staging hosting, Google/Firebase/SMTP credentials and live opt-in.
See [mobile product architecture](docs/product/mobile-product-architecture.md),
[frontend roadmap](docs/product/frontend-mvp-roadmap.md), and
[D2 live blockers](docs/product/d2-live-validation.md).

For web development use Node 24 and the committed npm lockfile. From `web/`, run `npm ci`,
`npm run typecheck`, `npm run lint`, `npm run test`, `npm run build` and `npm run test:browser`.
For Android, open either `mobile/driver-android` or `mobile/customer-android` independently in Android Studio and follow its explicit local URL/toolchain
setup; the Gradle wrapper builds debug and unsigned release variants. No API or signing secrets
belong in the application. Current I20 checks and device limitations are in the evidence above.

- [Executable demo guide](docs/demo/README.md)
- [Historical target architecture proposal](docs/migration/target-architecture.md)
- [Stabilization audit](docs/migration/backend-stabilization-audit.md)
- [Initial Git baseline audit](docs/migration/git-baseline-f08.md)

## D2 staging preparation

The [D2 staging architecture and deployment runbook](docs/product/d2-staging-architecture.md),
[configuration/IAM contract](docs/product/d2-provider-configuration.md),
[live validation gates](docs/product/d2-live-validation.md) and [cost controls](docs/product/d2-cost-controls.md)
prepare an isolated environment with default-off workers. `ops/staging/preflight.py` validates configuration
without provider calls; optional DB checks are read-only. [D2 evidence](docs/product/d2-evidence/README.md)
records fresh local verification separately from live results. **D2-LIVE remains BLOCKED** until approved
Google/Firebase, HTTPS/SMTP, physical/OEM testing and explicit live opt-in are available.
No cloud deployment, provider migration or commercial pilot is authorized by local test success.

## Version control

Repository: [jelgorn/TAXIDO](https://github.com/jelgorn/TAXIDO), default branch `main`.
The initial audited checkpoint is tracked by [Issue #1](https://github.com/jelgorn/TAXIDO/issues/1).
Historical reports saying that Git had no HEAD describe their original audit dates; they remain
unchanged as historical evidence. The initial-baseline audit records the transition to version control.

Commit source, reviewed configuration examples, migrations, wrappers and dependency lockfiles.
Keep local credentials, signing keys, DB dumps, build output, dependency caches and machine-specific
IDE state out of Git. Inspect both staged filenames and staged content before every commit.
Existing migrations must not be rewritten. The initial baseline introduced no CI/CD or deployment;
the current Git/CI procedure is maintained in the [development workflow](docs/development/workflow.md).

## I23 Customer Android

The Driver project moved with `git mv`; applicationId `eu.taxido.mobile[.debug]` and its Keystore identity are unchanged.
Customer is a separate Gradle project/APK, `eu.taxido.customer[.debug]`, with its own encrypted no-backup session store.
It implements register/verify/resend/login/me/refresh/logout, email-token password recovery and GET/POST/PATCH customer profiles.
See [directory migration](docs/product/android-app-directory-migration.md),
[Customer build and E2E](docs/product/android-customer-foundation.md),
[authentication/security](docs/product/android-customer-authentication.md),
[profile contract](docs/product/android-customer-profile.md) and [new I23 evidence](docs/product/android-customer-evidence/README.md).
Customer has no Driver GPS/FCM/Navigation dependencies. Booking/history are implemented in I25.
KMP/iOS remain out of scope; D2B/D2-LIVE remains BLOCKED.

## I24 Customer route builder and quotes

Customer now has an auth-first, three-step pickup/VIA/dropoff → category → server quote flow.
Google Maps SDK20.1.0, Maps Compose9.0.1 and Places(New)6.0.2 are real Customer dependencies,
with independent restricted keys and explicit default-off opt-in. No key means NOT_CONFIGURED;
only debug diagnostics and test-source adapters supply synthetic points. One-shot foreground
location has no background service, tracking or upload. The client validates account/route/category
echo and exact decimal server prices; edits invalidate quotes and mutation responses never auto-retry.
I24 never creates a booking. Live Google and D2B gates remain separate from local technical evidence.

See [route/UX architecture](docs/product/android-customer-route-builder.md),
[Google configuration/licensing](docs/product/android-customer-google-maps.md),
[Places/session billing](docs/product/android-customer-places.md),
[quote contract](docs/product/android-customer-quotes.md) and
[tests, real Spring/PostgreSQL evidence and limits](docs/product/android-customer-route-evidence/README.md).
