# Card-only GoPay v3 lifecycle

| Field | Value |
| --- | --- |
| type | REFERENCE |
| checked_ref_web_ux_payment_03_final | 2026-12-16 · `60762a0241516de28c579eb96ce648c832ee3963` + rozpracovaný `codex/web-color-01`. [Overenie](../STATUS.md#web-ux-payment-03-final). |
| checked_ref_web_ux_payment_03 | 2026-12-16 · `60762a0241516de28c579eb96ce648c832ee3963` + rozpracovaný `codex/web-color-01`. [Overenie](../STATUS.md#web-ux-payment-03). |
| checked_ref_pay_08 | 2026-12-12 · branch `codex/26-financial-consistency` over `d3440cc2be9b9c98894f7e6201918e34321e55bf`. [Verification](../STATUS.md#pay-08). |
| checked_ref_data_fix_01 | 2026-11-30 · `main` / `d3ec612bcc00305b51e62d684402b230009d3567` + DATA-FIX-01 WIP; authorization read semantics. [Verification](../STATUS.md#data-fix-01). |
| status | CURRENT |
| owner | Backend/payments maintainer; Web and Customer Android maintainers |
| scope | New card-only bookings, durable GoPay operations, historical payment reads |
| checked_at | 2026-11-26 |
| checked_ref | `dev` / `922305777777205a7f04eee7b667a8019c778ad7` + WIP. [DEMO-13-I](../STATUS.md#demo-13-i), [DEMO-02-PREP](../STATUS.md#demo-02-prep). |
| checked_scope | V42 controlled native checkout/recovery, general staging admission OFF and Next.js controlled payment regressions. Historical provider and Full-App runs keep their own revisions. |
| sources | [ADR-004](adr-004-card-only-gopay.md), [payments module](../../backend/src/main/java/eu/taxido/backend/payments), [V36–V40](../../backend/src/main/resources/db/migration), [verification](../STATUS.md#gopay04a), [Sandbox runbook](../operations/gopay-sandbox.md) |

## WEB-UX-PAYMENT-03-FINAL

Pred odoslaním môže zákazník upraviť trasu alebo kategóriu. Od vytvárania zámeru počas nevyriešeného pokusu klient blokuje úpravy vrátane priameho otvorenia `/jazda` a `/jazda/vyber` v relácii s identifikovaným pokusom. Zákazník sa môže vrátiť k overovaniu. Pôvodný journal, idempotencia a podmienky `checkoutResolved` zostávajú v platnosti.

Booking `EXPIRED` znamená „Nenašli sme vodiča“. Zákazník môže začať novú objednávku. Uvoľnenie rezervácie potvrdzuje finančný stav `VOIDED`, zatiaľ čo `AUTHORIZED` stále zobrazuje rezervovanú sumu. Expirácia samotného platobného zámeru má vlastný návrat do checkoutu.

## WEB-UX-PAYMENT-03

Zmena prezentácie z 15. 12. 2026 zachováva kontrakty a pravidlá obnovy z PAYMENT-02. Po výslovnom kliknutí ostane checkout otvorený, úpravy a ďalšie odoslanie sú zablokované. Pri pomalej odpovedi sa zobrazí pomoc. Návrat používa sústredený režim s logom, automatickým overením, informáciou o výpadku siete a pôvodnou bezpečnou obnovou. Časovače textov neodkladajú otvorenie brány ani prechod k objednávke.

Na detaile kartovej jazdy v stave `SEARCHING` sa zobrazí samostatný panel. Hľadanie indikuje iba aktuálny stav pri dostupnom spojení, bez neistého storna a s overeným záznamom `GOPAY / AUTHORIZED`. Web nemá údaj o aktivácii dispatch workera, kandidátoch ani o odoslanej ponuke. Stav jazdy a povolenie storna naďalej určuje Booking. Pri zmene stavu panel opustí existujúci detail automaticky cez SSE alebo REST.

Pri povolenej konfigurácii sa pre hľadanie načíta mapa cez existujúci Google loader bez Places. Google SDK dostane bod nástupu a oblasť mapy. Nepoužívajú sa dáta vodiča, ďalšie body ani čas príchodu. Zobrazenie polohy priradeného vodiča naďalej vyžaduje samostatnú voľbu. [Overenie a obmedzenia](../STATUS.md#web-ux-payment-03).

## WEB-UX-PAYMENT-02

Pred úpravou web po CREATE zobrazil sprostredkujúcu obrazovku s odkazom do GoPay. Po návrate ponúkal manuálnu kontrolu, opakovanie pôvodného pokusu a pri existujúcej objednávke odkaz do detailu. Kód považoval samotné `REJECTED` a `EXPIRED` za dostatočný dôvod na ukončenie lokálnej obnovy. Server pritom samostatne rozhoduje, či je checkout finančne uzavretý.

```mermaid
flowchart LR
  A[Checkout] --> B[Platobná obrazovka] --> C[Klik do GoPay] --> D[Kontrola a výsledok]
  D --> E[Obrazovka úspechu] --> F[Klik do detailu jazdy]
  D --> G[Samostatná chyba] --> H[Nový výber]
```

```mermaid
flowchart LR
  A[Checkout] --> B[Automatické otvorenie GoPay] --> C[Overujeme platbu]
  C -->|Overená objednávka| D[Stav existujúcej jazdy] --> E[Aktívna jazda alebo história]
  C -->|Server uzavrel neúspešný pokus| F[Checkout s pôvodnou trasou a chybou]
```

| Serverový stav | Používateľský stav |
|---|---|
| Vytvára sa zámer | Otvárame platobnú bránu (CTA od PAYMENT-03). Jedna mutácia s pôvodnou ochranou idempotencie. |
| `PENDING_AUTHORIZATION` | Overujeme platbu. Web otvorí autorizovanú GoPay URL len pri čerstvom používateľskom pokuse. Po návrate môže ponúknuť pokračovanie do tej istej platby. |
| `UNKNOWN`, `AUTHORIZED` bez objednávky a `REJECTED` alebo `EXPIRED` bez `checkoutResolved` | Overujeme platbu. Pri dlhšom čakaní sa zobrazí výzva neopakovať platbu a odkaz na pomoc. |
| `BOOKING_CREATED` s overenou autorizáciou a úspešným owner GET detailu | Automatický prechod do konkrétneho detailu. Nadpis a ďalšie akcie určuje serverový stav jazdy. |
| `REJECTED` alebo `EXPIRED` s `checkoutResolved: true` | Návrat do checkoutu. Hláška rozlišuje zamietnutie, nedokončenie a vypršanie. Zákazník znova odsúhlasí použiteľnú cenu alebo výslovne vyžiada novú. |
| `AUTHORIZED`, `CAPTURED`, `VOIDED`, `REFUNDED`, `RECONCILIATION_REQUIRED` na finančnom zázname objednávky | Sekundárne informácie v detaile. Aktívnosť, storno a dokončenie jazdy vychádzajú zo stavu Booking. |

`/platba/navrat` smeruje na checkout bez query parametrov. Web číta vlastnený intent existujúcim GET plánovačom so single-flight, backoffom, `Retry-After` a 15-minútovým oknom. Backendový worker spracúva GoPay nezávisle od stránky. Existujúce SSE a REST obnovovanie detailu riadia zmeny už vzniknutej jazdy. Klientský tok platby neodosiela automatický opakovaný POST ani požiadavku reconcile.

Pri neúspešnom pokuse sa po plnom návrate obnovuje objednávaná trasa, poradie bodov a kategória z existujúceho owner GET konkrétnej ponuky. Klient znova overí účet, ID a cenovú väzbu z journalu. Ak server už ponuku nemá, rozhranie ponúkne výslovný nový výber po finančnom uzavretí pokusu. Zobrazenie obnovených bodov používa všeobecné popisy, keď API nevrátilo pôvodný používateľský popis. Súradnice a prijatie ceny ostávajú v pamäti.

Pri úplnej strate `sessionStorage` môže zákazník otvoriť vzniknutú jazdu cez vlastnený zoznam. Web bez identifikátora nepriradí rozpracovanú autorizáciu k používateľovi podľa návratovej URL. Pri neúplnom ochrannom zápise GET ostáva použiteľná cesta cez podporu. [Overenie](../STATUS.md#web-ux-payment-02).

## Historical CLEANUP-15 delivery and verification boundary

P3 Customer CARD/recovery, P4 Driver and the V41 Full-App test repair are locally committed.
[STATUS](../STATUS.md#cleanup-15) owns their prior tested identities and distinct results; CLEANUP-15 adds no application run.
The full-app browser uses `ignoreHTTPSErrors: true`; it is not a production PKI check.
GoPay is mocked there, payment stays AUTHORIZED and CAPTURE is queued only. Live provider, physical device,
production capture, visual/release approval remain separate gates. Historical V40 A/B artifacts do not prove V41 runtime.

## Activation and product authority

### Authorization timestamps (DATA-FIX-01)

`PaymentView.authorizedAt` denotes the original server-verified authorization time, matching
the bound `PaymentIntent.authorizedAt`. For GoPay this is the first verified AUTHORIZED status
observation, not a provider-reported card-network timestamp. It can precede payment-record
`createdAt`, which denotes booking binding. The booking detail and standalone payment endpoint
use the same repository projection, including historical bound DEMO intents. Legacy records
without an intent retain their own authorization time; an unauthorized record still returns null.
Settlement must remain at or after both creation and authorization.

Storage is unchanged: `payment_record.authorized_at` and its AUTHORIZE event still record local
recognition at binding, preserving V28/V37 checks and immutable receipts. The original time is
read from `payment_intent.authorized_at`; no migration, historical UPDATE or financial operation
is needed. The historical WEB-PAY-02 description below refers to that stored recognition time.

### Existing activation boundary

TAXIDO-GOPAY-02 explicitly removes CASH for every new Booking. The application rejects it
with `409 CASH_NOT_SUPPORTED`; V36 rejects new CASH inserts even for the migration role and
freezes existing CASH rows. Exact committed receipt replay and owned history reads remain.
Historical CASH, DEMO receipts, audits and earnings are never reclassified as real card money.

DRV-REAL-01 originally retained a disabled CASH button. The owner’s WEB-UX02 direction removes
unsupported payment choices from the current customer presentation. No new CASH handler,
capability or booking/payment request exists; historical CASH reads/recovery remain intact.

### FULL-APP-E2E-01: controlled CARD test boundary

The shared HTTPS/browser/APK test uses the existing PaymentIntent, GoPayLifecycle and Booking
services with `GoPayTestConfiguration` on the **test classpath only**. The explicit
`-FullAppE2e` launcher creates a fresh PostGIS DB and loopback Routes and Matrix HTTP fixtures; the only
authorization control is authenticated by a generated private fixture key. No production
frontend, runtime property or schema capability is added to bypass checkout guards.

The real customer UI obtains/accepts an owned synthetic Google Routes quote and creates a CARD intent. Reload
and explicit original replay retain its ID, quote and idempotency key. A protected test
control then calls the existing worker against the controlled provider until it creates the
Booking through the standard verified-authorization binding. The existing browser GET
recovery validates the result. No hosted URL is opened and no client URL validator is relaxed.
The runtime labels its HTTP responses `CONTROLLED_AUTHORIZATION_NOT_LIVE_GOPAY`.

Automatic SYSTEM dispatch, native Driver commands and browser detail/history share that one
Spring/DB instance. The test verifies one Booking, intent, accepted offer and reservation;
one CREATE/ASSIGN/ARRIVE/START/COMPLETE audit each; and release of capacity. After COMPLETE,
the payment remains **controlled AUTHORIZED**, with one READY CAPTURE operation. The worker
is not scheduled and no CAPTURE/VOID/REFUND is executed, including by the controlled provider.
This is not real GoPay PAID/CAPTURED or Sandbox scenario B. [Results](../STATUS.md#full-app-e2e-01).

### WEB-SEC-01: proposed isolated CASH workflow (not activated)

**SUPERSEDED by the owner's FULL-APP-E2E-01 direction on 2026-11-18: do not implement
CASH-LOCAL-01. New CASH remains forbidden.** The proposal below is retained as historical
context, not an active implementation task or activation authority.

Checked against the WIP on 2026-11-18. New CASH is currently **unsupported**, beyond the
disabled button: `BookingCreation.create` returns for CASH, `BookingService.create` rejects
it, V36 rejects inserts and freezes old CASH, `PaymentService.created` rejects the old
creation path, and booking/dispatch eligibility SQL admits only verified GoPay CARD.
Removing the frontend guard alone cannot produce a valid dispatched ride.

The earlier **CASH-LOCAL-01** proposal was limited to a fresh disposable local
database, loopback Spring/Next/OSRM and the existing Driver APK:

1. Add a default-OFF CASH capability restricted to the isolated local/test instance. A new
   Flyway migration must preserve V1–V40 checksums and frozen `legacy_cash_booking` rows,
   and require an operator-provisioned database capability that the runtime role cannot
   create or enable. Production and the preserved V40 financial database remain disabled.
2. Permit the existing owned quote → Booking transaction only when both local capability
   checks pass. Preserve customer/profile validation, quote TTL and single use, amount
   snapshot, account-scoped idempotency, audit and transaction boundaries. Do not create a
   GoPay intent or financial operation. `PaymentSummary` can use the existing NONE/UNRECORDED
   owner-read fallback; CASH completion must not claim PAID or create DEMO earnings.
3. Extend the established booking/payment eligibility relation to explicitly admitted local
   CASH bookings, including automatic discovery, acceptance and search expiry. Preserve
   the normal SYSTEM offer, ownership, GPS freshness, capacity and lifecycle constraints.
   Existing legacy CASH records remain read-only and ineligible for new dispatch.
4. Advertise `cash=true` only for that isolated capability. Bind the existing checkout button
   to `BookingCreation` and `bookingApi.create` using the original durable quote/method/key
   journal; retain GET reconciliation and explicit original retry. Keep CARD/GoPay closed.
5. Extend the isolated HTTPS browser/APK runner to execute a new CASH booking through
   real OSRM, SYSTEM dispatch, Android ACCEPT/ARRIVE/START/COMPLETE, then browser detail
   and history. Assert one booking/assignment/terminal transition, no financial operations,
   duplicate-request safety, ownership and restart/network recovery. No SQL assignment,
   imported completed row or simulated UI can serve as evidence for this new workflow.

WEB-SEC-01 implements none of this activation. Its historical browser data is an explicit
pre-V36 import in a disposable DB, used only to verify current owner reads and presentation.
It does not prove a new CASH booking or a Customer → Driver completed ride.

Checkout remains **OFF**. The owner confirmed Sandbox v3/preauthorization/capture/void support on
2026-11-14; actual provider capability and public HTTPS callbacks remain unverified. `/api/v1/payments/methods`
returns `cash=false`, `provider=GOPAY`, and `card=false` by default. Explicit Sandbox checkout
also requires enabled transport, enabled worker, confirmed v3 capabilities and a verification
reference. Production checkout is rejected by configuration in this task. Syntax validation or
a verification-reference string does not prove delivery, live verification or commercial approval.

Implementation, activation and test results are distinct. Local controlled providers exercise
real PostgreSQL/HTTP/application guards. Real Sandbox TLS/OAuth/GoID preflight passed again on 2026-11-15;
financial E2E remains blocked by undeployed/unverified public HTTPS callbacks and deployment approval.
No production readiness, physical-device or visual approval follows from local checks.

## Durable ownership and persistence

### DEMO-13-I — historical V42 admission for native checkout

V46 stores the approval and cumulative reservation in PostgreSQL. Use the current native admission contract in the [GoPay Sandbox runbook](../operations/gopay-sandbox.md#demo-13-i-native-admission).

The general Sandbox transport and worker settings do not grant new Customer checkout. Configure a private
approval file through `TAXIDO_GOPAY_NATIVE_ADMISSION_FILE` for that purpose. It is exclusive with A/B
journals and the existing specific approved quote option. The authenticated account, current approval
window and count determine the CARD capability. On a new CREATE the server locks the account and quote,
checks the exact EUR charge against the configured cap and rejects any unresolved checkout without a
Booking for that account. The same key and intent/quote pair replay their persisted result. Operation and
quote uniqueness still apply. The durable CREATE records the approval reference and file hash.

The owner intent response adds `providerState` and `checkoutResolved`. Terminal intent status alone
cannot establish that the hold was released. An expired authorization remains unresolved until verified
VOID, and UNKNOWN without a provider ID remains blocked. A confirmed Booking is followed by an owner
Booking GET. The Android detail uses the existing `BookingView.payment` projection and validates the
booking, method, amount and currency before rendering a payment state.

Removing the private file or reaching its closing time closes new admission. Keep binding, status,
notification and compensation available for existing consent. See the [runbook](../operations/gopay-sandbox.md#demo-13-i-native-admission)
and [verification](../STATUS.md#demo-13-i).

`PaymentIntent` remains the booking consent owner. V36–V39 add provider snapshots, leased
operations, verified observations, callback coalescing, reconciliation request identities and
append-only revision audit. New intents use mode GOPAY and generated integer EUR cents.
Owner, quote, tariff, order reference (the intent UUID), environment, merchant and amount are
immutable. V40 places pg_temp last in the privileged audit function search_path. The CREATE
payload includes only the mandatory payer e-mail obtained through IdentityAccountAccess while
the owner is locked; it is never accepted from the payment request or logged. Provider numeric IDs remain separate from internal UUIDs. Historical DEMO is read-only.

Customer requests lock the identity account, quote and intent before committing CREATE work.
Workers lock account → bound Booking (when present) → intent → provider → operation. A worker
claims at most 16 operations per pass with a 90-second UUID lease; observations and updates
require the current unexpired lease. Network operations run outside PostgreSQL transactions.
Runtime grants cannot rewrite receipts, observations, audits or provider financial facts.
Financial facts require corresponding leased observations and eligible persisted ride state.

There is one established Booking creation path. The worker calls its trusted authorized-intent
entry point without impersonating a browser/session. Creation atomically revalidates active
CUSTOMER, contact, immutable accepted quote/TTL, current authenticated AUTHORIZED proof and
uniqueness, then writes Booking/stops/receipt/payment/audit and binds the intent exactly once.
Direct new `POST /bookings` CARD cannot bypass an intent. The worker's internal receipt key is
the intent UUID; client intent request keys retain their own account-scoped identity.

Quote TTL is unchanged: owned quotes default to PT5M; public estimates have their existing
separate TTL. Tests may explicitly select PT90S. Hosted checkout does not extend quote validity.

## First authorization/void boundary (GOPAY-04A)

Historical only. New quotes through this retired preset are blocked under #69.

Scenario A does not require a Driver ride or Matrix: a genuine OSRM route may feed QuoteService
and the unchanged calculator; verified authorization binds SEARCHING through BookingService,
then the authenticated owner cancels and the payment worker verifies void. Automatic dispatch
and offers can remain OFF without a new booking contract or forced offer. OSRM alone does not
enable the full Driver completion scenarios. Isolated OSRM and the selected route passed local
verification against real OpenStreetMap data. Application coverage approval is pending.

The [OSRM/coverage/route/tariff proposal](../operations/gopay-sandbox.md#gopay-04a-isolated-local-osrm-proposal-and-scenario-a-approval-gates)
records the measured route and draft tariff. The authenticated server quote determines the payable
amount after tariff approval. Scenario A and financial provider operations remain NOT_RUN.

For a financial test, closing NEW checkout at ingress must retain owned status, notifications,
customer cancel and the private operator/worker path. Do not switch off the backend checkout flag
while an accepted intent still needs normal binding: BookingService currently checks that capability.
The reviewed ops marker closes new ingress without changing accepted consent or restarting Spring.
Financial timer expiry retains services for operator review; manual stop requires drained customer
requests and a read-only quiescence audit. UNKNOWN/REVIEW/unavailable evidence blocks stop.
An unsigned notification count is not proof of genuine GoPay delivery; delivery evidence is a
separate real gate, and polling success alone cannot yield Scenario A PASS.

## States, settlement and compensation

| Trigger or observation | Persisted action |
| --- | --- |
| Accepted owned quote | PENDING_AUTHORIZATION + durable CREATE; no Booking or dispatch |
| CREATE claimed before HTTP | UNKNOWN committed before POST; stable merchant order UUID |
| Valid create response | Save numeric provider ID and allowlisted hosted URL; queue authenticated STATUS |
| STATUS AUTHORIZED, quote/customer eligible | AUTHORIZED proof, then one Booking + GOPAY AUTHORIZED receipt |
| Pending provider state | UNKNOWN and bounded safe STATUS polling. Booking waits for verified AUTHORIZED. |
| CANCELED / TIMEOUTED before binding | REJECTED; retain request identity and audit |
| Late AUTHORIZED or eligibility invalidation | EXPIRED + durable VOID; no Booking from expired quote |
| Persisted COMPLETED | Atomically enqueue full immutable-fare CAPTURE |
| Verified PAID after eligible capture | CAPTURED receipt with settledAt. An existing Sandbox earning snapshot can project CONFIRMED. |
| CANCELLED / EXPIRED / ABORTED with eligible authorization | Atomically enqueue one logical VOID. A verified CANCELED observation establishes VOIDED. |
| Terminal booking with a pending CAPTURE or observed PAID | Existing captured receipt stays authoritative. Otherwise payment remains in REVIEW. The enqueue and worker guards prevent a competing VOID. |
| Approved ADMIN full refund of captured completed fare | Durable REFUND; only verified REFUNDED establishes full refund |
| ACCEPTED / FINISHED operation reply | Never settlement proof; status inquiry still required |
| Financial timeout or unresolved reply | POSSIBLY_SENT. The original mutation enters UNKNOWN if STATUS can use a bound provider ID, or REVIEW if CREATE has no ID. |
| Unexpected PAID, partial refund or unresolved CREATE without provider ID | REVIEW; operator reconciliation required |

### TXD-005/006 durable recovery

- The operation retains its ID, intent, key, amount, and audit history. READY acquires a 90-second
  lease and becomes IN_FLIGHT before provider I/O. Only the leased attempt can commit evidence.
  The worker keeps account → booking (if any) → intent → provider → operation lock order. HTTP runs after the claim commits.
- NOT_SENT requires proof that the financial POST was never started. Local validation is final
  for that attempt. OAuth failure or an unsuccessful prerequisite STATUS permits up to three
  claims for the same operation, with 3- and 6-second delays. Eligibility and admission are checked
  afresh. A preflight retry uses the original CREATE consent and records AUTHORIZE_STARTED once.
- When the active CREATE claim proves NOT_SENT and local validation fails or three claims are
  exhausted, an unbound UNKNOWN intent becomes REJECTED and the original operation becomes FAILED
  with NOT_SENT and the failure reason. The same transaction records the local AUTHORIZE_RESULT
  and operation audit. Checkout recovery clears and staging drain treats the operation as terminal.
  The provider binding and observation remain absent, and the financial reservation stays consumed.
- A transport failure once the mutation exchange begins, a malformed or lost reply, an
  inconclusive receipt, or an expired mutation lease is POSSIBLY_SENT. A failed status read
  after a completed mutation exchange does not change this certainty. CAPTURE, VOID and the
  existing full REFUND recover via authenticated reads. A confirmed matching observation closes
  the original UNKNOWN or REVIEW; duplicate reads do not create a second settlement.
- STATUS has six automatic claims per recovery episode, with 3, 6, 12, 24 and 30-second delays and
  a three-minute persisted deadline. PostgreSQL time drives due scheduling, the deadline and the
  lease. A claim reserves 24 seconds for OAuth and up to two safe GET exchanges. A read already in
  flight is fenced by its existing lease. A successfully closed
  episode releases its budget. Failed booking binding retains that budget and a later attempt first
  requires fresh AUTHORIZED proof. The values suit the 3/8-second transport limits and controlled
  DEMO. They are local policy values and carry no provider SLA.
- On STATUS exhaustion, REVIEW records a reason and stops due polling. A known-ID notification can
  schedule a single authenticated read from REVIEW (coalesced by payment and minute). An ADMIN
  evidence submission can also schedule one read, subject to the private admission policy.
  Both share the existing STATUS operation, and an inconclusive probe returns to REVIEW with the
  original automatic budget. A verified late AUTHORIZED after expiry uses the existing VOID path.
- GoPay v3 STATUS requires a payment ID. The stable UUID order number is verified in the response,
  along with ID, environment, merchant, amount and EUR. When a CREATE response is lost, the
  unbound callback ID alone cannot correlate the operation. Authorized reconciliation uses the
  merchant records or GoPay support to obtain a candidate ID. See the [operator runbook](../operations/gopay-sandbox.md#txd-005006-operator-recovery).

### PAY-08 confirmed settlement and STATUS replay

The worker locks account → booking (if any) → intent → provider → current operation → receipt
when applying a response or technical failure. A live lease and matching token fence finalization.
An authenticated observation may resolve the original UNKNOWN or eligible REVIEW mutation. An
IN_FLIGHT mutation retains its own lease. Its worker finishes that claim when the durable fact
already confirms its effect.

| From | To | Authority |
| --- | --- | --- |
| UNSETTLED | AUTHORIZED | Binding to the intent with verified AUTHORIZED proof and unchanged fare |
| AUTHORIZED | RECONCILIATION_REQUIRED | Initial indeterminate mutation when neither capture nor void is confirmed |
| AUTHORIZED or RECONCILIATION_REQUIRED without settledAt | CAPTURED | Verified PAID, original CAPTURE and COMPLETED booking |
| AUTHORIZED or RECONCILIATION_REQUIRED without settledAt | VOIDED | Verified CANCELED, original eligible VOID and no capture |
| CAPTURED or legacy RECONCILIATION_REQUIRED with settledAt | REFUNDED | Verified REFUNDED for the existing approved full REFUND. The original capture event and settledAt remain. |
| Legacy RECONCILIATION_REQUIRED with settledAt | CAPTURED | Stored captured fact and original CAPTURE event support a one-time projection repair while processing a fenced result |

CAPTURED keeps its financial status through uncertain REFUND. UNKNOWN and REVIEW remain visible
through operation state and receipt reconciliation. VOIDED and REFUNDED are terminal receipt
states. Matching replays can record a new observation without a receipt revision. Older states
incompatible with confirmed facts are retained as observations while the trusted financial
projection stays in place. CANCELED after capture, or PAID/refund evidence after void, records
REVIEW. External refund projection remains [#28](https://github.com/jelgorn/TAXIDO/issues/28).

CAPTURE, VOID and REFUND use the original mutation UUID as `payment_event.adapter_reference`
and SHA-256 of `operation:mutation UUID` as `key_hash`, even when STATUS delivers the first
definitive result. The reusable STATUS UUID identifies the read operation, its lease token
identifies an attempt, and the observation UUID identifies the immutable response. Receipt
revision orders projection changes. Historical STATUS-keyed financial events retain their UUID,
key and reference. Repair of a regressed legacy capture appends RECONCILE/CAPTURED with a
payment-scoped key and the original CAPTURE reference, preserving one logical capture effect.
Observation, provider fact, receipt revision, payment event and claim completion commit together.
See the [local acceptance evidence](../STATUS.md#pay-08).

The capture deadline conservatively uses intent creation + four days, based on the documented
[preauthorization window](https://help.gopay.com/en/articles/16847057-pre-authorised-payments).
Holds within six hours of that deadline, unknown creates, stuck authorizations, oldest pending
age and pending financial operations have aggregate metrics. Operators must act before expiry;
this is no promise that any ride/provider will remain capturable indefinitely.

Refund policy in this task permits one full captured-fare refund only. It requires current ADMIN,
a business approval reference, a stable request key, completed Booking, matching currency and
verified captured funds. No customer refund route, partial-fare policy, commercial commission,
EARN-01 synthetic accrual or driver payout is enabled. `DemoCommissionPolicy.enabled()` is false.

## API and notification contracts

All private responses use no-store. Existing web cookie/CSRF, bearer, ownership, role and
session rotation boundaries remain; no general public payment mutation is introduced.

| Route | Contract |
| --- | --- |
| GET `/api/v1/payments/methods` | `{cash,card,provider}` capability; no user-supplied activation |
| POST `/api/v1/payment-intents` | `{intentId,quoteId}` + Idempotency-Key; 200 persisted snapshot, asynchronous work |
| GET `/api/v1/payment-intents/{id}` | Owned DB snapshot, no provider POST |
| POST `/api/v1/payment-intents/{id}/reconcile` | `{}` + owned request key; bounded 30/min admission; schedules status only |
| GET `/api/v1/bookings/{id}/payment` | Owned historical or GOPAY receipt; real states distinct from DEMO |
| POST `/api/v1/admin/bookings/{id}/refund` | `{approvalReference}` + Idempotency-Key; 202 operation receipt |
| GET `/api/v1/admin/payments/gopay/backlog` | ADMIN aggregate operation backlog and expiring holds |
| GET `/api/v1/admin/payments/gopay/intents/{id}` | ADMIN sanitized state, timestamps, cents, observation/notification counts and unresolved operation IDs/reasons |
| POST `/api/v1/admin/payments/gopay/operations/{id}/review` | ADMIN evidence request using an Idempotency-Key. 202 while queued, 200 on replay after the observation is recorded or verification fails. |
| GET `/api/v1/payments/gopay/notifications?id=...` | Exact public v3 hint receiver; schedules status and returns 200 without business proof |

Intent/receipt projections include `environment` (SANDBOX/PRODUCTION for GOPAY, null for historical
DEMO/NONE). Intent includes nullable validated `gwUrl`. Clients clearly label Sandbox. NONE/CASH
means unrecorded historical payment, never a new checkout method or collection confirmation.

The [official v3 notification contract](https://doc.gopay.com/) is a GET with numeric `id`,
followed by authenticated status inquiry; it is not a signed v4 JSON webhook. This implementation
supports non-recurring payments only and rejects extra parameters, duplicate IDs, noncanonical
IDs, query >64 characters, request bodies, transfer encoding and non-GET methods (including HEAD).
Known and unknown IDs have the same acknowledgment. A constant-memory 600/min process limiter,
2-second DB transaction and per-provider/minute coalescing bound admission. A valid-looking ID
cannot create money or a Booking: all merchant/order/EUR/cents/provider-ID checks occur S2S.

Only exact callback security is public/stateless; private CSRF/session rules are unchanged.
Trusted ingress must add TLS, body/header limits and per-source/rate limits. Never authorize by
untrusted X-Forwarded-For. GoPay source-IP filtering is additional ingress defense, not financial
proof. Missed/duplicate/delayed callbacks are recovered by durable status work.

## Transport and clients

`GoPayPaymentGateway` remains the only main-source HTTP provider: fixed v3 Sandbox/production
base URLs; scoped OAuth; strict payment/receipt validation; 3-second connect/8-second request
limits. Its dedicated Apache HTTP client disables internal retries, redirects and authentication
challenges. The gateway retries safe STATUS GET once on an I/O failure or 5xx. Financial POST
replay is governed by the durable NOT_SENT rule. Boundary errors are redacted.
The packaged transport probe runs under Java 21 with the gateway and Apache client loaded from the
executable JAR. It counts loopback POSTs after dropped and stalled responses, redirects,
authentication challenges and 503. It also checks connection refusal. The staging service uses
`java -jar` and the preflight rejects ambient JVM option overrides.
No PAN, CVV, OAuth token/secret or raw sensitive provider payload is persisted or logged.

Web uses its existing account-scoped same-tab journal. It saves intent/key before POST, opens only
the validated hosted URL, then independently GETs on recovery/focus/return and polls only while
visible (bounded foreground interval). No return query parameter authorizes anything. New checkout
has one card action or a localized unavailable state; legacy CASH recovery can only replay its
original request. Owner/generation guards discard delayed responses after account switches.

Customer Android registers typed requests in MobileHttpApi/AuthRepository. New commands save
schema-2 CARD recovery ciphertext before POST; schema-1 legacy CASH remains readable. AES-GCM,
AAD, Keystore/session/file identities and independent APK ownership are unchanged. Chrome Custom
Tabs (AndroidX Browser 1.10.0) opens only the validated environment URL. Foreground return and
bounded resumed polling independently read the owned server status; no WebView or deep-link success.
Historical CARD/CASH detail/list labels are accurate. No local Booking construction is authority.

Configuration, real Sandbox execution, operational reconciliation and rollback are in the
[Sandbox runbook](../operations/gopay-sandbox.md). Gate results/source identity belong to
[STATUS](../STATUS.md#gopay03), implementation/activation to [FEATURE_MATRIX](../FEATURE_MATRIX.md#t5).

<a id="legacy-intent-retention-v52"></a>
## Legacy DEMO intent retention (DATA-FIX-03A)

[V52](../../backend/src/main/resources/db/migration/V52__restrict_legacy_payment_intent_cleanup.sql) narrows the existing database cleanup function. The ADMIN routes are `GET /api/v1/admin/payment-intents/backlog` and `POST /api/v1/admin/payment-intents/cleanup`. The POST accepts `{}` and one Idempotency-Key. It requires an active ADMIN and a current session. The database policy stays **OFF** by default. The owner approved a seven-day minimum after expiry for this legacy scope. The existing policy still requires a separate approval reference to enable execution and defaults to 50 rows per batch with a maximum of 100.

V52 filters for `mode='DEMO'`, no authorization or claim, and an expiry strictly before the policy cutoff. It requires a contiguous receipt sequence from `CREATE`, the intent's owner and adapter reference on every event, and nondecreasing event times. An unauthorised expiry requires `EXPIRE` in revision 1 at or after the quote expiry. A rejection must end in a matching authorization or reconcile result with outcome `REJECTED`. Results match the immediately preceding attempt by operation and key. Legacy reconciliation can follow a recorded `UNKNOWN` outcome or take over an outstanding attempt after its 30-second claim expires. A final rejection closes recovery for the same adapter reference. Ambiguous or damaged histories stay intact.

Any booking for the intent or its quote, bound payment record, GoPay payment, reconciliation request, or sandbox approval for the intent or its quote excludes it. The GoPay payment parent covers operation, observation, audit and financial reservation dependencies. The quote remains available as a separate pricing record.

The SQL entry point requires `READ COMMITTED` and rejects other isolation levels before any write. The policy row serializes batches. The nonwaiting share lock excludes concurrent sandbox approval writes before candidate selection takes its snapshot. A writer that holds the conflicting lock first causes a sanitized `503` and the operator can retry with the same key. Candidates are ordered by expiry and ID and locked with `FOR UPDATE SKIP LOCKED`. Foreign keys remain the final guard for physical references. Deletion of the selected intent events and intents and insertion of the immutable batch receipt commit together. The same actor and key return the original batch ID and count while the policy is enabled. [Final verification](../STATUS.md#data-fix-03a-final).

Sandbox admission takes the approval table write lock before locking the approval row and reserving the V46 budget. After consuming approval, it checks the actual database time against the quote deadline, approval deadline and end of the budget window. Expiry rolls back consumption and reservation and causes the enclosing checkout transaction to roll back its `CREATE`. The worker still checks expiry before provider work. [Sandbox admission runbook](../operations/gopay-sandbox.md).

The function signature, runtime grant and receipt format continue across V51 and V52. The V51 application can call the V52 function. A staging rollback that swaps application artifacts still requires matching migration manifests. See the [verification and deployment gate](../STATUS.md#data-fix-03a-final).

## Historical WEB-PAY-01A checkpoint (superseded runtime, evidence preserved)

# WEB-PAY-01A — Payment intent before Booking

Baseline: `5b32eece480e375773f3cab0e40dd80eac65d6fb`, branch `dev`. This decision supersedes WEB-PAY-01's creation of SEARCHING Bookings before authorization. No real money moves.

## Root cause and resulting behavior

WEB-PAY-01 inserted CARD Booking and its payment record before asking the demo adapter. REJECTED/UNKNOWN therefore became real SEARCHING rows, blocked later by dispatch. New CARD requests now persist an independent PaymentIntent first. Only a durable successful server authorization permits the Booking transaction. REJECTED, UNKNOWN, PENDING_AUTHORIZATION and EXPIRED have no Booking ID. CASH keeps the existing explicit `/bookings` flow.

## Data model and migrations

V28 and all older migrations remain unchanged. V29 adds `payment_intent`, immutable `payment_intent_event`, nullable unique Booking/PaymentRecord bindings, the exact quote/owner/tariff/amount/currency/expiry composite foreign key and deferred receipt/binding checks. No route/contact snapshot is duplicated. Intents use UUID identity, owner, quote, CARD/DEMO, amount/currency from the locked server quote, status, creation/expiry/authorization times, optional Booking ID, SHA-256 idempotency identity, immutable adapter reference, revision and a short claim lease.

A quote has at most one intent, an owner/key identifies one exact request, and an intent binds at most one Booking/payment record. A failed attempt requires a newly calculated and explicitly accepted quote for a new CARD attempt. Caller fields for owner, amount, currency, outcome, status or method are rejected by strict request decoding. Client-proposed UUID conveys identity only, never authority.

Events have contiguous unique revisions, immutable owner/reference, constrained operation/outcome/status combinations, one AUTHORIZE_STARTED and one BOOKING_CREATED maximum. Deferred checks require CREATE and current receipts, successful authorization proof and exact mutual Booking/payment binding. New CARD cannot be directly inserted without a successful bound intent, including by the runtime DB role. Booking time must be after authorization and before quote expiry.

V30 adds a default-disabled retention policy, immutable batch audit and one bounded SECURITY DEFINER cleanup entry point. The runtime role can read policy, cannot enable it, cannot delete intents/events, cannot rewrite receipts, and cannot write the legacy registry or batch audit. Only narrow lifecycle columns are writable. The definer has a fixed search path and no PUBLIC execute privilege.

The Booking-bound record's stored `authorized_at` denotes recognition/import of the already successful authorization at binding time (`INTENT_BINDING` source, original adapter reference). The actual earlier authorization timestamp remains in the immutable intent receipt. This preserves V28's existing `authorized_at >= payment_record.created_at` invariant without changing V28 or calling the adapter again. DATA-FIX-01 changes the public `PaymentView.authorizedAt` projection as described above, while retaining this storage contract.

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


<a id="web-ux02"></a>
## WEB UX-02 — customer payment presentation and source audit

Presentation only; no backend contract, financial policy or migration change. The card row
uses “Platba kartou”, secondary “Cez GoPay” and the unmodified official light-background logo
from [GoPay banners](https://help.gopay.com/en/articles/16847098-gopay-banners)
([original SVG](https://static1.gopaycdn.com/images/gopay-logo/default.svg)). No unsupported
card-scheme, Apple Pay or Google Pay badges are advertised.

The existing flow creates a durable intent only after explicit quote acceptance. Its verified
hosted gwUrl is opened by redirect; TAXIDO never collects PAN/CVC/expiry. Return query parameters
cannot prove success: owned intent and Booking GET recovery remain authoritative. Capability
loading/error/unavailable states do not advertise a usable checkout. A changed price shows the
previous estimate; unchanged pricing still requires the original explicit acceptance action.

Current source audit (not a new live GoPay verification):

- GoPayConfiguration has separate Sandbox/Production hosts and credentials. Checkout activation
  explicitly requires Sandbox, enabled worker and verification reference. Production transport
  scaffolding therefore does not establish a usable production checkout; configuration alone is
  insufficient under the current guard. This UX task does not relax it.
- GoPayPaymentGateway sends PAYMENT_CARD only and preauthorization=true. GoPayLifecycle verifies
  the provider result/binding before createAuthorizedCard; notifications enqueue status work and
  do not directly mark a payment successful. Stable keys and durable unknown-operation handling
  remain unchanged. Failure/reload/replay/forged-return browser regressions use explicit fixtures.
- Completion queues a full original-amount CAPTURE; CANCELLED/EXPIRED/ABORTED queue VOID when
  eligible. Capture is guarded before intent.createdAt + 4 days. Expiring holds are monitored
  six hours before that bound. Operational expiry reconciliation/release has not been newly
  executed here. Higher final fares, uplift authorization and partial capture are not implemented
  by this presentation task; the existing snapshot/capture uses the originally authorized amount.
- GoPay documents a four-day guaranteed preauthorization window and separately activated production
  preauthorization in its [official v3 documentation](https://doc.gopay.com/). No generic “charged
  after the ride” promise is shown before actual authorization or for disabled/unverified checkout.

Customer payment statuses: AUTHORIZED → reserved amount; CAPTURED → successful payment;
VOIDED → reservation released; REFUNDED → returned payment; UNKNOWN/RECONCILIATION_REQUIRED →
waiting for confirmation. Historical DEMO states never imply real payment and SANDBOX remains
explicit. These strings do not create or change a financial state. The production provider,
callback, hold expiry, capture/void and changed-fare gates remain separate [STATUS gates](../STATUS.md#web-ux02).
