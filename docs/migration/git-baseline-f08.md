# F08 — audited initial Git baseline

25 October 2026. Task: [Issue #1](https://github.com/jelgorn/TAXIDO/issues/1).
Repository: [jelgorn/TAXIDO](https://github.com/jelgorn/TAXIDO), private when inspected.

## Starting state and scope

The existing Git root was exactly `TAXIDO1.0`, on unborn branch `main`, with no commits, no indexed
files and no remote. GitHub reported an empty repository with default branch `main`; `git ls-remote`
also returned no refs. This is the first honest checkpoint of the existing implementation, not a
reconstruction of past commits. Earlier audit reports correctly describe their original no-HEAD
state and are retained unchanged. The commit SHA is available in Git and recorded on Issue #1
after successful publication; this document does not attempt to embed its own containing commit SHA.

The issue authorizes the initial commit and push to `origin/main`, without a mandatory bootstrap PR.
The remote is `https://github.com/jelgorn/TAXIDO.git`. No force-push, release tag, business feature,
new dependency, CI/CD workflow, migration rewrite or legacy-project import is part of this task.

## Files and preservation

The staged baseline contains 232 files: root Git configuration/README and the existing `backend/`,
`web/`, `mobile/android/`, `infra/` and `docs/` tree, plus this audit. Web, Android and infra are
currently placeholders, not implemented clients or a new deployment system.

Only three pre-existing working files changed: `.gitignore`, `.gitattributes` and `README.md`.
The old root README described an unrelated IKEA project; its local backup is ignored, and the
replacement describes the actual TAXIDO implementation. SHA-256 comparison of the 232-file
pre-task inventory confirms all other existing files, including application sources, tests,
Flyway V1–V20, configuration examples and historical audits, remain byte-for-byte unchanged.
The inventory includes ignored local configuration by hash only; it is not published.

`.gitignore` covers local env files, signing/private-key material, Java/Maven and Android/Gradle
output, React/Node dependencies/output, local databases/dumps/backups and machine IDE state.
The two actual env examples were reviewed: their secret fields are empty. Wrapper files and
dependency lockfiles are preserved by policy; no Node/Gradle lockfiles exist in the placeholder
clients yet. SQL migrations and the existing SQL preflight scripts are versioned, not blanket-ignored.

`.gitattributes` gives text an LF default, with CRLF for Windows command scripts and binary handling
for common binary assets/wrapper JARs. The Maven wrapper and PostgreSQL bootstrap shell script have
Git executable mode `100755`. No nested repositories, submodules, symlinks, build artifacts,
database data or dependency caches are staged. The largest staged file is the existing backend
README, about 110 KB; staged content is about 2 MB.

## Security and staged-content review

Review covered staged filenames, the staged diff and security-relevant configuration content,
including env templates, runtime properties, Compose, wrapper metadata and bootstrap boundaries.
The full staged patch, file/mode inventory and scanner outputs are retained locally under ignored
`backend/target/f08/`; they are not source artifacts to publish.

Gitleaks **8.30.1** was obtained from the official `gitleaks/gitleaks` GitHub release. The Windows x64
archive was verified against the release API's SHA-256 digest before execution:
`d29144deff3a68aa93ced33dddf84b7fdc26070add4aa0f4513094c8332afc4e`.
The staged scan used the default rules, full redaction and `--ignore-gitleaks-allow`; no custom
rule exclusions, finding baseline or new allowlist was added. **Zero findings**, exit 0.

Supplemental staged-content checks found no embedded URI credentials, private-key blocks, JWT
literals, PostgreSQL dump headers or COPY-from-stdin data. No non-example email literal was found;
existing test accounts use synthetic domains. Synthetic test passwords and randomly generated
test credentials are test fixtures, not production secrets. Historical documentation contains
developer workstation paths/names and references to external legacy schema files; these were
reviewed as existing technical context for this private repository. The referenced external files
and operational customer datasets are not included. The existing configured Git author identity
is used for the checkpoint. This review does not prove the absence of every possible sensitive value.

Ignore checks passed for **16** sensitive/generated path cases and **14** preservation cases,
including future Maven/Gradle wrapper JARs and Node/Gradle lockfiles. Actual staged-path checks found
zero forbidden/generated paths and all **20** existing Flyway migrations. The real local `.env`,
Maven output, downloaded scanner, scanner reports, staged export and README backup remain ignored.

## Verification and known warning

An export of the staged index, independent of ignored working-directory build output, ran:

```powershell
.\mvnw.cmd -B -ntp '-Dtest=BackendDemoIntegrationTest,ModuleBoundaryTest' test
```

Result: **BUILD SUCCESS, 14 tests, 0 failures/errors/skipped**, 34.014 seconds, finishing
25 October 2026 at 14:46:56 +01:00. This includes a fresh PostgreSQL bootstrap/Flyway V1–V20,
real HTTP/SMTP demo through COMPLETE, capacity reuse and ADMIN ABORT, plus 13 module-boundary tests.
The existing process-local Windows JDK socket-directory workaround was used. Hikari shut down
normally. No new business tests or source changes were needed for Git setup.

The preceding demo-readiness task's full Maven verify passed **1,354 tests** with zero
failures/errors/skipped, and its packaged-JAR smoke passed; see the
[demo report](backend-demo-readiness.md). That complete suite was **not rerun for F08**. The staged
export's 14-test result is distinct from the earlier complete-suite result, not a replacement claim.

The standard `git diff --cached --check` exits **2** for one pre-existing warning:
`docs/migration/stabilization-f04-fix.md:263: new blank line at EOF`.
The historical report is deliberately unchanged. The same check with only `blank-at-eof` disabled
passes; there are no other detected whitespace errors. This exception is recorded rather than
reported as a clean standard whitespace check.

## Publication evidence and future workflow

The initial commit message is `chore(repo): #1 establish audited initial baseline`. The final staged
tree is rescanned before committing. Publication uses a normal push to `origin/main`; the remote
commit/ref must equal the local HEAD and the worktree/index must be clean before F08 is considered
closed. The commit identifier and final publication result are recorded on Issue #1 and in the
handoff, avoiding a second self-referential audit commit.

For subsequent work, branch from the verified `main` checkpoint, review both staged filenames and
content, keep env files/output out of Git, and rerun checks appropriate to the change. No branch
protection, CI status, deployment or production readiness is implied by this initial checkpoint.
