> Historical evidence only: runtime demo payments were retired by [TAXIDO-GOPAY-01](web-payment-intent-lifecycle.md). Durable GoPay lifecycle is implemented; transport, worker and checkout default OFF. Current state and scope are in [STATUS](../STATUS.md#cleanup-15). The original checkpoint below is preserved.

> Superseded CARD creation decision: [WEB-PAY-01A](web-payment-intent-lifecycle.md) now requires an authorized PaymentIntent before every new CARD Booking. This document records the original WEB-PAY-01 baseline.

# WEB-PAY-01 — Persistent internal demo payments

2026-11-03, dev. Baseline: 3ba4a3de6f3b8d8fa16759538355d114b523257e.
Delivery SHA: `git log -1 --format=%H -- docs/architecture/web-demo-payment-system.md`.
Status: **Internal demo checkpoint PASS.** No real PSP, money transfer or production activation.

## Decision and audit

The user selected: create the CARD Booking immediately; block dispatch until authorization.
The Booking starts SEARCHING, including rejected/UNKNOWN card authorization. WAITING_PAYMENT
and its protected, unimplemented transitions remain unused. Existing search deadline/cancel/expiry
rules still apply; authorization does not extend a Booking deadline.

Reviewed root/web AGENTS.md (no backend AGENTS.md exists), 04A–05B2 implementation/docs, BookingService,
BookingRepository, BookingView/ListItem, BookingStateMachine, DispatchBookingSnapshot, automatic dispatch
relation/filters, V10–V27 migrations, SecurityConfiguration, IdentityAccountAccess, checkout, recovery,
customer history/detail and existing Spring/browser/HTTPS fixtures. The new functionality uses existing
owner/session, quote, lifecycle and resource lock boundaries. No Android app, Google config, real payment
provider, invoice, tax receipt, dispatch algorithm or production deployment is added.

## Schema, state and immutable facts

V28 adds payment_record and append-only payment_event. Each record has a unique Booking FK, method
CASH/CARD, mandatory DEMO execution mode, authoritative gross amount/currency, immutable quote/tariff
references, created/authorized/settled timestamps and a monotonically increasing revision.
A composite FK binds method, amount, currency and snapshot references to the immutable Booking.
No client amount, currency, actor, success or provider credential is accepted.

Events contain payment ID/revision, operation CREATE/AUTHORIZE/SETTLE/RECONCILE, resulting status,
server actor account, source, hashed idempotency key, timestamp and opaque UUID adapter reference.
No raw idempotency key, card number, CVC/CVV, expiry date, bank credential or fake PSP secret is stored.
There is no PAID enum or LIVE execution mode. DEMO_SUCCEEDED always means a simulation.

| Method/state | Allowed operation/result |
| --- | --- |
| New CASH in demo | UNSETTLED; creation is not payment |
| New CARD in demo | UNSETTLED followed by server AUTHORIZE → DEMO_AUTHORIZED / DEMO_REJECTED / UNKNOWN |
| Rejected CARD, still SEARCHING | Explicit ADMIN AUTHORIZE with a new key may retry a known rejection |
| UNKNOWN | New execution is forbidden; explicit ADMIN RECONCILE uses the same persisted adapter reference |
| CASH + receipted COMPLETED | Explicit ADMIN SETTLE → DEMO_SUCCEEDED / DEMO_REJECTED / UNKNOWN |
| Authorized CARD + receipted COMPLETED | Explicit ADMIN SETTLE with the same possible outcomes |
| DEMO_SUCCEEDED | Immutable final result; another key cannot settle again |

PaymentStatus enforces result transitions in Java. DB checks/triggers also enforce an unsettled initial
record, immutable binding/amount/mode, monotonic revisions/timestamps, receipt continuity, authorization
receipts, settlement only after confirmed completion and final immutability. UNKNOWN reconciliation
must retain its adapter reference. Runtime has SELECT/INSERT and only named current-state UPDATE columns;
no event UPDATE/DELETE, record DELETE, DDL, trigger control or financial snapshot UPDATE is granted.

V10's CASH-only Booking/receipt checks are replaced transactionally by CASH/CARD validation plus an
exact deferred receipt-to-Booking method binding. New CARD Bookings require a bound payment record;
assigned/executing/completed/aborted CARD Bookings require an authorization receipt. V18 lifecycle
receipt rules, accepted offer/capacity integrity and historic financial snapshots are retained.
Flyway migration/version assertions in callers/fixtures advance to V28; prior migrations are unchanged.
No runtime schema modification or Flyway repair is performed.

Old CASH rows are not backfilled with invented financial facts. GET returns NONE/UNRECORDED when no
payment exists. Explicit UAT settlement may attach a DEMO record to a receipted completed legacy CASH
Booking. Historical COMPLETED rows without a completion timestamp remain ineligible for settlement.

## Transaction, dispatch and recovery boundaries

Booking creation keeps existing account/quote locking, owner checks, price validity, snapshots and
creation idempotency. Demo record creation and the pure in-process simulated authorization commit
atomically with Booking creation. A rejected/UNKNOWN simulated authorization commits a genuine CARD
Booking and durable events, never a disguised CASH row. Adapter exceptions fail to UNKNOWN.

A real PSP must not simply replace this in-transaction simulator: external calls, outbox/worker state,
webhooks, SCA, voids, settlement, refunds and chargebacks need a separate production design.

Mutation lock order is live actor Account → Booking → Payment. ADMIN authorization is rechecked after
locking the account. Payment mutations do not alter Booking lifecycle, price, accepted offer or capacity.
Driver COMPLETE never invokes payment settlement. A concurrent completion/settlement serializes on the
Booking; a premature settlement is rejected. Concurrent settlement calls serialize and permit only one
successful event. Events remain immutable even when a replay returns a newer aggregate projection.

Dispatch's minimal read and locked assignment checks require CARD authorization and an enabled demo
policy. Automatic discovery excludes unauthorised CARD rows through the payment module's read relation.
The deferred DB gate independently prevents assignment without authorization. CASH keeps its existing
eligibility. No matching, driver ETA or allocation algorithm is replaced.

A mutation key is scoped to actor and request identity (Booking/payment + operation). Reusing it for a
different identity is a conflict. Same-key replay returns the current payment projection without executing
the adapter again. After UNKNOWN, only explicit reconciliation is allowed; repeated reconciliation with
the same key is read-only. There is no automatic money-mutation retry. Known rejections may be retried
explicitly with a fresh key. Each actor has bounded admission (30 recent payment events per minute),
serialized by the existing Account lock; a blocked creation rolls back Booking/payment together.

Unknown authorization on a cancelled/expired Booking is retained honestly for operator review;
authorization cannot reactivate a terminal Booking. Void/cancel reconciliation is a production blocker.
Completed-ride settlement UNKNOWN can be reconciled through the supported explicit path.

## Isolation, API and operator workflow

Both `taxido.payments.demo.enabled=true` and an explicit `demo` or `uat` active profile are required.
Only demo/uat/test profile combinations are allowed. Default, test-only, local, prod, production,
unknown or mixed production profiles fail closed even if the private flag is true. A NEXT_PUBLIC flag
cannot authorize the adapter. The default configuration remains disabled.

Use a separately provisioned disposable demo/UAT database and existing secure HTTPS/cookie setup.
Example server parameters: `--spring.profiles.active=uat --taxido.payments.demo.enabled=true`.
Do not point this profile at production data. The simulator uses private server-only
`taxido.payments.demo.authorize-outcome`, `settle-outcome`, `reconcile-outcome` settings, each one of
SUCCESS/REJECTED/UNKNOWN (default SUCCESS). Invalid adapter configuration becomes UNKNOWN, not success.
Changing a setting requires controlled server configuration, not a public request parameter.

| REST | Authorization and behavior |
| --- | --- |
| POST /api/v1/bookings | Existing CUSTOMER + CSRF/Idempotency-Key; CASH or enabled CARD; quote reference only |
| GET /api/v1/payments/methods | CUSTOMER, no-store; authoritative demoCard capability |
| GET /api/v1/bookings/{UUID}/payment | Active CUSTOMER owner, no-store; current record or factual UNRECORDED projection |
| POST /api/v1/admin/demo-payments/{UUID}/authorize | Live ADMIN, enabled isolated demo, JSON {}, one Idempotency-Key |
| POST .../{UUID}/settle | Same; only receipted COMPLETED, and authorization required for CARD |
| POST .../{UUID}/reconcile | Same; only UNKNOWN, stored reference and server-controlled outcome |

The path UUID is the Booking ID. POST bodies accept no amount/result fields. Existing cookie CSRF
policy also applies to these admin mutations; bearer/internal actor flows retain existing security.
No GET mutates payment. No customer/driver settlement permission or new public UAT bypass is introduced.
No-store and sanitized error responses are used. Production requests return unavailable rather than
running the simulator. No ADMIN mutation proxy is added to the customer Next app.

Operators use the existing authorized backend ADMIN channel in isolated UAT: inspect GET, explicitly
settle a completed ride with a durable unique key, then inspect GET. On lost acknowledgment, retry the
same operation/key or read; never invent a replacement request while the result is UNKNOWN. Use the
explicit reconcile operation for UNKNOWN. No new Driver operations frontend is built.

## Customer web

The existing quote checkout offers Hotovosť and, only after a positive server capability, Kartou (DEMO).
It states that no money is taken. There are no card fields or imitated bank/3DS pages. Before creation,
method changes select the method that will be frozen with the intent. The durable recovery journal
stores it before POST; saved method replacement is forbidden. Create/replay send the saved method,
and current detail validation checks it alongside owner, quote, customer and price digest. Existing
CASH v1 journal rows remain readable. Logout/account/session and stale-quote protections are retained.

Confirmed Booking result, history and detail read actual owner-scoped payment status, method, amount,
currency, DEMO label and settlement time. They never infer payment success from COMPLETED.
Payment reads happen on mount or explicit refresh, not a new polling loop. One request per displayed
Booking is a documented bounded list shortcut; batching should precede substantial list traffic.
Booking and payment projections are separate read snapshots. Unknown/unavailable results never become
paid labels. Payment DTO validation binds amount/currency/method/Booking and timestamps, projects away
unknown data, and does not persist financial payloads in browser storage.

## Verification

| Gate | Final result | Evidence under ignored .cache/web-pay-01 |
| --- | --- | --- |
| Backend unit/integration/Flyway/least privilege | 527/527 PASS, zero skipped across 13 classes | backend-canonical.log + backend-create-final.log; backend-results.json |
| Typecheck | PASS | typecheck-final.log |
| ESLint, zero warnings | PASS | lint-final.log |
| Next unit | 189/189 PASS | unit-final.log |
| Full browser contracts/responsive/Axe, including 04/05 regressions | 140/140 PASS | contracts-final.log |
| Preview regressions | 8/8 PASS | preview.log |
| Real-mode production build | PASS | build-final.log |
| HTTPS existing CASH/Booking/lifecycle, demo OFF | 17/17 PASS | https-cash.log |
| HTTPS real DEMO CASH and CARD, isolated demo profile | 2/2 PASS | https-demo-final.log |
| HTTPS quote/login handoff | 6/6 PASS | https-handoff.log |
| HTTPS public prices | 6/6 PASS | https-public.log |

Backend class counts: DemoPaymentPolicy 2, PaymentStatus 2, ModuleBoundary 14, BookingCreation 57,
RideCompletion 93, BookingReceiptIntegrity 50, DispatchAcceptance 74, BookingFulfillment 32,
BookingList 28, BookingState 43, Bootstrap 22, RuntimeLeastPrivilege 86, AutomaticDispatchAd02 24.
The final 57-case creation rerun replaces that class's initial run, not an extra 57 distinct cases.
Its new CSRF fixture originally expected login 200; the established endpoint returns 204. The exact
assertion was corrected and the class passed. An earlier development run hit a V28 checksum mismatch
while its resource was being edited/compiled; clean isolated final runs used the stable migration.
No Flyway repair, checksum suppression, ignored failure or relaxed timeout was used.

New tests cover durable CARD identity/snapshot, success/rejection/UNKNOWN/adapter outage, replay,
explicit reconciliation, ownership, DRIVER/customer denial, pre-completion rejection, client-supplied
amount/result rejection, cookie CSRF, bounded admission, immutable amount/events, concurrent settlement,
final settlement rejection, production-profile denial even with the private flag true, and persistence
through history reload/new login. Actual CASH and CARD use the approved driver lifecycle then explicit
ADMIN settlement; no completion/payment success is fabricated by SQL. Browser contracts additionally
cover method switching, lost CARD acknowledgment with the same saved key/method, capability OFF,
390/768/1440 layouts and scoped Axe. The repeated landmark found by Axe was corrected to a group.

Existing tracking remains one map/60 cycles with 30 GPS GET, 300 HTTP/1,710 JDBC executions and zero
hidden-tab operations in the retained HTTPS regression. Initial payment summary reads add bounded
read cost; a separate assignment window observed 1,385 JDBC rather than the old 1,380 when its initial
summary read overlapped the window. This is not a new payment polling loop or a production load result.
Preview retains pre-existing asset aspect-ratio/LCP warnings. Tests do not verify a real PSP, bank,
production deployment, physical driver device or actual Google provider.

The HTTPS demo gate explicitly selects only its two CASH/CARD scenarios in a fresh demo/test instance;
the normal gate excludes those opt-in scenarios and verifies the existing CASH flow with demo OFF.
Test-only internal controls invoke real ADMIN/DRIVER services in disposable PostgreSQL, never fabricate
Booking completion or payment success by SQL. Google, where used by existing regressions, remains an
SDK fixture. TLS certificates are self-signed test PKI. No real PSP or bank operation is exercised.

Reproduce: Node 24/JDK 21/Docker/Chrome; existing ASCII checkout workaround for Windows Next.
Run relevant Maven tests with `-DargLine=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-pay-java`,
web typecheck/lint/unit, backend=true build and playwright.spring.config.ts. Stop owned Next before
separate `Run-NextHttpsGate.ps1 -ConfirmIsolated -BookingLifecycle` and `-DemoPayments` runs; provide
fresh protected -PrivateDirectory, absolute -Node/-Nginx. Handoff/public gates remain separate.
Preview uses its own dev-only Playwright server. Never mutate a shared .next or compiled migration
resource while another gate validates it. Ignored logs live under .cache/web-pay-01.

## Release boundary and WEB-DOC-01 proposal

Production payments remain unimplemented: no real authorization, money received, external settlement,
PSP authentication/secrets, webhook verification, SCA/3DS, reconciliation worker, cancellation void,
refund, chargeback or fiscal/eKasa integration. Security/privacy/legal/accounting and an approved PSP
rollout need independent review. No production activation or deployment is included.

WEB-DOC-01 may consume immutable Booking price snapshots plus payment event references to design
receipts/documents with an unmistakable DEMO watermark and no claim of real payment or tax validity.
It must separately specify issuer/legal metadata, authorization, numbering, storage, retention and
rendering tests. No invoice/PDF/document implementation has started in this checkpoint.

## Changed files

Backend fixture-only schema version assertions include the two Android *backend* launch fixtures;
no mobile/Android app source or device tests are changed by this task. Other migration-caller
assertions advance their expected migration count/version, without weakening validation.

```text
backend/src/main/java/eu/taxido/backend/bookings/api/BookingController.java
backend/src/main/java/eu/taxido/backend/bookings/api/BookingExceptionHandler.java
backend/src/main/java/eu/taxido/backend/bookings/application/BookingPaymentAccess.java
backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java
backend/src/main/java/eu/taxido/backend/bookings/application/DispatchBookingSnapshot.java
backend/src/main/java/eu/taxido/backend/bookings/repository/BookingRepository.java
backend/src/main/java/eu/taxido/backend/configuration/SecurityConfiguration.java
backend/src/main/java/eu/taxido/backend/dispatch/repository/AutomaticDispatchRepository.java
backend/src/main/java/eu/taxido/backend/payments/api/PaymentController.java
backend/src/main/java/eu/taxido/backend/payments/api/PaymentExceptionHandler.java
backend/src/main/java/eu/taxido/backend/payments/application/DemoPaymentAdapter.java
backend/src/main/java/eu/taxido/backend/payments/application/DemoPaymentPolicy.java
backend/src/main/java/eu/taxido/backend/payments/application/PaymentDispatchEligibility.java
backend/src/main/java/eu/taxido/backend/payments/application/PaymentException.java
backend/src/main/java/eu/taxido/backend/payments/application/PaymentService.java
backend/src/main/java/eu/taxido/backend/payments/application/PaymentView.java
backend/src/main/java/eu/taxido/backend/payments/application/ServerDemoPaymentAdapter.java
backend/src/main/java/eu/taxido/backend/payments/domain/PaymentStatus.java
backend/src/main/java/eu/taxido/backend/payments/repository/PaymentRepository.java
backend/src/main/resources/db/migration/V28__demo_payments.sql
backend/src/test/java/eu/taxido/backend/AdminDispatchOfferIntegrationTest.java
backend/src/test/java/eu/taxido/backend/AdminDispatchReadIntegrationTest.java
backend/src/test/java/eu/taxido/backend/AndroidActiveRideDeviceFixture.java
backend/src/test/java/eu/taxido/backend/AndroidDriverDeviceFixture.java
backend/src/test/java/eu/taxido/backend/AutomaticDispatchAd02IntegrationTest.java
backend/src/test/java/eu/taxido/backend/BackendDemoIntegrationTest.java
backend/src/test/java/eu/taxido/backend/BookingCreationIntegrationTest.java
backend/src/test/java/eu/taxido/backend/BookingFulfillmentIntegrationTest.java
backend/src/test/java/eu/taxido/backend/BookingLifecycleBrowserFixture.java
backend/src/test/java/eu/taxido/backend/BookingReceiptIntegrityIntegrationTest.java
backend/src/test/java/eu/taxido/backend/BookingStateIntegrationTest.java
backend/src/test/java/eu/taxido/backend/BootstrapIntegrationTest.java
backend/src/test/java/eu/taxido/backend/CustomerDispatchDriverHttpLifecycleIntegrationTest.java
backend/src/test/java/eu/taxido/backend/CustomerIntegrationTest.java
backend/src/test/java/eu/taxido/backend/DemoPaymentPolicyTest.java
backend/src/test/java/eu/taxido/backend/DispatchAcceptanceIntegrationTest.java
backend/src/test/java/eu/taxido/backend/DispatchOffersIntegrationTest.java
backend/src/test/java/eu/taxido/backend/DriverArrivalIntegrationTest.java
backend/src/test/java/eu/taxido/backend/DriverOnboardingIntegrationTest.java
backend/src/test/java/eu/taxido/backend/DriversVehiclesIntegrationTest.java
backend/src/test/java/eu/taxido/backend/FleetIntegrationTest.java
backend/src/test/java/eu/taxido/backend/GoogleOidcIntegrationTest.java
backend/src/test/java/eu/taxido/backend/HistoricalClosureIntegrityIntegrationTest.java
backend/src/test/java/eu/taxido/backend/IdentityIntegrationTest.java
backend/src/test/java/eu/taxido/backend/NextAuthBrowserFixture.java
backend/src/test/java/eu/taxido/backend/PasswordResetIntegrationTest.java
backend/src/test/java/eu/taxido/backend/PaymentStatusTest.java
backend/src/test/java/eu/taxido/backend/PricingIntegrationTest.java
backend/src/test/java/eu/taxido/backend/RefreshSessionIntegrationTest.java
backend/src/test/java/eu/taxido/backend/RideCompletionIntegrationTest.java
backend/src/test/java/eu/taxido/backend/RideRecoveryIntegrationTest.java
backend/src/test/java/eu/taxido/backend/RideStartIntegrationTest.java
backend/src/test/java/eu/taxido/backend/RuntimeLeastPrivilegeIntegrationTest.java
docs/architecture/web-demo-payment-system.md
ops/staging/Run-NextHttpsGate.ps1
web/README.md
web/next.config.ts
web/src/components/design/Checkout.tsx
web/src/features/booking/BookingDetailScreen.tsx
web/src/features/booking/BookingResult.tsx
web/src/features/booking/CustomerBookingScreen.tsx
web/src/features/booking/PaymentSummary.tsx
web/src/features/booking/create-booking.ts
web/src/features/booking/recovery.ts
web/src/features/screens/ConfirmScreen.tsx
web/src/lib/api/bookings.ts
web/src/lib/api/contracts.ts
web/src/lib/api/payments.ts
web/tests/backend-contract/booking-create.spec.ts
web/tests/booking-create-live/create.spec.ts
web/tests/bookings.test.ts
web/tests/payments.test.ts
```
