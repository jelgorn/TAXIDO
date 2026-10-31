param(
    [Parameter(Mandatory)][string]$FixtureFile,
    [string]$Serial = 'emulator-5554'
)
$ErrorActionPreference = 'Stop'
$android = Split-Path $PSScriptRoot -Parent
$repo = Split-Path (Split-Path $android -Parent) -Parent
$output = Join-Path $repo '.cache/i26-cust01'
New-Item -ItemType Directory -Path $output -Force | Out-Null
$fixture = Get-Content -LiteralPath $FixtureFile -Raw | ConvertFrom-Json
if (!$fixture.email.EndsWith('@example.test') -or !$fixture.otherEmail.EndsWith('@example.test')) { throw 'Isolated synthetic Customer identities required' }
function Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    $result = & adb.exe -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'Customer tracking ADB failed (details redacted)' }
    return $result
}
try {
    Adb @('reverse','tcp:18150','tcp:18150') | Out-Null
    Adb @('reverse','tcp:18151','tcp:18151') | Out-Null
    Adb @('install','-r',(Join-Path $android 'app/build/outputs/apk/debug/app-debug.apk')) | Out-Null
    Adb @('install','-r',(Join-Path $android 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')) | Out-Null
    Adb @('shell','run-as','eu.taxido.customer.debug','mkdir','-p','no_backup') | Out-Null
    $transfer = [Diagnostics.ProcessStartInfo]::new()
    $transfer.FileName = (Get-Command adb.exe).Source
    $transfer.UseShellExecute = $false; $transfer.CreateNoWindow = $true
    $transfer.RedirectStandardInput = $true; $transfer.RedirectStandardOutput = $true; $transfer.RedirectStandardError = $true
    foreach ($argument in @('-s',$Serial,'shell','-T','run-as','eu.taxido.customer.debug','sh','-c',"'cat > no_backup/i26-cust01-fixture.json'")) { $transfer.ArgumentList.Add($argument) }
    $process = [Diagnostics.Process]::Start($transfer)
    $process.StandardInput.Write(($fixture | ConvertTo-Json -Compress)); $process.StandardInput.Close(); $process.WaitForExit()
    if ($process.ExitCode -ne 0) { throw 'Customer private fixture transfer failed' }; $process.Dispose()
    $result = Adb @('shell','am','instrument','-w','-e','class','eu.taxido.customer.LiveCustomerTrackingDeviceTest',
        '-e','i26CustomerLive','yes','eu.taxido.customer.debug.test/androidx.test.runner.AndroidJUnitRunner')
    $result | Set-Content (Join-Path $output 'live-device.log')
    if (!(($result -join "`n").Contains('OK (1 test)'))) { throw 'Customer live integration failed; inspect device log' }
    Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:18151/customer/results' -Headers @{Authorization="Bearer $($fixture.controlKey)"} |
        ConvertTo-Json -Depth 12 | Set-Content (Join-Path $output 'live-server-results.json')
    'Customer Android -> Spring -> PostgreSQL V27: PASS'
} finally {
    Adb @('shell','run-as','eu.taxido.customer.debug','rm','-f','no_backup/i26-cust01-fixture.json') | Out-Null
    Adb @('reverse','--remove','tcp:18150') | Out-Null
    Adb @('reverse','--remove','tcp:18151') | Out-Null
}
