param(
    [Parameter(Mandatory)][string]$FixtureFile,
    [string]$Serial = 'emulator-5554'
)
$ErrorActionPreference = 'Stop'
if ($Serial -notmatch '^emulator-[0-9]+$') { throw 'I23 requires an isolated emulator' }
$android = Split-Path $PSScriptRoot -Parent
$repo = Split-Path (Split-Path $android -Parent) -Parent
$output = Join-Path $repo '.cache/cust-ap01/live'
New-Item -ItemType Directory -Path $output -Force | Out-Null
$fixture = Get-Content -LiteralPath $FixtureFile -Raw | ConvertFrom-Json
if (!$fixture.email.EndsWith('@example.test') -or !$fixture.otherEmail.EndsWith('@example.test')) { throw 'Synthetic I23 fixture required' }
if (!((Get-Content -LiteralPath (Join-Path $android 'local.properties')) -contains 'taxido.debug.baseUrl=http://127.0.0.1:18140')) {
    throw 'Exact isolated Customer debug URL required'
}
function Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    $result = & adb.exe -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "I23 ADB command failed: $($Arguments[0]) (output redacted)" }
    return $result
}
function Wait-Screen([string]$Expected) {
    $deadline = [DateTime]::UtcNow.AddSeconds(35)
    do {
        Adb @('shell','uiautomator','dump','/sdcard/taxido-i23-window.xml') | Out-Null
        $xml = (Adb @('shell','cat','/sdcard/taxido-i23-window.xml')) -join "`n"
        if ($xml.Contains($Expected)) { return }
        Start-Sleep -Milliseconds 250
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'I23 expected screen missing (content redacted)'
}
function Instrument([string]$Method, [string]$LogName) {
    $result = Adb @('shell','am','instrument','-w','-e','i23Live','yes','-e','class',"eu.taxido.customer.CustomerE2eDeviceTest#$Method",
        'eu.taxido.customer.debug.test/androidx.test.runner.AndroidJUnitRunner')
    $result | Set-Content -LiteralPath (Join-Path $output $LogName)
    if (!(($result -join "`n").Contains('OK (1 test)'))) { throw 'I23 instrumentation failed (private stage diagnostics)' }
}
try {
    if (((Adb @('emu','avd','name')) | Select-Object -First 1).Trim() -ne 'taxido_cust02_api37') { throw 'CUST-AP01 requires the dedicated isolated AVD' }
    if (((Adb @('shell','getprop','ro.build.version.sdk')) -join '').Trim() -ne '37') { throw 'I23 requires API37' }
    $gradle = Join-Path $android 'gradlew.bat'
    & $gradle -p $android :app:assembleDebug :app:assembleDebugAndroidTest *> (Join-Path $output 'assemble.log')
    if ($LASTEXITCODE) { throw 'Customer APK assembly failed' }
    Adb @('install','-r',(Join-Path $repo 'mobile/driver-android/app/build/outputs/apk/debug/app-debug.apk')) | Out-Null
    Adb @('install','-r',(Join-Path $android 'app/build/outputs/apk/debug/app-debug.apk')) | Out-Null
    Adb @('install','-r',(Join-Path $android 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')) | Out-Null
    Adb @('shell','pm','clear','eu.taxido.customer.debug') | Out-Null
    Adb @('shell','run-as','eu.taxido.customer.debug','mkdir','-p','no_backup') | Out-Null
    # Android logs shell arguments. Transfer only through stdin, never CLI/runner args.
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = (Get-Command adb.exe).Source
    $start.UseShellExecute = $false; $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true; $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
    foreach ($arg in @('-s',$Serial,'shell','-T','run-as','eu.taxido.customer.debug','sh','-c',"'cat > no_backup/i23-test-fixture.json'")) { $start.ArgumentList.Add($arg) }
    $transfer = [Diagnostics.Process]::Start($start)
    $transfer.StandardInput.Write(($fixture | ConvertTo-Json -Compress)); $transfer.StandardInput.Close(); $transfer.WaitForExit()
    if ($transfer.ExitCode) { throw 'Private I23 fixture transfer failed' }; $transfer.Dispose()
    Adb @('reverse','tcp:18140','tcp:18140') | Out-Null
    Adb @('reverse','tcp:18141','tcp:18141') | Out-Null
    Adb @('logcat','-c') | Out-Null
    $driverUid = ((Adb @('shell','run-as','eu.taxido.mobile.debug','id','-u')) -join '').Trim()
    $customerUid = ((Adb @('shell','run-as','eu.taxido.customer.debug','id','-u')) -join '').Trim()
    if (!$driverUid -or !$customerUid -or $driverUid -eq $customerUid) { throw 'APK UID isolation failed' }
    & adb.exe -s $Serial shell run-as eu.taxido.customer.debug ls /data/user/0/eu.taxido.mobile.debug/no_backup *> (Join-Path $output 'isolation-denied.log')
    if ($LASTEXITCODE -eq 0) { throw 'Customer unexpectedly accessed Driver private storage' }
    Adb @('shell','am','force-stop','eu.taxido.mobile.debug') | Out-Null
    # Compare all existing encrypted Driver stores before/after Customer work, without copying credentials.
    $driverBefore = (Adb @('shell','run-as','eu.taxido.mobile.debug','sh','-c',"'find no_backup -type f -exec sha256sum {} \;'")) -join "`n"
    Instrument 'registerDeliveredCodeLoginCreateUpdateAndPrepareRealProcessDeath' 'prepare.log'
    Adb @('shell','am','start','-W','-n','eu.taxido.customer.debug/eu.taxido.customer.app.MainActivity') | Out-Null
    Wait-Screen 'Vaša cesta začína tu'
    $before = (Adb @('shell','run-as','eu.taxido.customer.debug','sha256sum','no_backup/customer-refresh.v1')) -join ''
    $pidBefore = ((Adb @('shell','pidof','eu.taxido.customer.debug')) -join '').Trim()
    Adb @('shell','am','force-stop','eu.taxido.customer.debug') | Out-Null
    Adb @('shell','am','start','-W','-n','eu.taxido.customer.debug/eu.taxido.customer.app.MainActivity') | Out-Null
    Wait-Screen 'Vaša cesta začína tu'
    $pidAfter = ((Adb @('shell','pidof','eu.taxido.customer.debug')) -join '').Trim()
    $after = (Adb @('shell','run-as','eu.taxido.customer.debug','sha256sum','no_backup/customer-refresh.v1')) -join ''
    if (!$pidAfter -or $pidBefore -eq $pidAfter -or $before -eq $after) { throw 'Real process death / rotated credential gate failed' }
    Instrument 'afterHostProcessDeathRestoresServerProfileThenLogoutAndSwitchAccount' 'recovery.log'
    Instrument 'accountProfileRecoveryThroughRealSpringAndDeliveredResetToken' 'account-profile-recovery.log'
    Instrument 'prepareRealProcessDeathDuringRefresh' 'refresh-prepare.log'
    Adb @('shell','am','force-stop','eu.taxido.customer.debug') | Out-Null
    Adb @('shell','am','start','-W','-n','eu.taxido.customer.debug/eu.taxido.customer.app.MainActivity') | Out-Null
    Wait-Screen 'Vaša cesta začína tu'
    Instrument 'afterPhoneLanguageProcessDeathRestoresConfirmedServerProfile' 'profile-fields-restored.log'
    $profileRestored = ((Adb @('shell','run-as','eu.taxido.customer.debug','cat','no_backup/i23-ap01-profile-restored.json')) -join '') | ConvertFrom-Json
    if (!$profileRestored.confirmedPhoneLanguageRestored) { throw 'Phone/language process-death recovery failed' }
    Adb @('shell','am','force-stop','eu.taxido.customer.debug') | Out-Null
    Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:18141/hold-refresh' -Headers @{Authorization="Bearer $($fixture.controlKey)"} | Out-Null
    Adb @('shell','am','start','-W','-n','eu.taxido.customer.debug/eu.taxido.customer.app.MainActivity') | Out-Null
    $refreshDeadline = [DateTime]::UtcNow.AddSeconds(20)
    do {
        $held = Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:18141/refresh-held' -Headers @{Authorization="Bearer $($fixture.controlKey)"}
        if ($held.committed) { break }
        if ([DateTime]::UtcNow -gt $refreshDeadline) { throw 'Real committed refresh was not held' }
        Start-Sleep -Milliseconds 200
    } while ($true)
    $interruptedPid = ((Adb @('shell','pidof','eu.taxido.customer.debug')) -join '').Trim()
    Adb @('shell','am','force-stop','eu.taxido.customer.debug') | Out-Null
    Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:18141/release-refresh' -Headers @{Authorization="Bearer $($fixture.controlKey)"} | Out-Null
    Instrument 'afterDeathDuringCommittedRefreshFailsClosedWithoutCredentialReplay' 'refresh-after-death.log'
    $interrupted = ((Adb @('shell','run-as','eu.taxido.customer.debug','cat','no_backup/i23-ap01-interrupted-refresh.json')) -join '') | ConvertFrom-Json
    if (!$interruptedPid -or $interruptedPid -eq $interrupted.processIdAfter -or !$interrupted.noCredentialReplay) { throw 'Interrupted refresh process-death gate failed' }
    $recovery = ((Adb @('shell','run-as','eu.taxido.customer.debug','cat','no_backup/i23-ap01-recovery-results.json')) -join '') | ConvertFrom-Json
    if ($recovery.status -ne 'PASS') { throw 'Incomplete Account/Profile recovery receipt' }
    $driverAfter = (Adb @('shell','run-as','eu.taxido.mobile.debug','sh','-c',"'find no_backup -type f -exec sha256sum {} \;'")) -join "`n"
    if ($driverBefore -ne $driverAfter) { throw 'Customer flow modified Driver private stores' }
    $result = ((Adb @('shell','run-as','eu.taxido.customer.debug','cat','no_backup/i23-device-results.json')) -join '') | ConvertFrom-Json
    if ($result.status -ne 'PASS' -or !$result.realSpring -or !$result.accountSwitch) { throw 'Incomplete I23 device evidence' }
    $logs = (Adb @('logcat','-d')) -join "`n"
    foreach ($value in @($fixture.email,$fixture.otherEmail,$fixture.password,$fixture.controlKey,($fixture.password+'-renewed'),'+421900000023','+421900000024','+421900000025','Žofia','Šťastná','Zuzana','Jana','Testová','Neuložené')) {
        if ($logs.Contains($value)) { throw 'I23 PII/credential log scan failed (value redacted)' }
    }
    if ($logs -match '"(accessToken|refreshToken)"\s*:|Bearer\s+[A-Za-z0-9_-]{43}\b') { throw 'Token appeared in logs' }
    $result | Add-Member -NotePropertyName processDeath -NotePropertyValue 'PASS'
    $result | Add-Member -NotePropertyName credentialIsolation -NotePropertyValue 'PASS'
    $result | Add-Member -NotePropertyName piiLogScan -NotePropertyValue 'PASS'
    $result | Add-Member -NotePropertyName accountProfileRecovery -NotePropertyValue $recovery
    $result | Add-Member -NotePropertyName interruptedRefresh -NotePropertyValue $interrupted
    $result | Add-Member -NotePropertyName profileFieldsAfterProcessDeath -NotePropertyValue $profileRestored
    $result | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $output 'device-results.json')
    Write-Output 'CUST-AP01 real Android/Spring/PostgreSQL/Mailpit and recovery PASS; Driver stores unchanged.'
} finally {
    & adb.exe -s $Serial shell run-as eu.taxido.customer.debug rm -f no_backup/i23-test-fixture.json *> $null
    & adb.exe -s $Serial shell rm -f /sdcard/taxido-i23-window.xml *> $null
    & adb.exe -s $Serial reverse --remove tcp:18140 *> $null
    & adb.exe -s $Serial reverse --remove tcp:18141 *> $null
}
