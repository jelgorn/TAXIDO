# ADR-004 — Card-only Booking and durable GoPay v3 operations

| Field | Value |
| --- | --- |
| type | ADR |
| status | CURRENT |
| owner | Product owner; Backend/payments and DB maintainers |
| scope | New payment methods, provider trust, durable financial operations and Booking consent |
| sources | Explicit TAXIDO-GOPAY-02 user request of 2026-11-12; [lifecycle](web-payment-intent-lifecycle.md); [V36–V39](../../backend/src/main/resources/db/migration) |
| decision | ACCEPTED product/task scope; owner confirmed Sandbox capabilities, provider verification pending, activation OFF |

## Decision

Rides are paid by card through GoPay hosted checkout only. TAXIDO has no cash payment: the API and
clients carry no payment method, and since V71 PostgreSQL accepts only CARD records. Historical DEMO
card facts remain readable and immutable.

Extend the existing PaymentIntent and Booking owners. Persist consent and leased provider work
before HTTP, use authenticated GoPay v3 status observations as financial authority, and bind one
Booking only while current authorization, owner eligibility and the original quote TTL are valid.
The worker has a narrow trusted entry point and does not impersonate a browser session.

Financial POSTs execute outside transactions. Database idempotency cannot prove exactly-once
external execution. A CREATE with no known provider ID after an ambiguous outcome requires
operational reconciliation. Capture, void and approved full refund use durable work and verified
provider states; ACCEPTED/FINISHED responses alone do not establish settlement.

GoPay v3 is required because the requested preauthorization/capture/void lifecycle is not the v4
replacement contract. Public GET notifications are hints only; private status reads remain the
authority. Browser returns and Android deep links cannot authorize payments or ride transitions.

A completed ride whose location evidence does not support it keeps its authorization in `REVIEW` without a
capture until an administrator decides or the release window elapses
([ride integrity](../product/booking-rules.md#integrita-jazdy-ride-integrity-01), V78).

## Consequences and approvals still required

With checkout OFF, new bookings are intentionally blocked.
Existing consented card work can continue reconciliation/compensation when the worker is enabled;
turning off new checkout must not abandon a possible hold or captured payment.

Quote TTL is unchanged and may expire during hosted checkout. Late authorization is voided rather
than creating a ride. Unknown provider outcomes remain visible until reconciled; no replacement
payment, blind retry, synthetic earnings or automatic driver payout is permitted.

The owner confirmed Sandbox v3/preauthorization/capture/void capability on 2026-11-14. Real Sandbox
verification and secure public HTTPS endpoints remain external gates. Production checkout, commercial earnings/commission/payout
terms, physical-device verification and visual approval require separate evidence/decisions.
