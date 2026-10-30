# DRV-02C — Driver Navigation and safe command recovery

Baseline: clean local `dev` at `d3782cff3fc6f3c77792f11d8a7834ac533e04a7`; safe fetch found one incoming commit. Fast-forwarded directly on `dev` to requested `697cbee7282e6bd00b8b15b70899d83258b33272`. No branch, worktree, PR, Actions, reset, rebase, force push or removal of existing edits.

## Production presentation

`DriverNavigationScreen` uses existing DS-01 C2 semantic surfaces, bundled Lato, headings, polite status semantics, loading indicators and minimum 48dp actions. `NavigationPresentation` exhaustively maps existing MN01 statuses; it creates no business status or owner. Opening, recomposition and refresh do not initialize Google or order a route. Start delegates only to the original `DriverViewModel.navigate()` preflight. Missing/stale ride and server ARRIVED cannot start. The plan's verified server phase is displayed while the ViewModel is refreshing.

| MN01 status | Visible title / explanation | Actions and behavior |
|---|---|---|
| NOT_CONFIGURED | Navigácia nie je nakonfigurovaná; ride confirmations remain available | Start disabled; Back/STOP and licenses available |
| STOPPED | Pripravené na vedomý štart; opening does not order a route | Explicit start after fresh authorized ride; no auto-resume |
| INITIALIZING | Spúšťame navigáciu; connecting SDK | Loading; duplicate start disabled; STOP available |
| TERMS_REQUIRED | Súhlas s podmienkami Google; original Google consent dialog | Loading; no custom acceptance or bypass; STOP available |
| READY | Google navigácia je pripravená; SDK ready, route follows explicit start | Transient loading; no second start |
| ROUTE_LOADING | Načítavame trasu; Google route request in progress | Loading; no auto retry; STOP available |
| ROUTE_READY | Trasa je pripravená; waiting for guidance | Transient loading; no second start |
| GUIDING | Navigácia prebieha; follow Google and actual road conditions | Dominant native viewport, voice toggle, STOP; no lifecycle command |
| ARRIVED_AT_WAYPOINT | Navigačná zastávka dosiahnutá; server state unchanged | VIA explicit continue only; pickup ARRIVE and dropoff COMPLETE are separate Active Ride actions |
| PAUSED | Navigácia je pozastavená; Terms not accepted | Explicit fresh start or STOP; no implicit continuation |
| LOCATION_UNAVAILABLE | Presná poloha nie je dostupná; require FINE and GPS | Error; new explicit start after correction |
| NETWORK_UNAVAILABLE | Navigácia čaká na pripojenie; network/provider unavailable | Error; no automatic retry; explicit fresh start |
| NO_ROUTE | Trasu sa nepodarilo nájsť; Google found no road route | Error; no business transition; explicit fresh start |
| QUOTA_EXCEEDED | Navigácia je obmedzená; quota could not be confirmed | Error; no automatic retry or quota/billing change |
| UNAVAILABLE | Google navigácia nie je dostupná; Play services/configuration may need attention | Error; no imitation map; explicit fresh start |
| FAILED | Navigácia sa nepodarila; failure or deadline | Error; server ride unchanged; explicit fresh start |

All explicit starts require no active plan, a fresh authorized ASSIGNED/IN_PROGRESS ride, no pending/busy and the original ViewModel checks. Errors do not display successful ETA. Google owns the native ETA, lane/turn cards and attribution; TAXIDO no longer duplicates its raw seconds/metres. Navigation ETA is explicitly distinguished from booking/dispatch estimates. No fabricated ETA, manoeuvre, distance, address or geometry is added.

Guidance uses sibling viewport/control regions: viewport receives two thirds of the available space in portrait; in landscape it receives two thirds of width and full height. TAXIDO text/buttons scroll separately, including at 200% text. No TAXIDO overlay covers native safety UI. STOP/Back delegates to original cleanup, closes the full-screen host and returns to existing Active Ride state. No ARRIVE/START/COMPLETE, new intent or route restoration occurs. Google live sizing, road safety and attribution remain unverified until the provider gate.

