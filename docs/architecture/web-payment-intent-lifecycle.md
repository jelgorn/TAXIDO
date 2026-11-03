# WEB-PAY-01A — Payment intent before Booking

Baseline: `5b32eece480e375773f3cab0e40dd80eac65d6fb`, branch `dev`. This decision supersedes WEB-PAY-01's creation of SEARCHING Bookings before authorization. No real money moves.

## Root cause and resulting behavior

WEB-PAY-01 inserted CARD Booking and its payment record before asking the demo adapter. REJECTED/UNKNOWN therefore became real SEARCHING rows, blocked later by dispatch. New CARD requests now persist an independent PaymentIntent first. Only a durable successful server authorization permits the Booking transaction. REJECTED, UNKNOWN, PENDING_AUTHORIZATION and EXPIRED have no Booking ID. CASH keeps the existing explicit `/bookings` flow.

## Data model and migrations

V28 and all older migrations remain unchanged. V29 adds `payment_intent`, immutable `payment_intent_event`, nullable unique Booking/PaymentRecord bindings, the exact quote/owner/tariff/amount/currency/expiry composite foreign key and deferred receipt/binding checks. No route/contact snapshot is duplicated. Intents use UUID identity, owner, quote, CARD/DEMO, amount/currency from the locked server quote, status, creation/expiry/authorization times, optional Booking ID, SHA-256 idempotency identity, immutable adapter reference, revision and a short claim lease.

A quote has at most one intent, an owner/key identifies one exact request, and an intent binds at most one Booking/payment record. A failed attempt requires a newly calculated and explicitly accepted quote for a new CARD attempt. Caller fields for owner, amount, currency, outcome, status or method are rejected by strict request decoding. Client-proposed UUID conveys identity only, never authority.

Events have contiguous unique revisions, immutable owner/reference, constrained operation/outcome/status combinations, one AUTHORIZE_STARTED and one BOOKING_CREATED maximum. Deferred checks require CREATE and current receipts, successful authorization proof and exact mutual Booking/payment binding. New CARD cannot be directly inserted without a successful bound intent, including by the runtime DB role. Booking time must be after authorization and before quote expiry.

V30 adds a default-disabled retention policy, immutable batch audit and one bounded SECURITY DEFINER cleanup entry point. The runtime role can read policy, cannot enable it, cannot delete intents/events, cannot rewrite receipts, and cannot write the legacy registry or batch audit. Only narrow lifecycle columns are writable. The definer has a fixed search path and no PUBLIC execute privilege.

The Booking-bound record's `authorizedAt` denotes recognition/import of the already successful authorization at binding time (`INTENT_BINDING` source, original adapter reference). The actual earlier authorization timestamp remains in the immutable intent receipt. This preserves V28's existing `authorized_at >= payment_record.created_at` invariant without changing V28 or calling the adapter again.

## State machine

| From | Allowed transition | Meaning |
| --- | --- | --- |
| PENDING_AUTHORIZATION | UNKNOWN | Durable claim before external authorization starts |
| PENDING_AUTHORIZATION | EXPIRED | Quote expired before any authorization |
| UNKNOWN | UNKNOWN | Unknown response or explicit reconciliation claim/result |
| UNKNOWN | AUTHORIZED | Successful response, quote still fresh |
| UNKNOWN | REJECTED | Explicit server rejection |
| UNKNOWN | EXPIRED | Successful response arrived after expiry; proof retained |
| AUTHORIZED | BOOKING_CREATED | Atomic Booking, payment binding and receipt commit |
| AUTHORIZED | EXPIRED | Binding recovery found an expired quote; proof retained |

REJECTED, EXPIRED and BOOKING_CREATED are terminal intent states. UNKNOWN does not become EXPIRED just because time passes: an unresolved provider result requires reconciliation. Successful authorization after expiry never consumes the stale quote.

## Transactions, races and recovery

1. Validate live CUSTOMER, profile/contact and fresh owned quote; lock Account then Quote, reject consumed quotes, enforce 30 intents/account/minute. Commit PENDING_AUTHORIZATION + CREATE before touching the adapter.
2. In a short transaction lock Account/Intent, revalidate authority and quote, write UNKNOWN + unique AUTHORIZE_STARTED and a 30-second claim UUID. Commit.
3. Call server demo adapter with immutable reference **outside a database transaction**. Exceptions/null mean UNKNOWN. A repeated create never calls AUTHORIZE again.
4. In a new transaction revalidate live session/owner and the claim UUID. Persist outcome and immutable result receipt. A stale reply cannot overwrite a newer reconciliation claim. If logout/database failure intervenes, the durable UNKNOWN is recovered with the same reference.
5. Only AUTHORIZED enters a separate Booking transaction: Account/Intent/Quote, existing Booking creation validations, SEARCHING Booking + stops + audit + creation receipt, imported authorized PaymentRecord, intent binding + BOOKING_CREATED receipt. Commit all or none.

