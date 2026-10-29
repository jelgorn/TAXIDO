param(
    [Parameter(Mandatory)][string]$FixtureFile,
    [string]$Serial = 'emulator-5554',
    [ValidateSet('Full','Prepare','Recover')][string]$Phase = 'Full',
    [switch]$Drv01Recovery
)
$ErrorActionPreference = 'Stop'
$android = Split-Path $PSScriptRoot -Parent
$repo = Split-Path (Split-Path $android -Parent) -Parent
$output = Join-Path $repo '.cache/i22'
New-Item -ItemType Directory -Path $output -Force | Out-Null
$fixture = Get-Content -LiteralPath $FixtureFile -Raw | ConvertFrom-Json
if (!$fixture.email.EndsWith('@example.test') -or !$fixture.otherEmail.EndsWith('@example.test')) { throw 'Synthetic I22 fixture required' }
if (!(Get-Content -LiteralPath (Join-Path $android 'local.properties') | Where-Object { $_ -eq 'taxido.debug.baseUrl=http://127.0.0.1:18130' })) { throw 'Exact isolated debug origin required' }
function Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    $result = & adb.exe -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "ADB I22 command failed: $($Arguments[0]) $($Arguments[1]) (output redacted)" }
    return $result
}
function Control([string]$Path) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:18131$Path" -Headers @{Authorization="Bearer $($fixture.controlKey)"} }
function Transfer {
    Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'mkdir', '-p', 'no_backup') | Out-Null
    $start = [Diagnostics.ProcessStartInfo]::new(); $start.FileName = (Get-Command adb.exe).Source
    $start.UseShellExecute = $false; $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true; $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
    foreach ($arg in @('-s', $Serial, 'shell', '-T', 'run-as', 'eu.taxido.mobile.debug', 'sh', '-c', "'cat > no_backup/i22-test-fixture.json'")) { $start.ArgumentList.Add($arg) }
    $process = [Diagnostics.Process]::Start($start)
    $process.StandardInput.Write(($fixture | ConvertTo-Json -Compress)); $process.StandardInput.Close(); $process.WaitForExit()
    if ($process.ExitCode -ne 0) { throw 'Private I22 stdin transfer failed' }; $process.Dispose()
}
function Wait-Pending {
    $deadline = [DateTime]::UtcNow.AddSeconds(30)
    do {
        Adb @('shell', 'uiautomator', 'dump', '/sdcard/taxido-i22-window.xml') | Out-Null
        $xml = (Adb @('shell', 'cat', '/sdcard/taxido-i22-window.xml')) -join "`n"
        if ($xml.Contains('Výsledok dokončenia nie je potvrdený')) { return }
        Adb @('shell', 'input', 'swipe', '500', '1500', '500', '500', '250') | Out-Null
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'Pending COMPLETE did not survive normal process bootstrap (content redacted)'
}
function Start-App {
    Adb @('shell', 'am', 'start', '-W', '-n', 'eu.taxido.mobile.debug/eu.taxido.mobile.app.MainActivity') | Out-Null
    Wait-Pending
}
$gpsJob = $null
try {
    Adb @('reverse', 'tcp:18130', 'tcp:18130') | Out-Null; Adb @('reverse', 'tcp:18131', 'tcp:18131') | Out-Null
    if ($Phase -ne 'Recover') {
        Adb @('logcat', '-c') | Out-Null
        & (Join-Path $android 'gradlew.bat') -p $android :app:assembleDebug :app:assembleDebugAndroidTest *> (Join-Path $output 'device-assemble.log')
        if ($LASTEXITCODE -ne 0) { throw 'I22 APK assembly failed' }
        Adb @('install', '-r', (Join-Path $android 'app/build/outputs/apk/debug/app-debug.apk')) | Out-Null
        Adb @('install', '-r', (Join-Path $android 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')) | Out-Null
        Adb @('shell', 'pm', 'clear', 'eu.taxido.mobile.debug') | Out-Null
    }
    Transfer
    $gpsJob = Start-Job -ArgumentList $Serial -ScriptBlock {
        param($device)
        while ($true) { & adb.exe -s $device emu geo fix 17.1235 48.1235 0 10 *> $null; Start-Sleep -Seconds 5 }
    }
    if ($Phase -ne 'Recover') {
        & (Join-Path $android 'gradlew.bat') -p $android :app:connectedDebugAndroidTest `
            '-Pandroid.testInstrumentationRunnerArguments.class=eu.taxido.mobile.I22DeviceSuite' `
            '-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true' *> (Join-Path $output 'device-prepare.log')
        if ($LASTEXITCODE -ne 0) { throw 'I22 UI/prepare instrumentation failed; diagnostics are sanitized' }
        $reports = Get-ChildItem (Join-Path $android 'app/build/outputs/androidTest-results/connected') -Recurse -Filter '*.xml'
        $report = $reports | Select-Object -First 1; [xml]$tests = Get-Content -LiteralPath $report.FullName -Raw
        if ([int]$tests.testsuites.failures -or [int]$tests.testsuites.errors -or [int]$tests.testsuites.skipped -or [int]$tests.testsuites.tests -ne 7) { throw 'Incomplete I22 prepare suite' }
        @{status='PASS';tests=7;failures=0;errors=0;skipped=0} | ConvertTo-Json | Set-Content (Join-Path $output 'prepare-results.json')
    }
    if ($Phase -ne 'Prepare') {
        Start-App
        $beforeHash = (Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'sha256sum', 'no_backup/driver-command.v1')) -join ''
        $beforePosts = (Control '/transport').mobileMutations
        $beforePid = (Adb @('shell', 'pidof', 'eu.taxido.mobile.debug')) -join ''
        # Real runtime revoke can itself terminate the emulator process; consent is never restored.
        Adb @('shell', 'pm', 'revoke', 'eu.taxido.mobile.debug', 'android.permission.ACCESS_FINE_LOCATION') | Out-Null
        Adb @('shell', 'pm', 'revoke', 'eu.taxido.mobile.debug', 'android.permission.ACCESS_COARSE_LOCATION') | Out-Null
        Start-App
        $revokedPid = (Adb @('shell', 'pidof', 'eu.taxido.mobile.debug')) -join ''
        if (!$revokedPid -or $beforePid -eq $revokedPid) { throw 'Permission revoke did not replace the process' }
        Adb @('shell', 'am', 'force-stop', 'eu.taxido.mobile.debug') | Out-Null
        Start-App
        $afterPid = (Adb @('shell', 'pidof', 'eu.taxido.mobile.debug')) -join ''
        $afterHash = (Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'sha256sum', 'no_backup/driver-command.v1')) -join ''
        if (!$afterPid -or $afterPid -eq $revokedPid -or $beforeHash -ne $afterHash -or $beforePosts -ne (Control '/transport').mobileMutations) {
            throw 'Pending COMPLETE/process/GET-only bootstrap invariant failed'
        }
        @{pendingCompleteProcessDeath='PASS';permissionRevoke='PASS';bootstrapMutationReplay=$false;ciphertextPreserved=$true} |
            ConvertTo-Json | Set-Content (Join-Path $output 'process-death-results.json')
        $recoveryMethod = if ($Drv01Recovery) { 'restoredCompleteReplayPreservesCurrentRideAndRequiresExplicitActions' } else { 'restoredCompleteAReplayPreservesBAndContactIsolation' }
        $recovered = Adb @('shell', 'am', 'instrument', '-w', '-e', 'class', "eu.taxido.mobile.LiveActiveRideRecoveryDeviceTest#$recoveryMethod",
            'eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner')
        $recovered | Set-Content (Join-Path $output 'device-recovery.log')
        if (!(($recovered -join "`n").Contains('OK (1 test)'))) { throw 'I22 real recovery/PII instrumentation failed' }
        if (!$Drv01Recovery) { Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'cat', 'no_backup/i22-device-results.json') | Set-Content (Join-Path $output 'device-results.json') }
        @{status='PASS';tests=1;failures=0;errors=0;skipped=0} | ConvertTo-Json | Set-Content (Join-Path $output 'recovery-results.json')
    }
    $log = (Adb @('logcat', '-d')) -join "`n"
    foreach ($file in Get-ChildItem (Join-Path $android 'app/build/outputs/androidTest-results/connected') -Recurse -Filter 'logcat-*.txt') { $log += [IO.File]::ReadAllText($file.FullName) }
    if ($log.Contains($fixture.password) -or $log.Contains($fixture.controlKey) -or
        $log -match '"(accessToken|refreshToken)"\s*:|Bearer\s+[A-Za-z0-9_-]{43}\b|Synthetic I22[AB]|\+42190000002[12]|(?<![\d.])(48\.1234|48\.1235|17\.1234|17\.1235)\d*') {
        throw 'I22 credentials/customer/GPS log gate failed (content redacted)'
    }
    @{credentialsCustomerAndGpsFreeLogcat='PASS'} | ConvertTo-Json | Set-Content (Join-Path $output 'log-results.json')
} finally {
    if ($gpsJob) { Stop-Job $gpsJob; Remove-Job $gpsJob }
    Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'rm', '-f', 'no_backup/i22-test-fixture.json') | Out-Null
    Adb @('reverse', '--remove', 'tcp:18130') | Out-Null; Adb @('reverse', '--remove', 'tcp:18131') | Out-Null
}
