# DRV-02A — actual reference comparison

The original `Downloads/TAXIDO-ALL-IN-ONE-DEMO-BUNDLE.zip` is present. Its SHA-256 is
`c5828f87d00d90403d39350c7b2e790fb19f9183eaca5ec1c86200003b7406ee`, matching DRV-01 provenance.
All 13 extracted DRV-01 reference files were rehashed and matched their recorded digests.
Opened the actual `03N-offer-preview.png`, `04B2-C2-driver-offer-dark.png` and `04C-driver-mobile.png`;
read their accompanying Driver UX, C2 and component specifications. See
[provenance](drv02a-evidence/reference-provenance.json). Original standalone 04A remains absent as recorded
in DRV-01; the Lato/spacing contract is available in the handoff and existing DS-01 implementation.
No required 03N/04B.2/04C reference is missing.

| Real reference | Applied in Compose | Deliberate difference / limitation |
|---|---|---|
| 03N offer: short task title, contextual route, accept followed by weaker decline | Dedicated offer detail; ordered approximate route areas; dominant accept, text decline; explicit next confirmation | No illustrative city map, prototype addresses, modelled 3.2km or 8min; server supplies approximate points only |
| 04B.2 C2 dark offer: distinct page/panel, Lato, plum CTA | Existing DS-01 neutral dark surfaces, primary `#E0C8E3`, Lato and spaced task hierarchy | No fake map/drag handle or reward panel; light follows existing tokens and system theme |
| 04C Driver card: explicit server feedback and uncertain-result recovery | Category/status cards, correlated details, busy/pending/errors, original server receipts and recovery destination | No simulated completion, reward number or reset-scenario behavior; list pagination is real HTTP paging |

There is no exact approved Offer List, accept/decline confirmation or server-receipt PNG in the archive.
These are implementations of the approved hierarchy/component rules, not claimed pixel matches.
The runtime uses normal scrolling and native dialogs so large text and landscape remain usable.
At ordinary portrait sizes, detail actions sit in a separate bottom surface while route content scrolls.
At 200% text/short landscape height, actions join the scrollable content so the viewport remains usable.
Map/sheet composition, physical in-motion use and provider validation require their own later approval.

Actual rendered views are linked in [evidence](drv02a-evidence/README.md). Visual review remains
**VISUAL_REFERENCE_REVIEWED / VISUAL_APPROVAL_PENDING**; screenshot availability is not user approval.
