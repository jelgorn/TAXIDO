# TAXIDO 1.0

Modular monolith backend for a taxi booking workflow. This repository is the first Git checkpoint
of an existing implementation; it does not reconstruct the project's earlier development history.

The implemented backend uses Java 21, Spring Boot 4.1.2, Maven and PostgreSQL 17. Flyway migrations
V1–V25 define the schema and runtime permissions. Identity, Customers, Drivers, Vehicles, Fleet,
Pricing, Bookings and Dispatch support a controlled synthetic local API demo through completion
and administrative abort. This is not approval for production taxi operations.

## Repository layout

| Directory | Current purpose |
|---|---|
| `backend/` | Implemented Spring Boot application, Maven wrapper, migrations and tests |
| `web/` | React/TypeScript customer, driver and diagnostic ADMIN client; cookie/CSRF auth |
| `mobile/android/` | Kotlin/Compose I20 auth foundation; MOBILE bearer, Keystore refresh and recovery |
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

## Current verification and boundaries

The full local Maven verify on 25 October 2026 passed **1,354 tests**, with no failures, errors or
skipped tests. The synthetic demo passed from an empty PostgreSQL database, including real HTTP
registration, SMTP verification, booking, acceptance, arrival, start, completion, capacity reuse and
ADMIN abort. A packaged-JAR smoke check also passed. These are recorded local results, not CI status
or a production readiness claim; see the [demo readiness report](docs/migration/backend-demo-readiness.md).

The paragraph above records the original 25 October baseline. Subsequent work added real HTTP driver
presence/offers/lifecycle, the React client, foreground driver location, pickup ETA and default-off
automatic dispatch orchestration. These capabilities have separate evidence and operational gates;
they do not approve a production pilot. CASH does not imply PAID; payment processing and mobile
background delivery are not implemented.

I20 adds an Android authentication client with login, server-authoritative `/me`, serialized refresh,
crash recovery and truthful logout. It does not yet include driver offers, GPS or active rides.
See the [Android foundation](docs/product/android-foundation.md),
[authentication contract](docs/product/android-authentication.md) and
[current verification evidence](docs/product/android-auth-evidence/README.md).
The [frontend roadmap](docs/product/frontend-mvp-roadmap.md) and
[automatic dispatch operations](docs/product/automatic-dispatch-operations.md) describe later stages.

For web development use Node 24 and the committed npm lockfile. From `web/`, run `npm ci`,
`npm run typecheck`, `npm run lint`, `npm run test`, `npm run build` and `npm run test:browser`.
For Android, open `mobile/android` in Android Studio and follow its explicit local URL/toolchain
setup; the Gradle wrapper builds debug and unsigned release variants. No API or signing secrets
belong in the application. Current I20 checks and device limitations are in the evidence above.

- [Executable demo guide](docs/demo/README.md)
- [Target architecture](docs/migration/target-architecture.md)
- [Stabilization audit](docs/migration/backend-stabilization-audit.md)
- [Initial Git baseline audit](docs/migration/git-baseline-f08.md)

## Version control

Repository: [jelgorn/TAXIDO](https://github.com/jelgorn/TAXIDO), default branch `main`.
The initial audited checkpoint is tracked by [Issue #1](https://github.com/jelgorn/TAXIDO/issues/1).
Historical reports saying that Git had no HEAD describe their original audit dates; they remain
unchanged as historical evidence. The initial-baseline audit records the transition to version control.

Commit source, reviewed configuration examples, migrations, wrappers and dependency lockfiles.
Keep local credentials, signing keys, DB dumps, build output, dependency caches and machine-specific
IDE state out of Git. Inspect both staged filenames and staged content before every commit.
Existing migrations must not be rewritten. No CI/CD or deployment is introduced by this baseline.
