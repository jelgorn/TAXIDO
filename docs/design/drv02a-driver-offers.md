# DRV-02A — Driver offers, detail and decisions

Baseline: clean `dev` / `origin/dev` `93225b4f5d99350f4f051b16aba5f6a80008eb6a` after fetch;
DRV-01 implementation `73af8a1545b3906284d794860395d19aefdbdaec`. No branch, worktree, PR or Actions.

`DriverOffersScreen` is the normal OFFERS destination of `DriverAppShell`. It replaces the diagnostic offer
presentation with separate list/detail views and DS-01 confirmation dialogs. HOME, ACTIVE_RIDE, PROFILE,
VEHICLE, OPERATIONS and RECOVERY retain their existing implementations. The shell adds the OFFERS slot with its own bounded viewport.
`DriverWorkspace` retains the same `remember(epoch)` destination, ViewModelStore boundary, ViewModel,
repository, process-wide commands, lifecycle observer and push correlation. There is no second navigation owner.
Back from detail calls the existing `selectOffer(null)`; Back from list returns Home. Selection remains memory-only.

## Presentation and server contracts

The list displays cards named by real vehicle category, server `effectiveStatus`, absolute expiry and explicit
decision availability. UUIDs are absent from list content; a secondary exact reference identifies detail,
confirmation and receipts. Stable card keys and opening-action tags use the original offerId. Refresh keeps
the list/detail controls mounted. No refresh-dependent key or replacement loading button is introduced.

Page controls call the original `DriverViewModel.page`, which reads `OfferQuery(page, 20)` through the existing
repository. Next requires fresh `hasNext`; previous remains reachable after a failed nonzero page read.
Empty, initial loading, refreshing, stale, error, busy and unresolved pending states are distinct.
Pending offers route to existing RECOVERY; this stage does not redesign recovery or implement another retry.

The detail presents the real category, effective status, validity and ordered PICKUP/VIA/DROPOFF areas.
Only server-provided `APPROXIMATE_0_01_DEGREE` coordinates are formatted to two decimals. These are labelled
as approximate areas, never addresses or a navigable road route. Missing points have a text fallback.
There is no reverse geocoder, map SDK request, distance, price, earnings or travel ETA. No sample prototype
address or financial figure enters runtime code.

`offerRemaining` is a device-clock display hint. At zero it explicitly says the device's validity time elapsed
and that the server determines availability; it never changes `effectiveStatus` or `actionable`.
The existing sequential foreground poll supplies subsequent EXPIRED/REVOKED/non-actionable state.
`canDecideOffer` requires fresh, correlated selected detail, server actionable, no busy/decision/pending.
Preparing and confirming still perform their original fresh server reads and command guards.

ACCEPT/DECLINE open separate native DS-01 dialogs with category, expiry and exact offer reference.
The positive buttons are explicitly named in Slovak. Dismiss/Back call only `cancelDecision`.
Submission calls only `confirm`; busy disables further activation. A busy notice claims processing,
not server success. Only the existing parsed `AcceptanceView` produces ASSIGNED receipt and the
"Zobraziť aktívnu jazdu" action. Only the existing server-confirmed decline produces DECLINED receipt.
Receipts identify their original offer; another selected offer does not display a previous offer's success.
Acceptance time describes the historical receipt; opening Active Ride performs the existing current read.

## Preserved safety boundary

No changes to `DriverViewModel`, `DriverRepository`, `DriverCommands`, encrypted command/session storage,
HTTP/parser contracts, backend, Flyway, identity, polling policy, FCM, GPS or navigation runtime.
The original process-wide mutex, verified durable encrypted pre-POST intent, no automatic unsafe replay,
account/epoch/generation isolation, read-only lost-response reconciliation, explicit original-intent retry,
storage fail-closed behavior and first-read-failure invalidation remain authoritative.
FCM still revalidates session and selects the exact offerId; the tap never prepares or confirms a decision.
Navigation, scroll and Back do not invoke business commands. Production FLAG_SECURE and backup policy remain.

## Design and validation boundary

Existing C2 semantic tokens and bundled Lato are used unchanged: primary light `#664B68`, dark `#E0C8E3`,
separate dark background/surface/alt roles, explicit status text, native disabled semantics, headings and
polite feedback. Actions use the existing minimum 48dp DS-01 button. Detail actions stay in a bottom action area with at least 480dp of available height and font scale below 150%.
At larger text or shorter viewports they join the scrollable content; both actions remain reachable.
Dialog content and actions scroll together for 200% text and landscape; no fixed-height text or ellipsis hides important data.

Actual builds, JVM/device/backend results, APK identities, screenshots and failures are recorded in
[evidence](drv02a-evidence/README.md). Visual decisions and differences from the real archive are in
[reference comparison](drv02a-reference-comparison.md). **VISUAL_APPROVAL_PENDING** remains.
Issue [#16](https://github.com/jelgorn/TAXIDO/issues/16) stays **OPEN**, previous I22 root cause
**INCONCLUSIVE**. This work does not perform another I22 RCA or claim to fix it.
DRV-02B and DRV-02C are not implemented by this stage.
