# DRV-02B — evidence and reproduction

Baseline: clean local `dev` initially `f3367eddff15f20c36f4f509898b0eb66656330e`, safe `git fetch origin`, reviewed eight incoming commits, `git merge --ff-only origin/dev` to requested `d3782cff3fc6f3c77792f11d8a7834ac533e04a7`. Work stayed directly on dev. No branch/worktree/PR/Actions/reset/rebase/force push. Historical evidence is preserved; none of its PASS counts are reported as new execution.

## Production scope and safety

Exactly four runtime sources:

- `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/ride/ActiveRideScreen.kt`
- `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/ride/ActiveRidePresentation.kt` (new)
- `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/home/DriverAppShell.kt`
- `mobile/driver-android/app/src/main/java/eu/taxido/mobile/feature/driver/DriverScreen.kt`

The screen observes DriverState and delegates the existing callbacks. DriverViewModel/Repository/Commands/Auth, strict parsers/HTTP, encrypted v1 envelope/AAD/Keystore, process-wide mutex, foreground polling, session epoch/generation, FCM, GPS/FGS and DriverNavigationOwner are unchanged. Backend/API/database, web, Customer runtime, dependencies and permissions are unchanged. No persistence, command retry engine, provider call, map overlay, geocoder, dial intent, ETA or financial claim is introduced. Contact is not saved, logged or captured. Production FLAG_SECURE remains enabled.

## Build and JVM

New baseline execution: [162/162 JVM](baseline-jvm-results.json). Final execution: [167/167 JVM](jvm-results.json), including five presentation tests plus all existing tests. [Build/lint](build-results.json), [APK hashes](apk-sha256.json). Debug + unsigned release + instrumentation APK and lintDebug; lint 0 errors, 3 pre-existing warnings. Customer debug/test APK built from this same checkout for cross-app tests; Customer runtime was not edited.

This checkout uses existing `T:` path alias, not `R:` (which belongs to a different checkout). `GRADLE_USER_HOME=C:\Android\Gradle\user-home`, `JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=C:\Android`. Ignored local.properties uses escaped SDK path and isolated loopback debug origin; no live provider keys are configured.

```powershell
cd T:\mobile\driver-android
.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease assembleDebugAndroidTest lintDebug '-Pkotlin.incremental=false' --max-workers=2 --console=plain
cd ..\customer-android
.\gradlew.bat assembleDebug assembleDebugAndroidTest '-Pkotlin.incremental=false' --max-workers=2 --console=plain
```

The first lint attempt rejected only the untracked local SDK property escaping; fixed before final PASS. Device harness attempts are [recorded separately](initial-device-attempt.json): a new identity assertion needed the dialog root, and the retained shell fixture needed its new ACTIVE_RIDE slot with its own scroll. Original command counts, Back, ciphertext, identity and recovery assertions are retained. No retry click, artificial sleep or timeout increase masks a production failure.

## Android API37 and synthetic screenshots

Dedicated `taxido_cust03_driver_api37` on emulator-5580 only, density320. Matrix is 384dp portrait (768×1600), 360dp portrait (720×1600), landscape800×384dp (1600×768); each renders light/dark, font100/200. Native confirmation windows are additionally tested with actual Android `font_scale=2`, because a Compose-host LocalDensity override does not propagate into a native Dialog window. The final font200 confirmation PNGs come from the system-font test, with separate top/actions captures. Real Compose controls and native dialogs are used; no provider/backend is involved in the synthetic matrix. Fixtures have no contact, credentials or real GPS: zero-coordinate test stops are unrelated to any person. Only the synthetic Compose root/dialog is captured, without altering production FLAG_SECURE.

```powershell
python -B mobile/driver-android/scripts/run_drv02b_device.py --serial emulator-5580
```

The matrix checks phase-specific action, original-booking identity, native Back/cancel, double tap, busy/no-success, stale/suspended/contact404/wrong booking guards, original pending recovery, 48dp targets, long contact/eightVIA at200%, scroll reachability and stable portrait CTA bounds under refresh. The retained shell/security/operations/Offers/navigation block preserves other destinations.

