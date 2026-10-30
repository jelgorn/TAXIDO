# DRV-02C — reproducible evidence and gate boundaries

Baseline: clean local `dev` at `d3782cff3fc6f3c77792f11d8a7834ac533e04a7`; safe fetch and fast-forward to requested `697cbee7282e6bd00b8b15b70899d83258b33272`. Work stays directly on dev. Historical evidence remains unchanged. [Implementation and status/action mapping](../drv02c-driver-navigation-recovery.md), [actual reference comparison](../drv02c-reference-comparison.md), [reference hashes](reference-provenance.json).

Final technical execution: **173 JVM / 322 focused backend / 65 display-and-retained-UI / 1 MN01 / 11 I22 / 4 I21 / 2 MD01 / 6 cross-app test executions PASS**, zero failures/skips in the final runs. These are execution counts, including repeated retained tests, not a count of unique device methods. Both cross-app race outcomes and the final display matrix have identical final APK identities. **612 synthetic PNGs** are hash-verified. [Final gates](gate-results.json), [security/scope review](security-results.json). The Driver UI is ready for a common technical QA checkpoint with the visual/provider/physical gates below still open.

## Environment and production scope

Windows, JDK 21, Android API 37, SDK/build tools/locked Gradle dependencies unchanged. **R:** aliases this checkout; **T:** is a different checkout and is not used. `GRADLE_USER_HOME=C:\Android\Gradle\user-home`, `JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=C:\Android`. Ignored local.properties retains isolated loopback API origins. No live Google/Firebase key or production provider request is used. Dedicated existing AVDs: `taxido_cust03_driver_api37` / emulator-5580, `taxido_cust02_api37` / emulator-5578. PostgreSQL 17.11 Testcontainers and original test-only Spring fixtures provide isolated server lifecycle; routing/matrix use local stubs.

Production changes: DriverNavigationScreen, new NavigationPresentation, minimum 48dp informational controls in NavigationInformation, new DriverRecoveryScreen/RecoveryPresentation, RECOVERY slot and blocked-pending Home link in DriverAppShell, callback integration and removal of old diagnostic retry actions in DriverScreen. No command/repository/ViewModel, navigation owner/engine/bridge, auth/storage/parser/API, GPS/FGS/FCM, permissions/dependencies, backend, Customer runtime or web change. The exact scope/security review is recorded separately. No contacts or real GPS are included in synthetic screenshot hosts; production FLAG_SECURE and backup exclusions remain enabled.

## Build and JVM

[Baseline JVM](baseline-jvm-results.json):167 tests. [Current JVM](jvm-results.json):173 tests, including six new presentation/identity classification tests and all existing driver/auth/storage/command/navigation tests. [Build/lint](build-results.json), [APK SHA-256](apk-sha256.json). Debug, unsigned release, test APK and lintDebug are separate from live operation. Lint has 0 errors and 3 existing warnings. Customer debug/test APKs are rebuilt from this checkout for E2E; Customer runtime is unchanged.

```powershell
cd R:\mobile\driver-android
.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease assembleDebugAndroidTest lintDebug '-Pkotlin.incremental=false' --max-workers=2 --console=plain
cd ..\customer-android
.\gradlew.bat assembleDebug assembleDebugAndroidTest '-Pkotlin.incremental=false' --max-workers=2 --console=plain
```

Initial failed attempts are [recorded](test-attempts.json). Selectors were adapted to actual native dialog roots and scrollable actions, without weakening original identity, mutation-count, receipt, ciphertext, contact or late-callback assertions. No new touch RCA, retry click, timeout increase or production workaround masks Issue16.

## Android presentation, accessibility geometry and sanitized screenshots

```powershell
python -B mobile/driver-android/scripts/run_drv02c_device.py --serial emulator-5580
```

Actual results and installed APK identities: [device matrix](device-results.json). Portrait384dp/360dp and landscape800×384dp, density320, light/dark, font100/200. The native retry dialog is also tested with actual Android `font_scale=2`; a Compose LocalDensity override alone cannot establish native-dialog scaling. New matrix covers all 16 NavigationStatus values, pickup pre-start, ARRIVED no-plan, GUIDING test viewport, VIA/dropoff arrival, recovery ACCEPT/COMPLETE A, still pending, confirmed receipt, network/server/protocol/storage/auth/account blockers, every operation's retry confirmation, Back/dismiss/recomposition without commands, identity invalidation,48dp actions and test viewport/control non-overlap. Retained Active Ride, shell, Offers, storage, location, notifications and navigation tests run separately on the same APKs.

Only synthetic Compose roots and test dialogs are captured. No production screenshot-security flag is changed. Test viewport text explicitly identifies FAKE ENGINE / no live map/GPS/Google guidance. [Screenshot manifest and hashes](screenshots.json); captures with `heading`, `actions` or `confirmation-actions` identify the scroll position, rather than claiming that all200% text fits one frame. [Actual representative image review](visual-review.json) is distinct from automated geometry assertions. **VISUAL_APPROVAL_PENDING.**

## Spring/PostgreSQL and original device flows

