# Dokumentácia TAXIDO

Kód, validácia, security a migrácie určujú implementované správanie; dokumenty vysvetľujú hranice,
rozhodnutia a postupy. Pravidlá údržby: [GOVERNANCE](GOVERNANCE.md).

| Téma | Dokument |
|---|---|
| Stav, blokery a release gates | [STATUS](STATUS.md) |
| Schopnosti a aktivácia | [FEATURE_MATRIX](FEATURE_MATRIX.md) |
| Produkt a business pravidlá | [produktový baseline](product/mobile-product-architecture.md), [storno a stavy jazdy](product/booking-rules.md), [pilotné brány](product/pilot-gates.md) |
| Architektúra systému | [prehľad](architecture/overview.md), [backend](architecture/backend.md), [dátový model](architecture/data-model.md) |
| Klienti | [web](architecture/web.md), [Customer Android](architecture/customer-android.md), [Driver Android](../mobile/driver-android/README.md) |
| Platby | [GoPay lifecycle](architecture/web-payment-intent-lifecycle.md) |
| Rozhodnutia (ADR) | [001 poloha služby](architecture/adr-001-driver-shift-location.md), [002 mapa vodiča](architecture/adr-002-driver-demo-map.md), [003 PostGIS a dispatch](architecture/adr-003-postgis-automatic-dispatch.md), [004 CARD-only GoPay](architecture/adr-004-card-only-gopay.md), [005 realtime](architecture/adr-005-transactional-realtime.md), [006 Google Routes](architecture/adr-006-google-routing.md) |
| Google Places v EEA | [analýza](architecture/google-places-eea-compliance.md) |
| Dizajnový systém a identita | [design](design/README.md), [webové farby](branding/web-color.md), [značka](branding/BRAND_RULES.md) |
| Lokálny vývoj a testy | [root README](../README.md), [backend](../backend/README.md), [web](../web/README.md), [lokálne demo](demo/README.md), [Git a CI](development/workflow.md) |
| Prevádzka | [staging deployment](operations/staging-deployment.md), [staging databáza](operations/staging-database.md), [hosted kandidát](operations/sandbox-candidate.md), [GoPay Sandbox](operations/gopay-sandbox.md), [web za HTTPS](operations/web-https.md), [push](operations/mobile-push.md) |
