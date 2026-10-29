> Final checkpoint: I22 risk **OPEN**, root cause **INCONCLUSIVE**, no confirmed production bug or fix. Original 6 PASS / 1 FAIL retained; later 35/35 diagnostic PASS and 10/10 gestures do not resolve it. [Release gate and issue](i22-touch-checkpoint.md).

# DRV-01 — evidence and open gates

Baseline `dev` / `origin/dev`: `893f74c3f188f442d30d28663bb3563eb125fb0b`, clean before changes.
No branch/worktree/PR/Actions, reset or force push. Baseline [140 JVM tests](baseline.json) passed before implementation.
This folder is a new checkpoint; DS-01 and I20–I25 historical evidence is unchanged.

## Gates

| Gate | Actual result |
|---|---|
| Driver JVM | [153 tests](jvm-results.json): original 140 + 13 new, 0 failures/errors/skips |
| Debug / unsigned release / test APK | [PASS](build-results.json) |
| Lint | 0 errors, 3 pre-existing warnings |
| API37 presentation + native/security/operations | [36 executed tests](device-results.json), all PASS |
| New screenshots | [132 PNG / SHA-256](screenshots.json), synthetic hosts only |
| Standalone Maps SDK dependency | [No matching dependency](maps-dependency-check.txt); existing Navigation SDK 8.0.0 only |
| I25-C Android↔Android | [ACCEPT winner](i25-c-accept-winner-server-results.json) and [CANCEL winner](i25-c-cancel-winner-server-results.json), both complete new Driver + Customer runs PASS |
| Focused I22 real process/recovery | [7 prepare tests](i22-focused-prepare-results.json) + [1 recovery test](i22-focused-recovery-results.json), [real process/permission replacement](i22-focused-process-death-results.json), [PII-free logs](i22-focused-log-results.json) PASS |
| Extended I22 contact scenario | [Fixture order corrected](i22-extended-results.json); [original earlier failure, root cause INCONCLUSIVE](fixture-correction-results.json), not a full I22 PASS |
| Live Google / Firebase provider | **LIVE_GOOGLE_BLOCKED**; no new live calls |
| Physical TalkBack / Switch Access / OEM | **PHYSICAL_OEM_NOT_RUN**, physical accessibility NOT RUN |
| Visual approval | **VISUAL_REFERENCE_REVIEWED**, **VISUAL_APPROVAL_PENDING** |
| D2B / D2-LIVE | **BLOCKED** |

The automatic accessibility scope is native semantics, text labels, enabled guards, 48dp target assertions, focus/password
handling, scroll/IME and Back, 360/384dp plus actual 800×384dp landscape, light/dark, Compose font 100/200%.
Home 200% renders cover dark availability and pending/active CTA; login/unknown logout cover both themes at both scales.
This scope is **AUTOMATED_ACCESSIBILITY_PASS**, not a physical TalkBack or in-motion safety approval.

## Reproduction

