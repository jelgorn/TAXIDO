# DRV-02B — comparison with actual design references

The real `Downloads/TAXIDO-ALL-IN-ONE-DEMO-BUNDLE.zip` is available. SHA-256 `c5828f87d00d90403d39350c7b2e790fb19f9183eaca5ec1c86200003b7406ee` matches existing provenance. Re-extracted and rehashed all 13 recorded 03N / 04B.2 / 04C files. Opened actual 03N desktop, C2 pickup/trip/done dark and 04C Driver PNGs; read real 03N HTML plus Driver UX, C2 and 04C component/interaction specifications. [Provenance](drv02b-evidence/reference-provenance.json).

| Actual source | Applied | Difference / limit |
|---|---|---|
| 03N pickup / arrived / trip HTML: one phase, target, one principal action; separated bottom actions | Distinct Slovak phase heading, highlighted target, explicit lifecycle CTA and boarding/stopping guidance | Current API exposes coordinates, no postal labels; no illustrative street, model kilometres or ETA |
| 04B.2 C2 Driver pickup/trip dark PNGs | C2/Lato, neutral page/panel layers, selected target surface, plum primary CTA | Honest text fallback replaces unverified map viewport; original native SDK opens separately |
| 04B.2 C2 done dark PNG | “Jazda dokončená”, semantic success and dedicated result | Only parsed CompletionView proves success; no payout, payment or automatic online/GPS transition |
| 04C Driver mobile and interaction rules | Server-confirmed statuses, warning/error roles, explicit unknown-result recovery; minimum48dp controls | No reset-simulation button, fabricated reward or new backend action |

There is no standalone C2 ARRIVED PNG; ARRIVED follows the actual 03N HTML and C2 component rules. No exact approved ARRIVE/START/COMPLETE confirmation PNG, completion-A/current-B PNG, Active Ride contact/error/loading matrix or large-font/landscape reference exists in the reviewed package. Those screens apply the approved composition/component rules; they are not claimed pixel matches. Standalone original04A remains absent, as already recorded; handoff and DS-01 supply Lato/spacing contracts.

Actual Compose renders are compared for hierarchy, spacing, alignment, text wrapping, clipping/scroll reachability and CTA placement. At portrait100 the main CTA stays below the scrolling body; at font200 and landscape it scrolls with content. The map fallback necessarily changes the map/sheet balance. The shell's existing wordmark/menu/Back occupy more height at font200; no reduced font or truncation hides required text. Receipt references wrap over lines and are never replaced by the current booking's identity.

**VISUAL_REFERENCE_REVIEWED / VISUAL_APPROVAL_PENDING.** Technical device PASS is not visual, physical accessibility or road-use approval. [Evidence and representative screenshots](drv02b-evidence/README.md).
