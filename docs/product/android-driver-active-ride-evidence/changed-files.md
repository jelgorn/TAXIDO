# I22 — zmenené súbory

Inventár voči I21 `1becc07e5801329166c4aa88338b905693f106b8`. Bez backend production zmeny, migrácie, web zdrojov alebo historickej evidence.

- Produkcia: plná ride projekcia/parser/UI, existujúci DRIVER repository/ViewModel a spoločný command coordinator; existujúci Activity auth hook revaliduje pri RESUME.
- Testy: strict DTO, HTTP, command/storage/session races, Compose, skutočný Android/Spring fixture a host process-death harness.
- Dokumentácia: I22 kontrakty/evidencia, aktuálna architektúra a roadmap.

| Súbor | Zmena |
|---|---|
| `backend/src/test/java/eu/taxido/backend/AndroidActiveRideDeviceFixture.java` | nový |
| `backend/src/test/java/eu/taxido/backend/AndroidActiveRideHttpIntegrationTest.java` | nový |
| `docs/product/android-driver-active-ride-evidence/gate-results.json` | nový |
| `docs/product/android-driver-active-ride-evidence/changed-files.md` | nový |
| `docs/product/android-driver-active-ride-evidence/README.md` | nový |
| `docs/product/android-driver-active-ride.md` | nový |
| `docs/product/android-foundation.md` | upravený |
| `docs/product/frontend-mvp-roadmap.md` | upravený |
| `mobile/android/app/src/androidTest/java/eu/taxido/mobile/ActiveRideDeviceSupport.kt` | nový |
| `mobile/android/app/src/androidTest/java/eu/taxido/mobile/ActiveRideUiDeviceTest.kt` | nový |
| `mobile/android/app/src/androidTest/java/eu/taxido/mobile/I22DeviceSuite.kt` | nový |
| `mobile/android/app/src/androidTest/java/eu/taxido/mobile/LiveActiveRideDeviceTest.kt` | nový |
| `mobile/android/app/src/androidTest/java/eu/taxido/mobile/LiveActiveRideRecoveryDeviceTest.kt` | nový |
| `mobile/android/app/src/androidTest/java/eu/taxido/mobile/LiveDriverDeviceTest.kt` | upravený |
| `mobile/android/app/src/androidTest/java/eu/taxido/mobile/RidePrivacyRule.kt` | nový |
| `mobile/android/app/src/main/java/eu/taxido/mobile/app/MainActivity.kt` | upravený |
| `mobile/android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverRepository.kt` | upravený |
| `mobile/android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverScreen.kt` | upravený |
| `mobile/android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverViewModel.kt` | upravený |
| `mobile/android/app/src/main/java/eu/taxido/mobile/feature/offers/DriverCommands.kt` | upravený |
| `mobile/android/app/src/main/java/eu/taxido/mobile/feature/offers/PendingCommand.kt` | upravený |
| `mobile/android/app/src/main/java/eu/taxido/mobile/feature/ride/ActiveRideJson.kt` | nový |
| `mobile/android/app/src/main/java/eu/taxido/mobile/feature/ride/ActiveRideModels.kt` | nový |
| `mobile/android/app/src/main/java/eu/taxido/mobile/feature/ride/ActiveRideScreen.kt` | nový |
| `mobile/android/app/src/test/java/eu/taxido/mobile/ActiveRideCommandsTest.kt` | nový |
| `mobile/android/app/src/test/java/eu/taxido/mobile/ActiveRideHttpTest.kt` | nový |
| `mobile/android/app/src/test/java/eu/taxido/mobile/ActiveRideJsonTest.kt` | nový |
| `mobile/android/app/src/test/java/eu/taxido/mobile/ActiveRideViewModelTest.kt` | nový |
| `mobile/android/app/src/test/java/eu/taxido/mobile/DriverFixtures.kt` | upravený |
| `mobile/android/app/src/test/java/eu/taxido/mobile/DriverHttpTest.kt` | upravený |
| `mobile/android/app/src/test/java/eu/taxido/mobile/EncryptedCommandStoreTest.kt` | upravený |
| `mobile/android/app/src/test/java/eu/taxido/mobile/RideFixtures.kt` | nový |
| `mobile/android/scripts/Run-ActiveRideDeviceGate.ps1` | nový |

Spolu **33 súborov**. `LiveDriverDeviceTest` mení iba text selectoru nahradeného ACTIVE placeholdera; historické assertiony ostali zachované. Žiadny APK, fixture manifest, logcat, customer údaj ani local.properties nie je súčasťou commitu.
