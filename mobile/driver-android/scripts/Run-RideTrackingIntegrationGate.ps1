param(
    [Parameter(Mandatory)][string]$FixtureFile,
    [string]$Serial = 'emulator-5554',
    [switch]$SkipBuild,
    [switch]$ProcessDeath,
    [switch]$CustomerWeb,
    [string]$Node = 'node',
    [string]$CustomerWebOrigin = 'http://127.0.0.1:3001'
)
$ErrorActionPreference = 'Stop'
if ($CustomerWeb -and $ProcessDeath) { throw 'Run CustomerWeb and ProcessDeath separately' }
$android = Split-Path $PSScriptRoot -Parent
$repo = Split-Path (Split-Path $android -Parent) -Parent
$output = Join-Path $repo '.cache/i26-int01'
New-Item -ItemType Directory -Path $output -Force | Out-Null
$fixture = Get-Content -LiteralPath $FixtureFile -Raw | ConvertFrom-Json
if (!$fixture.email.EndsWith('@example.test') -or !$fixture.otherEmail.EndsWith('@example.test')) { throw 'Isolated synthetic I26 identities required' }
function Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    $result = & adb.exe -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "I26 ADB failed: $($Arguments[0]) (details redacted)" }
    return $result
}
function Control([string]$Path) {
    Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:18131/i26/$Path" -Headers @{Authorization="Bearer $($fixture.controlKey)"}
}
$instrumentation = $null
$browser = $null
try {
    Adb @('reverse','tcp:18130','tcp:18130') | Out-Null
    Adb @('reverse','tcp:18131','tcp:18131') | Out-Null
    if (!$SkipBuild) {
        & (Join-Path $android 'gradlew.bat') -p $android :app:assembleDebug :app:assembleDebugAndroidTest *> (Join-Path $output 'assemble.log')
        if ($LASTEXITCODE -ne 0) { throw 'I26 APK assembly failed' }
    }
    Adb @('install','-r',(Join-Path $android 'app/build/outputs/apk/debug/app-debug.apk')) | Out-Null
    Adb @('install','-r',(Join-Path $android 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')) | Out-Null
    Adb @('shell','pm','clear','eu.taxido.mobile.debug') | Out-Null
    Adb @('shell','run-as','eu.taxido.mobile.debug','mkdir','-p','no_backup') | Out-Null
    $transfer = [Diagnostics.ProcessStartInfo]::new()
    $transfer.FileName = (Get-Command adb.exe).Source
    $transfer.UseShellExecute = $false; $transfer.CreateNoWindow = $true
    $transfer.RedirectStandardInput = $true; $transfer.RedirectStandardOutput = $true; $transfer.RedirectStandardError = $true
    foreach ($argument in @('-s',$Serial,'shell','-T','run-as','eu.taxido.mobile.debug','sh','-c',"'cat > no_backup/i26-int01-fixture.json'")) { $transfer.ArgumentList.Add($argument) }
    $process = [Diagnostics.Process]::Start($transfer)
    $process.StandardInput.Write(($fixture | ConvertTo-Json -Compress)); $process.StandardInput.Close(); $process.WaitForExit()
    if ($process.ExitCode -ne 0) { throw 'I26 private fixture transfer failed' }; $process.Dispose()
    if ($ProcessDeath) {
        $instrumentation = Start-Job -ArgumentList $Serial -ScriptBlock {
            param($device)
            & adb.exe -s $device shell am instrument -w -e class eu.taxido.mobile.LiveRideTrackingDeviceTest -e i26LiveProcessDeath yes eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner
        }
        $deadline = [DateTime]::UtcNow.AddSeconds(100)
        do {
            $ready = (& adb.exe -s $Serial shell run-as eu.taxido.mobile.debug cat no_backup/i26-int01-live-kill-ready 2>$null) -join ''
            if ($ready.Trim() -eq 'READY') { break }
            if ($instrumentation.State -ne 'Running') { throw 'I26 live kill preparation exited before readiness' }
            Start-Sleep -Milliseconds 250
        } while ([DateTime]::UtcNow -lt $deadline)
        if ($ready.Trim() -ne 'READY') { throw 'I26 live kill readiness deadline exceeded' }
        $service = (Adb @('shell','dumpsys','activity','services','eu.taxido.mobile.debug')) -join "`n"
        if (!$service.Contains('DriverLocationService') -or !$service.Contains('isForeground=true')) { throw 'I26 live FGS missing before process kill' }
        $before = Control 'results'
        $trackingPid = ((Adb @('shell','pidof','eu.taxido.mobile.debug')) -join '').Trim()
        if ($trackingPid -notmatch '^\d+$') { throw 'I26 target process missing' }
        Adb @('shell','run-as','eu.taxido.mobile.debug','kill','-9',$trackingPid) | Out-Null
        Wait-Job $instrumentation -Timeout 10 | Out-Null
        Receive-Job $instrumentation | Set-Content (Join-Path $output 'process-death-interrupted.log')
        $recovery = Adb @('shell','am','instrument','-w','-e','class','eu.taxido.mobile.RideTrackingDeviceTest#afterActualProcessDeathNoTrackingTicketOrService',
            'eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner')
        $recovery | Set-Content (Join-Path $output 'process-death-recovery.log')
        if (!(($recovery -join "`n").Contains('OK (1 test)'))) { throw 'I26 process recovery assertions failed' }
        $after = Control 'results'
        if ($before.ridePuts -ne $after.ridePuts) { throw 'I26 process recovery replayed a location request' }
        Control 'point' | Out-Null # Still within the original server expiry; process death is not remote deletion.
        Control 'abort' | Out-Null
        @{result='PASS';liveFgsBeforeKill=$true;automaticRestart=$false;putReplay=$false;originalExpiryRespected=$true} |
            ConvertTo-Json | Set-Content (Join-Path $output 'process-death-results.json')
        'I26 live FGS process death -> no restart/replay: PASS'
    } else {
        $runner = @('shell','am','instrument','-w','-e','class','eu.taxido.mobile.LiveRideTrackingDeviceTest')
        if ($CustomerWeb) {
            $runner += @('-e','i26WebGate','yes')
            $peer = Join-Path $PSScriptRoot 'i26-customer-web-gate.mjs'
            $browser = Start-Job -ArgumentList $Node,$peer,(Resolve-Path $FixtureFile).Path,$Serial,$CustomerWebOrigin -ScriptBlock {
                param($binary,$script,$fixturePath,$device,$origin)
                & $binary $script $fixturePath $device $origin
                if ($LASTEXITCODE -ne 0) { throw 'I26 customer web peer failed' }
            }
        }
        $runner += 'eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner'
        $result = Adb $runner
        $result | Set-Content (Join-Path $output 'device.log')
        if (!(($result -join "`n").Contains('OK (1 test)'))) { throw 'I26 live Android integration failed; inspect sanitized device.log' }
        if ($browser) {
            Wait-Job $browser -Timeout 10 | Out-Null
            Receive-Job $browser -ErrorAction Stop | Set-Content (Join-Path $output 'customer-web-results.log')
            if ($browser.State -ne 'Completed') { throw 'I26 customer web peer did not complete' }
        }
        Adb @('shell','run-as','eu.taxido.mobile.debug','cat','no_backup/i26-int01-android-results.json') |
            Set-Content (Join-Path $output 'android-results.json')
        'I26 Android -> Spring -> PostgreSQL -> owner CUSTOMER tracking: PASS'
    }
} finally {
    if ($browser) { Stop-Job $browser; Remove-Job $browser }
    if ($instrumentation) { Stop-Job $instrumentation; Remove-Job $instrumentation }
    Adb @('shell','run-as','eu.taxido.mobile.debug','rm','-f','no_backup/i26-int01-fixture.json') | Out-Null
    Adb @('reverse','--remove','tcp:18130') | Out-Null
    Adb @('reverse','--remove','tcp:18131') | Out-Null
}