A failed binding rolls back Booking writes while retaining the earlier AUTHORIZED proof. Explicit replay retries binding only, with the same intent. Expiry is checked again; AUTHORIZED then becomes EXPIRED without creating a Booking. Generic read failure remains uncertain. Recovery never infers absence from an unavailable GET.

Account locks serialize competing requests from the same owner. Unique quote/request/binding constraints and deferred audit checks close duplicate/parallel races. Reconciliation is explicit, uses the original adapter reference, distinct persisted request keys and the claim lease; it does not call AUTHORIZE. It is limited to 30 started reconciliations/account/minute. A process death after the authorization claim leaves UNKNOWN; after the lease, reconciliation resolves the reference. There is no automatic second authorization.

## REST and web

- `POST /api/v1/payment-intents`: `{intentId, quoteId}`, one Idempotency-Key, CUSTOMER, 200 current intent with no-store and Location.
- `GET /api/v1/payment-intents/{id}`: owner-scoped read; foreign/missing returns 404; no mutation.
- `POST /api/v1/payment-intents/{id}/reconcile`: `{}`, CUSTOMER, one key, explicit reconciliation/binding recovery.
- New direct CARD `/bookings` requests return CARD_INTENT_REQUIRED. Existing completed legacy creation receipts remain replayable under the existing demo capability policy.
- Backend-only ADMIN `GET /api/v1/admin/demo-payment-intents/backlog` and `POST .../cleanup`. No admin rewrite is exposed by Next.

All mutation routes retain live session validation and existing web CSRF. Next rewrites and the shared client's idempotency allowlist include only exact customer intent routes. No client outcome switch, card entry, fake bank/3DS page or real PSP integration exists.

The per-tab account-scoped journal durably records intent UUID and original key **before POST**. Lost responses/reload use the known intent GET, without searching ride lists or auto-replaying mutations. UNKNOWN says verification is pending and no driver is being searched; explicit reconciliation is offered. AUTHORIZED offers binding replay. PENDING can explicitly replay its original request to claim authorization once. REJECTED/EXPIRED show no Booking ID and allow a new independent selection/quote after explicit journal finish. Confirmed Booking still requires a validated fresh Booking GET and price digest. Delayed responses are discarded on logout/account switch. Legacy journals without intent UUID keep their old Booking recovery path. The existing 24-hour journal horizon/tombstone behavior remains.

`/moje-jazdy` continues to query Bookings only. Failed new payment attempts cannot appear as rides because they have no Booking. Existing historical failed CARD rides are not hidden or deleted.

## Retention and operational metrics

Cleanup is OFF by default and no scheduler was added. Enabling requires a database-owner-approved row in `payment_intent_retention_policy`: `enabled`, nonempty `approval_reference`, `retain_days` (7–3650, default 7), `batch_size` (1–100, default 50). Application/admin HTTP cannot change this configuration. Production demo policy still rejects demo operations regardless of this row.

The approved ADMIN POST executes exactly one batch, requires a live ACTIVE ADMIN session in both application and SQL, and a hashed request key. A policy-row lock serializes batches; same actor/key returns the same batch ID/count. Oldest candidates use LIMIT and FOR UPDATE SKIP LOCKED. Eligibility is **all** of: CARD/DEMO intent, REJECTED/EXPIRED, no Booking, no payment record, no successful authorization timestamp, no outstanding claim, expiry older than the approved cutoff. Events and intent are removed atomically, and an immutable batch receipt retains approval reference, actor, cutoff, count and selected UUIDs. Audit failure rolls the transaction back. Retries keep the batch receipt.

UNKNOWN, PENDING, AUTHORIZED, BOOKING_CREATED and EXPIRED with successful authorization proof are never cleanup candidates. Financial records/bindings remain subject to a separate approved financial retention policy; this change does not delete them. No partitioning or archive infrastructure is introduced.

The minimum seven days **after quote expiry** exceeds the supported 24-hour browser recovery horizon. Before changing either horizon, preserve this ordering. After approved deletion beyond the horizon, intent GET returns 404 and stale expired quote cannot recreate a Booking. Audit stores minimal batch identity, not a second full financial snapshot.

Backlog endpoint returns count and oldest creation timestamp per status, including pending, UNKNOWN and EXPIRED when present (missing status = zero). Operators should track count, age of oldest UNKNOWN/PENDING, closed eligible backlog, and batch removed counts/age from cleanup audit. Pending intents abandoned before authorization are retained for investigation; explicit original POST can close them as EXPIRED. There is deliberately no blind UNKNOWN/pending reaper. With cleanup OFF, backlog requires operational review; this is not a claim of zero database growth.

## Historical compatibility and dispatch

V29 copies only IDs of actual pre-migration CARD Bookings to a read-only legacy registry. It does not modify Booking snapshots, statuses, payment values or events. Existing rejected/UNKNOWN CARD can continue through supported administrative reconciliation/authorization, cancellation, expiry and recovery rules. No direct status repair or DELETE is introduced. Migration tests preserve V28 rejected, UNKNOWN and authorized CARD financial rows byte-for-byte apart from new nullable columns, then exercise supported cancellation.

