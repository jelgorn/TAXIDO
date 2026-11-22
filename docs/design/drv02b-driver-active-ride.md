# DRV-02B — Driver Active Ride, confirmations and server receipts

Baseline: clean local `dev` initially `f3367eddff15f20c36f4f509898b0eb66656330e`; safe fetch found eight newer commits. Reviewed `HEAD..origin/dev` and fast-forwarded directly on `dev` to the requested `d3782cff3fc6f3c77792f11d8a7834ac533e04a7`. No branch, worktree, PR, Actions, reset, rebase or force push. Existing files were preserved.

`DriverAppShell.ACTIVE_RIDE` now has its own bounded slot, following OFFERS. `DriverWorkspace` passes the same `DriverState`, `prepareRide`, `confirmRide`, `cancelRideDecision`, refresh and explicit navigation callbacks. RECOVERY still renders the original workflow. The epoch-keyed workspace, destination memory, contact cleanup through `model.section(ACTIVE)`, shell Back and native full-screen Navigation SDK owner are unchanged.

## Presentation

The new `ActiveRideScreen` presents one task per server phase:

- ASSIGNED: Cesta k zákazníkovi; highlighted server pickup; primary Potvrdiť príchod.
- ARRIVED: Na mieste vyzdvihnutia; confirmed arrival context; primary Začať jazdu after boarding.
- IN_PROGRESS: Jazda prebieha; final destination and server-ordered VIA context; primary Dokončiť jazdu after stopping.

The dominant CTA stays mounted in a bottom surface with at least 480dp available viewport and font scale below 150%. Refresh does not change its key or label. At 200% text and short landscape height, controls join the single scroll viewport. All actions use DS-01 minimum48dp buttons. Named native dialogs scroll content and controls together. Back/dismiss only calls cancel; submit only calls the original confirmation callback. Busy never implies success.

The route uses only the parsed authorized `ActiveRide.stops`, preserving position and PICKUP → 0–8 VIA → DROPOFF. Coordinates are explicitly points, not postal addresses. IN_PROGRESS does not infer which VIA was already visited: the route lists every server stop in order. There is no map imitation, geocoder, route purchase on recomposition, offer-derived navigation plan, ETA, distance, fare, earnings or payment claim. Explicit navigation opens the original separate MN01 destination; ARRIVED has no navigable plan. Vehicle brand/model/registration are displayed only when `vehicleId` matches the ride; otherwise the exact server vehicle reference remains in expanded details. Exact booking references are secondary in details and always explicit in confirmations and receipts.

`ActiveRidePresentation.kt` classifies INITIAL_LOADING / REFRESHING / FRESH_ACTIVE / STALE / NETWORK_ERROR / SERVER_ERROR / ABSENT / SUSPENDED / PENDING_UNKNOWN / CONFIRMED_RECEIPT over existing state. This is transient presentation, with no persistence or new business lifecycle. Freshness/errors remain independent of historical receipts. A pending COMPLETE plus active404 never becomes success; contact404 never becomes absent/completed. Unknown commands open existing RECOVERY without implementing new retry behavior.

Completion renders a dedicated “Jazda dokončená” card with the original booking and all three server timestamps, including displayed time zone. ARRIVED/IN_PROGRESS receipts retain their original booking/times. Completion A and current B have independent keyed semantics and explicit references. Neither a receipt nor section navigation claims B completed or that no new ride exists; absence is stated only after fresh active read.

## Privacy and command boundaries

The presentation requires ACTIVE, fresh + rideFresh, no read/contact failure, correlated profile driverId, APPROVED, no busy/pending/decision and matching contact bookingId. Session epoch/generation/foreground validity are enforced by the unchanged workspace, repository and ViewModel; no duplicate session field or owner is introduced. Refresh, section departure, PAUSE/STOP, account switch/logout and completion still clear contact using I22. Contact is memory-only, has no dial intent and is never saved, logged or included in screenshots. Synthetic render fixtures contain no contacts and only zero-coordinate test points, unrelated to any person.

Production changes are limited to `feature/ride/ActiveRideScreen.kt`, new `feature/ride/ActiveRidePresentation.kt`, `feature/home/DriverAppShell.kt` and callback integration in `feature/driver/DriverScreen.kt`. No DriverViewModel/DriverRepository/DriverCommands/AuthRepository, parser/HTTP, encrypted pending v1/Keystore/AAD, mutex, polling, FCM, GPS/FGS, NavigationOwner, backend/API/database or dependency change. Tests adopt the new human labels and semantic booking/phase selectors while preserving the original identity, one-shot, response-loss, ciphertext, no-bootstrap-replay and contact assertions.

Actual commands/results/hashes and remaining gates: [evidence](drv02b-evidence/README.md). Actual reference differences: [comparison](drv02b-reference-comparison.md). Issue #16 remains OPEN / INCONCLUSIVE; no historical touch RCA or claimed fix. **VISUAL_APPROVAL_PENDING. DRV-02C not started.**
