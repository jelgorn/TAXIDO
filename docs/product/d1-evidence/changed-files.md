# D1 changed files

Base: `470a087a757629ba083c73c2cbdffadfe0785a01`; existing `dev`. No production source, migrations or historical evidence changed.

- `README.md`
- `backend/demo/Run-D1.ps1`
- `backend/src/test/java/eu/taxido/backend/AndroidActiveRideDeviceFixture.java`
- `backend/src/test/java/eu/taxido/backend/D1DispatchIntegrationTest.java`
- `backend/src/test/java/eu/taxido/backend/D1IntegratedDeviceFixture.java`
- `backend/src/test/java/eu/taxido/backend/D1LoopbackContainers.java`
- `backend/src/test/java/eu/taxido/backend/D1ProviderConfiguration.java`
- `backend/src/test/java/eu/taxido/backend/FullRideTestEnvironment.java`
- `backend/src/test/resources/META-INF/services/org.testcontainers.core.CreateContainerCmdModifier`
- `docs/product/d1-evidence/README.md`
- `docs/product/d1-evidence/changed-files.md`
- `docs/product/d1-evidence/gate-results.json`
- `docs/product/d1-integrated-demo.md`
- `docs/product/d1-pilot-gates.md`
- `docs/product/d1-readiness-assessment.md`
- `docs/product/frontend-mvp-roadmap.md`
- `docs/product/mobile-product-architecture.md`
- `mobile/android/app/src/androidTest/java/eu/taxido/mobile/D1DeviceTest.kt`
- `mobile/android/scripts/Run-D1DeviceGate.ps1`
- `web/e2e-real/d1-server.mjs`
- `web/e2e-real/d1.spec.ts`
- `web/playwright.d1.config.ts`

Test-only shared harness changes add a D1 stage with safe ADMIN bootstrap/Fleet setup and forward browser cookie/CSRF headers through the isolated gateway. New Testcontainers SPI binds D1 session ports including Ryuk to loopback. New cross-client/scheduler tests, launcher and runbooks cover D1. APK/JAR production configuration is unchanged.
