param(
    [Parameter(Mandatory)][string]$FixtureFile,
    [string]$Serial = 'emulator-5554',
    [switch]$SystemStopsOnly
)
$ErrorActionPreference = 'Stop'
$android = Split-Path $PSScriptRoot -Parent
$repo = Split-Path (Split-Path $android -Parent) -Parent
$output = Join-Path $repo '.cache/md02'
New-Item -ItemType Directory -Path $output -Force | Out-Null
$fixture = Get-Content -LiteralPath $FixtureFile -Raw | ConvertFrom-Json
if (!$fixture.email.EndsWith('@example.test') -or !$fixture.otherEmail.EndsWith('@example.test')) { throw 'Synthetic MD02 fixture required' }
if (!(Get-Content -LiteralPath (Join-Path $android 'local.properties') | Where-Object { $_ -eq 'taxido.debug.baseUrl=http://127.0.0.1:18130' })) { throw 'Exact isolated debug origin required' }
function Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    $result = & adb.exe -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "ADB MD02 command failed: $($Arguments[0]) $($Arguments[1]) (output redacted)" }
    return $result
}
function Control([string]$Path) { Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:18131$Path" -Headers @{Authorization="Bearer $($fixture.controlKey)"} }
function Transfer {
    Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'mkdir', '-p', 'no_backup') | Out-Null
    $start = [Diagnostics.ProcessStartInfo]::new(); $start.FileName = (Get-Command adb.exe).Source
    $start.UseShellExecute = $false; $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true; $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
    foreach ($arg in @('-s', $Serial, 'shell', '-T', 'run-as', 'eu.taxido.mobile.debug', 'sh', '-c', "'cat > no_backup/md02-test-fixture.json'")) { $start.ArgumentList.Add($arg) }
    $process = [Diagnostics.Process]::Start($start)
    $process.StandardInput.Write(($fixture | ConvertTo-Json -Compress)); $process.StandardInput.Close(); $process.WaitForExit()
    if ($process.ExitCode -ne 0) { throw 'Private MD02 stdin transfer failed' }; $process.Dispose()
}
function Instrument([string]$Method, [string]$Flag, [string]$Log) {
    $arguments = @('shell','am','instrument','-w','-e','class',"eu.taxido.mobile.ShiftDeviceTest#$Method")
    if ($Flag) { $arguments += @('-e',$Flag,'yes') }
    $arguments += 'eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner'
    $result = Adb @arguments
    $result | Set-Content (Join-Path $output $Log)
    if (!(($result -join "`n").Contains('OK (1 test)'))) { throw "MD02 device phase failed: $Method (diagnostics sanitized)" }
}
function Window {
    Adb @('shell','uiautomator','dump','/sdcard/taxido-md02-window.xml') | Out-Null
    [xml]$tree = (Adb @('shell','cat','/sdcard/taxido-md02-window.xml')) -join ''
    return $tree
}
function Click-Text([string]$Text) {
    # Service controls precede the section navigation; a section change can leave START above
    # the current scroll position. Search each action from the top of the normal scroll view.
    1..4 | ForEach-Object { Adb @('shell','input','swipe','500','500','500','1900','150') | Out-Null }
    $deadline = [DateTime]::UtcNow.AddSeconds(30)
    do {
        $tree = Window
        $node = $tree.SelectSingleNode("//node[@text='$Text']/ancestor-or-self::node[@clickable='true'][1]")
        if ($node -and $node.enabled -eq 'true' -and $node.bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
            if ([int]$Matches[3] -gt [int]$Matches[1] -and [int]$Matches[4] -gt [int]$Matches[2]) {
                $x = [int](([int]$Matches[1]+[int]$Matches[3])/2); $y = [int](([int]$Matches[2]+[int]$Matches[4])/2)
                Adb @('shell','input','tap',"$x","$y") | Out-Null; return
            }
            $node = $null
        }
        if (!$node) { Adb @('shell','input','swipe','500','1800','500','500','250') | Out-Null }
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "MD02 normal Activity action unavailable: $Text (content redacted)"
}
function Start-NormalShift {
    # Instrumentation termination kills its target process. Start consent again through normal UI
    # so each subsequent host kill really interrupts a live, non-instrumented foreground service.
    Adb @('shell','input','keyevent','224') | Out-Null; Adb @('shell','wm','dismiss-keyguard') | Out-Null
    Adb @('shell','am','start','-W','-n','eu.taxido.mobile.debug/eu.taxido.mobile.app.MainActivity') | Out-Null
    Click-Text 'Dostupnosť'
    Click-Text 'Obnoviť údaje'
    1..4 | ForEach-Object { Adb @('shell','input','swipe','500','1800','500','500','150') | Out-Null }
    $deadline = [DateTime]::UtcNow.AddSeconds(20)
    $confirmedOnline = $false
    do {
        $tree = Window
        if ($tree.SelectSingleNode("//node[@text='Serverová dostupnosť: ONLINE']")) { $confirmedOnline = $true; break }
        $online = $tree.SelectSingleNode("//node[@text='Prejsť ONLINE']/ancestor-or-self::node[@clickable='true'][1]")
        if ($online -and $online.enabled -eq 'true') { Click-Text 'Prejsť ONLINE' }
    } while ([DateTime]::UtcNow -lt $deadline)
    if (!$confirmedOnline) { throw 'MD02 normal Activity did not confirm ONLINE' }
    Click-Text 'Poloha'; Click-Text 'Začať službu a zdieľať polohu'
    $deadline = [DateTime]::UtcNow.AddSeconds(25)
    $before = (Control '/shift/snapshot').uploads
    do {
        $service = (Adb @('shell','dumpsys','activity','services','eu.taxido.mobile.debug')) -join "`n"
        if ($service.Contains('DriverLocationService') -and $service.Contains('isForeground=true') -and (Control '/shift/snapshot').uploads -gt $before) { return }
        Start-Sleep -Milliseconds 300
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'MD02 normal Activity did not establish foreground service and a new server upload'
}
$gpsJob = $null
$lockDisabled = (Adb @('shell','locksettings','get-disabled')) -join ''
$deepEnabled = (Adb @('shell','dumpsys','deviceidle','enabled','deep')) -join ''
try {
    Adb @('shell','locksettings','set-disabled','false') | Out-Null
    Adb @('shell','dumpsys','deviceidle','enable','deep') | Out-Null
    Adb @('reverse','tcp:18130','tcp:18130') | Out-Null; Adb @('reverse','tcp:18131','tcp:18131') | Out-Null
    $mainLog = if ($SystemStopsOnly) { (Adb @('logcat','-d')) -join "`n" } else { '' }
    Adb @('logcat','-c') | Out-Null
    if (!$SystemStopsOnly) {
        & (Join-Path $android 'gradlew.bat') -p $android :app:assembleDebug :app:assembleDebugAndroidTest *> (Join-Path $output 'device-assemble.log')
        if ($LASTEXITCODE -ne 0) { throw 'MD02 APK assembly failed' }
        Adb @('install','-r',(Join-Path $android 'app/build/outputs/apk/debug/app-debug.apk')) | Out-Null
        Adb @('install','-r',(Join-Path $android 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')) | Out-Null
        Adb @('shell','pm','clear','eu.taxido.mobile.debug') | Out-Null
    } else {
        $completed = Control '/evidence'
        foreach ($key in @('lockedScreenNewHttpReceiptFreshSingleRecord','lockedSchedulerPushContractExplicitAccept','androidArriveStartCompleteNoAutoRestart','stopNoFurtherPutNaturalExpiryNoSystemOffer')) {
            if ($completed.$key -ne 'PASS') { throw 'SystemStopsOnly requires the completed main gate on this same live fixture' }
        }
        Adb @('shell','am','force-stop','eu.taxido.mobile.debug') | Out-Null
    }
    Transfer
    $gpsJob = Start-Job -ArgumentList $Serial, (Join-Path $output 'gps-feed-status.json') -ScriptBlock {
        param($device, $statusFile)
        $attempts = 0
        while ($true) {
            $result = & adb.exe -s $device emu geo fix 17.1235 48.1235 0 10 2>&1
            @{attempts=++$attempts;exitCode=$LASTEXITCODE;accepted=(($result -join '').Contains('OK'));at=[DateTime]::UtcNow.ToString('O')} |
                ConvertTo-Json | Set-Content -LiteralPath $statusFile
            Start-Sleep -Seconds 5
        }
    }
    if (!$SystemStopsOnly) {
        Instrument 'lockedScreenSchedulerStopExpiryNetworkAndActiveRide' '' 'device-main.log'
        Adb @('shell','run-as','eu.taxido.mobile.debug','cat','no_backup/md02-device-results.json') | Set-Content (Join-Path $output 'device-results.json')
    }
    Start-NormalShift
    $oldPid = (Adb @('shell','pidof','eu.taxido.mobile.debug')) -join ''
    Adb @('shell','am','force-stop','eu.taxido.mobile.debug') | Out-Null
    Adb @('shell','am','start','-W','-n','eu.taxido.mobile.debug/eu.taxido.mobile.app.MainActivity') | Out-Null
    Start-Sleep -Seconds 5
    $newPid = (Adb @('shell','pidof','eu.taxido.mobile.debug')) -join ''
    if (!$newPid -or $oldPid -eq $newPid) { throw 'MD02 process replacement was not observed' }
    Instrument 'afterActualProcessDeathNoGpsRestart' 'md02Recovery' 'device-recovery.log'
    Start-NormalShift
    Adb @('shell','cmd','activity','stop-app','eu.taxido.mobile.debug') | Out-Null
    Adb @('shell','am','start','-W','-n','eu.taxido.mobile.debug/eu.taxido.mobile.app.MainActivity') | Out-Null
    Instrument 'afterActualProcessDeathNoGpsRestart' 'md02Recovery' 'device-task-stop.log'
    Start-NormalShift
    $killedPid = ((Adb @('shell','pidof','eu.taxido.mobile.debug')) -join '').Trim()
    Adb @('shell','run-as','eu.taxido.mobile.debug','kill','-9',$killedPid) | Out-Null
    Start-Sleep -Seconds 3
    Adb @('shell','am','start','-W','-n','eu.taxido.mobile.debug/eu.taxido.mobile.app.MainActivity') | Out-Null
    Instrument 'afterActualProcessDeathNoGpsRestart' 'md02Recovery' 'device-kill.log'
    Start-NormalShift
    $beforeRebootLog = (Adb @('logcat','-d')) -join "`n"
    Adb @('reboot') | Out-Null
    $bootDeadline = [DateTime]::UtcNow.AddSeconds(90)
    do {
        Start-Sleep -Milliseconds 500
        $boot = (& adb.exe -s $Serial shell getprop sys.boot_completed 2>$null) -join ''
    } while ($boot.Trim() -ne '1' -and [DateTime]::UtcNow -lt $bootDeadline)
    if ($boot.Trim() -ne '1') { throw 'MD02 emulator reboot timed out' }
    Adb @('reverse','tcp:18130','tcp:18130') | Out-Null; Adb @('reverse','tcp:18131','tcp:18131') | Out-Null
    # Non-secure API37 keyguard can still cover the Activity immediately after reboot.
    Adb @('shell','input','keyevent','82') | Out-Null
    Adb @('shell','input','keyevent','224') | Out-Null; Adb @('shell','wm','dismiss-keyguard') | Out-Null
    Adb @('shell','am','start','-W','-n','eu.taxido.mobile.debug/eu.taxido.mobile.app.MainActivity') | Out-Null
    # am start waits for Activity launch, not asynchronous refresh + /me. Instrumentation
    # replaces the target process: let normal bootstrap finish before that second replacement.
    $profileDeadline = [DateTime]::UtcNow.AddSeconds(35)
    $profileReady = $false
    do {
        if ((Window).SelectSingleNode("//node[@text='Môj profil']")) { $profileReady = $true; break }
        Start-Sleep -Milliseconds 250
    } while ([DateTime]::UtcNow -lt $profileDeadline)
    if (!$profileReady) { throw 'MD02 normal reboot bootstrap did not expose authenticated UI (content redacted)' }
    $afterRebootServices = (Adb @('shell','dumpsys','activity','services','eu.taxido.mobile.debug')) -join "`n"
    if ($afterRebootServices.Contains('DriverLocationService') -and $afterRebootServices.Contains('isForeground=true')) {
        throw 'MD02 reboot automatically restarted a location foreground service'
    }
    Instrument 'afterActualProcessDeathNoGpsRestart' 'md02Recovery' 'device-reboot.log'
    Start-NormalShift
    Adb @('shell','pm','revoke','eu.taxido.mobile.debug','android.permission.ACCESS_FINE_LOCATION') | Out-Null
    Adb @('shell','pm','revoke','eu.taxido.mobile.debug','android.permission.ACCESS_COARSE_LOCATION') | Out-Null
    Adb @('shell','am','start','-W','-n','eu.taxido.mobile.debug/eu.taxido.mobile.app.MainActivity') | Out-Null
    Instrument 'afterActualProcessDeathNoGpsRestart' 'md02Recovery' 'device-revoke.log'
    $log = $mainLog + $beforeRebootLog + ((Adb @('logcat','-d')) -join "`n")
    if ($log.Contains($fixture.password) -or $log.Contains($fixture.controlKey) -or
        $log -match '"(accessToken|refreshToken|firebaseInstallationId)"\s*:|Bearer\s+[A-Za-z0-9_-]{43}\b|Synthetic I22[AB]|\+42190000002[12]|(?<![\d.])(48\.1234|48\.1235|17\.1234|17\.1235)\d*') {
        throw 'MD02 credentials/customer/GPS/routing log gate failed (content redacted)'
    }
    @{status='PASS';mainTests=1;processDeath='PASS';taskManagerStop='PASS';abruptKill='PASS';reboot='PASS';permissionRevoke='PASS';logs='PASS';api=37;liveFirebase='NEOVERENE';physicalOEM='NEOVERENE'} |
        ConvertTo-Json | Set-Content (Join-Path $output 'device-gate-results.json')
} finally {
    if ($gpsJob) { Stop-Job $gpsJob; Remove-Job $gpsJob }
    Adb @('shell','dumpsys','deviceidle','unforce') | Out-Null
    if ($deepEnabled.Trim() -eq '0') { Adb @('shell','dumpsys','deviceidle','disable','deep') | Out-Null }
    Adb @('shell','settings','put','global','low_power','0') | Out-Null
    Adb @('shell','dumpsys','battery','reset') | Out-Null
    Adb @('shell','input','keyevent','224') | Out-Null
    Adb @('shell','wm','dismiss-keyguard') | Out-Null
    Adb @('shell','locksettings','set-disabled',$lockDisabled.Trim()) | Out-Null
    Adb @('shell','run-as','eu.taxido.mobile.debug','rm','-f','no_backup/md02-test-fixture.json') | Out-Null
    Adb @('shell','rm','-f','/sdcard/taxido-md02-window.xml') | Out-Null
    Adb @('reverse','--remove','tcp:18130') | Out-Null; Adb @('reverse','--remove','tcp:18131') | Out-Null
}
