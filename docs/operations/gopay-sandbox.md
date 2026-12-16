# GoPay v3 Sandbox gate and recovery

| Field | Value |
| --- | --- |
| type | RUNBOOK |
| status | CURRENT |
| owner | Backend/payments maintainer; authorized Sandbox operator |
| scope | Explicit isolated Sandbox E2E, callback ingress, uncertain-operation handling and rollback |
| sources | [Lifecycle](../architecture/web-payment-intent-lifecycle.md), [runner](../../ops/staging/Run-GoPaySandboxGate.ps1), [configuration](../../backend/src/main/resources/application.yaml), [verification](../STATUS.md#gopay04a) |
| checked_at | 2026-11-28 |
| checked_ref | `dev` / `922305777777205a7f04eee7b667a8019c778ad7` + WIP. [Presný V42 rozsah a identity](../STATUS.md#demo-02-prep). |
| checked_ref_demo_pay_guard_01 | `dev` / `6488d1fdd2046097b51141ec60cf0936de0d418c` + V46 working-tree changes. [Evidence](../STATUS.md#demo-pay-guard-01). |
| checked_scope | DEMO-PAY-GUARD-01 V46 durable native budget. Historical DEMO-13-I controlled native checkout a DEMO-02-PREP V42 admission/A/B/ingress regresie. CLEANUP-15 a staršie V40/V41 checkpointy zachovávajú pôvodné identity. |

## Routing decision on 2026-12-16 (#127)

Scenario A/B routing instructions and graph preparation below are historical.
The legacy runners cannot start new financial sessions. Keep recovery and ingress
shutdown available for existing journals. Use [offline CARD](../product/full-ride-integration.md#offline-ride-83a)
for synthetic verification. Live owned quotes remain blocked by #69.

## Historical CLEANUP-15 tooling checkpoint — P5 committed, providers OFF

The guarded tooling is committed in `8a6a3cd8bcb59d34c8daef37125be57b137a530a`.
Prior CLEANUP-14 checks and exact source identity are recorded in [STATUS](../STATUS.md#cleanup-15);
CLEANUP-15 only reviews documentation and source. No provider, DB, tunnel or financial operation was run.

| Class | Existing entry points and boundary |
| --- | --- |
| A — offline | `preflight.py` without `--check-db`, parser/static checks and reviewed unit-test entry points; no provider or DB access. |
| B — controlled local | Safe regression scripts use isolated temporary files, loopback/mock processes and archive fixtures. Nginx checks require a separately installed native binary; this is not a clean-source runtime dependency bundled by Git. |
| C — external/stateful | `preflight.py --check-db`, `Run-GoPaySandboxGate.ps1`, DB/tunnel/provider launchers and their `-PrepareOnly` paths require separate review/authorization; PrepareOnly is not automatically offline. |

From the repository root, existing safe checks are:

```powershell
python -B -m unittest discover -s ops/staging -p 'test_preflight*.py' -v
python -B -m unittest discover -s ops/staging -p 'test_gopay05b_closed_ingress.py' -v
# Controlled loopback: installed native nginx and its test ports must be available.
python -B -m unittest discover -s ops/staging -p 'test_gopay_scenario_a_ingress.py' -v
```

Reviewed controlled-local regressions are `Test-GoPay04CScenarioA.ps1`, `Test-GoPay05BScenarioB.ps1`,
`Test-GoPay05BDriverLocation.ps1`, `Test-GoPaySandboxTools.ps1`, `Test-GoPaySandboxGate.ps1`
and `Test-GoPaySandboxTunnel.ps1` under `ops/staging/` (invoke with `pwsh -NoProfile -NonInteractive -File`).
Their exact subsets and CLEANUP-14 counts are evidence, not permission to run operational C paths.
In particular, `Test-GoPaySandboxIngress.ps1` performs external HTTP checks and is not in this safe subset.
Windows DPAPI/ACL (`icacls`) checks, local native nginx installation and selected loopback ports are environment prerequisites.
Only the guarded test entry points are controlled-local; a similar script name does not establish safety.

The CLEANUP-15 checkout had Flyway V1–V41, including `V41__customer_ride_details.sql`.
Current DEMO-02-PREP controlled checkout adds V42 for identity recovery.
Original Sandbox A/B verification artifacts and pinned schemas below describe V40.
`Run-GoPaySandboxTunnel.ps1` consumes historical ignored JAR/verification
artifacts while its migration path uses checkout Maven resources. Before any future use, explicitly match
checkout, JAR identity, migration set and target schema; this documentation review did not execute that combination.

The financial example deliberately contains `REQUIRES_EXISTING_OWNED_QUOTE_UUID`. It must fail before HTTP
until replaced with a real authenticated owned quote. A historical UUID, a minimum-fare estimate or a placeholder
is not fresh exact-quote consent. A future A/B run needs renewed exact quote/cents, time window, identities and
explicit approval; old approvals and the expired B proposal below do not authorize another operation.

Keep GoPay provider/worker/checkout default OFF. Protect secrets through the existing private DPAPI/ACL flow;
never print credentials, hosted URLs, cookies or raw provider bodies. Review the ingress allowlist, callback route,
connector identity and secret-free logs before enabling a tunnel. Local preparation does not authorize live GoPay,
Google, FCM, production PKI, CAPTURE or release. Historical callback sender provenance stays NOT_VERIFIED.

## TXD-005/006 operator recovery

An unbound CREATE that proves NOT_SENT and ends with NOT_SENT_EXHAUSTED or PREFLIGHT_VALIDATION
closes locally as FAILED with a REJECTED intent. It clears checkout recovery and the financial
drain gate for that operation. The original operation, audit and consumed reservation are retained.

1. Through the private Spring operator connection, authenticate as ADMIN and inspect
   `GET /api/v1/admin/payments/gopay/backlog` and
   `GET /api/v1/admin/payments/gopay/intents/{intentId}`. Record the original operation UUID and its
   REVIEW reason. The intent UUID is the merchant order reference.
2. Obtain the numeric payment ID for that order from authorized merchant records or a GoPay support
   case. If the ID is unknown or multiple IDs are plausible, leave the case in REVIEW and escalate
   through the existing merchant support process. Preserve the original checkout and operation.
3. Submit `POST /api/v1/admin/payments/gopay/operations/{operationId}/review` with an
   `Idempotency-Key` (16–128 letters, digits, underscores or hyphens). The JSON fields are
   `reason` (`LOST_CREATE_RESPONSE`, `STATUS_RECOVERY_EXHAUSTED` or `PROVIDER_SUPPORT_UPDATE`),
   `evidenceReference` (an opaque case reference, 8–150 permitted characters
   `A–Z a–z 0–9 _ . / : -`) and numeric `providerPaymentId`. Use a case reference without
   customer details or provider credentials. For an already bound payment, the ID must match.
   An ID already bound to another intent in the same GoPay environment and merchant is rejected
   before scheduling STATUS. Cookie authentication requires the existing CSRF token. Spring
   applies the existing verified-bearer rule to a request authenticated with a bearer token.
4. The response provides `requestId`, `operationId`, `outcome` and optional `observationId`.
   Repeat the same request and key to read the outcome. QUEUED is HTTP 202. VERIFIED or
   UNVERIFIED is HTTP 200. A changed submission requires a new key. While another STATUS claim
   is due or in flight, the endpoint responds with a conflict. The local admission policy allows
   two new submissions per intent and twelve per ADMIN in a rolling minute. A replay uses the
   existing audit record and does not count against those limits. A known-ID callback can prompt
   one verified read per payment and PostgreSQL minute bucket through the same STATUS row.
5. Check the original operation and receipt after verification. VERIFIED means that GoPay returned
   a matching authenticated observation. A valid but pending provider state may leave REVIEW open.
   The submission cannot assert capture, void or refund or send a financial mutation. A late
   valid authorization follows the existing booking/expired-authorization rules.

Automatic STATUS stops at six claims or when the three-minute budget cannot fit another full read.
Failed or inconclusive evidence leaves outstanding exposure in REVIEW. The operational admission,
drain and activation rules below still apply. [Architecture and financial bindings](../architecture/web-payment-intent-lifecycle.md#txd-005006-durable-recovery)

<a id="demo-13-i-native-admission"></a>
## Native Sandbox admission — V46 durable financial budget

Default OFF. Only a separately approved DEC-02 run can use native admission. The database holds
the approved Sandbox GoID, account UUID cohort, immutable window and limits. Provision a row in
`taxido.sandbox_financial_budget` through the authorized database owner procedure after recording
DEC-02. Use a fresh UUID and unique approval reference. Review prior approvals and every open
merchant hold before provisioning new authority. PostgreSQL permits one unclosed budget per merchant.
A new window or cohort requires new approval and permanent closure of the previous budget.

| Budget field | Approved value or meaning |
| --- | --- |
| `id`, `approval_reference` | Immutable budget UUID and unique audit reference to the approval |
| `merchant_goid`, `accounts` | Sandbox GoID and fixed authenticated customer account UUID cohort |
| `opens_at`, `closes_at` | Inclusive opening and exclusive deadline using PostgreSQL time |
| `max_intent_cents` | Per-intent ceiling on the authoritative EUR quote |
| `max_intents_per_account` | Cumulative admitted CREATEs per account within this approval |
| `max_intents`, `max_total_cents` | Cumulative count and EUR cents across the whole cohort |
| `closed_at` | Permanent closure timestamp, set by the authorized database owner |

The approval must also name the operator and handover, the quote/consent process, separate
credentials and HTTPS return/notification routing, and the treatment of existing holds and
unknown work. Refunding, voiding, rejecting, expiring or reconciling an intent never replenishes
the cumulative budget. The reservation ledger records the full approved quote before external
CREATE. Open holds and confirmed CAPTURE, VOID and REFUND are determined from the existing provider
observations and operations. UNKNOWN and REVIEW remain unresolved exposure.

For the approved runtime only, point `TAXIDO_GOPAY_NATIVE_ADMISSION_FILE` to an absolute normalized
path ending in `native-admission.json` outside the checkout. The file contains exactly `budgetId`
(the canonical UUID) and `approvalReference` (the same approval reference as the row). The previous
file schema fails closed on V46. The file selects existing authority. Window, cohort, merchant
and limits come from the database. Missing or malformed files, mismatched rows and exhausted or
closed approvals deny new CREATE. Existing A/B journals and approved-quote mode are mutually
exclusive with the native file and continue to use their own explicitly approved identities.
The general staging preflight continues to block the native selector and financial flags.

Use an operator-owned directory and atomically publish an operator-created regular file on the
same filesystem. The runtime needs read/traversal access. Verify that it cannot replace the file
or change the budget, counters or reservation history. Verify effective target host ACLs separately.
The runtime database identity reads budget data and executes the narrow reservation function.
The function uses existing durable CREATE and payment facts, and commits in the account and quote
transaction with the intent, event, provider record and READY work.

### Close admission and drain the accepted work

1. Close new CREATE at ingress, remove the selector and set `closed_at=clock_timestamp()` for the
   approved budget with the authorized database owner. Confirm that precisely the intended row
   was closed, record the closure in the operations evidence and verify that new CARD admission
   is unavailable. The database closure serializes with in-flight reservations. Removing the file
   alone leaves a database approval that could be selected again.
2. Keep private owner/admin reads, binding, worker, status and notification routes available.
   Preserve the checkout configuration required to bind valid accepted authorizations. An already
   admitted CREATE may complete under its original consent. Use reconciliation for UNKNOWN or
   REVIEW. An uncertain CAPTURE must never receive a competing VOID or blind repeat.
3. Verify zero READY, IN_FLIGHT, UNKNOWN and REVIEW financial work, no unbound authorizations and
   no open holds before stopping the worker. Hand unresolved items over to the named operator and
   keep reconciliation available until resolved. Retain the approval, cumulative totals, reservations
   and provider evidence.

DEMO-RC-FINAL approves the internal-demo ceilings of 1,500 EUR cents per intent, 5 intents per
customer account, 10 intents total and 10,000 EUR cents cumulative across the two approved account
slots. DEC-02 still requires the actual account UUIDs, merchant, credentials, budget UUID/reference,
time window and activation authorization. DEC-08 requires individual manual quote and financial
operation approval, separate callback provenance and
authenticated S2S evidence. [Controlled verification and historical V42 evidence](../STATUS.md#demo-pay-guard-01).
[Previous DEMO-02-PREP scope](../STATUS.md#demo-02-prep).

### Isolated staging activation and quote approval (V47)

Normal staging preflight and CD remain provider-OFF. A separately approved operator uses the pure
`staging` profile, the migrated V47 database, the approved isolated Sandbox credentials and HTTPS
callbacks. Set `TAXIDO_GOPAY_STAGING_APPROVAL_REFERENCE` to the operating approval and
`TAXIDO_GOPAY_STAGING_APPROVED_GOID` to the same GoID as the Sandbox runtime. Activate transport and
worker together. Open checkout only with the root-owned, runtime-readable V46 budget selector
`native-admission.json`. Put it outside Git under a root-owned directory chain without group or
public write access. The runtime group may read the selector.
The staging runtime rejects approved-quote and A/B journal alternatives. The legacy controlled
`local/test` flows retain their existing rules. Historical live A/B and tunnel evidence describes
older pinned runtimes. The old tunnel launcher blocks new starts from a V47 checkout before it
starts a database or connector. Inspection and shutdown of historical runs remain available.

Before the operator opens staging, use the following pre-start override after host approval. It
checks the selected active budget, TLS and runtime grants. Unresolved work requires durable
quote consent and must belong to the selected Sandbox merchant.
`--allow-live-config` alone does not authorize this mode. Complete legacy obligations in their
original authorized runtime before moving a merchant here.

```ini
[Service]
ExecStartPre=
ExecStartPre=+/usr/bin/python3 -B /srv/taxido-staging/ops/preflight.py --env-file /etc/taxido-staging/backend.env --jar /srv/taxido-staging/backend.jar --allow-staging-sandbox --check-db
```

1. Keep the separate V46 merchant/cohort/count/cents budget and its existing close procedure.
2. For each fresh EUR quote, the authorized migration-owner operator records one row in
   `taxido.sandbox_quote_approval`. Verify `quote_id`, `budget_id`, `owner_account_id`, exact
   `amount_cents`, independent `approval_reference` and a deadline no later than the quote and
   budget deadlines. The runtime role has no direct approval writes. The row is immutable.
3. Record `allow_capture=true` only with explicit approval for this fare to be captured after
   COMPLETED. Every admission includes permission to VOID an outstanding authorization for the
   same amount when the lifecycle requires it. `allow_capture=false` permits a void-only run.
   Verified authorization then goes to expiry and VOID without creating a booking. Staging REFUND
   is disabled. A future staging refund requires a separate approved contract.
4. The V47 function consumes the exact approval and reserves V46 totals in the durable CREATE
   transaction. The V52 candidate takes the approval table write lock before the approval row and
   budget row. After writing consumption, it uses database wall time to check the quote, approval
   and budget deadlines. If any expired while waiting, the transaction rolls back the new
   reservation, approval consumption and CREATE together. An identical replay returns the original
   intent. The worker checks the persisted consumed approval before any financial POST, including
   exact cents. STATUS and reconciliation
   remain available. The operator must verify the existing V43 activation timestamp/reference
   separately before enabling `TAXIDO_EARNINGS_SANDBOX_ENABLED`.
5. Close the budget permanently before withdrawing the selector. For a restart in drain mode,
   clear the selector and disable checkout, while keeping the stage authority, same merchant,
   provider and worker. Existing idempotent replay, verified booking binding, capture, void and
   reconciliation remain available. Retain approval evidence and keep the worker up until the
   accepted work is resolved.

## Present result — historical V40 Sandbox A closure

GOPAY-04C is closed as **AUTH_CANCEL_VOID_VERIFIED** for the owner-approved final Sandbox A.
Full E2E evidence is **PARTIAL / NOT_FULLY_VERIFIED**. The original runner returned exit 1
before two asynchronous callbacks arrived; its corrected wait has controlled regression coverage.
Independent callback sender provenance remains **NOT_VERIFIED**. Historical runtime/provider
audits and their SHA checks are in [closure STATUS](../STATUS.md#gopay04c-close).

The last live audit on 2026-11-15 verified the final payment 3311229350 and the prior payment
3311227842 as CANCELED, with no held authorization, unresolved operation, capture or refund.
The final Customer cancellation returned HTTP 200/CANCELLED and generated one durable VOID.
Both journals and the original financial history were retained. These recorded results remain
the financial evidence for closure; a later offline workstation check does not establish a new
live database/provider result.

The initial closure check on 2026-11-17 found Docker unavailable and no isolated listeners.
GOPAY-05A subsequently started Docker Desktop normally and restored only the original V40
container and existing private OSRM containers. Read-only SQL, TLS verify-full, runtime-role
checks and both journal SHA checks passed. There are still exactly two CANCELED payments,
two finished CREATE and two finished VOID, no capture/refund/pending work/open hold. This is a
fresh database audit; provider status was not fetched again. Backend/worker and public tunnel
remain OFF; DB/OSRM listen on loopback 18543/15000. See [05A](#gopay05a) for current scope.

### Callback provenance for the next approved test

Existing evidence can correlate application receipt times, the minute-bucket counts and
authenticated GoPay status observations. The Nginx log contains time, method, status, bytes and
duration; it lacks the request path, a request identifier and authenticated source identity.
The 42-line connector diagnostic log contains no per-callback delivery record or payment ID.
No provider-owned delivery record was available in the retained evidence. Correlation of timing
and status does not promote the sender verdict beyond NOT_VERIFIED.

Prepare the following logging change for a separately authorized test. This is a design proposal
and has not been enabled:

- Generate a request ID at the trusted ingress and overwrite any incoming audit-ID header before
  forwarding. Log UTC time, this ID, the fixed callback route label, method, HTTP status, elapsed
  time, byte count and a non-secret session alias. Record validated application receipt using
  the same ID and a keyed HMAC reference to environment/merchant/payment ID. Keep that key outside
  the repository. The financial database remains the owner of the raw provider identity.
- Exclude query strings, request bodies, credentials, cookies, bearer tokens, card details, hosted
  URLs and arbitrary headers. Use restricted append-only evidence storage with a short defined
  retention period and SHA manifests. An integrity hash proves preservation of a record, not who
  sent the callback.
- Accept the origin hop only through the verified connector/private ingress. Loopback remote_addr
  identifies the connector, not GoPay. Do not use User-Agent, X-Forwarded-For, CF-Ray, CF-Connecting-IP
  or the incoming audit ID as sender authentication on their own. Cloudflare documents Worker
  cases where forwarded client-IP values change. A source-IP claim needs authenticated
  edge-owned telemetry and a validated trust chain through every hop.
- If controlled ingress offers its own exportable request records, retrieve them through its
  authenticated control plane. Correlate an ingress-generated ID, time, endpoint, outcome and
  verified peer attribution against a provider-owned delivery record for the same transaction.
  Request that record from an authorized GoPay portal/support channel if available. This task
  neither accessed such a portal nor sent a support request.
- GoPay v3 documents notification IDs and Sandbox sender addresses. Revalidate that primary
  source before each test; do not freeze an address list as permanent authentication policy.
  Continue authenticated GoPay GET status verification regardless of callback provenance.
  Without trusted source telemetry or a provider delivery record, report sender NOT_VERIFIED.

[GoPay v3 notification and preauthorization contract](https://doc.gopay.com/),
[Cloudflare header trust boundaries](https://developers.cloudflare.com/fundamentals/reference/http-headers/).

<a id="gopay05b-prep"></a>
## GOPAY-05B-PREP — approval proposal and controlled readiness (2026-11-18)

**Live B BLOCKED. Safe local preparation is complete; no new live quote or financial operation.**
The tested checkout is `dev` / `c2c4ccda76cf21177135a0f0d7379deb33a449d5` plus preserved WIP,
identified by the PREP manifest — `backend/target/gopay-05b-prep-source-manifest.json` (lokálny historický dôkaz; nie je súčasťou Git checkoutu) and
results — `backend/target/gopay-05b-prep-results.json` (lokálny historický dôkaz; nie je súčasťou Git checkoutu). No commit/push/deployment/reset.

Read-only audit of the original container/volume, TLS verify-full/runtime role and Flyway
validate passed all 40 migrations. Authenticated GoPay GET status again confirmed 3311227842
and 3311229350 CANCELED, each 200 EUR cents and the original order/merchant. No financial POST;
OAuth token POST is authentication only. Existing financial rows/journals are unchanged, with
zero held/pending/review/capture/refund work. Persistent inventory: two accounts, zero Driver
roles/profiles/vehicles, nine historical quotes, two intents/payments and four notification receipts.
OAuth/merchant preflight also passed against the original Sandbox merchant. This does not prove
real capture capability or independent callback provenance, which remains NOT_VERIFIED.

### Exact pending B approval proposal

| Item | Proposed scope; not activated |
| --- | --- |
| Coverage | BRATISLAVA / Staré Mesto, municipality 528595; latitude 48.145–48.153, longitude 17.108–17.120. Same validated cells/rules as A, but A approval does not authorize B. [Draft](../../backend/config/gopay-05b-coverage.draft.json) has an explicit PENDING reference. |
| Route | Pickup 48.1486,17.1112 → dropoff 48.1465,17.1170; TAXI/ECONOMY. [Exact request](../../backend/config/gopay-05b-route.draft.json). Real private OSRM Route + Table both return 1376.2 m / 217.7 s. Google OFF. |
| Tariff | [Proposed API payload](../../backend/config/gopay-05b-tariff.draft.json): version 2026111901, checked unused on 2026-11-18; BRATISLAVA/TAXI/ECONOMY/EUR; perKmNet 1.00, outsidePerKmNet 1.00, minimumNet 2.00, vatPercent 0.00. Isolated test only, not production pricing or tax policy. |
| Proposed window | 2026-11-19T08:00:00Z–2026-11-19T10:00:00Z, i.e. 09:00–11:00 Bratislava. Replaces the unapproved 18 November proposal after interruption. A concrete proposal for owner approval, not an appointment or automatic activation. If no longer future/available, propose another interval/version and obtain a new approval. |
| Test location | Stationary 48.1486,17.1112, accuracy 10 m; separately approve test-position writes. This is a declared test signal through Driver API, not physical GPS evidence or synthetic fare routing. |

No tariff/coverage was activated. No new server quote exists. Do not populate PaymentIntent
with the minimum fare: only the later authenticated server quote determines the binding cents.

### Persistent Driver onboarding — requires explicit DB-write approval

Prepared identity is `driver05b@example.test`, vehicle registration `GOPAY05B` (subject to a fresh
uniqueness check), ECONOMY, four seats. No corresponding persistent account/profile/vehicle was
created. Existing Customer/Admin remain distinct. The complete API sequence was exercised in
fresh PostgreSQL/PostGIS controlled integration tests; test identities are not persistent B identities.

| Step / actor | Existing private API and body |
| --- | --- |
| Register Driver account | POST `/api/v1/auth/register`, email + a newly generated unique password held only in the protected B identity file. Expect 202. |
| Email verification | POST `/api/v1/auth/verify-email`, email + actual delivered six-digit code; expect 204. Use only the isolated private Mailpit inbox. No verification SQL or direct role insert. |
| Resolve identity | Native POST `/api/v1/auth/login`, then GET `/api/v1/auth/me`; verify ACTIVE/verified authentication and exact account UUID. Keep native bearer separate from Customer cookies and ADMIN session. |
| ADMIN onboarding | POST `/api/v1/admin/drivers`, `{accountId}` → 201; POST `/api/v1/admin/drivers/{driverId}/approve`, JSON `{}` → 200. |
| ADMIN vehicle | POST `/api/v1/admin/vehicles`, `{registrationNumber:GOPAY05B,brand:TAXIDO,model:Sandbox B,passengerCapacity:4,category:ECONOMY}` → 201; approve and POST `/{vehicleId}/activity` with `{active:true}`. |
| Assignment | POST `/api/v1/admin/drivers/{driverId}/vehicle-assignments`, `{vehicleId}` → 201. Verify Driver's GET `/api/v1/drivers/me/active-vehicle`. |
| DRIVER online/location | PATCH `/api/v1/drivers/me/presence`, `{online:true}`; PUT `/api/v1/drivers/me/location` with the approved coordinates, accuracy and current observedAt. |

Private Mailpit is currently OFF; the existing pinned A mailbox definition uses SMTP 127.0.0.1:11035
and inbox 127.0.0.1:18035. Prepare/reuse it only under the approved local runtime/provisioning step,
never expose it through ingress. No mail delivery was sent to a new persistent identity in PREP.
Persist returned UUIDs into the new B manifest; do not invent them. On lost onboarding response,
inspect the existing owned profile/vehicle/assignment through APIs before attempting another write.
Original A identity files/journals stay unchanged; PREP copied existing credentials only to a new
owner/SYSTEM-only B directory. New Driver credentials may be added there only after approval.

`Run-GoPay05BDriverLocation.ps1` is an explicit opt-in private helper. It authenticates the exact
manifest Driver/account/vehicle, then publishes one sample every five seconds through the same
Driver API. The backend minimum remains two seconds, freshness 30 seconds, future skew two
seconds and max accuracy 100 m. API constraints, role and ownership checks are not bypassed.
One helper owns this dedicated test Driver's location; do not run Android GPS or another writer
for that account concurrently. A private lock prevents a second helper in the same session.
Auth expiry, HTTP errors/rate limits/order conflicts stop the helper without silent re-login or
retry. Heartbeat records only actor/vehicle IDs, owned process identity, last success/expiry and
count, never credentials. B runner refuses stale/stopped/wrong heartbeat before CREATE and accept.
The helper never calls quote, intent, lifecycle or financial endpoints and never stops recovery.

### Production-class runtime and runner preparation

`Prepare-GoPay05BManifest.ps1 -PrepareOnly -BackendJar <tested JAR>` creates a new ACL-protected
B directory, disabled `backend.env.draft`, CLOSED marker and a nonlaunchable `runtime.json`.
The pointer is PREP session path — `backend/target/gopay-05b-prep-session-path.txt` (lokálny historický dôkaz; nie je súčasťou Git checkoutu).
The manifest fixes the original container/volume/baseline hash, production JAR SHA, V1–V40
inventory, private operator 127.0.0.1:8081, future B journal path, real OSRM origins, four workers,
timing policies and all unresolved approval/identity/origin fields. Proposed application flags
are a review target, not applied configuration. The actual draft has providers/checkout/dispatch
OFF, no public origin or Driver UUIDs, no financial approvals and no journal.

`preflight_gopay05b.py` validates this offline proposal and rejects changed JARs, test providers,
wrong migration inventory, Google routing, privileged/foreign/non-verify-full DB, wrong timing,
active runtime or implied financial approval. General production staging checks were not relaxed.
After approvals, materialize a separately reviewed effective configuration and record its SHA;
do not source proposed flags or the original A launcher as authorization.

The packaged production JAR was launched on a separate fresh PostGIS DB with the real GoPay
adapter **disabled**, four actual scheduled workers enabled, OSRM routing configured and no test
provider in the archive. Customer native authentication and CLOSED payment methods passed;
zero intents/operations were created. That smoke is not a running preserved-DB B session or a
real enabled-provider capture test. Current preserved-DB backend/reconciliation worker are OFF,
with no financial work requiring recovery. After the 2026-11-18 read-only recheck the three original
DB/OSRM containers were stopped again, preserving their original identities and volume.

### Executed regression scope and limitations

- Broader Maven invocation: 779 cases, 0 assertion failures, 12 harness errors, exit 1. All 12
  were in BookingReceiptIntegrityIntegrationTest because the isolated backend copy lacked
  `../docs/migration/stabilization-f02-preflight.sql`; no business defect was hidden or assertion
  changed. The corrected disposable layout reran all 53 cases of that class via Maven verify:
  53/0/0/0, exit 0. The other 726 broader cases passed, including four multi-JVM dispatch cases,
  process crash/recovery, bookings, Driver, identity/security and GoPay capture recovery.
- New explicit Windows integration gates: GoPayBReadinessIT 3/0/0/0 and packaged production
  runtime 1/0/0/0. Latest per-scope results cover 783 distinct cases. This is not a claim that
  the original 779-case Maven invocation exited successfully or that the full repository passed.
- B closed-ingress transport contracts 4/4; offline preflight tests 28/28; real native Nginx
  allowlist tests 3/3; controlled A/B runner, exact consent, GPS/heartbeat and B shutdown checks
  passed. No public TLS B preflight, physical GPS, real capture, Web or Android suite ran here.
- Tests ran on 2026-11-17; read-only preserved DB/TLS/role/OSRM checks were repeated 2026-11-18.
  Concurrent Android/Web work is retained, not attributed to this task. Production backend
  sources and selected test sources match the tested copy; unrelated changed device/web fixtures
  are individually listed in the manifest and, with client WIP, outside this verification scope.

B entry point stays `Run-GoPay05BScenarioB.ps1`. It now requires authenticated Customer reads
of `/payments/methods`, exact Driver/vehicle IDs, the live helper heartbeat and B-specific public
evidence. The exact APPROVE/300-second quote TTL/≥120-second reserve and flushed durable journal
remain. It verifies an actual automatic offer for the approved vehicle with time left, then uses
authenticated JSON accept/arrive/start/complete. It never retries lost COMPLETE or provider POST.
Single-B approval, conditional pre-capture VOID cleanup and retaining PAID without auto-refund
are separate explicit manifest gates. No such approval has been granted in PREP.

### B-specific closed ingress, independent of historical A checker

`Test-GoPay05BClosedIngress.ps1` calls `gopay05b_closed_ingress.py`, locks the B session and checks
unchanged nonempty historical financial state before/after. It never assumes zero payments.
The Python transport has an authentication-POST-only allowlist: it cannot POST quotes, intents,
Driver transitions, captures or refunds, even to test rejection. Ownership uses a read of an
existing historical quote and a different authenticated Customer/Driver account. Login/logout
exercise CSRF, secure cookies and Origin; read-only checks cover return query stripping, callback
validation and denial of ADMIN/Driver/provisioning/OSRM Table/Route/DB/mail/actuator/debug.
Checkout closure is checked via authenticated capabilities plus the reviewed CLOSED ingress
configuration; it is not probed with a live intent POST. Unknown callback ID is not either A payment
and is not provider delivery evidence. Failure invalidates prior usable evidence while retaining it.

The report is `PASS_B_CLOSED_INGRESS` only after execution against a separately approved new
origin, is bound to time/origin/SHA, records no quote/intent/financial POST and keeps provenance
NOT_VERIFIED. Only controlled transport/native Nginx tests ran in PREP; no public origin or tunnel.
Use the existing sealed-503 → verify assigned HTTPS origin → exact Customer/callback allowlist
sequence after separate tunnel approval. Driver/Admin/provisioning stay private throughout.

Minimal future callback audit remains the design above: server-generated request ID overwritten
at the trusted ingress, UTC, fixed callback label, method/status/elapsed/bytes/session alias;
validated application receipt correlated without raw query/body/card/token/IP logs. Client headers,
loopback peer, CF-Ray or forwarded IPs do not authenticate GoPay. Only independently obtained
trusted ingress/provider-owned delivery evidence can change sender provenance. No such evidence
was produced and no fake callback was sent to either existing payment.

### Recovery and one-live-B plan

| Observed state | Safe action after the separately approved live start |
| --- | --- |
| AUTHORIZED, no usable Driver / unfinished Booking | No capture or replacement intent. Preserve backend, worker and journal; inspect owned Booking and actual automatic offers/GPS. Customer cancellation or existing search expiry queues VOID only within the explicit conditional cleanup approval. Verify provider CANCELED and local VOIDED/unresolved=0. This is failed B with resolved hold, not a captured B PASS. |
| COMPLETE response lost | Read the original owned Booking and payment. COMPLETED may already have queued capture. No automatic COMPLETE retry, new intent or direct CAPTURE. Controlled duplicate COMPLETE separately proves idempotency. |
| CAPTURE UNKNOWN / accepted but not PAID | Keep reconciliation alive; authenticated provider GET and durable operations decide. AUTHORIZED is not permission to resend capture. No cancel/void/refund while capture outcome is uncertain; operator incident if it remains ambiguous. |
| PAID / CAPTURED | Verify exact amount/order/merchant, one completed Booking/automatic acceptance/receipt/CAPTURE, capacity released and zero unresolved work; retain this Sandbox payment. No automatic refund. Refund is a new separate financial authorization. |
| Proven cancelled/expired Booking, CANCELED / VOIDED | Conditional-cleanup terminal audit permits ingress shutdown only with one CREATE, one VOID, no capture/refund and unchanged A history. No-Booking/rejected/other unexpected terminal cases remain manual incident review; never manufacture a Booking to satisfy a guard. |

Next approvals are the B cell/route and exact tariff interval, persistent account/vehicle/API
onboarding and the declared stationary GPS owner, then local B runtime/private mailbox and new
nonfinancial tunnel/preflight. All of these are reviewable now; none is implied by PREP.
Only after those gates pass: operator/GPS helper ready → READY → one fresh server quote → display
UUID/actual cents/expiry → exact APPROVE with ≥120 seconds → one CREATE → manual hosted
authorization → verified AUTHORIZED/one Booking → automatic 15-second offer/Driver accept →
ARRIVED → IN_PROGRESS → COMPLETED → worker capture → verified PAID/CAPTURED → independent
GoPay/PostgreSQL and original-history audit → B shutdown guard. No B–E batch runner or refund.

<a id="gopay05a"></a>
## GOPAY-05A — verified local dispatch/capture preparation

**PARTIAL / controlled Driver dispatch READY; live B NOT_RUN / BLOCKED_BEFORE_LIVE_CAPTURE.**
Verification is tied to `dev` / `c2c4ccda76cf21177135a0f0d7379deb33a449d5` plus the dirty
source manifest — `backend/target/gopay-05a-source-manifest.json` (lokálny historický dôkaz; nie je súčasťou Git checkoutu), not HEAD alone.
Results and log hashes — `backend/target/gopay-05a-results.json` (lokálny historický dôkaz; nie je súčasťou Git checkoutu) distinguish the 152-test
scoped Maven verify, final 44-test verify after NoTable/partial-null handling, ops tests and live
read-only OSRM/DB checks. No new real quote/intent, GoPay financial operation or public tunnel.

### Architecture audit and changes

| Existing owner | Finding / GOPAY-05A change |
| --- | --- |
| AutomaticDispatchWorker/Settings | Existing scheduler, bounded search, offer expiration, location freshness and lease guards retained. OSRM is accepted alongside GOOGLE/DISABLED; no parallel dispatcher. Defaults remain OFF. |
| DispatchCandidateReadRepository / DispatchDiscoveryRepository | Existing PostGIS/GiST selection requires active verified DRIVER, approved online profile, approved active matching-category vehicle/current assignment, compatible active fleet where used, fresh accurate GPS, no capacity/conflicting offer and configured zones. No candidate SQL changed. |
| DriverPickupEtaProvider / EtaProviderGuard | New OsrmTableEtaProvider uses N Driver origins and one trusted pickup destination. Existing candidate/round/element/call/concurrency/timeout/retry/breaker limits and persistent attempt reservations remain; OSRM does not acquire Google budget. Google adapter unchanged. |
| Driver offers and ride commands | Existing automatic SYSTEM offer, 15-second deadline, ownership and atomic capacity reservation on accept; arrive/start/complete use the same owned Booking. No new assignment API or forced transition. |
| PaymentService.lifecycle / GoPayLifecycle / GoPayWorker | COMPLETED queues one durable CAPTURE. Existing status-before-mutation, full amount, completed-bound Booking, authorization and four-day guard remain. PAID is required before CAPTURED. Lost capture is reconciled with status, never blind mutation retry. No payment lifecycle code changed. |
| Single-intent admission | Existing closed admission accepts either an exclusive scenario-a journal or the new scenario-b journal. Both configured at once fail startup; B has its own filename and directory. Quote/idempotency constraints unchanged. No migration added or rewritten. |
| Runner and shutdown | New B entry point delegates to the existing runner's B-only branch. Timed exact APPROVE parser is shared with A without importing A's runtime parameters. Separate B audit permits terminal PAID/CAPTURED; A guard unchanged. |

The private OSRM Nginx bridge now admits GET `/route/v1/driving/` and `/table/v1/driving/` on
127.0.0.1:15000 only. The router still has no host port. Public application ingress did not expand.
The adapter rejects bad coordinates, stale snapshots, wrong dimensions/waypoints, invalid metrics,
asymmetric nulls, excessive snap, fallback cells, duplicate keys, trailing JSON, oversized bodies,
redirects, timeouts and unavailable transport. Paired null cells and NoTable never become zero
routes. No fallback_speed or synthetic traffic. [OSRM Table contract](https://project-osrm.org/docs/v5.24.0/api/#table-service).

`taxido.dispatch.automatic.osrm` owns its base-url, allowed-addresses, loopback opt-in and snap
limit. Fare remains `taxido.pricing.osrm`. The closed
[B env example](../../ops/staging/gopay-scenario-b.env.example) enables nothing. Google remains
a separate option. The general production staging policy was not relaxed.

### Isolated integration evidence

`OsrmDispatchCaptureIntegrationTest` creates a fresh PostgreSQL 17/PostGIS database and runs
Flyway V1–V40, real Spring HTTP Customer/Driver/Admin flows, approved Driver + vehicle and fresh
GPS. The scheduled existing automatic worker creates the offer; cross-owner acceptance is
rejected, the actual offered Driver accepts, arrives, starts and completes. Before COMPLETED
there is no capture request; repeated completion and lifecycle batches produce one CAPTURE
request, one captured receipt and no void/refund. Capacity is released. Fare and Table used
the existing real local OSRM in the executed opt-in run. Payments are a controlled test provider
and payment lifecycle batches are invoked by the test. This is **not real GoPay capture evidence**.
Without `-Dtaxido.test.osrm.origin=http://127.0.0.1:15000`, routing transports are explicitly
controlled fixtures; that run cannot count as real OSRM evidence.

GoPay regressions cover lost CREATE/capture responses, restart, accepted capture waiting for PAID,
void, immutable bindings, duplicate callbacks, ownership/CSRF and runtime DB permissions. The
final narrow verify rechecks the changed adapter and real OSRM flow. No full repo/web/device PASS.

### B-only runner contract (implemented, not activated)

Entry point: `ops/staging/Run-GoPay05BScenarioB.ps1`. New protected directory:
`C:/Temp/taxido-gopay05b-<32 lowercase hex>`. The
[session example](../../ops/staging/gopay-scenario-b.session.example.json) is deliberately invalid
until a separately approved B runtime is prepared. Never point it at an A run.
Keep `checkout.closed` = CLOSED. Matching effective backend env SHA/process identities, original
container/volume, original financial SHA, both A journal hashes, fresh full public HTTPS/CSRF/
ownership evidence, Sandbox OAuth/merchant, eligible Driver + GPS, exact approved tariff/interval
and TLS verify-full are prerequisites. A-only coverage approval is insufficient.

Prepare-only creates no quote. Interactive preflight runs first, then READY, then exactly one
fresh authenticated server quote. READY after 60 seconds of stale preparation stops before quoting.
The runner prints UUID, actual server cents/EUR and expiry, requires exact
`APPROVE <UUID> <cents> EUR`, and rechecks at least 120 seconds before journal admission/CREATE.
TTL stays five minutes. It never substitutes a fixed 2.00 EUR amount.

One journal-bound intent enters through the private operator path; public checkout stays closed.
The core opens only the Sandbox hosted URL, waits for verified authorization and one Booking,
reads the Driver's actual automatic offer, then JSON accept → arrive → start → complete. The
worker owns capture. The runner waits for PAID/CAPTURED and callback receipt; read-only SQL then
verifies one durable capture and unchanged A baseline. Callback provenance remains NOT_VERIFIED.

Failure retains the journal/result and closes intake. Never rerun after journal creation. Lost
completion may already have queued capture: inspect that intent, authenticated provider status
and durable operations first. UNKNOWN capture uses existing status reconciliation. AUTHORIZED
after uncertain capture does not permit another CAPTURE. UNKNOWN CREATE without ID follows the
merchant/order incident procedure. No replacement intent, SQL financial mutation or automatic
refund. A stuck pre-completion hold needs a supported cancellation/void cleanup decision;
a refund needs separate authorization.

`-StopIngress` applies the B read-only terminal guard, or unchanged two-payment pre-CREATE
baseline, before stopping owned connector/Nginx processes. It keeps backend, worker and DB.
Pending/review/held/inconsistent work refuses shutdown. No timer stops recovery infrastructure.
Do not use A's guard for captured B. Controlled runner tests cover B only, exact consent, private
Driver JSON, no refund/void, lost completion and rerun refusal; guard tests reject open holds,
UNKNOWN/pending work, duplicates and inconsistent receipts. Full B launch/public preflight NOT_RUN.

### Required next-phase approvals and blockers

1. Reapprove the Staré Mesto cell and exact pickup/dropoff for **B**; previous approval was A-only.
   Keep real OSRM Route/Table and Google OFF.
2. Approve exact test-only tariff values and a future UTC interval before ADMIN activation.
   Existing 2026111501 ended `2026-11-16T00:00:00Z`. Proposal, **not activated/approved**:
   2026111801 if free, BRATISLAVA/TAXI/ECONOMY/EUR, perKmNet 1.00, outsidePerKmNet 1.00,
   minimumNet 2.00, vatPercent 0.00; `2026-11-18T08:00:00Z` to `2026-11-18T10:00:00Z`.
   Reapprove if no longer usable. This is not a production price or tax policy.
3. Provision/verify persistent isolated Driver via existing authorized APIs, separate from Customer/
   Admin. Maintain current GPS throughout hosted authorization and the 15-second offer window.
   Integration-test identities were isolated and are not persistent B identities.
4. Prepare tested B JAR/config/runtime manifest/private operator and reconciliation worker.
   A journals and histories remain untouched. This task did not deploy the new application build.
5. Separately authorize a new Quick Tunnel and complete TLS, login, secure cookies, CSRF,
   ownership, callback/return and private-path checks before quote creation. Produce fresh
   `PASS_PUBLIC_CLOSED_INGRESS`, no `quote`, bound origin/time/hash, age ≤300 seconds. The old
   ad-hoc 04B checker assumes zero payments and may create a quote; do not run it unchanged.
   The B wrapper refuses stale/quote-producing evidence. Full live B preflight remains a gate.
6. Separate financial consent for one B, then exact quote approval in the interactive console.
   GOPAY-05A authorizes no live B financial operation. Agree capture-uncertainty recovery,
   pre-capture hold cleanup and post-capture no-auto-refund handover before starting.

<a id="gopay05-scenario-b-assessment"></a>
## GOPAY-05 Scenario B technical assessment

**NOT_RUN / BLOCKED_BEFORE_LIVE_CAPTURE.** Scope would be one new quote and intent, hosted
authorization, genuine automatic assignment and authenticated Driver ride transitions, followed
by one full capture. The two canceled A payments are historical evidence and cannot fund B.

| Prerequisite | Current finding and required preparation |
| --- | --- |
| Restored isolated runtime | GOPAY-05A restored the original PostgreSQL 17/PostGIS V40 container/volume and private OSRM. TLS verify-full, runtime role, version and unchanged terminal A histories passed. New B backend/worker/operator session remains unstarted. Never reuse A journals. |
| Fresh tariff and quote | Tariff 2026111501 expired at 2026-11-16T00:00:00Z. Obtain approval for a new exact test interval before activation through the supported ADMIN mechanism. Retain the real OSRM pricing route and original quote TTL; require approval of the actual new quote and cents. |
| Automatic dispatch and Matrix | GOPAY-05A adds OSRM Table alongside GOOGLE/DISABLED through the existing ETA abstraction and worker. Real local OSRM fare/Table, automatic offers and Driver lifecycle passed with a controlled payment provider. Fare and dispatch origins are independent; all workers/timing guards remain prerequisites. |
| Paid-provider approval | A restricted Matrix server key, billing/project readiness and an explicit approved call/element budget are absent from this task's authorization. Existing application limits include at most 20 candidates, 3 rounds and 60 elements per Booking; these limits do not authorize spend. Review retries, shared GoogleCallBudget, persistent reservation, breaker and Google project quotas before activation. |
| Driver and vehicle | There is no evidence establishing a B-ready Driver session. Provision through existing APIs and verify active/email-verified DRIVER role, approved profile, online presence, approved active ECONOMY vehicle and current assignment. If a fleet is used, Driver/vehicle membership must agree and the fleet must be active. No active capacity reservation or conflicting offer may exist. |
| Geography, position and offer | Require PostGIS/GiST discovery and fresh valid Driver location. Current policy defaults are 30-second freshness, 100 m maximum accuracy, 2-second future skew and 2-second minimum update interval. Revalidate enabled operating-zone policy. Driver must accept the automatically issued offer within its 15-second window. No manual SQL offer or test fixture may substitute for assignment. |
| Private Driver lifecycle | Keep Driver/ADMIN endpoints private. Existing Driver APIs accept its offer and progress arrive → start → complete for the same owned Booking/reservation. Use JSON bodies where required and preserve separate Customer/Driver sessions. A public Driver ingress is not part of the A allowlist. |
| Capture trigger and proof | COMPLETED enqueues CAPTURE through PaymentService.lifecycle. The worker requires a bound COMPLETED Booking, authorization, no prior void/capture and its four-day local guard. It reads status before the capture POST and recognizes capture only after verified PAID, then records CAPTURED. Merchant capture support was owner-confirmed, but a real Sandbox capture has not been observed. |
| B-only orchestration and shutdown | Use Run-GoPay05BScenarioB.ps1 and its new B directory/journal. A-E is forbidden for one B. A guard unchanged; B guard recognizes PAID/CAPTURED and requires one capture/receipt/completed Booking/automatic acceptance, unchanged A history and zero pending/review/refund/held work. Full live B ingress/preflight NOT_RUN. |
| Recovery | Retain worker, outbox, journal and private diagnostics beyond intake cutoff. UNKNOWN CREATE without ID requires the original-order incident procedure. A lost capture response uses authenticated status reconciliation and must not repeat capture. Verify the restart/lost-response path in controlled tests. A pre-capture hold cleanup needs an approved cancel/void path; post-capture refund is a separate authorization. |
| Ingress and provenance | A new approved HTTPS origin is required because the old Quick Tunnel is retired. It must survive authorization, ride completion and reconciliation. Implement the scoped logging proposal before the next test if provenance is to be evidenced, and keep missing independent delivery proof visible. |

The normal Driver endpoints are POST /api/v1/drivers/me/offers/{id}/accept, then POST
/api/v1/drivers/me/bookings/{id}/arrive, /start and /complete. Successful authenticated
COMPLETED is the financial trigger. Driver readiness and recovery must therefore be established
before opening the one-intent window.

A proposed execution gate is one authenticated new quote/intent → AUTHORIZED → exactly one
Booking → automatic offer/acceptance → ARRIVED → IN_PROGRESS → COMPLETED → one CAPTURE →
authenticated provider PAID and owned CAPTURED receipt → independent database/recovery audit.
Check no duplicate capture, equal quote/intent/provider cents, released Driver capacity and
unchanged A histories. Preserve callback receipt and sender-provenance verdicts separately.
Controlled lifecycle tests cover capture/restart behavior; they do not establish a real Driver,
Matrix service or captured Sandbox payment.

GoPay documents a four-day capture window for preauthorizations and full capture using its
original amount. Google bills Compute Route Matrix per element. Both facts need to be included
in the B approval and run plan. [GoPay v3](https://doc.gopay.com/),
[Routes usage and billing](https://developers.google.com/maps/documentation/routes/usage-and-billing).

The implementation assessment uses the current dirty checkout of the
[dispatch settings](../../backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchSettings.java),
[automatic worker](../../backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/AutomaticDispatchWorker.java),
[Driver eligibility](../../backend/src/main/java/eu/taxido/backend/drivers/repository/DispatchCandidateReadRepository.java),
[Driver lifecycle API](../../backend/src/main/java/eu/taxido/backend/dispatch/api/DriverBookingController.java),
[payment lifecycle](../../backend/src/main/java/eu/taxido/backend/payments/application/GoPayLifecycle.java),
[runner](../../ops/staging/Run-GoPaySandboxGate.ps1) and
[A shutdown guard](../../ops/staging/Run-GoPaySandboxTunnel.ps1).

## Historical planning baseline for the first Sandbox payment and scenarios A–E


At its last live SQL inspection on 2026-11-14, the retained V40 database had no accounts, tariff,
Booking or financial operation; those row counts were not re-queried after shutdown.
Preserve it; do not reset it or substitute persistent demo/customer data. Its earlier zero-row
SQL snapshot is historical evidence. VERIFY-FINAL inspects its stopped volume read-only; it does
not restart it merely to repeat row counts. All test accounts below are future isolated identities
created through supported APIs, not existing credentials copied from another environment.

### Required owner decisions before activation

| Decision | Concrete scope to approve; current state |
| --- | --- |
| Public test window | Approve a new dedicated HTTPS origin and duration, public customer allowlist + exact callback/return, private ADMIN/Driver access, and an operator available until all possible holds are reconciled. The expired callback-only approval does not authorize a new tunnel. |
| Provider and merchant | Fixed GoPay SANDBOX, v3 preauthorization/capture/void; owner confirmation recorded, real capability still NOT_VERIFIED. Explicitly approve test CREATE/authorization/capture/void and a separate full-refund scenario with an approval reference. No production credentials/endpoints. |
| Test tariff | Supply/approve the exact Draft fields below and activation period. No rates or VAT are inferred from old test fixtures or historical demo policies. |
| Routing and cost | Approve an actual provider/coverage and protected credential location. Google Routes + Route Matrix are NOT_APPROVED. Earlier proposed totals of 20 route calculations/100 matrix elements are NOT an enforced lifetime limit in current code; existing limits are per-minute/per-booking. Before approving that total budget, provision verified provider-side project quotas or implement/test a durable total budget. |
| Customer/Driver/operator identities | Approve isolated test identities, locations, vehicles and operator access. Verify email via the approved isolated delivery channel; use separate live CUSTOMER, DRIVER and ADMIN sessions. No passwords/tokens in chat, CLI arguments or evidence. |
| Hosted interaction and cleanup | An operator accepts each actual server quote, uses GoPay-approved Sandbox payment methods and completes authentication manually. Approve cleanup of A's hold and the disposition of B's separate captured TEST payment. No real personal card is required. |

The current callback-only launcher deliberately denies all customer/Driver/admin APIs and stops
its workers/database at expiry. It **must not** be reused for financial E2E unchanged. Before
activation, prepare and verify the customer-only ingress and a lifecycle that disables new
checkout first, retains the private operator path and keeps reconciliation available until holds
and uncertain operations are resolved. A timer must not abandon a possible hold. This operational
preparation remains an activation blocker; it is not evidence that the backend payment gate failed.

### Supported preparation and authentication flow

1. After approval, restore service access to the preserved isolated V40 DB with its original
   separate migration/runtime credentials and TLS verification. Validate Flyway/checksums; do not
   migrate as the runtime role. Start only the verified production JAR, without test profiles,
   test provider classes or direct business SQL fixtures. Keep checkout OFF during preparation.
2. Register/verify the first operator account through `/api/v1/auth/register` and
   `/api/v1/auth/verify-email`. Use the documented offline
   [first-local-ADMIN bootstrap](../../backend/README.md) with the temporary dedicated provisioner
   role, then disable that provisioner. Do not insert accounts, sessions or grants directly as a
   substitute for that flow. CUSTOMER/DRIVER bearer sessions use `/api/v1/auth/login`; browser
   customers retain `/api/v1/web/auth/csrf` + `/api/v1/web/auth/login`, secure cookies and CSRF.
3. Create the customer profile via `/api/v1/customers/me`. ADMIN onboards/approves a separate
   driver with `/api/v1/admin/drivers`, approves an isolated vehicle via the existing vehicle API,
   and assigns it via `/api/v1/admin/drivers/{id}/vehicle-assignments`. DRIVER authenticates as
   itself, sets `/api/v1/drivers/me/presence` and sends fresh approved test positions through
   `PUT /api/v1/drivers/me/location`. These are synthetic test identities/positions, not a claim
   of physical-device GPS verification.
4. ADMIN creates and activates the approved tariff through
   `POST /api/v1/admin/pricing/tariffs` then `POST /api/v1/admin/pricing/tariffs/{id}/activate`.
   The actual request contract is:

   | Field | Required owner input or fixed contract |
   | --- | --- |
   | `versionNumber` | Unused positive version, explicitly selected for this test |
   | `regionCode` | Optional approved code consistent with actual routing coverage |
   | `serviceType`, `vehicleCategory`, `currency` | `TAXI`, approved category such as `ECONOMY`, `EUR` |
   | `perKmNet`, `outsidePerKmNet`, `minimumNet`, `vatPercent` | Explicit approved numeric values; no assumed defaults |
   | `validFrom`, `validUntil` | Explicit UTC interval covering the test window |

   Entry/fixed/per-minute fees are fixed to zero by the current administration API; this plan does
   not invent controls for them. Review and record the resulting server tariff ID/version.
5. Enable only approved real routing/coverage and its verified quotas. GOOGLE remains supported
   for Routes and Matrix. GOPAY-05A also supports separate private OSRM Route for quotes and
   Table for dispatch, without Google calls. Preserve limits and review its static, traffic-unaware
   ETA before any wider pilot. No synthetic
   routing response, fake price or forced offer may be used with the real GoPay financial test.
6. Re-run non-financial merchant preflight and public HTTPS/CSRF/private-path checks with the
   final origin. Configure query-free return/notification URLs before CREATE and retain that
   origin for the entire unresolved lifecycle. Enable transport/worker/checkout only for this
   isolated Sandbox after explicit approval, referencing this local checkpoint without labeling
   it a real Sandbox PASS. Production approval remains false.

### First payment and independent scenarios

For each row, Customer submits only the actual route to `POST /api/v1/quotes`, reviews the
returned amount/expiry, explicitly accepts it, then posts `{intentId, quoteId}` with its stable
idempotency key to `/api/v1/payment-intents`. The backend derives the amount/EUR cents exclusively
from the persisted quote and calls the real adapter. Never send a synthetic nominal amount or
extend quote TTL for hosted checkout. Browser returns trigger owned status reads; query parameters
never establish payment success. Only a verified AUTHORIZED observation may bind one Booking.

| Scenario | Supported actions and required server/provider proof |
| --- | --- |
| A — first payment | Open the validated Sandbox `gwUrl`, manually authorize, record genuine received notification and authenticated GoPay status AUTHORIZED. Assert exactly one Booking and no dispatch before authorization. Cancel the eligible Booking through its owner API and verify cleanup as CANCELED/VOIDED. |
| B — separate capture | A new quote/intent/payment. After authorization, real automatic dispatch creates the offer. DRIVER reads `/drivers/me/offers`, accepts its offer via `/drivers/me/offers/{id}/accept`, then calls its Booking `arrive`, `start`, `complete` routes. Worker capture must resolve to provider PAID and one owned CAPTURED receipt; no earnings/payout is inferred. |
| C — separate void | A new authorization, then customer `POST /bookings/{id}/cancel` before capture. Require provider CANCELED and owned VOIDED, zero capture and no confirmed earning. |
| D — canceled/rejected checkout | A separate hosted payment canceled/rejected through approved GoPay test mechanisms. Require authoritative CANCELED/TIMEOUTED, rejected intent, no Booking/dispatch/payment success and safe owned recovery. |
| E — separate refund | A separate new authorization + supported Driver completion + verified PAID. ADMIN posts the explicit approval reference and stable key to `/admin/bookings/{id}/refund`; require REFUNDED/full cents and immutable receipt, same-key replay identity and rejection of another full refund. |

Driver/admin paths stay private. No public administrative rewrite, `AutomaticOfferFixture`,
retired demo settlement endpoint, session impersonation or SQL state transition is part of this
real-provider plan. The existing interactive `Run-GoPaySandboxGate.ps1` drives customer/admin
requests, quote acceptance and hosted opening; supported Driver actions remain operator steps.
It does not provision accounts/tariffs, enforce a total Google budget or turn callback-only
ingress into financial ingress. Those prerequisites cannot be silently claimed PASS.

Record distinct intent/order/operation identities, expected quote cents/currency, verified final
states/timestamps and actual delivered notification counts in sanitized evidence. Do not export
hosted tokens, raw responses, Authorization headers or contact data. If CREATE is ambiguous with
no provider ID, freeze that order for reconciliation. Never repeat a financial POST to force PASS.
Run only A first; inspect and close its hold before authorizing continuation to B–E. A partial
result remains partial if any required operation/delivery is unsupported or unresolved.

<a id="gopay04b-quick-alternative"></a>
## GOPAY-04B temporary public ingress option

The named origin is blocked by the DNS gate. The three authoritative Websupport servers
return A `37.9.175.197` and AAAA `2a00:4b40:aaaa:2009::6` for `sandbox.taxido.eu`.
A random-label probe returned the same addresses, consistent with wildcard handling.
Cloudflare control and a compatible setup could not be verified. Any future named mapping
must be limited to `sandbox.taxido.eu` and reviewed against the actual records in the
authoritative DNS control panel. The DNS snapshot — `backend/target/gopay-04b-dns-audit.json` (lokálny historický dôkaz; nie je súčasťou Git checkoutu)
records the pre-change state. DNS change count is zero.

The [Cloudflare Quick Tunnel](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/)
option uses a temporary `*.trycloudflare.com` origin and the prepared isolated database.
Request approval for the closed public rehearsal on that origin. DNS writes are unnecessary.

1. Apply the prepared loopback TLS config that returns 503 on every path before starting the
   connector. Keep the existing `checkout.closed` marker and the provider transport OFF.
   Start the connector with the pinned loopback origin and CA, internal Host header and
   loopback-only metrics. Keep origin TLS verification enabled.
2. After the connector assigns a hostname, verify its exact format, wait for public DNS,
   and verify HTTPS trust and public 503 responses. Then regenerate the reviewed Scenario A
   Nginx allowlist with that hostname and syntax-check before reload. Keep checkout
   hard-closed. Registration, ADMIN, Driver, diagnostics, DB, OSRM and the mailbox
   remain private. The unauthenticated callback exposes only its GET route.
3. Verify login, CSRF, ownership, denied paths, callback shape and return handling.
   Use an unknown-payment callback only for routing evidence.
   Preserve the backend and recovery on expiry. Stop only the connector owned by this
   rehearsal after checking the financial audit and confirming the absence of unresolved work.
4. Keep genuine provider delivery and financial Scenario A as separate gates. A Quick Tunnel
   hostname changes on restart and Cloudflare provides no uptime guarantee. Its use for
   a financial attempt would require separate approval, an origin that stays fixed through
   settlement, and a plan to continue reconciliation if the connector is interrupted.

The 2026-11-15 approved rehearsal loaded the sealed configuration, verified the assigned
public origin, then loaded the closed allowlist. The [status and sanitized evidence](../STATUS.md#gopay04b-quick)
record the temporary origin, the verified Customer flow and shutdown after zero unresolved operations.
The tested hostname was retired. Confirm the next approved origin stays reachable through reconciliation
and request a fresh server quote before any separate Scenario A financial authorization.

<a id="gopay04c-quick-scenario-a"></a>
## GOPAY-04C Scenario A on a Quick Tunnel

The Quick Tunnel starts with 503 on every route. After public DNS, hostname, TLS trust and
503 pass, load the closed Customer allowlist. Bind the backend's GoPay return and notification
URLs to this exact origin before any financial attempt. The GET callback and return page remain
available with new checkout closed. Private Customer bearer and ADMIN operations use loopback.

Keep the public intent collection closed throughout the attempt. Complete the isolated backend
startup before issuing the quote. Configure TAXIDO_GOPAY_SCENARIO_A_JOURNAL to point to the
protected scenario-a-intent.json for this session and keep the file absent before approval.
Spring rejects new intents until that file exists and then accepts only its exact intent UUID,
quote UUID and idempotency key. The database's unique quote constraint and existing idempotency
binding prevent a second intent. Public payment methods remain closed and the worker can bind
the accepted intent while public checkout remains closed.

Use Run-GoPay04CScenarioA.ps1 with -PrepareOnly to check readiness without issuing a quote.
For the owner-attended attempt, open one visible local PowerShell console and run the same
script with -Interactive. The owner types READY once they can complete the hosted test.
The script verifies the isolated runtime, OSRM route, tariff, authentication, public HTTPS,
Sandbox merchant and browser before it issues one authenticated server quote.

The console displays the UUID, EUR amount, cents and expiry. The owner must enter the exact
APPROVE <UUID> <cents> EUR line shown in that console. Empty lines keep the prompt open.
An incorrect line is rejected and can be re-entered before the deadline. Esc cancels the
attempt and Ctrl+C clears the current line. The deadline leaves at least 120 seconds of
the quote's original five-minute TTL for manual hosted authorization and booking.
The protected consent record distinguishes approval, timeout, cancellation and input
errors without storing what the owner typed. The runner rechecks the owned quote and reserve
before the only private submission and opens the hosted Sandbox checkout for the owner.
It retains the durable journal on any ambiguous submission and keeps the public checkout
marker closed.

The quote uses the normal five-minute TTL. If it expires, obtain a fresh OSRM quote and explicit
approval for its UUID, cents, currency and expiry before submitting. An existing journal or
unresolved intent blocks a replacement attempt. Keep the original backend worker, callback
and private operator access running after the intake deadline while money or provider state
is unresolved. Do not use a process shutdown timer for the financial window.

For a connector interruption, freeze intake, retain the journal and recover from the persisted
intent. With a known provider ID, use status reconciliation through the server and audit the
binding and hold. For an ambiguous CREATE without a provider ID, use the private operator
incident procedure and GoPay evidence to resolve or hand off the original order. Do not replay
the provider POST. A new Quick Tunnel gets a different hostname and cannot replace the existing
payment's callback URL. Report genuine notification delivery separately from successful status
polling. After verified void, drain requests, verify no pending, held or review state and stop
the owned connector and proxy, then confirm external unavailability. Preserve the original V40
database and local operations.

<a id="gopay04c-final"></a>
## GOPAY-04C-FINAL customer cancellation and final Sandbox A plan

The original intent d95738e7-6613-45d8-b0a0-f5ad63b8852c and Sandbox payment 3311227842
are terminal. Authenticated provider GET and the database agree on CANCELED with one completed
VOID, zero capture/refund and no unresolved operation. Keep the original journal and financial
history. Its Booking expired after the cancellation request failed with HTTP 415.

The Customer cancellation contract is POST /api/v1/bookings/{bookingId}/cancel. The repaired
runner sends Content-Type application/json and body {}. The DTO is empty and optional.
A verified Customer bearer authorizes the private runner request without a CSRF token.
Cookie transport requires its CSRF token. Ownership failures return 404. A successful response
is HTTP 200 with the same bookingId and status CANCELLED. Repeated cancellation of that
Booking is state-idempotent and produces one CANCEL transition and one VOID. The runner also
checks the returned identity and state before waiting for CANCELED and the owned VOIDED receipt.
It propagates HTTP or invalid-response failures and retains recovery and the submission journal.

The two stored notifications prove application receipt for the original provider ID. The
authenticated status observations independently prove provider state. Existing edge access
records store timestamp, method, status, bytes and duration and lack source identity and path.
They cannot establish GoPay as sender. Independent delivery provenance remains NOT_VERIFIED
until a provider-side delivery record can be correlated. Do not replay test callbacks against
the old payment to fill this evidence gap.

For one separately approved final Scenario A:

1. Recheck the terminal original payment and preserve its fingerprints, journal and evidence.
   Prepare a distinct protected attempt directory and new absent journal path. Keep the same V40
   database and original volume. The previous run remains sealed by its existing journal.
   Bind the backend journal configuration to the new attempt only after approval and before
   issuing a quote. Carry an explicit baseline of the one resolved original payment into the
   new attempt's preflight. Global checks must still reject every open, held or pending state.
2. Before the fresh quote, verify the tunnel, private operator, worker, Sandbox credentials,
   active tariff, real OSRM route, Customer authentication and browser. Complete any runtime
   binding before the owner types READY. Keep public checkout closed throughout.
3. Issue one new five-minute server quote. Show the exact UUID, cents, EUR and expiry in the
   active console. Require the owner's exact APPROVE line and at least 120 seconds remaining
   immediately before the only intent submission. A missing approval or timeout stops the attempt.
4. Persist a new intent identity/key once, perform one Sandbox CREATE, and open hosted
   preauthorization for the owner. Verify AUTHORIZED and exactly one new Booking.
5. Immediately POST the JSON customer cancellation. Require CANCELLED with the same Booking
   ID, one Customer CANCEL audit and no EXPIRE transition for this new Booking. Poll the
   existing worker's VOID and verify GoPay CANCELED and the owned VOIDED receipt.
6. Audit one new CREATE and VOID, no CAPTURE/REFUND, no duplicate, no held or pending state,
   and unchanged original history. Record application callback receipt and provider delivery
   provenance independently. A missing provider delivery record keeps that gate NOT_VERIFIED.
7. Drain clients and run the shutdown guard. It must retain worker and callback access while
   any financial state is unresolved. After terminal resolution, stop only the owned public
   connector/proxy and verify external unavailability. Preserve the local backend and database.

The final financial attempt remains unactivated. Approval must explicitly cover only this new
Scenario A. B–E remain outside its scope. The detailed test and audit results are in
[STATUS](../STATUS.md#gopay04c-final).

### Executed owner-approved final attempt on 2026-11-15

The new protected session reused the original V40 database and Quick Tunnel. Its intake
baseline verified the one resolved prior intent and still rejected all open or pending work.
The original journal was retained at its original path and the backend was bound to a new
absent journal before READY. The exact new quote approval led to one CREATE and one VOID.

Customer cancellation returned 200/CANCELLED and the audit confirms no expiration for the
new Booking. The runner returned exit 1 because it checked notification count immediately
after confirmed void. Actual callbacks reached the controller five seconds later. Its bounded
wait now requires both confirmed void and a received notification, without any new provider
mutation. The controlled delayed-notification regression passed. Provider delivery identity
remains NOT_VERIFIED. The [final audit](../STATUS.md#gopay04c-final-session) records both
provider identities, preserved journals and the independent terminal status checks.

After quiescence the public connector and temporary proxy were stopped, with external
unavailability verified. The local backend, reconciliation worker and original database
remain available for private diagnostics. This completed attempt must not be launched again.

<a id="gopay-04a-isolated-local-osrm-proposal-and-scenario-a-approval-gates"></a>
## GOPAY-04A: isolated local OSRM and Scenario A approval gates

The 2026-11-15 [final local preparation](../STATUS.md#gopay04a-final-preparation) supersedes the
pending local coverage, tariff, identity and DB TLS items in the OSRM notes below.

### Closed local environment, ready for the public ingress approval step

[Start-GoPay04ALocal.ps1](../../ops/staging/Start-GoPay04ALocal.ps1) owns the closed local setup.
It uses the preserved V40 database, protected files under `C:/Temp/taxido-gopay04a-prep` and the
verified JAR. The local OSRM adapter uses the approved BRATISLAVA cell and the pinned router at
`127.0.0.1:15000`. The separate [Scenario A preflight](../../ops/staging/preflight_gopay04a.py)
checks the exact closed runtime configuration and live OSRM route. The general staging preflight
retains its existing provider and SMTP policy.

The owner approved the cell, route and tariff on 2026-11-15. The tariff was activated through
the private ADMIN API as version 2026111501 for the original approved UTC interval. The local
CUSTOMER and ADMIN accounts passed email verification and authenticated login. The protected
local directory contains their disposable credentials. The one-use database provisioning login
was dropped after invoking the existing audited bootstrap function over verify-full.

The DB server certificate was replaced while PostgreSQL was stopped and the previous pair was
retained in the protected DB directory. The renewed certificate has localhost and 127.0.0.1
SANs and expires 2026-12-15T06:40:41Z. Runtime verify-full passed and rejected a wrong hostname.
The database system identifier and volume matched the preserved evidence. Flyway validated
all 40 existing migrations.

The authenticated server produced a 2.00 EUR PriceQuote from the verified OSRM route and the
active tariff. Quote TTL is five minutes. To create another quote while the same closed local
stack and approved tariff are active, run
`python ops/staging/verify_gopay04a_local.py --quote-only`. This uses the protected test identities.
The financial approval must reference the exact unexpired quote created for the approved run.

The proposed named tunnel is `https://sandbox.taxido.eu`.
The [Cloudflare configuration example](../../ops/staging/cloudflared-gopay04a.yml.example) passed
offline ingress validation. It pins origin hostname and trust on the loopback TLS listener,
sets the internal Host header and rejects other hostnames. Provision the dedicated connector
credentials and DNS only after public ingress approval. Cloudflare origin TLS parameters are
documented in [Cloudflare's HTTPS origin guidance](https://developers.cloudflare.com/tunnel/troubleshooting/https-origins/).

- Customer login and scoped routes use the existing web/CSRF rules. The GoPay callback receives
  only GET. ADMIN, registration, Driver, actuator, OSRM and the mailbox have private access.
- Proposed notification is `https://sandbox.taxido.eu/api/v1/payments/gopay/notifications`.
  Proposed return is `https://sandbox.taxido.eu/platba/navrat`.
- The local HTTPS rehearsal passed login, cookie flags, CSRF, ownership, callback validation,
  return redirection and checkout denial. The GoPay transport stays disabled in the local
  preparation profile. A valid synthetic callback reaches the handler and receives 503.
- The expiry timer closes only intake. The local check preserved backend process identity.
  Controlled backend recovery tests exercised provider status reconciliation. Genuine GoPay
  delivery, authorization and void remain pending the approved financial run.

Before opening the named tunnel, confirm DNS ownership, isolated test access and an operator
available through final hold resolution. Verify external TLS, login and callback routing with
checkout closed. The later financial approval must name the exact quote, amount, currency and
allowed CREATE/authorize/void operations. Keep the reconciliation worker available until the
provider and local records agree on the final state.

### Previous OSRM checkpoint

**LOCAL OSRM PASS / REAL SCENARIO A BLOCKED, 2026-11-15.** The owner approved the local OSRM
download, build, startup and route verification. The route passed against real OpenStreetMap data
and the existing TAXIDO adapter. Coverage activation, tariff activation, public HTTPS and the
financial test have separate approval gates. The first financial test covers authorization and
customer cancel/void. Full Driver scenarios have separate routing and Matrix requirements.

### Feasibility without Google or Driver dispatch

[PricingConfiguration](../../backend/src/main/java/eu/taxido/backend/pricing/infrastructure/PricingConfiguration.java)
supports a real OSRM HTTP adapter. Its coverage, response/legs/snap validation feeds the unchanged
server PriceCalculator. [BookingService](../../backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java)
binds the current AUTHORIZED intent to SEARCHING without consulting Matrix or requiring a Driver.
Customer cancellation queues durable VOID through PaymentService. The automatic worker exists
only when its worker-enabled flag is true; its ETA provider returns PROVIDER_DISABLED when disabled.
Thus **OSRM is supported for A**, with automatic dispatch, offers and Google disabled. Scenario B/E
Driver completion still needs a provider for dispatch ETA.

The unchanged backend passed 90 focused tests: OSRM 36, routing-to-quote 27, calculator 12 and
GoPay lifecycle 15. Provider/route fixtures in those tests are controlled; no fixture is a real
financial test. The latter suite includes driverless cancellation and lost-response restart recovery.

### Verified local OSRM setup

- The isolated project uses `C:/Temp/taxido-gopay04a-osrm-20261115/data`. It has its own Compose
  networks and bind mount. Preparation started with 48 GiB of free disk and 13.48 GiB of available
  Docker memory.
- Use the [official OSRM container/pipeline](https://github.com/Project-OSRM/osrm-backend/blob/master/README.md)
  and the pinned Linux/amd64 image in [historical Compose configuration](https://github.com/jelgorn/TAXIDO/blob/60762a0241516de28c579eb96ce648c832ee3963/ops/staging/compose.gopay-osrm.yaml).
  Registry metadata resolves digest
  `sha256:641770fc71eb46209353a547143b13237bb63bd984cc38ddaa20f6c666bda8dd`.
  The pulled binary reports `v26.11.0`. Car profile SHA-256 is
  `57778a757711e2ebef95d304e03e6ddf1a5693110d13a151914642344d59fa66`.
- The dated [Geofabrik Slovakia extract](https://download.geofabrik.de/europe/slovakia.html) is
  `slovakia-261113.osm.pbf`, 348,420,349 bytes, timestamp `2026-11-13T21:22:20Z`.
  Download MD5 matched `64ffc79414f02e077dc70d5ac4b6f478`. SHA-256 is
  `cbe8ce61d769678a46fd3486f3683d89a0f7414dd1c5d5d4b9ed8a1428b3199f`.
  Map data © [OpenStreetMap contributors, ODbL](https://www.openstreetmap.org/copyright).
- Extract, partition and customize each finished successfully. Preparation runs one step at a time,
  with 2 threads, at most 2 CPUs/6 GiB, and no network or published port. The graph files are made
  readable for the unprivileged router.
- Docker Desktop did not publish the port directly from the internal network. The router remains
  on that network with no published port. A dedicated Nginx proxy publishes only **127.0.0.1:15000**
  and forwards only GET requests on the driving route path. Both run without root or capabilities,
  with read-only filesystems and mounts. The aggregate limit is **1 CPU/2 GiB**.

The following sequence builds the graph from a checksum-verified extract in a fresh data directory.
For the existing graph, run only the final line to start the local service.

```powershell
$env:TAXIDO_OSRM_DATA_DIR = 'C:/Temp/taxido-gopay04a-osrm-20261115/data'
foreach ($step in 'extract','partition','customize') {
    docker compose -f ops/staging/compose.gopay-osrm.yaml run --rm $step
    if ($LASTEXITCODE) { throw 'OSRM preparation stopped; inspect this isolated build' }
}
docker compose -f ops/staging/compose.gopay-osrm.yaml --profile serve up -d proxy
```

To stop both services while retaining the graph, use
`docker compose -f ops/staging/compose.gopay-osrm.yaml --profile serve stop proxy router`
with the same data directory configured. The OSRM adapter validation used at most one concurrent
request, 10 HTTP attempts/minute and zero retries. Paid Google allowance is zero.
Runtime and graph evidence — `backend/target/gopay-04a-osrm-results.json` (lokálny historický dôkaz; nie je súčasťou Git checkoutu).

### Coverage, route and tariff for owner review

The [coverage draft](../../backend/config/gopay-04a-coverage.draft.json) defines one conservative
cell, not a rectangular replacement for the whole city's administrative boundary:
latitude **(48.145, 48.153)**, longitude **(17.108, 17.120)**, business region `BRATISLAVA`,
municipality `528595` (Bratislava–Staré Mesto). Bounds are strict in PilotCoverage.
The [city's public ArcGIS district layer](https://services8.arcgis.com/pRlN1m0su5BYaFAS/ArcGIS/rest/services/hranice/FeatureServer/1)
belongs to the Magistrát organization (`pRlN1m0su5BYaFAS`, item `489194895355424d9d602453951e5e0d`).
Its WGS84 snapshot hash is `6c1e9c53a8591fc531da2a30e7e068f52b7fd7e5255c642ac71f2cd94bf237e6`.
A separate disposable, network-disabled PostGIS check confirms the complete cell lies inside
Staré Mesto, with a minimum boundary margin of **347 m**. The original Geoportal download returned
403; the verified municipal ArcGIS source was used instead. This geometric check is not operator
approval, proof of drivable roads, or a production service area.

The draft's empty `approvalReference` intentionally fails activation validation. After owner approval,
copy it outside Git with the genuine approval reference; never activate the repository draft or the
pre-existing synthetic `bratislava-operating-zone.draft.geojson`.

[Verified test route](../../backend/config/gopay-04a-route.draft.json) runs from **48.1486, 17.1112** to
**48.1465, 17.1170**, TAXI/ECONOMY, with no stops. OSRM returned **1,376.2 m in 217.7 s**, with
waypoint snaps of **38.96 m** and **4.32 m**. A disposable PostGIS check confirmed that the full
79-vertex route lies within the proposed cell and Staré Mesto, with **438 m** to the district
boundary. The production adapter parsed the same metrics from a real HTTP response. Its local
validation used a separate coverage copy. Application coverage approval remains pending.

[Exact proposed tariff request](../../backend/config/gopay-04a-tariff.draft.json), not posted:

| Field | Proposed test value |
| --- | --- |
| versionNumber / regionCode | `2026111501` (recheck unused) / `BRATISLAVA` |
| serviceType / vehicleCategory / currency | `TAXI` / `ECONOMY` / `EUR` |
| perKmNet / outsidePerKmNet | `1.00` / `1.00` EUR/km |
| minimumNet / vatPercent | `2.00` EUR / `0.00` percent, explicitly proposed for this isolated test only |
| validFrom / validUntil | `2026-11-15T00:00:00Z` / `2026-11-16T00:00:00Z` |

No production VAT/pricing claim or legacy DEMO rate is inferred. All entry/fixed/minute fees are
zero by the current API. For real OSRM distance D metres the existing calculator produces
`rawNet = max(D / 1000 × 1.00, 2.00)` and `gross = HALF_UP(rawNet × (1 + 0 / 100), 2)` EUR.
The measured 1.3762 km and the draft minimum yield an indicative **2.00 EUR**. The actual payable
amount requires an authenticated server quote. Owner approval is required before ADMIN posts the draft
and activates it through the existing APIs. If the validity interval expires, obtain new approval.

### Environment, opening and hold-safe closure

[Inactive environment proposal](../../ops/staging/gopay-scenario-a.env.example) keeps routing and
all GoPay activation OFF. It is a review overlay, not a complete launch environment. The current
general `preflight.py` deliberately accepts only DISABLED/GOOGLE routing and an exact reviewed
two-driver staging environment; it rejects OSRM/extra OSRM fields. Its SMTP policy also rejects
loopback Mailpit. Do not omit or weaken those checks to obtain PASS. Before any A deployment,
implement/test a narrowly reviewed A-specific configuration scope (real private OSRM, Matrix OFF,
approved identity delivery and preserved DB identity), or choose a separately approved supported
alternative. That configuration-validator/launcher integration remains an implementation blocker.
Once routing is approved, use OSRM at `http://127.0.0.1:15000`, explicit
loopback allowlist, and the approved external coverage file. Loopback selects a real local service;
it is not a test-provider override. Preserve quote TTL **PT5M**. Existing booking search expiry
PT3M can remain enabled for compensation, while automatic dispatch/offers/Matrix stay OFF.
No Driver account or vehicle is required for A. CUSTOMER and ADMIN registration/email verification
and first-ADMIN provisioning use the supported private flows described above, not business SQL.

The preserved DB passed today's live read-only audit: runtime password login with TLS verify-full,
limited role, 40 Flyway checksum validations, and zero accounts/quotes/intents/payments/operations/
notifications/bookings/earnings. Its original volume/cluster identity was validated first and it
was stopped cleanly again. Its temporary certificate expires **2026-11-15T11:19:35Z**. Before the
financial environment starts, preserve the old pair in its protected folder, renew a localhost/SAN
certificate for 30 days, update the server pair and client trust consistently, and repeat TLS checks.
Do not overwrite a live server's trust mid-payment or allow certificate expiry to break recovery.

No new hostname is approved/assigned. Proposed intake window: 30 minutes; recovery access remains
available beyond it until final resolution/operator incident handoff. Prefer controlled `sandbox.taxido.eu` after separate ownership,
TLS and deployment approval; the temporary alternative needs a new approved origin. Both callback
URLs must use that origin with their exact paths, no prepopulated query. The old URL stays expired.
The callback-only `Start` launcher still creates a new callback DB and must not be used to start
this reused financial environment unchanged.

For the Quick Tunnel alternative, `New-GoPayTunnelConfig -ScenarioA` now prepares exact customer
login/profile/quote/intent/owned-booking/return routes and denies registration, ADMIN, Driver,
actuator, debug and the driver demo map. It forwards customer traffic through the existing Next
allowlist; Spring retains authentication, CSRF and ownership. Default new checkout is 503.
Controlled native Nginx tests verify forwarding/Origin/private-path/callback-method boundaries;
real external TLS, login and CSRF remain pending a separately approved environment.

Before any financial activation, persist `financialSession=true` in the protected runtime state
and create `checkout.closed`. Prepare the reviewed `-ScenarioA -AllowNewCheckout` config with
`-CheckoutMarkerPath <protected-run-directory>/checkout.closed`; the file keeps preflight closed.
Only after final Scenario A approval remove that one marker. Immediately after the single intent
is accepted, recreate it. This requires no proxy reload or backend restart. Owned status, callbacks
and customer cancel remain available. Keep the backend checkout setting needed to bind already
accepted intents; switching it off too early prevents their normal Booking creation.

`Stop-GoPayTunnelRun` now closes that marker first for a marked financial session, reads the
owned DB in a read-only transaction under `taxido_app`, and refuses to stop anything if a payment
is open, an authorization is held, an operation is not FINISHED, REVIEW exists, CAPTURE/REFUND
was attempted, an application transaction is active, or evidence is unavailable/malformed.
Timer expiry only closes new checkout and always retains the financial session until operator
review. Before manual stop, drain customer clients/requests, audit the single approved identity
and call the DB guard; do not race an in-flight private/customer CREATE. Pending/unknown work
retains connector, workers, private operator access and DB. This is deliberately conservative for A; no automatic incident
handoff/override is provided. An operator must stay available, restore recovery after crashes,
and obtain a documented GoPay incident handoff if an ambiguous CREATE cannot be resolved.

The runner defaults to **A only**; `-Scenario A-E` is an explicit, separately unauthorized wider
scope. A requires `-ApprovedQuoteId` and `-RunDirectory` for the matching protected financial
session. It reads that already approved quote through the private backend with the CUSTOMER's
own bearer, rather than replacing it with another quote after approval. After ACCEPT and an
unchanged expiry check, it creates and flushes to disk `scenario-a-intent.json` before the only
intent POST; an existing journal blocks another run. The journal contains the intent/quote UUID,
amount/currency and stable key, no credentials or hosted token. Keep it protected and retain it
even on failure. The POST's finally block recreates `checkout.closed`, including on timeout;
it never retries or chooses a replacement identity. It verifies the owned VOIDED receipt but emits PARTIAL pending the independent final DB
and delivery audit. An unsigned notification count alone does not attest GoPay delivery: correlate
the genuine provider delivery record/operator confirmation with sanitized edge timing and DB
notifications. If delivery cannot be established, keep the result PARTIAL/FAIL even if polling works.

Only after the final A approval, invoke the existing runner with `-Scenario A`,
`-ApprovedQuoteId $approvedQuoteId`, `-RunDirectory $protectedRunDirectory`,
`-BaseUrl $approvedOrigin`, private `-AdminBaseUrl`, `-EnableSandbox` and the protected `-SecretFile`.
The variables must identify the actual approved quote/session; they are not prefilled by this proposal.

### Next authorization, before the financial authorization

Approve the verified route and coverage for Scenario A and its exact tariff above. Complete
the scoped configuration validator and launcher integration, then prepare the HTTPS origin,
private operator access, certificate,
identities and routing. Rehearse worker restart without sending a payment and repeat all ten
preflight checks. Only when the actual hosted-test origin, genuine server quote amount/cents,
immutable tariff/route and operator availability are known should financial approval for
**CREATE, AUTHORIZE, VOID — A only** be requested. If its quote expires before consent, stop;
obtain a new real quote and approval, with no TTL extension or synthetic amount.

## Approved callback-only tunnel window, 2026-11-14

The owner authorized Cloudflare, then explicitly limited this phase to the tunnel and callback
verification. Google Routes/Matrix, test tariffs, checkout and worker activation were not approved
for this phase. No financial scenario or real hosted checkout was started.

- Observed origin: `https://chapters-published-picks-largely.trycloudflare.com`.
- Configured notification: that origin + `/api/v1/payments/gopay/notifications`, without query.
- Configured return: that origin + `/platba/navrat`, without query.
- Automatic expiry: **2026-11-14 12:49:35 Europe/Bratislava**. This is a recorded test window,
  not a promise that the temporary service remains reachable after expiry or interruption.
- Public access permits only the exact GET callback, return/confirmation pages and their static
  assets. All other APIs, including customer/auth/quotes/intents/ADMIN/Driver, are denied. Backend
  GoPay transport is configured for SANDBOX so the actual controller can acknowledge unknown IDs;
  worker, checkout and routing are OFF. No tariff or accounts were created.
- 23 public HTTPS checks passed using normal platform certificate validation: unknown-ID 200,
  malformed/duplicate/extra query and body rejection, POST/HEAD rejection, foreign Origin rejection,
  private API denial and return query stripping. This is **ingress PASS**, not GoPay notification
  delivery. The isolated DB still has zero accounts, intents, payments, operations, notifications
  and bookings. An unknown-ID acknowledgment does not create a notification receipt.
- A fresh labeled PostgreSQL 17/PostGIS volume uses V40, separate bootstrap/migration/runtime
  roles, database TLS verify-full and a non-superuser runtime. The verified production JAR is used;
  no test providers or synthetic business SQL were loaded. Migration credentials are removed
  before the backend starts; web, Nginx and cloudflared receive no DB/GoPay secrets.
- Cloudflared `2026.11.0` came from the official Cloudflare release and matched its published
  SHA-256 `d5c1d82031da6253dcdcff64c944cd0fe063016edeb2e4fd088075fc9bd52d0a`.
  Existing native Nginx 1.28.3 is reused. Neither binary is added to Git or installed as a service.
- Startup diagnostics remain protected outside Git. Failed setup attempts were stopped; their
  newly created isolated database volumes were retained. Existing demo volumes were not changed.

[Launcher](../../ops/staging/Run-GoPaySandboxTunnel.ps1),
[local guard tests](../../ops/staging/Test-GoPaySandboxTunnel.ps1),
[public contract checks](../../ops/staging/Test-GoPaySandboxIngress.ps1),
sanitized ingress results — `backend/target/gopay-tunnel-ingress.json` (lokálny historický dôkaz; nie je súčasťou Git checkoutu).

The launcher refuses occupied loopback ports and does not reuse existing database data. It uses
the already verified JAR and existing production web build, with a protected private run folder.
Its expiry process stops only the recorded processes with matching creation times and the exact
labeled container; the database volume and private evidence remain. To stop this window early:

```powershell
pwsh -NoProfile -File .\ops\staging\Run-GoPaySandboxTunnel.ps1 -Action Stop `
  -RunDirectory C:/Temp/taxido-gopay-sandbox-f6b9cea152014bf6b0eb63ec8a131b11
```

Use `-Action Inspect` with the same directory to inspect the recorded origin/expiry. This
callback-only launcher must not be repurposed to stop financial E2E with unresolved holds.
The broader deployment and A–E procedure below remains a plan with separate activation gates.

## Secure local credential setup

From the repository root in an interactive PowerShell 7 window:

```powershell
pwsh -NoProfile -File .\ops\staging\Configure-GoPaySandboxSecrets.ps1
```

The three prompts are hidden. The script writes only Windows DPAPI-encrypted SecureStrings to
`%LOCALAPPDATA%\TAXIDO\GoPaySandbox\credentials.clixml`, with inherited permissions removed
and access limited to the current Windows account and SYSTEM. Do not start a transcript. Do not
paste values into chat or put them directly in commands. DPAPI binds the file to this Windows
account/machine; do not copy it to a Linux server. The script refuses to overwrite existing data.
The loader reuses the existing three TAXIDO_GOPAY_SANDBOX_* process variables and rejects a file
inside the repository. It does not create user-wide environment variables.

After saving, run the non-financial preflight (no payment is created):

```powershell
pwsh -NoProfile -File .\ops\staging\Test-GoPaySandboxPreflight.ps1 `
  -SecretFile "$env:LOCALAPPDATA\TAXIDO\GoPaySandbox\credentials.clixml"
```

Only sanitized check codes are printed. It requests `payment-all` at the fixed Sandbox OAuth
endpoint and queries payment instruments for the configured GoID. A successful merchant-scoped
read proves access to that GoID, not preauthorization/capture/void/refund capability. An OAuth
400/401 cannot safely distinguish a bad secret from credentials for the wrong environment;
the preflight reports this ambiguity. Scope refusal, permission denial, merchant mismatch and
service failure have separate results. Never print provider response bodies for diagnosis.

## Preconditions and isolation

Use an explicitly authorized TEST merchant with GoPay-confirmed v3 preauthorization, capture,
void and refund support. Obtain only Sandbox GoID/Client ID/Client Secret through a protected
secret store or process environment. Do not paste them into chat, command history or versioned
files. Production credentials must remain separate and unused.

Prepare an isolated Spring/PostgreSQL 17 + PostGIS environment using the established migrations
and separate migration/runtime roles. Never point this gate at persistent demo/customer data.
Prepare an approved active tariff/routing/coverage, CUSTOMER profile and fresh short-lived customer
and ADMIN bearer sessions. The existing Driver lifecycle must be usable by the test operator;
there is no settlement shortcut or revived ADMIN demo endpoint.

Provision an approved public HTTPS staging origin or an explicitly authorized tunnel separately.
This runner never creates a tunnel or publishes a service. Forward exactly
`GET /api/v1/payments/gopay/notifications` to Spring. Keep ADMIN, actuator, database, Mailpit and
private control surfaces protected; a public callback does not require exposing those surfaces.
Apply TLS, request/query/header/body limits, trusted proxy configuration and ingress rate limits.
Do not trust caller-supplied X-Forwarded-For. Optional source-IP filtering must use the current
[official GoPay documentation](https://doc.gopay.com/) and trusted ingress observations. It is not
payment proof and must not replace authenticated status verification.

The proposed `/platba/navrat` redirects to the existing `/jazda/potvrdenie` owned recovery page
and discards query parameters. Browser/Custom Tabs
return causes server reads, never success from URL parameters. The notification URL must have
the exact callback path and no merchant secret, user token or success-state parameter.

## Configuration and execution

Populate these process-environment names using the secret store (values intentionally omitted):

```text
TAXIDO_GOPAY_ENVIRONMENT=SANDBOX
TAXIDO_GOPAY_SANDBOX_GOID
TAXIDO_GOPAY_SANDBOX_CLIENT_ID
TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET
TAXIDO_GOPAY_RETURN_URL
TAXIDO_GOPAY_NOTIFICATION_URL
TAXIDO_GOPAY_V3_PREAUTHORIZATION_CONFIRMED=true
TAXIDO_GOPAY_ENABLED=true
TAXIDO_GOPAY_WORKER_ENABLED=true
TAXIDO_GOPAY_CHECKOUT_ENABLED=true
TAXIDO_GOPAY_VERIFICATION_REFERENCE
TAXIDO_GOPAY_PRODUCTION_APPROVED=false
TAXIDO_GOPAY_GATE_BASE_URL
TAXIDO_GOPAY_GATE_ADMIN_BASE_URL
TAXIDO_GOPAY_GATE_CUSTOMER_ACCESS
TAXIDO_GOPAY_GATE_ADMIN_ACCESS
TAXIDO_GOPAY_SANDBOX_REFUND_APPROVAL
```

Enabling isolated Sandbox checkout is an explicit operator action after deterministic lifecycle
verification and capability confirmation. Record that evidence in verification-reference; the
string itself is not proof. These values are not instructions to activate the current workspace.
Start the existing backend with the isolated configuration; never start a second provider backend
or fall back to production. A worker may remain enabled while new checkout is disabled so that
existing consented operations can be reconciled or compensated.

Create a protected route JSON file matching the existing POST `/quotes` contract: TAXI service,
an allowed vehicleCategory, pickup/dropoff coordinates and optional ordered stops. It contains
test locations only and no price, payment result or merchant credentials. The server prices it.

The following legacy A–E command requires separate approval for all five financial scenarios;
it is not authorized by GOPAY-04A. The A-only command instead requires the approved existing
quote UUID and protected financial run directory described above. From the repository root:

```powershell
pwsh -NoProfile -File .\ops\staging\Run-GoPaySandboxGate.ps1 `
  -EnableSandbox -Scenario A-E -RouteFile C:\Temp\taxido-sandbox-route.json `
  -AdminBaseUrl http://127.0.0.1:8081 `
  -SecretFile "$env:LOCALAPPDATA\TAXIDO\GoPaySandbox\credentials.clixml"
```

The gate checks required configuration and does not print secrets or provider responses. A-E
requests new quotes; A reads its approved existing quote. It displays server fare/expiry, requires explicit ACCEPT, saves one intent/key
in the server and opens the fixed Sandbox hosted checkout in the interactive default browser.
Application/provider/operator environment values are removed during browser launch and restored
only in the runner; they must not be inherited by the browser or other public-facing children.
Complete hosted checkout within the existing quote TTL. If it expires, the run fails and the
server handles late authorization through durable void; do not extend the quote or force a ride.

The runner requires a separate private operator origin (for example loopback through an approved
SSH forward); it never publishes ADMIN endpoints. It rejects configured callback queries, differing
callback/customer origins and production configuration, and requires a successful OAuth/merchant
preflight before creating an intent. A private HTTPS operator origin remains an operator/network
responsibility; the script cannot prove that an arbitrary HTTPS hostname is private.

Each scenario has a new intent/order identity:

| Scenario | Interactive action and authoritative result |
| --- | --- |
| A | Authorize, require AUTHORIZED and Booking binding, then cancel/verify void to clean up the hold. |
| B | A separate authorization; complete the ride through the existing Driver workflow, require PAID and owned CAPTURED receipt. |
| C | A separate authorization; customer cancel before capture, require CANCELED/void and no capture. |
| D | Cancel/reject a separate hosted checkout using approved Sandbox methods; require rejected intent, no Booking/auth/capture and real CANCELED/TIMEOUTED evidence. |
| E | A separate authorization and capture; approved full refund, stable-key replay identity, REFUNDED exact cents, and rejection of another full refund. |
| F | Deterministic PostgreSQL/provider tests for duplicate/missing callbacks, UNKNOWN, leases, rollback, races, expiry, late authorization and duplicate mutations; not provider fault injection. |

The runner requires received notification evidence for the completed external flows. Local mocked
notification tests and a GET to an unknown ID are not delivery evidence. The separate B payment
remains captured in the TEST merchant; its later cleanup/refund requires the same approved operator
process. A failed run may leave a real Sandbox hold; use the recovery procedure below, never reset
its database or create a replacement intent blindly. No card number, response body or hosted token
is written to the result output.

The default A-only runner returns `PARTIAL_SCENARIO_A_AUTH_VOID_REQUIRES_FINAL_AUDIT` (exit 0),
never the final real Scenario A PASS. Its journal/re-run blocker uses exit 3. The separately
selected A-E runner's `PASS_REAL_GOPAY_SANDBOX_AUTH_CAPTURE_VOID_REFUND_CALLBACK` indicates its
script assertions only; independent genuine-delivery and final DB audits are still required.
Exit 1 is failed verification, 2 missing merchant credentials, 3 missing authorization or
configuration. Missing refund approval/support does not silently become PASS. OAuth/status/
callback/network failure or timeout fails the gate while preserving durable work. Short-lived
bearer expiry requires a fresh authorized run/recovery, never automatic financial POST replay.
Operator prompts/manual Driver actions mean this is an interactive E2E gate, not unattended CI.

## Proposed deployment, awaiting owner approval

There is no confirmed deployed TAXIDO staging environment or server inventory. Versioned files
are setup examples, not evidence of installed services. The following is a reviewable plan;
execution, host choice, DNS and public tunnel activation require separate approval.

| Surface | Proposed destination |
| --- | --- |
| Customer origin | `https://sandbox.taxido.eu` |
| Notification | `https://sandbox.taxido.eu/api/v1/payments/gopay/notifications` |
| Return | `https://sandbox.taxido.eu/platba/navrat` |
| Nginx | Public TLS; [prepared configuration](../../ops/staging/nginx-gopay-sandbox.conf.example) |
| Next.js | Loopback `127.0.0.1:3001`, existing customer API rewrite allowlist |
| Spring Boot | Loopback `127.0.0.1:8081`, existing authentication/CSRF/lifecycle owners |
| PostgreSQL | Dedicated PostgreSQL 17 + PostGIS database `taxido_gopay_staging`, separate instance/volume and credentials |
| ADMIN and Driver operator access | Private network or approved SSH loopback forward to Spring; never public Nginx |

1. Approve a dedicated host/VM (or explicitly reserve isolated resources on an identified host),
   deployment user, domain ownership, public ingress and test tariff/routing budget. Confirm no
   existing process or data is using the proposed loopback ports. Keep production `taxido.eu`
   and the unknown `tron.taxido.eu` environment outside this change.
2. Provision a NEW database/volume and the existing bootstrap roles using
   `backend/docker/postgres/00-bootstrap.sh`, `bootstrap.sql`, `10-taxido-postgis.sh` and
   `provision-postgis.sql`. Use separate bootstrap, `taxido_migration` and `taxido_app` passwords.
   Do not run `compose down -v`, reuse local demo PGDATA, restore customer data, or grant the
   runtime role migration/superuser rights. Require PostgreSQL TLS `verify-full` and a private
   listener. Fresh Flyway applies V1–V40 as the migration role; runtime starts with Flyway OFF.
3. Build the backend with Java 21 via `mvnw.cmd -B -ntp verify`. Preserve the resulting JAR hash
   and tested dirty source manifest. Use the established separate migration procedure in
   [LocalDbGate.java](../../ops/staging/LocalDbGate.java) as a reference and inspect runtime grants
   using [runtime-check.sql](../../ops/staging/runtime-check.sql). Do not run the disposable test
   gate against a server database. Do not start with test classes, `GoPayTestConfiguration`,
   test/mock profiles or synthetic adapter overrides on the classpath.
4. Create `/srv/taxido-sandbox` and `/etc/taxido-sandbox` with separate service identities.
   Prepare private copies of `taxido-staging.service.example` and `taxido-next.service.example`,
   replacing staging paths/user/service names with sandbox-specific names. Copy the exact
   `application-staging.properties` to the sandbox directory; keep its loopback bind, secure
   cookies, trusted framework forwarding and runtime Flyway OFF. Its contents must match the
   preflight reference; do not weaken that check.
5. Copy `backend.env.example` outside Git as `/etc/taxido-sandbox/backend.env` with mode 0600,
   owned/readable only by the backend service identity and authorized administrators. Set
   `SPRING_CONFIG_ADDITIONAL_LOCATION=file:/etc/taxido-sandbox/application-staging.properties`,
   isolated TLS DB/runtime password, fresh HMAC and approved identity delivery/route settings.
   The service `EnvironmentFile` is the existing Linux secret-loading mechanism. Enter merchant
   secrets there through the server's protected operator process; Windows DPAPI is not portable.
   All GoPay enable flags start false; SANDBOX is fixed; production approval is false and all
   production credentials are empty. Do not place the environment file in build assets.
6. Build Next.js with the repository's Node 24 requirement, `npm ci`, `npm test`,
   `npm run typecheck`, `npm run lint`, then `NEXT_PUBLIC_BACKEND_ENABLED=true`,
   `TAXIDO_BACKEND_ORIGIN=http://127.0.0.1:8081`, `TAXIDO_WEB_PREVIEW=false`, `npm run build`.
   Only the public backend-enabled flag enters the browser bundle; no GoPay credentials do.
   Run the existing service on loopback. Its logs are disabled because upstream errors may
   contain sensitive return/OAuth queries; use sanitized edge status metrics.
7. Run the existing offline check with the actual JAR and protected environment:
   `python3 ops/preflight.py --env-file /etc/taxido-sandbox/backend.env --jar /srv/taxido-sandbox/backend.jar`.
   Review any BLOCKED code. The checker validates Sandbox-only credentials, worker/checkout
   dependencies and query-free HTTPS callbacks while preserving prior dispatch/provider limits.
   Enabling reviewed provider features requires its existing explicit `--allow-live` gate; that
   switch does not itself provide owner approval. No production configuration is accepted.
8. After approval, create DNS for `sandbox.taxido.eu`, obtain a publicly trusted certificate
   with both leaf and chain, and install the prepared Nginx include. Run `nginx -t` before reload.
   Check the certificate name, expiry, full chain and external connectivity from outside the host.
   The local test used a self-signed fixture in a network-isolated container; it proves syntax,
   not DNS/public TLS. Expose only 443 and any separately approved certificate challenge port.
9. Verify public ADMIN/Driver/actuator/control routes are denied, customer authentication and
   CSRF still work, forwarded headers are replaced, and callback POST/HEAD/body/invalid query
   are rejected. Do not send fabricated callbacks to existing payment IDs. A valid unknown-ID
   GET proves ingress only. The controller bounds queries to 64 characters and 600 requests per
   process/minute, coalesces known notifications, and queues authenticated provider reads.
10. Complete full local gates, non-financial OAuth/GoID preflight and external callback preflight.
    Provision fresh test CUSTOMER/Driver/ADMIN identities and an approved tariff/coverage using
    established APIs over the private operator connection. No new lifecycle bypass or public
    ADMIN rewrite is introduced. With operator approval, enable transport, worker and checkout
    only for this isolated environment; set confirmed capabilities and a real verification
    reference. Run A–E interactively with short-lived sessions and approved Sandbox methods.
11. Record sanitized source/JAR/config hashes, distinct intent/operation IDs, server-verified
    states/cents/timestamps and actual delivered notification counts. Never export bearer tokens,
    full provider responses, contact e-mail, card information or checkout URLs. Disable new
    checkout after the gate and reconcile every hold/unknown operation before stopping workers.

The currently approved external provider scope is GoPay Sandbox only. Existing staging routing
examples use Google and require their own paid-provider authorization; do not enable them by
copying a flag. If no approved route provider/tariff/Driver environment is available, that remains
a separate E2E blocker rather than permission to use synthetic prices with the real PSP.

## Temporary HTTPS tunnel alternative

The approved callback-only window above has been executed. The broader financial E2E procedure
below remains a plan: approve the intended provider/account, temporary HTTPS origin and short test
window before expanding its scope. Keep the same disposable database and
production JAR locally; keep Spring and Next on loopback. Put a local ingress proxy in front of
them using the prepared Nginx rules with a private copy of the approved tunnel hostname. Forward
the tunnel only to that proxy's loopback listener, never directly to Spring or ADMIN. Use the
provider's certificate verification; no insecure TLS bypass. Retain exact GET callback routing,
public operator-path denial, query-free return URL and sanitized logs. Pin the public Host and
replace forwarded headers at the local proxy; do not trust arbitrary tunnel-client headers.

Configure both callback URLs to the approved temporary HTTPS origin before the first CREATE;
do not alter the stored merchant/order/callback identity mid-payment. Disable tunnel request
inspection/body recording and restrict dashboard access. Do not put bearer tokens, secret URLs
or client secrets in tunnel arguments. Public callback authentication must remain compatible
with GoPay; an interactive login wall would prevent delivery. Operator/API work stays loopback.
This plan does not authorize financial checkout exposure, paid routing, production deployment or
TAXIDO DNS changes. The approved callback-only scope is recorded above.
After the test, first disable checkout and resolve holds, then stop/revoke the tunnel and record
the window. Never delete financial history or clear client recovery state for cleanup.

Concrete optional proposal: [Cloudflare Quick Tunnel](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/).
A verified portable cloudflared binary is now available outside Git for the approved window;
ngrok was not installed. For an approved broader test, prepare a private Nginx copy: remove the
port-80 redirect server, replace the TLS listener with `listen 127.0.0.1:8180`, remove local TLS
directives, and pin the incoming Host to `gopay-tunnel.internal`. Initially return 503 for all paths.
The launcher uses this command shape with the verified executable and explicit lifecycle bounds;
do not start a second parallel connector manually:

```powershell
cloudflared tunnel --url http://127.0.0.1:8180 --http-host-header gopay-tunnel.internal
```

Record the assigned HTTPS hostname. In the private proxy copy, allow only that public Origin and
set upstream Host/X-Forwarded-Host explicitly to that public hostname, with HTTPS/443 forwarding;
retain the internal incoming Host guard. Restore the reviewed path rules and run `nginx -t`.
Test denied operator paths and customer CSRF before enabling checkout. The local HTTP hop is
loopback-only; Cloudflare terminates public TLS. Use both callback URLs on the assigned origin.
Quick Tunnels change hostname on restart and have no uptime guarantee; never restart one during
unresolved payments. Do not add the interactive email-login wall because GoPay cannot complete it.
See [origin configuration](https://developers.cloudflare.com/tunnel/configuration/) for Host handling.

## Uncertain operations and monitoring

Inspect authenticated ADMIN `/api/v1/admin/payments/gopay/backlog` and
`/api/v1/admin/payments/gopay/intents/{intentId}`. Restrict any metrics exposure at ingress:
`taxido.gopay.unknown.creates`, `pending.mutations`, `expiring.holds`, `stuck.authorizations`,
`oldest.pending.seconds`, `worker.errors`. Alert well before the conservative intent-created +
four-day capture deadline; expiring-holds counts the final six hours. Never publish hosted URLs,
raw payloads, session cookies, tokens or private environment values in incident evidence.

- Unknown CREATE with no provider ID: freeze that intent/order in REVIEW. Search the GoPay
  merchant dashboard or contact support using the immutable intent UUID/order reference. Verify
  merchant/environment/cents/currency and whether a hold/payment exists. Do not issue another
  CREATE. There is intentionally no invented order-search API or unsafe automatic attach/retry.
  If a hold exists, use the approved GoPay operational cancellation process; record the support
  receipt/business reference separately. Application resolution/attachment requires a reviewed
  procedure/change; do not edit provider facts, fabricate observations or reset UNKNOWN to READY.
- Unknown capture/void/refund with known ID: leave durable status reconciliation enabled. A
  process restart reclaims expired leases as UNKNOWN and uses safe status inquiry. No blind POST
  retry. If provider state remains unresolved, escalate with the recorded operation/order identity.
- Binding failure: retain authorization and let the worker recheck current provider state and
  original eligibility. An expired/invalid quote is compensated, never resurrected.
- Unexpected PAID/partial refund: REVIEW. Reconcile through an approved business procedure;
  do not create a Booking, synthetic earning or payout to conceal the discrepancy.

## Rollback and test boundaries

Disable new checkout first. Keep required reconciliation/compensation processing available until
all possible holds and pending financial operations are resolved. If worker/credentials must be
disabled, use the GoPay operational incident process immediately; disabling software does not
cancel a provider hold. Do not drop tables, rewrite migrations, reset persistent volumes or clear
client recovery/Keystore data. Production checkout remains unsupported by this task.

Level 1 deterministic tests use provider doubles plus real disposable PostgreSQL 17. Level 2
requires this real Sandbox gate. Neither proves production approval, real-money receipt, driver
payout, device behavior or visual approval. Keep sanitized results tied to the actual source SHA.