[Exact matrix APK identities](device-apk-sha256.json); later live-test selector edits change only the instrumentation APK. The production debug APK stays identical across the matrix, I22 and both cross-app runs.

Final [device results](device-results.json): **47 PASS / 0 FAIL / 0 SKIPPED**, including 24 phase/safety tests, 3 actual-system-font200 confirmation tests and 20 retained shell/security/operations/Offers/navigation tests. [330 screenshot hashes](screenshots.json); [representative actual visual review](visual-review.json).

- [ASSIGNED dark](screenshots/drv02b-768x1600-dark-100-assigned.png), [ARRIVED](screenshots/drv02b-768x1600-dark-100-arrived.png), [IN_PROGRESS](screenshots/drv02b-768x1600-dark-100-in-progress.png).
- [ARRIVE confirmation](screenshots/drv02b-768x1600-dark-100-arrive.png), [START](screenshots/drv02b-768x1600-dark-100-start.png), [COMPLETE](screenshots/drv02b-768x1600-dark-100-complete.png).
- [Completed receipt](screenshots/drv02b-768x1600-dark-100-completed.png), [CompletionA/currentB](screenshots/drv02b-768x1600-dark-100-completion-a-active-b.png), [A receipt](screenshots/drv02b-768x1600-dark-100-completion-a-active-b-receipt.png).
- [Loading](screenshots/drv02b-720x1600-light-100-loading.png), [refreshing](screenshots/drv02b-768x1600-dark-100-refreshing.png), [stale](screenshots/drv02b-720x1600-dark-100-stale.png), [network error](screenshots/drv02b-720x1600-dark-100-error.png), [suspended](screenshots/drv02b-720x1600-dark-100-suspended.png), [pending](screenshots/drv02b-720x1600-light-100-pending.png), [absent](screenshots/drv02b-768x1600-light-100-absent.png).
- Actual Android [font200 START light](screenshots/drv02b-768x1600-light-200-start.png), [landscape/font200 COMPLETE top](screenshots/drv02b-1600x768-dark-200-complete.png) and [actions](screenshots/drv02b-1600x768-dark-200-complete-actions.png).
 Actual image review is separate from technical assertions and is recorded in [reference comparison](../drv02b-reference-comparison.md). **VISUAL_APPROVAL_PENDING**.

## Real Spring/PostgreSQL lifecycle and recovery

[322/322 focused backend integration tests](backend-results.json) executed anew: AndroidActiveRideHttpIntegrationTest, DriverArrivalIntegrationTest, RideStartIntegrationTest, RideCompletionIntegrationTest and RideRecoveryIntegrationTest. This includes real ownership/authorization, forbidden START, completion replay/idempotence, contact scope, wrong identity, post-commit loss, active404/newB and originalA replay. It is not the full Maven suite.

```powershell
cd T:\backend
.\mvnw.cmd -q -DskipTests test-compile dependency:build-classpath '-Dmdep.outputFile=target/drv02b-classpath.txt' '-Dmdep.regenerateFile=true'
.\mvnw.cmd -q '-Dtest=AndroidActiveRideHttpIntegrationTest,DriverArrivalIntegrationTest,RideStartIntegrationTest,RideCompletionIntegrationTest,RideRecoveryIntegrationTest' test
```

Final real Android [I22 device results](i22-device-results.json) and [server invariants](i22-server-results.json): **10 prepare PASS + 1 full recovery PASS**, zero failures/skips on the final run. Actual permission revoke/process replacement, unchanged ciphertext and zero bootstrap mutation replay passed. The full contact replacement/account-switch/abort scenario passed, while historical Issue #16 stays OPEN / INCONCLUSIVE.

Dedicated Android I22 reproduction (runner owns and shuts down the unchanged Spring/PostgreSQL fixture):

