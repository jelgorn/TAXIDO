# I22 receipt navigation: OPEN / INCONCLUSIVE

Tracking: https://github.com/jelgorn/TAXIDO/issues/16

The original prepare device failure remains **6 PASS / 1 FAIL** at accepted_active_snapshot.
Backend acceptance was valid: ASSIGNED booking and ACCEPTED offer. DriverShift.ui reported
OFFERS, active=true, ride=null and AUTHENTICATED. That cached copy is not an authoritative
Compose destination observation. An absent callback logpoint does not prove event absence.

Subsequent bounded diagnosis without debugger: **5 fresh isolated fixture runs, 35/35 tests
PASS, 10/10 physical receipt gestures opened ACTIVE_RIDE**. Three runs used synchronous
diagnostic checkpoints; two used existing UI dispatch boundaries. Gestures, timeouts and
assertions were retained, with no retry, artificial sleep or semantics-action replacement.
Observer overhead can affect reproducibility. Temporary test-only probes were removed.

A dynamic receipt layout shift is confirmed. Run 3 changed before-click bounds
[32,470,443,550] to clipped [32,290,443,302] before DOWN at (237.5,296). That gesture still
hit the enabled target and passed. All 30 observed DOWN/MOVE/UP positions hit observed
target bounds. Final mutable Compose destination and rendered header confirmed Active Ride.
Direct callback entry and internal recognizer cancellation were NOT_OBSERVED; no dispatched
ACTION_CANCEL was recorded. There is no failing pointer trace establishing causality.

**No confirmed production bug. No implemented fix. Risk remains OPEN.** The diagnostic
successes do not resolve the original failure. On 2026-10-30 the user ended further diagnosis
and authorized Git checkpoint delivery. No overall TECHNICAL_PASS or VISUAL_PASS is claimed.

## Production release gate and reopening

Reopen investigation on repeated failure, a confirmed lost touch event, or failure of the
actual user journey. Before production release, verify the release candidate on identified
devices with source/APK hashes: first/repeated receipt to Active Ride during refresh/scroll
and busy-to-idle, full I22 recovery/contact replacement, both I25-C race outcomes, session
epoch/account switch and FCM entry. Preserve all security/recovery assertions and record
authoritative destination plus sanitized evidence. The full extended contact gate remains
OPEN; five diagnostic prepare suites do not close that recovery gate.

## Evidence provenance

Production debug APK SHA-256:
25446aeab4fbab847e1eb2dd51854b891aa1db52fa72cddd29f0260514f48017.
All 201 pre-existing files matched their baseline hashes after diagnostic cleanup. Local
raw traces and temporary probe sources remain in ignored .cache/drv01-touch and are excluded
from Git. This durable summary records their findings and limits.

I25-C CANCEL-winner used this production APK. Earlier ACCEPT-winner used cf54a418…;
these historical runs do not prove both outcomes on one identical final binary.
