# TAXIDO project instructions

## Stack and boundaries

- `backend/`: Java 21 / Spring Boot modular monolith. Use existing application boundaries between domains; do not bypass them through foreign repositories.
- PostgreSQL schema, constraints, audit and runtime permissions are defined by Flyway migrations in `backend/src/main/resources/db/migration/`. Never rewrite an existing migration.
- `web/`: Next.js customer web. Preserve Spring-owned authentication, authorization, pricing and lifecycle decisions; do not introduce a replacement backend.
- `mobile/customer-android/` and `mobile/driver-android/`: independent Kotlin/Compose projects and APK identities. Preserve isolated sessions, Keystore stores and platform owners.
- KMP/iOS remain on hold under the product decision. Do not introduce shared modules or change app/signing identities as incidental cleanup.
- Versioned configuration and `ops/staging/` describe setup; they do not prove deployment or authorize live providers.

## Canonical documentation

- Start with [docs/README.md](docs/README.md) for domain authority and relevant references.
- Follow [GOVERNANCE.md](docs/GOVERNANCE.md) for metadata, lifecycle, evidence and documentation impact.
- [FEATURE_MATRIX.md](docs/FEATURE_MATRIX.md) owns implementation/activation; [STATUS.md](docs/STATUS.md) owns verification, gates and blockers.
- Assess documentation impact for each implementation task. Update the owning document within task scope, or report `Documentation impact: NONE` with a reason.
- Do not create a task-report MD automatically. Historical evidence and imported originals retain their provenance.

## Source-of-truth precedence

- Code, request/response validation, security and migrations determine implemented behavior. Executed tests prove only their stated scope.
- Approved product/design decisions determine intended behavior. Report a mismatch with implementation; do not silently redefine the requirement.
- Plans, prototypes and historical PASS reports cannot establish current capability, API authority or readiness.
- Resolve authority conflicts through the governance process; use NEEDS_REVIEW/UNKNOWN when evidence is insufficient.

## Safe implementation and testing

- Preserve session rotation, cookie/CSRF, bearer authorization, ownership checks, Keystore boundaries and PII protections.
- Preserve booking/payment idempotency, durable recovery, transaction/audit invariants and migration/runtime credential separation.
- Keep a single established owner for GPS, foreground services and navigation resources. SDK callbacks must not invent server-side ride transitions.
- Run the relevant existing tests and configuration checks. Never remove tests, skip failures, weaken assertions or add retries merely to obtain green CI.
- Keep Testcontainers and synthetic provider fixtures separate from paid/live integrations. Enable live/provider/device gates only within explicit authorization.
- Read [web/AGENTS.md](web/AGENTS.md) before web changes; preserve its generated Next.js instructions.

## Working tree and Git

- Inspect branch, HEAD, staging and dirty/untracked files before work. Preserve unrelated content and pre-existing deletions.
- GitHub is authoritative for versioned code. Use the main local `TAXIDO1.0` checkout for sequential implementation tasks. Start clean, update `main` from `origin/main` by fast-forward only, and create a separate branch in that checkout for each task.
- Do not automatically create worktrees, clones or project copies. Use an isolated worktree only for a demonstrated need for parallel development or isolated testing.
- Do not stash, reset, clean, force push or overwrite existing work without explicit task authorization. Never automatically delete unintegrated changes, backup branches or stashes.
- Follow [docs/development/workflow.md](docs/development/workflow.md) for `main`, short-lived branches, PR and CI behavior; do not duplicate that procedure here.
- Stage only selected task paths and inspect their staged diff. Commit/push only when authorized; never include unrelated Android work or local secrets.

## Screenshot and evidence safeguards

- Screenshot capture is OFF by default. Capture only on explicit request and within its scope; no automatic bulk PNG galleries or screenshot manifests.
- Preserve automated JVM, UI, accessibility, security and E2E tests. Use programmatic layout, clipping and touch-target assertions.
- If a runner requires capture, propose an opt-in mode without weakening assertions. An instructions-only task does not authorize runner changes.
- Do not delete historical screenshots or evidence. Keep any new evidence concise and sanitized.
- Visual approval remains PENDING until the user explicitly approves the relevant UI. Passing tests or capturing images is not visual approval.
- Report PR head/base separately from the actual tested checkout SHA. Dirty runs need their source-state identity and limitations.
- Never fabricate live provider, physical-device, payment, deployment or release results. Distinguish implementation, activation, verification and readiness.
- Never publish secrets, private environment values or raw sensitive diagnostics in documentation, logs or artifacts.

## Final task summary

Report the outcome, documentation impact, checks with their scope/revision, unverified gates and remaining risks concisely in chat.