```powershell
cd R:\backend
.\mvnw.cmd -q -DskipTests test-compile dependency:build-classpath '-Dmdep.outputFile=target/drv02c-classpath.txt'
.\mvnw.cmd -q '-Dtest=AndroidActiveRideHttpIntegrationTest,DriverArrivalIntegrationTest,RideStartIntegrationTest,RideCompletionIntegrationTest,RideRecoveryIntegrationTest' test
cd ..
python -B mobile/driver-android/scripts/run_drv02c_navigation.py --serial emulator-5580
python -B mobile/driver-android/scripts/run_drv02c_recovery.py --serial emulator-5580
python -B mobile/driver-android/scripts/run_drv02c_offers_recovery.py --serial emulator-5580 --operation ACCEPT
python -B mobile/driver-android/scripts/run_drv02c_offers_recovery.py --serial emulator-5580 --operation DECLINE
python -B mobile/driver-android/scripts/run_drv02c_push.py --serial emulator-5580
```

[Focused backend results](backend-results.json):322 tests, zero failures/errors/skips. This is not the complete Maven suite. Original MN01 device flow uses real login/MD02/SYSTEM offer/ACCEPT/server lifecycle and injected fake navigation only; original I22 recovery proves process replacement, permission revoke, unchanged ciphertext, zero bootstrap mutation and explicit original COMPLETE A preserving B. Original I21 ACCEPT/DECLINE recovery proves read-only original receipt recovery after process death. Each fresh fixture validates its own server invariants and privacy log scan; execution results are separate files, not inherited historical PASS.

Actual original device runs:

- [MN01 device](navigation-device-results.json), [server](navigation-server-results.json): 1 test; 2 explicit fake route requests / 3 destinations; 0 Google route requests; no automatic lifecycle commands or GPS upload from navigation. ARRIVED asserts the existing disabled Active Ride navigation button plus unchanged request count, rather than activating that disabled control. Waypoint, cleanup, orientation and late-callback assertions remain.
- [I22 device](i22-device-results.json), [server](i22-server-results.json): 10 preparation + 1 recovery tests; actual replacement/revoke, identical ciphertext, zero bootstrap business replay, original COMPLETE A and preserved B, contact replacement/suspension/account isolation.
- [ACCEPT process death](process-death-accept.json), [server](process-death-accept-server-results.json); [DECLINE process death](process-death-decline.json), [server](process-death-decline-server-results.json): 2 tests per operation, unchanged ciphertext and no bootstrap/reconciliation mutation.
- [MD01 tap/process recovery](push-device-results.json), [server](push-server-results.json): 2 tests; real Android permission denial, background notification, immutable PendingIntent tap, exact offer revalidation, duplicate suppression, expiry, explicit accept, logout/account isolation and encrypted push-context process recovery. Provider is a local stub and payload is injected only in the test APK. **Real Firebase transport/delivery remains NOT RUN.** Test selectors follow the existing shell operations destination and current expiry label; authorization/no-auto-POST assertions are retained.

Every run records its own actual APK hashes. The production Driver APK stays identical across final server/device flows. Test-only selector/diagnostic changes during verification produce separately recorded instrumentation identities; both final cross-app race outcomes and the final display matrix use the same final instrumentation APK. [Exact scope/security review](scope-results.json).

## Cross-app current-build E2E

```powershell
python -B mobile/driver-android/scripts/run_drv02c_cross_app.py --customer emulator-5578 --driver emulator-5580 --race ACCEPT
python -B mobile/driver-android/scripts/run_drv02c_cross_app.py --customer emulator-5578 --driver emulator-5580 --race CANCEL
```

The unchanged I25-C fixture drives Customer Android → actual AD03 SYSTEM offer → Driver ACCEPT/Active Ride → ARRIVE/START/COMPLETE → Customer HISTORY. It also validates real ACCEPT-winner and CANCEL-winner races using both current APK identities, server capacity/audit invariants, customer process death and PII log scans. Race results and APK identities are stored in separate `cross-app-accept` and `cross-app-cancel` directories. A successful race outcome alone is not a live provider or production release gate.

## Gates

See [exact final gates](gate-results.json). Implementation checkpoint, technical verification, visual approval, live provider verification and production readiness are independent.

| Gate | Boundary |
|---|---|
| Implementation / technical QA | Assess only the actual current execution records and hashes above |
| Visual sign-off | **VISUAL_APPROVAL_PENDING** despite reference review and synthetic screenshots |
| Google project/restricted key/billing/Terms/native live viewport/guidance | **BLOCKED / NOT RUN**; fake engine cannot prove these |
| Home map-only PoC | **NOT RUN / out of scope** |
| Physical TalkBack/OEM/GPS outage/tunnel/road use | **NOT RUN** |
| Full backend Maven regression | **NOT RUN**; focused 322 tests only |
| Full legacy browser D1 orchestration / real FCM delivery | **NOT RUN**; requested Android↔Android flow and isolated MD01 tap gates are separate |
| Issue16 intermittent I22 | **OPEN / INCONCLUSIVE**, no new RCA/claimed fix |
| D2B/D2-LIVE and production release readiness | **BLOCKED**, unsigned release and missing provider/physical approval |
| Further implementation stage | **NOT STARTED**, requires new assignment |