```powershell
python -B mobile/driver-android/scripts/run_drv02b_recovery.py --serial emulator-5580
```

The original prepare suite has 10 tests after expanding the synthetic ActiveRide UI class from five to eight tests. Real prepare includes normal server lifecycle and receipts, logout/PAUSE contact removal, committed START response loss with read-only recovery, committed COMPLETE A loss/active404 and new B without success. Host then verifies actual process replacement after permission revoke and force-stop, byte-for-byte unchanged ciphertext and zero business mutations during bootstrap. [Recovery harness attempt](recovery-test-attempts.json) records the old START manual-read selector becoming absent after existing read-only reconciliation on entry to RECOVERY. The updated test asserts the original IN_PROGRESS, cleared pending and unchanged mutation count, without a retry click or production change. The full original recovery method explicitly replays A, checks preserved B, completes B through UI, verifies suspension/contact denial, held-old-contact cancellation and replacement, actual account switch and ADMIN abort. No contact/stop snapshots are persisted; raw logs/manifests stay ignored in `.cache/drv02b`.

## Real Android ↔ Android cross-app

Both actual APKs + unchanged Spring/PostgreSQL/AD03 fixture, local Matrix/Routes/FCM adapters; no live Google/Firebase. Main flow: Customer create CASH → SYSTEM offer/local notification → Driver ACCEPT receipt → repeated Home/Active Ride navigation → ARRIVE → START → COMPLETE → Customer HISTORY after Customer process death. Each customer-observed phase is real server state, with reservation/audit and PII-free-log assertions. Both race outcomes passed on identical final production/test APK identities: [ACCEPT server](cross-app-accept/server-results.json), [Customer](cross-app-accept/i25-c-customer-results.json), [Driver](cross-app-accept/i25-c-driver-results.json), [APK identities](cross-app-accept/i25-c-apk-sha256.json); [CANCEL server](cross-app-cancel/server-results.json), [Customer](cross-app-cancel/i25-c-customer-results.json), [Driver](cross-app-cancel/i25-c-driver-results.json), [APK identities](cross-app-cancel/i25-c-apk-sha256.json). Each run has 2 Customer + 1 Driver tests PASS, no failures/skips, and both app PII log scans PASS. The ACCEPT race ride also completed through the Driver UI; CANCEL has no reservation for its cancelled race booking. See [final gate summary](gate-results.json).

```powershell
python -B mobile/driver-android/scripts/run_drv02b_cross_app.py --customer emulator-5578 --driver emulator-5580 --race ACCEPT
python -B mobile/driver-android/scripts/run_drv02b_cross_app.py --customer emulator-5578 --driver emulator-5580 --race CANCEL
```

Each runner refuses an existing fixture manifest, starts isolated disposable services, uses synthetic accounts, preserves all existing assertions, records exact APK hashes, and shuts down its own fixture. No historic cross-app PASS is carried onto the new hash.

## Open gates

| Gate | Status |
|---|---|
| Actual 03N/04B.2/04C archive and reference review | VISUAL_REFERENCE_REVIEWED; [verified provenance](reference-provenance.json) |
| User design approval | **VISUAL_APPROVAL_PENDING** |
| Historical I22 intermittent receipt navigation, [Issue #16](https://github.com/jelgorn/TAXIDO/issues/16) | **OPEN / INCONCLUSIVE**, no new RCA/claimed fix |
| Physical TalkBack, Switch Access, OEM, real GPS and in-motion use | **NOT RUN** |
| Android API levels other than emulator API37 | **NOT RUN** |
| Full Maven/web regression | **NOT RUN**; no backend/web runtime edits |
| Live Google/Firebase/SMTP/TLS/provider gates | **BLOCKED** |
| Signed production APK / D2B / D2-LIVE | **BLOCKED** |
| DRV-02C Navigation/Recovery redesign | **NOT STARTED** |

Readiness for the separately scoped DRV-02C does not close the above release gates. This checkpoint covers the Active Ride presentation and its unchanged I22 integration only.
