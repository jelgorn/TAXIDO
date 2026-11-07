param(
    [Parameter(Mandatory)][string]$FixtureFile,
    [string]$Serial = 'emulator-5554'
)
$ErrorActionPreference = 'Stop'
$android = Split-Path $PSScriptRoot -Parent
$repo = Split-Path (Split-Path $android -Parent) -Parent
$output = Join-Path $repo '.cache/d1'
New-Item -ItemType Directory -Path $output -Force | Out-Null
$fixture = Get-Content -LiteralPath $FixtureFile -Raw | ConvertFrom-Json
if (!$fixture.email.EndsWith('@example.test') -or !$fixture.otherEmail.EndsWith('@example.test')) { throw 'Synthetic D1 fixture required' }
if (!(Get-Content -LiteralPath (Join-Path $android 'local.properties') | Where-Object { $_ -eq 'taxido.debug.baseUrl=http://127.0.0.1:18130' })) { throw 'Exact isolated debug origin required' }
. (Join-Path $PSScriptRoot 'Assert-TaxidoDevice.ps1')
$transport = Get-TaxidoTransport $Serial
function Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    Assert-TaxidoTransport $Serial $transport
    $result = & adb.exe -t $transport @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "ADB D1 command failed: $($Arguments[0]) (output redacted)" }
    return $result
}
$gpsJob = $null
try {
    if (((Adb @('shell','getprop','ro.build.version.sdk')) -join '').Trim() -ne '37') { throw 'D1 evidence requires API37' }
    Adb @('reverse','tcp:18130','tcp:18130') | Out-Null
    Adb @('reverse','tcp:18131','tcp:18131') | Out-Null
    & (Join-Path $android 'gradlew.bat') -p $android :app:assembleDebug :app:assembleDebugAndroidTest *> (Join-Path $output 'device-assemble.log')
    if ($LASTEXITCODE -ne 0) { throw 'D1 assembly failed' }
    Adb @('install','-r',(Join-Path $android 'app/build/outputs/apk/debug/app-debug.apk')) | Out-Null
    Adb @('install','-r',(Join-Path $android 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')) | Out-Null
    Adb @('shell','pm','clear','eu.taxido.mobile.debug') | Out-Null
    Adb @('shell','run-as','eu.taxido.mobile.debug','mkdir','-p','no_backup') | Out-Null
    $start = [Diagnostics.ProcessStartInfo]::new(); $start.FileName = (Get-Command adb.exe).Source
    $start.UseShellExecute = $false; $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true; $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
    foreach ($arg in @('-t',$transport,'shell','-T','run-as','eu.taxido.mobile.debug','sh','-c',"'cat > no_backup/i22-test-fixture.json'")) { $start.ArgumentList.Add($arg) }
    Assert-TaxidoTransport $Serial $transport
    $process = [Diagnostics.Process]::Start($start)
    $process.StandardInput.Write(($fixture | ConvertTo-Json -Compress)); $process.StandardInput.Close(); $process.WaitForExit()
    if ($process.ExitCode -ne 0) { throw 'D1 private stdin transfer failed' }; $process.Dispose()
    Adb @('logcat','-c') | Out-Null
    $gpsJob = Start-Job -ArgumentList (Join-Path $PSScriptRoot 'Assert-TaxidoDevice.ps1'),$Serial,$transport, (Join-Path $output 'gps-feed-status.json') -ScriptBlock {
        param($guard, $serial, $device, $statusFile)
        . $guard
        $attempts = 0
        while ($true) {
            Assert-TaxidoTransport $serial $device
            $result = & adb.exe -t $device emu geo fix 17.1235 48.1235 0 10 2>&1
            @{attempts=++$attempts;exitCode=$LASTEXITCODE;accepted=(($result -join '').Contains('OK'));at=[DateTime]::UtcNow.ToString('O')} |
                ConvertTo-Json | Set-Content -LiteralPath $statusFile
            Start-Sleep -Seconds 5
        }
    }
    Invoke-TaxidoInstrumentation $Serial $transport 'eu.taxido.mobile.D1DeviceTest' *> (Join-Path $output 'device-connected.log')
    $results = ((Adb @('shell','run-as','eu.taxido.mobile.debug','cat','no_backup/d1-device-results.json')) -join '') | ConvertFrom-Json
    if ($results.status -ne 'PASS' -or !$results.realSpring -or !$results.realMd02Shift -or $results.fakeRouteRequests -ne 2 -or $results.googleRoutes -ne 0) { throw 'Incomplete D1 evidence' }
    $results | ConvertTo-Json | Set-Content (Join-Path $output 'device-results.json')
    $logs = (Adb @('logcat','-d')) -join "`n"
    $logs | Set-Content (Join-Path $output 'device-logcat.txt')
    foreach ($value in @($fixture.email,$fixture.otherEmail,$fixture.customerEmail,$fixture.password,$fixture.controlKey,'+999123456789','+421900000021','+421900000022','48.123456','17.123456')) {
        if ($logs.Contains($value)) { throw 'D1 privacy log scan failed (value redacted)' }
    }
    Write-Output 'D1 Android/Spring fake-adapter gate PASS; Google live gate NEOVERENE'
} finally {
    if ($gpsJob) { Stop-Job $gpsJob; Remove-Job $gpsJob }
    Adb @('shell','run-as','eu.taxido.mobile.debug','rm','-f','no_backup/i22-test-fixture.json') *> $null
    Adb @('reverse','--remove','tcp:18130') *> $null
    Adb @('reverse','--remove','tcp:18131') *> $null

}