The existing Windows Unicode checkout requires the ASCII `R:` alias to this same checkout, the existing
`GRADLE_USER_HOME=C:\Android\Gradle\user-home`, and `JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=C:\Android`.
This is not a new worktree. From `R:\mobile\driver-android`:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug assembleRelease assembleDebugAndroidTest lintDebug '-Pkotlin.incremental=false' --max-workers=2 --console=plain
```

The incremental flag avoids mixing pre-existing absolute Unicode and alias paths in the local Kotlin cache. No project
toolchain/dependency setting changed. Baseline initially failed before tests due to loopback/class-loading path issues;
the successful baseline and final 153-test run use the same alias/runtime workaround.

Dedicated `taxido_cust03_driver_api37` emulator, API37, loopback-only debug API configuration:

```powershell
python -B mobile/driver-android/scripts/run_drv01_device.py --serial emulator-5580
```

The runner clears only this dedicated test APK, executes native permission/GPS first, feeds emulator GPS, then the three
viewport blocks and existing operations/security tests. Raw private logs are in ignored `.cache/drv01/device`.
The initial native gate ran with pre-existing permissions and correctly failed its denied precondition; the runner ordering
was fixed to clear the test app and provide GPS. The original assertions were not weakened. Subsequent native gate passed.

I25-C uses the existing `AndroidCrossAppFixture` and its documented explicit local opt-ins, disposable PostgreSQL/Mailpit,
Spring runtime and AD03 worker. Start it using the existing I25 classpath/runbook, then:

```powershell
python -B mobile/driver-android/scripts/run_drv01_cross_app.py --customer emulator-5578 --driver emulator-5580
```

The wrapper imports the existing runner unchanged, copies only its private manifest into ignored DRV-01 cache and redirects
results to this folder. It never rewrites I25 versioned evidence. Business provisioning and mutations use the existing HTTP
contracts; SQL is read-only evidence. Driver selectors were updated for Menu and explicit shift consent; original HTTP and
security assertions remain intact. Local FCM payload → actual notification PendingIntent is distinct from live Firebase delivery.

The focused I22 gate uses the existing `Run-ActiveRideDeviceGate.ps1 -Drv01Recovery` with a fresh original I22 fixture.
It retains native permission, original prepare UI/lifecycle assertions, actual permission-revoke/force-stop PID changes,
unchanged pending ciphertext, zero bootstrap mutations, explicit COMPLETE A replay preserving B, and explicit B lifecycle.
The original extended method is retained. It reaches `held_contact_consent` with fresh/authenticated/ONLINE state,
an active ride and no pending command; the pre-existing MD02 active-ride guard blocks dispatch GPS. Both that guard and
the original UI active-ride restriction are present at baseline. The user explicitly authorized the test-only fixture order correction; it now completes the original ride through the
authorized lifecycle and verifies driver/vehicle capacity before GPS and before replacement. No production GPS safety guard is relaxed. A separate prepare attempt also had a timing
timeout on an active snapshot; the subsequent fresh prepare gates passed without changing its assertions.

One CANCEL-winner attempt exposed a presentation callback retaining the offer section after an accepted-ride action.
Navigation callbacks now read the current ViewModel busy/selection state at activation. The final real C run adds repeated
Home↔active-ride hops immediately after ACCEPT and has a recorded lifecycle/race PASS on its identified APK. This earlier callback adjustment is not a confirmed fix for intermittent I22. [Recorded failed attempt and resolution](i25-c-cancel-attempt-1.json).
The final CANCEL-winner [APK hashes](i25-c-cancel-winner-apk-sha256.json) identify the resulting build; the earlier ACCEPT
checkpoint keeps its own hashes. The overall strict delivery gate remains [NOT CLOSED](gate-results.json) because the
original I22 prepare failure remains OPEN / INCONCLUSIVE. Git delivery is authorized with this risk recorded; consult Git history for delivery status. See [final I22 checkpoint](i22-touch-checkpoint.md).

## Render review

[Real reference provenance](reference-provenance.json), [comparison and differences](../drv01-reference-comparison.md).
Opened actual 03N offer, 04B.2 C2 Driver offer/pickup/trip/done dark and 04C Driver PNGs.
Inspected new dark OFFLINE Home, light/dark Login, approximate GPS detail, and large-text/landscape outputs.
Login/unknown-logout capture hosts now supply the same opaque Material Surface as production; an initial synthetic host
omitted it and rendered incorrect dark background. Final captures replace those outputs. Production FLAG_SECURE is unchanged.

The PNGs include login, OFFLINE/ONLINE, GPS disabled/stale/denied/approximate/unavailable, unapproved profile, missing vehicle,
actionable offer, active-ride CTA, pending COMPLETE and unknown logout. Home contains actual `MAP_NOT_CONFIGURED` fallback
text. There is no fake map, price, earnings or ETA. Font/layout references inform composition, but no exact approved
Login/OFFLINE Home PNG exists. Map-only rendering PoC and final task-sheet composition remain open design/provider gates.

DRV-02 still owns full Offer List/Detail, accept/decline, Active Ride, lifecycle confirmations, navigation and pending
recovery presentation replacement. Their existing functional controls remain available in the labelled wrapper.
KMP/iOS is unchanged and ON HOLD. Full web/backend regression and full infrastructure D2A are outside this run.
