param(
    [Parameter(Mandatory)][string]$FixtureFile,
    [string]$Serial = 'emulator-5554'
)
$ErrorActionPreference = 'Stop'
$android = Split-Path $PSScriptRoot -Parent
$repo = Split-Path (Split-Path $android -Parent) -Parent
$output = Join-Path $repo '.cache/md01'
New-Item -ItemType Directory -Path $output -Force | Out-Null
$fixture = Get-Content -LiteralPath $FixtureFile -Raw | ConvertFrom-Json
if (!$fixture.email.EndsWith('@example.test') -or !$fixture.otherEmail.EndsWith('@example.test')) { throw 'Synthetic MD01 fixture required' }
if (!(Get-Content -LiteralPath (Join-Path $android 'local.properties') | Where-Object { $_ -eq 'taxido.debug.baseUrl=http://127.0.0.1:18130' })) { throw 'Exact isolated debug origin required' }
function Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    $result = & adb.exe -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "ADB MD01 command failed: $($Arguments[0]) (output redacted)" }
    return $result
}
function Control([string]$Path) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:18131$Path" -Headers @{Authorization="Bearer $($fixture.controlKey)"} }
function Start-ConfirmedApp {
    Adb @('shell', 'am', 'start', '-W', '-n', 'eu.taxido.mobile.debug/eu.taxido.mobile.app.MainActivity') | Out-Null
    $deadline = [DateTime]::UtcNow.AddSeconds(25)
    do {
        Adb @('shell', 'uiautomator', 'dump', '/sdcard/taxido-md01-window.xml') | Out-Null
        $screen = (Adb @('shell', 'cat', '/sdcard/taxido-md01-window.xml')) -join "`n"
        if ($screen.Contains('Session: overená serverom')) { return }
        Start-Sleep -Milliseconds 150
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'MD01 normal bootstrap did not confirm session (content redacted)'
}
function Transfer {
    Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'mkdir', '-p', 'no_backup') | Out-Null
    $start = [Diagnostics.ProcessStartInfo]::new(); $start.FileName = (Get-Command adb.exe).Source
    $start.UseShellExecute = $false; $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true; $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
    foreach ($arg in @('-s', $Serial, 'shell', '-T', 'run-as', 'eu.taxido.mobile.debug', 'sh', '-c', "'cat > no_backup/md01-test-fixture.json'")) { $start.ArgumentList.Add($arg) }
    $process = [Diagnostics.Process]::Start($start)
    $process.StandardInput.Write(($fixture | ConvertTo-Json -Compress)); $process.StandardInput.Close(); $process.WaitForExit()
    if ($process.ExitCode -ne 0) { throw 'Private MD01 stdin transfer failed' }; $process.Dispose()
}
$gpsJob = $null
try {
    Adb @('reverse', 'tcp:18130', 'tcp:18130') | Out-Null; Adb @('reverse', 'tcp:18131', 'tcp:18131') | Out-Null
    Adb @('logcat', '-c') | Out-Null
    & (Join-Path $android 'gradlew.bat') -p $android :app:assembleDebug :app:assembleDebugAndroidTest *> (Join-Path $output 'device-assemble.log')
    if ($LASTEXITCODE -ne 0) { throw 'MD01 APK assembly failed' }
    Adb @('install', '-r', (Join-Path $android 'app/build/outputs/apk/debug/app-debug.apk')) | Out-Null
    Adb @('install', '-r', (Join-Path $android 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')) | Out-Null
    Adb @('shell', 'pm', 'clear', 'eu.taxido.mobile.debug') | Out-Null
    Transfer
    $gpsJob = Start-Job -ArgumentList $Serial -ScriptBlock {
        param($device)
        while ($true) { & adb.exe -s $device emu geo fix 17.1235 48.1235 0 10 *> $null; Start-Sleep -Seconds 5 }
    }
    & (Join-Path $android 'gradlew.bat') -p $android :app:connectedDebugAndroidTest `
        '-Pandroid.testInstrumentationRunnerArguments.class=eu.taxido.mobile.PushDeviceTest#isolatedSchedulerPushPermissionTapExpiryAndAccountSwitch' `
        '-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true' *> (Join-Path $output 'device-main.log')
    if ($LASTEXITCODE -ne 0) { throw 'MD01 permission/tap/account gate failed; diagnostics are sanitized' }
    $report = Get-ChildItem (Join-Path $android 'app/build/outputs/androidTest-results/connected') -Recurse -Filter '*.xml' | Select-Object -First 1
    [xml]$tests = Get-Content -LiteralPath $report.FullName -Raw
    if ([int]$tests.testsuites.failures -or [int]$tests.testsuites.errors -or [int]$tests.testsuites.skipped -or [int]$tests.testsuites.tests -ne 1) { throw 'Incomplete MD01 device suite' }
    Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'cat', 'no_backup/md01-device-results.json') | Set-Content (Join-Path $output 'device-results.json')
    $ui = Adb @('shell', 'am', 'instrument', '-w', '-e', 'class', 'eu.taxido.mobile.NotificationUiDeviceTest', 'eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner')
    $ui | Set-Content (Join-Path $output 'device-ui.log')
    if (!(($ui -join "`n").Contains('OK (1 test)'))) { throw 'MD01 dark/large-font notification UI failed' }
    Start-ConfirmedApp
    $beforeHash = (Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'sha256sum', 'no_backup/push.v1')) -join ''
    $beforePid = (Adb @('shell', 'pidof', 'eu.taxido.mobile.debug')) -join ''
    Adb @('shell', 'am', 'force-stop', 'eu.taxido.mobile.debug') | Out-Null
    Start-ConfirmedApp
    $afterPid = (Adb @('shell', 'pidof', 'eu.taxido.mobile.debug')) -join ''
    $afterHash = (Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'sha256sum', 'no_backup/push.v1')) -join ''
    if (!$afterPid -or $beforePid -eq $afterPid -or $beforeHash -ne $afterHash) { throw 'MD01 process replacement/routing ciphertext invariant failed' }
    Control '/push/no-post' | Out-Null
    $recovered = Adb @('shell', 'am', 'instrument', '-w', '-e', 'class', 'eu.taxido.mobile.PushDeviceTest#afterActualProcessDeathContextRemainsBoundToCurrentOwner',
        '-e', 'md01Recovery', 'yes', 'eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner')
    $recovered | Set-Content (Join-Path $output 'device-recovery.log')
    if (!(($recovered -join "`n").Contains('OK (1 test)'))) { throw 'MD01 process-death recovery failed' }
    $log = (Adb @('logcat', '-d')) -join "`n"
    foreach ($file in Get-ChildItem (Join-Path $android 'app/build/outputs/androidTest-results/connected') -Recurse -Filter 'logcat-*.txt') { $log += [IO.File]::ReadAllText($file.FullName) }
    if ($log.Contains($fixture.password) -or $log.Contains($fixture.controlKey) -or $log.Contains(('c' + ('m' * 21))) -or
        $log -match '"(accessToken|refreshToken|firebaseInstallationId)"\s*:|Bearer\s+[A-Za-z0-9_-]{43}\b|Synthetic I22[AB]|\+42190000002[12]|(?<![\d.])(48\.1234|48\.1235|17\.1234|17\.1235)\d*') {
        throw 'MD01 credentials/customer/GPS/routing log gate failed (content redacted)'
    }
    @{status='PASS';mainTests=1;uiTests=1;recoveryTests=1;processDeath='PASS';logs='PASS';liveFirebase='NEOVERENE'} | ConvertTo-Json | Set-Content (Join-Path $output 'device-gate-results.json')
} finally {
    if ($gpsJob) { Stop-Job $gpsJob; Remove-Job $gpsJob }
    Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'rm', '-f', 'no_backup/md01-test-fixture.json') | Out-Null
    Adb @('shell', 'rm', '-f', '/sdcard/taxido-md01-window.xml') | Out-Null
    Adb @('reverse', '--remove', 'tcp:18130') | Out-Null; Adb @('reverse', '--remove', 'tcp:18131') | Out-Null
}
