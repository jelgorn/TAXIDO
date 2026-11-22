# DRV-01 — Driver application shell

Baseline: clean `dev` / `origin/dev` `893f74c3f188f442d30d28663bb3563eb125fb0b`, I25-C checkpoint.
Only Driver Android runtime changes. Customer Android, web, backend contracts, lockfiles and historical evidence remain unchanged.
Results are recorded separately in [DRV-01 evidence](drv01-evidence/README.md).

The scrolling Activity prototype is replaced by `DriverAppShell`. The Activity hosts DS-01 session/login or the epoch-keyed
workspace; each destination has its own scroll viewport and safe drawing/IME space. Typed presentation destinations are
HOME, OFFERS, ACTIVE_RIDE, PROFILE, VEHICLE, OPERATIONS and RECOVERY. Menu replaces the six always-visible technical tabs.
Home contains direct offer/ride/recovery actions; profile and vehicle show server-confirmed readiness without UUIDs or email.
Operational diagnostics are secondary and explicitly expandable.

`DriverWorkspace` still creates exactly one remembered `ViewModelStore` and owner in `key(epoch)`, one
`DriverViewModel` via its existing factory and the existing application `DriverCommands`. Disposal clears the store.
No repository, navigation, location or command owner is created by Home. The existing foreground polling and generation
checks continue; presentation navigation uses `model.section` to preserve I22 reads and MN01 stop rules. Refresh/session
transitions continue to hide protected content, and owner disposal follows the original auth/epoch subtree boundary.
Destinations are memory-only: recreation/process death returns Home, then reads server state and restores encrypted commands.

System Back closes platform dialogs first. Offer detail Back clears selection, then returns Home. Other destination Back
returns Home; Home allows Activity Back. Busy actions cannot trigger a section change. No Back path invokes presence,
accept/decline or ride lifecycle commands. Leaving ACTIVE invokes the existing `section` cleanup for contact/navigation.
The native navigation dialog retains its full viewport and unobscured Google safety UI; closing it only stops navigation.

Login uses C2/Lato, text TAXIDO, explicit driver title, labelled email/password, show/hide, IME Next/Done, error live region
and a single dominant CTA. Password remains `remember` memory only and is cleared before submission. AuthRepository,
single-use refresh, Keystore, FLAG_SECURE and backup exclusions are unchanged. Role gate accepts DRIVER/mixed DRIVER
and denies CUSTOMER-only/ADMIN-only. BOOTSTRAPPING, REFRESHING, SESSION_EXPIRED, LOGGING_OUT and LOGOUT_UNCONFIRMED
remain distinct. Unknown logout hides protected content and retains retry/local-only actions with honest copy.

MD01 still owns registration, notification permission, signal, immutable PendingIntent and identity/context validation.
The workspace revalidates auth before selecting the correlated offerId and switches the new presentation destination to
OFFERS. Busy/pending commands defer consuming the tap until selection is allowed. Foreground signals request the existing
refresh only; a push never authorizes ACCEPT. Re-entry uses server `OfferView.actionable` and the original named confirmation.

DRV-02 will replace the retained Offer List/Detail, accept/decline, Active Ride, lifecycle confirmations, Navigation and
pending recovery presentation. The wrapper marks this accurately. They remain functional and reachable in DRV-01.

DRV-01 final checkpoint: I22 remains OPEN / INCONCLUSIVE, with no confirmed production bug or implemented fix. Original 6/1 failure and later 35/35 diagnostic PASS (10/10 gestures) are retained. See [I22 release gate](drv01-evidence/i22-touch-checkpoint.md). DRV-02 may start after Git delivery but is not implemented here.
