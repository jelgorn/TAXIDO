# AD02 — zmenené súbory

Scope: pickup read model, geografická query, bezpečný Matrix adapter/budget, jedno explicitné vyhodnotenie, hardened SYSTEM vetva a izolované testy/evidence.

V1–V24, historické evidence a webové zdroje bez zmien. Žiadny AD03 worker/controller, branch/worktree/PR.

- `backend/src/main/java/eu/taxido/backend/bookings/application/BookingService.java`
- `backend/src/main/java/eu/taxido/backend/bookings/application/DispatchPickup.java`
- `backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchEvaluation.java`
- `backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticDispatchSettings.java`
- `backend/src/main/java/eu/taxido/backend/dispatch/application/AutomaticOfferDecision.java`
- `backend/src/main/java/eu/taxido/backend/dispatch/application/DispatchService.java`
- `backend/src/main/java/eu/taxido/backend/dispatch/application/DriverPickupEtaProvider.java`
- `backend/src/main/java/eu/taxido/backend/dispatch/application/GeographicDriverDiscovery.java`
- `backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/AutomaticDispatchConfiguration.java`
- `backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/EtaProviderGuard.java`
- `backend/src/main/java/eu/taxido/backend/dispatch/infrastructure/GoogleRouteMatrixEtaProvider.java`
- `backend/src/main/java/eu/taxido/backend/dispatch/repository/DispatchDiscoveryRepository.java`
- `backend/src/main/java/eu/taxido/backend/drivers/application/DriverLocationService.java`
- `backend/src/main/java/eu/taxido/backend/drivers/repository/DispatchCandidateReadRepository.java`
- `backend/src/main/java/eu/taxido/backend/drivers/repository/DriverLocationRepository.java`
- `backend/src/main/java/eu/taxido/backend/pricing/application/GoogleCallBudget.java`
- `backend/src/main/java/eu/taxido/backend/pricing/infrastructure/GoogleRoutesRoutingProvider.java`
- `backend/src/main/java/eu/taxido/backend/pricing/infrastructure/PricingConfiguration.java`
- `backend/src/test/java/eu/taxido/backend/Ad02Settings.java`
- `backend/src/test/java/eu/taxido/backend/AutomaticDispatchAd02IntegrationTest.java`
- `backend/src/test/java/eu/taxido/backend/AutomaticDispatchConfigurationTest.java`
- `backend/src/test/java/eu/taxido/backend/AutomaticDispatchEvidenceFixture.java`
- `backend/src/test/java/eu/taxido/backend/DispatchOffersIntegrationTest.java`
- `backend/src/test/java/eu/taxido/backend/FullRideTestEnvironment.java`
- `backend/src/test/java/eu/taxido/backend/GeographicDriverDiscoveryIntegrationTest.java`
- `backend/src/test/java/eu/taxido/backend/GoogleRouteMatrixEtaTest.java`
- `backend/src/test/java/eu/taxido/backend/MatrixHttpStub.java`
- `backend/src/test/java/eu/taxido/backend/dispatch/application/AutomaticDispatchRankingTest.java`
- `backend/src/test/java/eu/taxido/backend/dispatch/application/AutomaticOfferTestBridge.java`
- `backend/src/test/java/eu/taxido/backend/dispatch/application/AutomaticSystemOfferTest.java`
- `backend/src/test/java/eu/taxido/backend/dispatch/infrastructure/EtaProviderGuardTest.java`
- `docs/product/automatic-dispatch-ad02-evidence/README.md`
- `docs/product/automatic-dispatch-ad02-evidence/ad01-regression-results.json`
- `docs/product/automatic-dispatch-ad02-evidence/fixture.sh`
- `docs/product/automatic-dispatch-ad02-evidence/geo-benchmark.json`
- `docs/product/automatic-dispatch-ad02-evidence/i19-regression-results.json`
- `docs/product/automatic-dispatch-ad02-evidence/runtime-metrics.json`
- `docs/product/automatic-dispatch-ad02-evidence/verify.sh`
- `docs/product/automatic-dispatch-architecture.md`
- `docs/product/automatic-dispatch-eta.md`
- `docs/product/automatic-dispatch-system-offer.md`
- `docs/product/frontend-api-gap-analysis.md`
- `docs/product/frontend-mvp-roadmap.md`
- `docs/product/automatic-dispatch-ad02-evidence/changed-files.md`
- `docs/product/automatic-dispatch-ad02-evidence/gate-results.json`
- `docs/product/automatic-dispatch-ad02-evidence/benchmark.md`
