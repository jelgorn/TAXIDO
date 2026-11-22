# DRV-01 — actual reference review

Source: local Downloads `TAXIDO-ALL-IN-ONE-DEMO-BUNDLE.zip`, exact file/archive hashes in
[reference-provenance.json](drv01-evidence/reference-provenance.json). Read 03N Driver UX, 04B2 design review,
04C component specification and 04C3 interaction rules before implementing.

Actual PNGs opened: `03N-offer-preview.png`, `04B2-C2-driver-pickup-dark.png`, `04C-driver-mobile.png`.
The archive also contains the Driver offer/trip/done dark variants, extracted and hashed for comparison.
The original standalone 04A is absent. The supplied DS-01 handoff/tokens provide Lato and spacing.

| Reference observation | DRV-01 implementation / open difference |
|---|---|
| 03N map as context, task panel, one primary action | Honest context fallback + operational panel and priority CTA; no fake map/route |
| 03N simple brand/header, separate offer state | TAXIDO DRIVER header, concise Menu, explicit new-offer/active/pending states |
| 04B.2 dark neutral surfaces, plum task action, semantic green ONLINE | Existing C2 dark token palette, Lato, independent availability label |
| 04C state text, uncertainty before retry, driver-safe interaction | Pending blocks conflicting input; original recovery confirmations preserved |
| 03N simulated offers/pickup/route | Not copied as server data; offer/ride/navigation presentation awaits DRV-02 |
| Reference map and rewards/ETA illustrations | Not reproduced in production; no live map proof and no invented earnings/ETA |

There is no exact approved login/offline Home PNG in this bundle. Their composition is an implementation of the stated
03N/04C principles, awaiting review, not a claimed pixel match. The Home panel uses ordinary scroll for large text/landscape;
it does not ship an unverified draggable map sheet. Exact sheet behavior/visual composition remains a design review item.

**VISUAL_REFERENCE_REVIEWED** records the real files above. **VISUAL_APPROVAL_PENDING** applies to all new screens.
Rendered screenshot coverage and inspection notes are listed in [evidence](drv01-evidence/README.md).
Physical TalkBack/OEM and live Google/provider validation cannot be inferred from these renders.
