# DRV-02A — evidence, reproduction and open gates

Baseline was clean `dev` / `origin/dev` `93225b4f5d99350f4f051b16aba5f6a80008eb6a` after `git fetch origin`;
HEAD and origin had 0/0 divergence. DRV-01 runtime checkpoint is `73af8a1545b3906284d794860395d19aefdbdaec`.
No branch, worktree, PR, Actions, reset, rebase or force push. Only relevant Driver UI, tests, runners and
new DRV-02A documentation/evidence are delivered. Historical evidence is preserved.

## Build and JVM

[Build results](build-results.json), [162 JVM tests](jvm-results.json), [APK SHA-256](apk-sha256.json).
Debug, unsigned release, instrumentation APK and lint passed; lint has 0 errors and 3 pre-existing warnings.
The pre-change baseline invocation reused cached 153-test results; it is not reported as a new baseline execution.
The final changed-code JVM suite executed successfully: 162 tests, 0 failures/errors/skips.

The same Unicode-checkout workaround as DRV-01 is required: `R:` points to this checkout (not another worktree),
`GRADLE_USER_HOME=C:\Android\Gradle\user-home`, `JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=C:\Android`.
From `R:\mobile\driver-android`:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease assembleDebugAndroidTest lintDebug '-Pkotlin.incremental=false' --max-workers=2 --console=plain
```

Original safety tests remain: mutex, pre-POST durable storage, encrypted v1 compatibility/failure, no unsafe replay,
strict receipt identity, session/account isolation, stale HTTP publication, polling/backoff/paging, push correlation,
Active Ride, GPS/shift and navigation boundaries. New tests cover presentation guards, effective status versus clock,
both confirmation cancels, first-read-failure invalidation, double DECLINE/opposite ACCEPT, exact offer selection,
NETWORK/503 original-intent reconciliation for both operations and definitive 409 without receipt/retry.

## API37 device and renders

[Device results](device-results.json), [168 screenshot hashes](screenshots.json).
Dedicated `taxido_cust03_driver_api37` emulator only:

```powershell
python -B mobile/driver-android/scripts/run_drv02a_device.py --serial emulator-5580
```

The runner asserts AVD/API identity and installs only the test APKs. Four new tests run at 768×1600,
720×1600 and 1600×768 pixels with density320 (384dp/360dp portrait and 800×384dp landscape).
Light/dark and Compose font100/200% render every scene. The 21-test retained shell/security/operations
block checks other destinations, secure storage, original controls, Active Ride, shift, push settings and navigation UI.
Device rendering never disables production FLAG_SECURE; it captures only synthetic Compose hosts with no real identity,
contact, precise stops or credentials. Absolute fixture timestamps are synthetic, not an extension of the real 20-second offer window.

Representative dark100 renders:

- [Offers List](screenshots/drv02a-768x1600-dark-100-list.png)
- [Offer Detail](screenshots/drv02a-768x1600-dark-100-detail.png) and [detail actions](screenshots/drv02a-768x1600-dark-100-detail-action.png)
- [Accept Confirmation](screenshots/drv02a-768x1600-dark-100-accept.png)
- [Decline Confirmation](screenshots/drv02a-768x1600-dark-100-decline.png)
- [Expired](screenshots/drv02a-768x1600-dark-100-expired.png) / [Revoked](screenshots/drv02a-768x1600-dark-100-revoked.png)
- [Loading](screenshots/drv02a-768x1600-dark-100-loading.png) / [Error](screenshots/drv02a-768x1600-dark-100-error.png)
- [Accepted Receipt](screenshots/drv02a-768x1600-dark-100-accepted.png)
- [Pending](screenshots/drv02a-768x1600-dark-100-pending.png) / [Empty](screenshots/drv02a-768x1600-dark-100-empty.png)

The initial Back test encountered Espresso's covered-Activity root focus selection; targeting the native dialog root
explicitly preserves the original no-mutation/cancel/dismissal assertions. An intermediate raw-key test did not dismiss
the dialog on API37 and was removed. [Attempt evidence](initial-device-attempt.json). This is not an I22 root-cause claim.
Render review also moved detail actions into a bottom area at ordinary text/portrait height, with full-scroll fallback
for larger text/shorter viewports. Pinned actions are tested as visible controls; offscreen content still must scroll
into view. No production command or security assertion was relaxed.

## Android ↔ backend and process recovery

Final [Driver](i25-c-driver-results.json), [Customer](i25-c-customer-results.json) and
[server](i25-c-server-results.json) gates passed on the [final APK identities](i25-c-apk-sha256.json).
The final race winner was **ACCEPT**; both the main ride and accepted race ride completed through Driver UI.
The earlier CANCEL-winner run is recorded separately below. Local notification → exact offer → explicit ACCEPT →
receipt → Active Ride, actual GPS/FGS, all five customer-observed server states, history after process death,
reservation/audit invariants and both apps' PII log scans passed. These are real Spring/PostgreSQL/AD03
and two actual Android APKs, with local provider adapters rather than live Google/Firebase.

Native [DECLINE](process-death-decline.json) and [ACCEPT](process-death-accept.json) both passed: two
instrumentation tests each, real PID replacement, unchanged pending ciphertext, no bootstrap/reconciliation
mutation replay, exact original server receipt and PII-free logs. ACCEPT opened its actual Active Ride.
[Decline server checks](process-death-decline-server-results.json) retain the original SQL/next-driver assertions.
[Recorded test-harness attempts](recovery-test-attempts.json) explain the corrected menu selector and timing.
Menu selectors now target the popup because Home also contains an offers action. The original next-driver
OFFERED/SQL gate executes before process replacement within its unchanged 20-second response window;
post-restart verification still requires A's original server-confirmed DECLINED and cleared pending.
No security assertion was removed and no production recovery implementation changed.

The existing I25-C and I21 fixtures are used without backend source/API changes. Their PostgreSQL/Mailpit containers
are disposable; real Spring/AD03 creates SYSTEM offers and server receipts. Matrix/Routes/FCM adapters remain local.
Private manifests and raw logs stay in ignored `.cache/drv02a`, never versioned.

Cross-app reproduction: start `AndroidCrossAppFixture` using `target/i25-classpath.txt` and the existing
`TAXIDO_D1_TECH=yes`, `TAXIDO_I25_C_FIXTURE=yes` opt-ins. Use one of the existing race ordering options if needed.
Then run:

```powershell
python -B mobile/driver-android/scripts/run_drv02a_cross_app.py --customer emulator-5578 --driver emulator-5580
```

Native pending recovery reproduction (after the cross-app fixture is shut down):

```powershell
python -B mobile/driver-android/scripts/run_drv02a_recovery.py --serial emulator-5580 --operation DECLINE
python -B mobile/driver-android/scripts/run_drv02a_recovery.py --serial emulator-5580 --operation ACCEPT
```

The recovery runner starts the unchanged I21 fixture, accepts only synthetic identities, creates a real offer through
the original scheduler, loses the response after a real committed decision, then launches the normal Activity.
Host force-stop/relaunch must replace PID, preserve exact pending ciphertext and leave the business mutation count
unchanged. Unblocking reads must recover only the original server receipt; ACCEPT opens its actual Active Ride.
No automatic retry, fabricated receipt or new production test endpoint is added.

The earlier [CANCEL-winner cross-app checkpoint](i25-c-cancel-winner-server-results.json) passed the real
Customer→Driver lifecycle, local notification tap, history after Customer process death, race single-winner,
reservation/audit and log-privacy checks. Its [own APK identities](i25-c-cancel-winner-apk-sha256.json) are retained.
It preceded formatting-only changes to the new runtime source and the final test helper refinements.

## Open gates

| Gate | Status |
|---|---|
| Actual reference review | **VISUAL_REFERENCE_REVIEWED**; archive and extracted hashes verified |
| User visual approval | **VISUAL_APPROVAL_PENDING** |
| Historic I22 receipt navigation, [Issue #16](https://github.com/jelgorn/TAXIDO/issues/16) | **OPEN / INCONCLUSIVE**; no new RCA or claimed fix |
| Live Google/Firebase provider | **BLOCKED**, no live provider calls in this stage |
| Physical TalkBack/Switch Access/OEM/GPS and in-motion use | **NOT RUN** |
| API levels other than the API37 emulator | **NOT RUN** |
| Full backend/web regression and original full I22 flaky suite | **NOT RUN** in this stage; runtime contracts unchanged and historic I22 risk retained |
| Signed production APK / D2B / D2-LIVE | **BLOCKED** |
| DRV-02B / DRV-02C | **NOT STARTED**, requires a separate assignment |

Automated semantics, minimum48dp targets, text200%, scroll/Back, theme and viewport evidence are not physical
accessibility or road-use approval. See [implementation](../drv02a-driver-offers.md) and
[actual reference differences](../drv02a-reference-comparison.md). DRV-02B can be separately scoped after reviewing this
checkpoint and its open risks; this evidence does not close the release gate.
