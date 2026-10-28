param(
    [Parameter(Mandatory)][string]$FixtureFile,
    [string]$Serial = 'emulator-5554',
    [string]$TestClass
)
$ErrorActionPreference = 'Stop'
$android = Split-Path $PSScriptRoot -Parent
$repo = Split-Path (Split-Path $android -Parent) -Parent
$output = Join-Path $repo '.cache/i21'
New-Item -ItemType Directory -Path $output -Force | Out-Null
$fixture = Get-Content -LiteralPath $FixtureFile -Raw | ConvertFrom-Json
if (!$fixture.email.EndsWith('@example.test') -or !$fixture.otherEmail.EndsWith('@example.test')) { throw 'Synthetic fixture required' }
if (!(Get-Content -LiteralPath (Join-Path $android 'local.properties') | Where-Object { $_ -eq 'taxido.debug.baseUrl=http://127.0.0.1:18130' })) {
    throw 'I21 device gate requires the exact isolated debug origin'
}
function Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    $result = & adb.exe -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "ADB I21 command failed: $($Arguments[0]) $($Arguments[1]) (output redacted)" }
    return $result
}
function Transfer([string]$Name) {
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = (Get-Command adb.exe).Source
    $start.UseShellExecute = $false; $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true; $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
    foreach ($arg in @('-s', $Serial, 'shell', '-T', 'run-as', 'eu.taxido.mobile.debug', 'sh', '-c', "'cat > no_backup/$Name'")) { $start.ArgumentList.Add($arg) }
    $process = [Diagnostics.Process]::Start($start)
    $process.StandardInput.Write(($fixture | ConvertTo-Json -Compress)); $process.StandardInput.Close(); $process.WaitForExit()
    if ($process.ExitCode -ne 0) { throw 'Private fixture stdin transfer failed' }; $process.Dispose()
}
function Wait-Screen([string]$Expected) {
    $deadline = [DateTime]::UtcNow.AddSeconds(25)
    do {
        Adb @('shell', 'uiautomator', 'dump', '/sdcard/taxido-i21-window.xml') | Out-Null
        $xml = (Adb @('shell', 'cat', '/sdcard/taxido-i21-window.xml')) -join "`n"
        if ($xml.Contains($Expected)) { return }
        Adb @('shell', 'input', 'swipe', '500', '1500', '500', '500', '250') | Out-Null
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'Expected I21 recovery screen did not appear (content redacted)'
}
$gpsJob = $null
try {
    Adb @('reverse', 'tcp:18130', 'tcp:18130') | Out-Null
    Adb @('reverse', 'tcp:18131', 'tcp:18131') | Out-Null
    Adb @('logcat', '-c') | Out-Null
    & (Join-Path $android 'gradlew.bat') -p $android :app:assembleDebug :app:assembleDebugAndroidTest *> (Join-Path $output 'device-gate-assemble.log')
    if ($LASTEXITCODE -ne 0) { throw 'Device assembly failed' }
    Adb @('install', '-r', (Join-Path $android 'app/build/outputs/apk/debug/app-debug.apk')) | Out-Null
    Adb @('install', '-r', (Join-Path $android 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')) | Out-Null
    Adb @('shell', 'pm', 'clear', 'eu.taxido.mobile.debug') | Out-Null
    Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'mkdir', '-p', 'no_backup') | Out-Null
    Transfer 'i21-test-fixture.json'
    Transfer 'i20-test-fixture.json'
    # Emulator-only synthetic GPS, delivered through the production platform LocationManager.
    $gpsJob = Start-Job -ArgumentList $Serial -ScriptBlock {
        param($device)
        while ($true) { & adb.exe -s $device emu geo fix 17.1235 48.1235 0 10 *> $null; Start-Sleep -Seconds 5 }
    }
    $runner = @('-Pandroid.testInstrumentationRunnerArguments.prepareDeath=yes', '-Pandroid.testInstrumentationRunnerArguments.i21Death=yes',
        '-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true')
    if ($TestClass) { $runner += "-Pandroid.testInstrumentationRunnerArguments.class=$TestClass" }
    else {
        # Every class, with the grant matrix first; avoids Windows/Gradle comma-list truncation.
        $runner += '-Pandroid.testInstrumentationRunnerArguments.class=eu.taxido.mobile.I21DeviceSuite'
    }
    & (Join-Path $android 'gradlew.bat') -p $android :app:connectedDebugAndroidTest @runner *> (Join-Path $output 'device-gate-gradle.log')
    if ($LASTEXITCODE -ne 0) { throw 'Connected I21 instrumentation failed; inspect local reports' }
    Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'cat', 'no_backup/i21-device-results.json') |
        Set-Content -LiteralPath (Join-Path $output 'device-results.json')
    if (!$TestClass) {
        $prepared = Adb @('shell', 'am', 'instrument', '-w', '-e', 'class', 'eu.taxido.mobile.LiveDriverDeviceTest#preparePendingProcessDeath',
            '-e', 'i21Death', 'yes', 'eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner')
        if (!(($prepared -join "`n").Contains('OK (1 test)'))) { throw 'I21 process-death preparation failed' }
        # Android terminates the instrumentation process. Start a normal foreground process before
        # recording its PID; the next force-stop/relaunch must replace that concrete process.
        Adb @('shell', 'am', 'start', '-W', '-n', 'eu.taxido.mobile.debug/eu.taxido.mobile.app.MainActivity') | Out-Null
        Wait-Screen 'Výsledok príkazu nie je potvrdený'
        $before = (Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'sha256sum', 'no_backup/driver-command.v1')) -join ''
        $beforeMutations = (Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:18131/mutation-count' -Headers @{Authorization="Bearer $($fixture.controlKey)"}).count
        $previous = (Adb @('shell', 'pidof', 'eu.taxido.mobile.debug')) -join ''
        Adb @('shell', 'am', 'force-stop', 'eu.taxido.mobile.debug') | Out-Null
        Adb @('shell', 'am', 'start', '-W', '-n', 'eu.taxido.mobile.debug/eu.taxido.mobile.app.MainActivity') | Out-Null
        Wait-Screen 'Výsledok príkazu nie je potvrdený'
        $next = (Adb @('shell', 'pidof', 'eu.taxido.mobile.debug')) -join ''
        if (!$next -or $previous -eq $next) { throw 'Process was not replaced' }
        $after = (Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'sha256sum', 'no_backup/driver-command.v1')) -join ''
        if ($before -ne $after) { throw 'Read-only bootstrap changed uncertain intent' }
        $afterMutations = (Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:18131/mutation-count' -Headers @{Authorization="Bearer $($fixture.controlKey)"}).count
        if ($beforeMutations -ne $afterMutations) { throw 'Bootstrap replayed a business mutation' }
        '{"pendingProcessDeath":"PASS","bootstrapMutationReplay":false}' | Set-Content (Join-Path $output 'process-death-results.json')
    }
    $log = (Adb @('logcat', '-d')) -join "`n"
    if ($log.Contains($fixture.password) -or $log.Contains($fixture.controlKey) -or $log -match '"(accessToken|refreshToken)"\s*:' -or
        $log -match 'Bearer\s+[A-Za-z0-9_-]{43}\b' -or $log -match '(?<![\d.])(48\.1235|17\.1235)\d*') {
        throw 'Secret-free device log gate failed (content redacted)'
    }
    '{"secretFreeLogcat":"PASS"}' | Set-Content (Join-Path $output 'log-results.json')
} finally {
    if ($gpsJob) { Stop-Job $gpsJob; Remove-Job $gpsJob }
    Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'rm', '-f', 'no_backup/i21-test-fixture.json', 'no_backup/i20-test-fixture.json') | Out-Null
    Adb @('reverse', '--remove', 'tcp:18130') | Out-Null
    Adb @('reverse', '--remove', 'tcp:18131') | Out-Null
}