Dispatch algorithm is unchanged. The new Booking does not exist before authorization, so offers/reservations cannot be attached to failed attempts. A successful bound Booking uses existing authorized-payment readiness checks. CASH readiness and legacy CARD blocks remain. Existing settlement stays explicit ADMIN demo-only and idempotent.

## Verification

Verified 2026-11-03 against disposable PostgreSQL 17.11 containers. Final results:

| Check | Result |
| --- | --- |
| Selected backend tests, 16 classes | **892 passed**, zero failures/errors/skips in final per-class reports |
| Web unit tests | **200 passed** |
| Browser contract suite | **143 passed** (142 final-suite cases plus the corrected-origin proxy case rerun separately) |
| Real HTTPS demo gate | **4 passed**: CASH full lifecycle/settlement/history/new session; CARD same; REJECTED lost response/reload; UNKNOWN lost response/reload/reconciliation |
| Next production build, TypeScript, ESLint | PASS |
| V28 checksum/content unchanged | PASS |
| Scoped whitespace/diff check | PASS |

Backend classes: BookingCreationIntegrationTest (68), RuntimeLeastPrivilegeIntegrationTest (86), ModuleBoundaryTest (14), RideCompletionIntegrationTest (93), BookingStateIntegrationTest (43), BookingReceiptIntegrityIntegrationTest (53), DemoPaymentPolicyTest (2), PaymentStatusTest (2), HistoricalClosureIntegrityIntegrationTest (101), DispatchOffersIntegrationTest (70), DispatchAcceptanceIntegrationTest (74), RideRecoveryIntegrationTest (129), AdminDispatchOfferIntegrationTest (80), AdminDispatchReadIntegrationTest (43), BookingFulfillmentIntegrationTest (32), CustomerDispatchDriverHttpLifecycleIntegrationTest (2). Counts are unique cases across the selected classes, not a claim that the entire repository suite ran.

Reproduce backend checks from `backend` using `mvnw.cmd -q -Dtest=<comma-separated classes above> -DargLine=-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-pay-java test`. The ASCII temporary directory is a Windows testcontainer runtime accommodation. Existing suites were retained; migration expectations now target V30. Historical snapshot checks explicitly account for the new NULL column while continuing to compare every pre-existing value and reject unexpected backfills. The logout-during-adapter test uses the existing live-session boundary's 403 response contract.

Web: `npm test`, `npm run typecheck`, `npm run lint`, `npm run build`, then `npx playwright test --config=playwright.spring.config.ts` against a production Next server built with backend enabled and `TAXIDO_BACKEND_ORIGIN=http://127.0.0.1:8081` (the proxy fixture binds that port). The initial proxy failures were test-build origin mismatches, corrected without changing its assertions. CARD contract failures found the shared client's missing intent idempotency allowlist and were fixed there.

HTTPS: `ops/staging/Run-NextHttpsGate.ps1 -ConfirmIsolated -DemoPayments -PrivateDirectory <new private ASCII path> -Node <Node 24 executable> -Nginx <nginx executable>`. On this Windows workspace, invoke through an ASCII drive alias to avoid the known Turbopack Unicode path issue. Final marker: `HTTPS_BOOKING_CREATE_SPRING_E2E_PASS`. The certificate is isolated/self-signed; public PKI was not verified. Test-only outcome switches and lost-response injection exist solely in backend test fixtures behind explicit isolated HTTPS configuration and a private control key; no production client can select outcomes.

Tests cover CASH, success/rejection/unknown, durable receipts, lost response, duplicate and parallel create, exactly-one binding/adapter execution, authorization outside transaction, failed binding recovery, quote expiry before/after authorization, sessions/CSRF/ownership, production denial, dispatch, legacy migration, immutable audit, runtime least privilege, retention default-off/age/eligibility/batch/replay, checkout/history and real HTTPS nginx → Next → Spring → PostgreSQL.

## Production limits

This is an isolated DEMO system, not production card processing. Existing DemoPaymentPolicy remains fail-closed outside explicit demo/UAT profiles and private enablement; prod and mixed prod profiles cannot authorize demo cards. No real money or card data is handled.

A future PSP needs durable idempotent reference mapping and provider timeouts, authenticated callbacks/reconciliation, signed amounts, cancellation/void/reversal receipts, and operational handling of late success after quote expiry. Proposed void flow: retain authorization proof, queue an idempotent void request keyed to its original provider reference in its own transaction, perform external call outside DB transaction, then persist result/unknown and reconcile until terminal. **Void/reversal is not implemented.** Such expired successful authorizations are retained, not cleaned.

Legacy Booking-bound adapter operations still use the existing transaction boundaries; migrate those before introducing external PSP HTTP. Demo adapter lease and reconciliation are adequate for the isolated immediate adapter; a real PSP must define definitive provider state and callback fencing. Financial-record retention, operational alert thresholds and any cleanup activation need approved policy. No production deployment or WEB-DOC-01 work is part of this task.
