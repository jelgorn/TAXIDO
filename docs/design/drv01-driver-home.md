# DRV-01 — availability and operational Home

Home is a state-oriented task panel beneath an honest [map fallback](drv01-map-sdk-boundary.md), not an account dashboard.
It reads immutable DriverState, LocationState and ShiftState; it never issues an HTTP request itself.

Presentation priority is security/storage blocker → unresolved command → existing active ride → fresh actionable offer →
ONLINE → OFFLINE → absent profile. An existing active ride retains its direct continuation CTA even beneath a blocker or
pending command. A network error marks cached values as unverified; an active ride is not removed merely because GPS failed.
An unapproved profile or missing/unapproved/inactive/unassigned vehicle is shown independently in readiness, including while OFFLINE.
An FCM signal alone is labelled as awaiting server verification. No invented ETA, earnings, fleet eligibility or driver name.

`DriverPresenceControl` routes to the existing `DriverViewModel.presence`, durable write-ahead intent and PATCH
`/api/v1/drivers/me/presence` with only `online`. UI never changes the boolean on input. Freshness, busy, approval and pending
guards disable input; the ViewModel and process-wide command mutex remain authoritative. Unknown response uses the existing
GET reconciliation. ONLINE is explicitly separate from dispatch eligibility. OFFLINE does not complete/cancel a ride.

Home separately labels:

1. last server-confirmed ONLINE/OFFLINE and its freshness;
2. local GPS sharing consent;
3. Android permission: denied, approximate-only or precise;
4. actual DriverShift service status (including starting/interrupted/network/session-invalid);
5. actual location pipeline status/receipt freshness (disabled/unavailable/inaccurate/stale/uploading/confirmed).

Starting FGS requires an explicit consent dialog describing precise position, locked-screen sharing, the Android notification,
stop mechanisms, ACCEPT/OFFLINE/session termination and no automatic restart after process death. A permission prompt does
not imply consent to retry FGS: the user starts again after permission/read revalidation. The single existing location launcher
stays workspace-owned. Home can stop the service directly; this never claims server OFFLINE.

`TaxidoApplication.driverShift`, its identity/epoch fencing, one location PUT owner, lease/watchdog, throttle, permission fencing,
no-history policy, START_NOT_STICKY and location foreground-service type are unchanged. Foreground-only sharing remains in
the expandable operations detail; it uses the same location owner. No background permission or new persisted consent.

Home, session and login use DS-01 TaxidoDesignTheme/Button/Surface/Type/spacing. Dark uses the approved C2 neutral dark
surfaces and semantic success for ONLINE. Light follows the system theme. Minimum touch targets are 48dp; text scales and
scrolls rather than using fixed-height controls. Statuses have explicit text and native semantics, headings and polite
announcements. Actual screenshot/font/orientation results and limitations are in [evidence](drv01-evidence/README.md).
Physical TalkBack/OEM and visual sign-off remain open; no claim of safe in-motion touch operation is made.
