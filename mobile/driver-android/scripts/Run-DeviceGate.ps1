param(
    [Parameter(Mandatory)][string]$FixtureFile,
    [string]$Serial = 'emulator-5554'
)
$ErrorActionPreference = 'Stop'
$android = Split-Path $PSScriptRoot -Parent
$repo = Split-Path (Split-Path $android -Parent) -Parent
$output = Join-Path $repo '.cache/i20'
New-Item -ItemType Directory -Path $output -Force | Out-Null
$fixture = Get-Content -LiteralPath $FixtureFile -Raw | ConvertFrom-Json
if (!$fixture.email.EndsWith('@example.test') -or !$fixture.otherEmail.EndsWith('@example.test')) { throw 'Synthetic fixture required' }
if (!(Get-Content -LiteralPath (Join-Path $android 'local.properties') | Where-Object { $_ -eq 'taxido.debug.baseUrl=http://127.0.0.1:18130' })) {
    throw 'Device gate requires the documented exact isolated debug URL'
}
. (Join-Path $PSScriptRoot 'Assert-TaxidoDevice.ps1')
$transport = Get-TaxidoTransport $Serial
function Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    Assert-TaxidoTransport $Serial $transport
    $result = & adb.exe -t $transport @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "ADB device gate command failed: $($Arguments[0]) (output redacted)" }
    return $result
}
function Wait-Screen([string]$Expected) {
    $deadline = [DateTime]::UtcNow.AddSeconds(20)
    do {
        Adb @('shell', 'uiautomator', 'dump', '/sdcard/taxido-i20-window.xml') | Out-Null
        $xml = (Adb @('shell', 'cat', '/sdcard/taxido-i20-window.xml')) -join "`n"
        if ($xml.Contains($Expected)) { return $xml }
        Start-Sleep -Milliseconds 200
    } while ([DateTime]::UtcNow -lt $deadline)
    throw 'Expected device screen did not appear (content redacted)'
}
function Restart-App {
    $previous = (& adb.exe -t $transport shell pidof eu.taxido.mobile.debug) -join ''
    Adb @('shell', 'am', 'force-stop', 'eu.taxido.mobile.debug') | Out-Null
    Adb @('shell', 'am', 'start', '-W', '-n', 'eu.taxido.mobile.debug/eu.taxido.mobile.app.MainActivity') | Out-Null
    $next = (Adb @('shell', 'pidof', 'eu.taxido.mobile.debug')) -join ''
    if (($previous -and $previous -eq $next) -or !$next) { throw 'Process was not replaced' }
}
function Prepare([string]$Recovery) {
    $result = Adb @('shell', 'am', 'instrument', '-w', '-e', 'class', 'eu.taxido.mobile.LiveAuthDeviceTest#prepareProcessDeath',
        '-e', 'prepareDeath', 'yes', '-e', 'recovery', $Recovery,
        'eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner')
    if (!(($result -join "`n").Contains('OK (1 test)'))) { throw 'Process-death preparation failed (output redacted)' }
}

Adb @('reverse', 'tcp:18130', 'tcp:18130') | Out-Null
Adb @('logcat', '-c') | Out-Null
$gradle = Join-Path $android 'gradlew.bat'
& $gradle -p $android :app:assembleDebug :app:assembleDebugAndroidTest --write-locks *> (Join-Path $output 'device-gate-assemble.log')
if ($LASTEXITCODE -ne 0) { throw 'Device APK assembly failed' }
Adb @('install', '-r', (Join-Path $android 'app/build/outputs/apk/debug/app-debug.apk')) | Out-Null
Adb @('install', '-r', (Join-Path $android 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')) | Out-Null
Adb @('shell', 'pm', 'clear', 'eu.taxido.mobile.debug') | Out-Null
Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'mkdir', '-p', 'no_backup') | Out-Null
# adbd logs shell arguments: feed the synthetic secret through stdin instead.
$start = [Diagnostics.ProcessStartInfo]::new()
$start.FileName = (Get-Command adb.exe).Source
$start.UseShellExecute = $false
$start.CreateNoWindow = $true
$start.RedirectStandardInput = $true
$start.RedirectStandardOutput = $true
$start.RedirectStandardError = $true
foreach ($arg in @('-t', $transport, 'shell', '-T', 'run-as', 'eu.taxido.mobile.debug', 'sh', '-c', "'cat > no_backup/i20-test-fixture.json'")) { $start.ArgumentList.Add($arg) }
Assert-TaxidoTransport $Serial $transport
$process = [Diagnostics.Process]::Start($start)
$process.StandardInput.Write(($fixture | ConvertTo-Json -Compress))
$process.StandardInput.Close()
$process.WaitForExit()
if ($process.ExitCode -ne 0) { throw 'Private synthetic fixture transfer failed' }
$process.Dispose()
Invoke-TaxidoInstrumentation $Serial $transport 'eu.taxido.mobile.I20DeviceSuite' 0 @('-e','prepareDeath','yes') *> (Join-Path $output 'device-gate-gradle.log')
# prepareProcessDeath leaves a genuine server-issued credential in the application's Keystore store.
$before = (Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'sha256sum', 'no_backup/refresh.v1')) -join ''
Restart-App
Wait-Screen $fixture.email | Out-Null
$after = (Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'sha256sum', 'no_backup/refresh.v1')) -join ''
if ($before -eq $after) { throw 'Restart did not persist a rotated credential' }

Prepare 'ROTATING'
Restart-App
$screen = Wait-Screen 'Prihlásenie'
if ($screen.Contains('Serverové roly:')) { throw 'Crash marker exposed protected UI' }

Prepare 'LOGOUT_PENDING'
Restart-App
$screen = Wait-Screen 'Zopakovať odhlásenie'
if ($screen.Contains('Serverové roly:')) { throw 'Pending logout exposed protected UI' }

# Explicit retry uses the visible button. No credentials or business commands are synthesized.
[xml]$tree = $screen
$button = $tree.SelectNodes('//node') | Where-Object { $_.text -eq 'Zopakovať odhlásenie' } | Select-Object -First 1
if ($button.bounds -notmatch '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') { throw 'Logout button bounds unavailable' }
$tapX = [int]( ([int]$Matches[1] + [int]$Matches[3]) / 2 )
$tapY = [int]( ([int]$Matches[2] + [int]$Matches[4]) / 2 )
Adb @('shell', 'input', 'tap', "$tapX", "$tapY") | Out-Null
Wait-Screen 'Server potvrdil odhlásenie.' | Out-Null

$logs = (Adb @('logcat', '-d')) -join "`n"
if ($logs.Contains($fixture.password) -or $logs.Contains('"accessToken":') -or $logs.Contains('"refreshToken":')) { throw 'Secret appeared in device logs' }
Adb @('shell', 'run-as', 'eu.taxido.mobile.debug', 'rm', 'no_backup/i20-test-fixture.json') | Out-Null
@{ device = $Serial; api = [int]((Adb @('shell', 'getprop', 'ro.build.version.sdk')) -join ''); instrumentation = 'PASS'; realKeystore = 'PASS'; normalProcessDeath = 'PASS';
   uncertainRotationProcessDeath = 'PASS'; pendingLogoutProcessDeath = 'PASS'; logoutRetry = 'PASS'; secretLogScan = 'PASS';
   hardwareBackedPhysicalDevice = 'NEOVERENÉ' } | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $output 'device-gate-results.json') -Encoding utf8
Adb @('shell', 'rm', '/sdcard/taxido-i20-window.xml') | Out-Null
Write-Output 'I20 emulator, real Keystore, process-death and logout gates PASS.'