`DriverRecoveryScreen` is a separate bounded RECOVERY shell slot. Home, Offers, Active Ride and the typed menu retain access. The former diagnostic screen now links to RECOVERY instead of exposing a second retry UI. The new screen renders original `DriverState.pending`, `failure`, busy/refresh and existing server receipts. It explains “Výsledok posledného príkazu zatiaľ nevieme potvrdiť.” and names all six operations in Slovak, with original time and secondary exact references.

“Overiť výsledok” calls only existing `reconcile()`/GET-first restore. “Zopakovať pôvodný príkaz” opens an explicit native confirmation for every operation, including PRESENCE/ACCEPT/DECLINE. The confirmation contains exact operation, UTC intent timestamp, original offer/booking/driver/vehicle references and states that it applies exclusively to the original intent. It is memory-only, invalidated by pending/account/retry-eligibility changes. Submission passes the immutable original intent back to the workspace, which compares it against the current ViewModel pending immediately before calling the original `retryPending()`; no newly selected ride can substitute for it. Back/dismiss only closes the dialog.

Recovery labels are presentation only: PENDING, VERIFYING, NETWORK, SERVER_UNAVAILABLE, STORAGE_FAILURE, AUTH_INVALID, ACCOUNT_MISMATCH, PROTOCOL_FAILURE, STILL_PENDING, CONFIRMED_RESULT, EMPTY. Account mismatch is shown only when identity evidence exists; STALE is treated as auth/session invalidation, not invented account evidence. Existing storage errors do not distinguish corrupt ciphertext from inaccessible storage/foreign stored intent; copy does not claim that distinction. Storage failure hides intent/retry and offers safe re-reading; auth/role/account blockers disable recovery actions. The upstream account-scoped restore remains authoritative. Protocol/network/server failures retain the original intent and existing explicit replay rules. An old receipt is never rendered as resolving a current pending command. PRESENCE resolution uses the separately fresh server availability, without inventing a receipt contract.

## Preserved contracts and bridge audit

No changes to DriverViewModel/Repository/Commands, pending encrypted v1 envelope or exact eight fields, Keystore/AAD, durable-before-POST/readback, process-wide mutex, server replay authorization, HTTP/parser contracts, foreground polling, GPS/shift/FCM, session epoch/generation or contact ownership. No contact, precise location, credential or raw transport message is persisted/logged/captured by the new presentation.

No changes to `DriverNavigationOwner`, engine, provider configuration, SDK 8.0.0, dependencies, Terms, route billing rules, lease, cancellation token, late callback fencing or waypoint identity/deduplication. Explicit VIA still calls existing `advanceWaypoint()`/`continueToNextDestination`; pickup/dropoff never invoke lifecycle commands.

Audited real `GoogleNavigationViewport`: remembers one view per Activity, calls create, synchronizes late attachment with current lifecycle, forwards start/resume/pause/stop/destroy, configuration/trim/low-memory, invokes save hook but discards routing UI state, unregisters observers/callbacks/provider on disposal and guards map callback by destroyed state/FINE permission. Existing Google engine fences generations and global pending getNavigator; cleanup removes listeners, stops guidance, clears destinations and cleans the Navigator. No lifecycle bridge modification was necessary. PAUSE/STOP/lock/revoke/logout/epoch/suspension/lease failure keep their original stop behavior.

COMPLETE A + response loss + active B + process replacement remains uncertain through bootstrap reads. Only original explicit replay and valid correlated CompletionView A close pending A; B remains separate. Existing assertions are retained. Issue [#16](https://github.com/jelgorn/TAXIDO/issues/16) remains OPEN / INCONCLUSIVE; no separate RCA or automatic closure.

## Verification and readiness

Actual executions, APK SHA-256 identities, environment, sanitized screenshot manifest, initial failed attempts and open gates are in [DRV-02C evidence](drv02c-evidence/README.md). Actual source comparison is in [reference comparison](drv02c-reference-comparison.md).

Implementation checkpoint, technical verification, visual approval, live provider verification and production readiness are separate gates. Neither fake engine tests nor emulator screenshots prove live Google operation, billing readiness, physical TalkBack/OEM behavior or production release readiness. No production Google/Firebase calls are authorized or performed. No Home map-only PoC or next implementation stage is included.
