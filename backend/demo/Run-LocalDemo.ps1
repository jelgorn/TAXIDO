#requires -Version 7.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('Start','Stop','Inspect','Reset')][string]$Action,
    [string]$Node,
    [string]$Nginx,
    [string]$CommissionRate,
    [string]$ResetConfirmation,
    [switch]$VerifyFullJourney,
    [string]$GoogleConfig,
    [switch]$WebOnly,
    [switch]$DriverDemoMap
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Assert-DemoPrivatePath.ps1')
. (Join-Path $PSScriptRoot 'DemoHostGuards.ps1')
. (Join-Path $PSScriptRoot 'Read-GoogleDemoConfig.ps1')
if ($DriverDemoMap) { $WebOnly = $true }
if ($WebOnly -and (!$GoogleConfig -or $Action -ne 'Start' -or $VerifyFullJourney)) { throw 'Web-only mode requires an explicit GoogleConfig interactive Start.' }
if ($GoogleConfig) {
    if ($Action -ne 'Start' -or $VerifyFullJourney) { throw 'Google mode requires an interactive Start; synthetic verification never uses live providers.' }
    $validatedGoogle = Read-GoogleDemoConfig $GoogleConfig -WebOnly:$WebOnly
    if ($DriverDemoMap -and $validatedGoogle.credentialMode -cne 'MAPS_DEMO') { throw 'DriverDemoMap requires a Maps Demo Key configuration.' }
}
$privatePath = 'C:/Temp/taxido-persistent-demo'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$database = Join-Path $PSScriptRoot 'Local-DemoDatabase.ps1'
$activeRun = Join-Path $privatePath 'active-run.txt'
if (Test-Path -LiteralPath $privatePath) { Assert-DemoPrivatePath $privatePath }
if ($Action -eq 'Inspect') { & $database -Action Inspect; return }
if ($Action -eq 'Stop') {
    if (!(Test-Path -LiteralPath $activeRun)) { throw 'No active local demo launcher.' }
    Assert-DemoPrivatePath $activeRun
    $runName = (Get-Content -LiteralPath $activeRun -Raw).Trim()
    if ($runName -notmatch '^run-[a-f0-9]{32}$') { throw 'Invalid owned demo run.' }
    $runDirectory = Join-Path $privatePath $runName
    Assert-DemoPrivatePath $runDirectory
    $stopFile = Join-Path $runDirectory 'stop-demo'
    if (Test-Path -LiteralPath $stopFile) { Assert-DemoPrivatePath $stopFile }
    [IO.File]::WriteAllText($stopFile,'stop')
    for ($attempt = 0; $attempt -lt 60 -and (Test-Path -LiteralPath $activeRun); $attempt++) { Start-Sleep -Seconds 1 }
    if (Test-Path -LiteralPath $activeRun) { throw 'Stop requested. The launcher has not finished cleanup yet.' }
    & $database -Action VerifyStopped
    $result = Join-Path $runDirectory 'stop-ok'
    if (!(Test-Path -LiteralPath $result)) { throw 'Demo launcher did not confirm successful cleanup.' }
    Assert-DemoPrivatePath $result
    return
}
if ($Action -eq 'Start' -and (!$Node -or !$Nginx -or !(Test-Path -LiteralPath $Node) -or !(Test-Path -LiteralPath $Nginx))) {
    throw 'Provide the local Node 24 and nginx executables.'
}
if (!(Test-Path -LiteralPath $privatePath)) {
    if ($Action -ne 'Start') { throw 'No existing local demo.' }
    New-Item -ItemType Directory -Path $privatePath | Out-Null
    $taskUser = $env:USERDOMAIN + '\' + $env:USERNAME
    & icacls $privatePath /inheritance:r /grant:r "${taskUser}:(OI)(CI)F" 'SYSTEM:(OI)(CI)F' | Out-Null
    if ($LASTEXITCODE) { throw 'Private demo ACL failed.' }
}
Assert-DemoPrivatePath $privatePath
$lockPath = Join-Path $privatePath 'launcher.lock'
if (Test-Path -LiteralPath $lockPath) { Assert-DemoPrivatePath $lockPath }
$lock = [IO.File]::Open($lockPath, 'OpenOrCreate', 'ReadWrite', 'None')
$databaseStarted = $false
$demoFinished = $false
$saved = @{}
try {
    foreach ($port in 18160,18161,3002,8443,8088) {
        if (Get-DemoListeningPort $port) { throw "Local port $port is occupied." }
    }
    if ($Action -eq 'Reset') {
        & $database -Action Reset -ResetConfirmation $ResetConfirmation
        return
    }
    $unsafeEnvironment = Get-ChildItem Env: | Where-Object {
        $_.Name -match '^(SPRING_|TAXIDO_|DOCKER_HOST$|DOCKER_CONTEXT$|NEXT_PUBLIC_)' -and $_.Name -ne 'TAXIDO_GATE_AVD'
    }
    if ($unsafeEnvironment) { throw 'Use a clean local shell with only TAXIDO_GATE_AVD set among the application overrides.' }
    $credentials = Join-Path $privatePath 'accounts.json'
    if (!(Test-Path -LiteralPath $credentials)) {
        if ($CommissionRate -notmatch '^(0(\.[0-9]{1,8})?|1(\.0{1,8})?)$') {
            throw 'Set an explicit synthetic -CommissionRate between 0 and 1 for initial provisioning.'
        }
        $accountConfig = @{
            password = [guid]::NewGuid().ToString('N') + '-Demo1!'
            controlKey = [guid]::NewGuid().ToString('N')
            provisionPassword = [guid]::NewGuid().ToString('N')
            hmacSecret = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
            commissionRate = $CommissionRate
        }
        $accountConfig | ConvertTo-Json | Set-Content -LiteralPath $credentials -Encoding utf8NoBOM
    }
    Assert-DemoPrivatePath $credentials
    $accountConfig = Get-Content -LiteralPath $credentials -Raw | ConvertFrom-Json
    if ($CommissionRate -and $CommissionRate -cne $accountConfig.commissionRate) { throw 'Commission rate belongs to the existing immutable demo policy.' }
    $userdata = Join-Path $privatePath 'android-TAXIDO_API_37'
    if (!$VerifyFullJourney -and !$WebOnly) {
        $binding = Join-Path $userdata 'taxido-demo-owner.txt'
        if (!(Test-Path -LiteralPath $userdata)) {
            New-Item -ItemType Directory -Path $userdata | Out-Null
            Assert-DemoPrivatePath $userdata
            [IO.File]::WriteAllText($binding,'TAXIDO_API_37|taxido_demo_local|127.0.0.1:18160')
        }
        Assert-DemoPrivatePath $userdata
        Assert-DemoPrivatePath $binding
        Get-ChildItem -LiteralPath $userdata -Force -Recurse | ForEach-Object { Assert-DemoPrivatePath $_.FullName }
        if ((Get-Content -LiteralPath $binding -Raw) -cne 'TAXIDO_API_37|taxido_demo_local|127.0.0.1:18160') {
            throw 'Android userdata has a different demo owner.'
        }
    }
    & $database -Action Start
    $databaseStarted = $true
    foreach ($name in 'TAXIDO_PERSISTENT_DEMO','TAXIDO_LOCAL_DEMO_PRIVATE','TAXIDO_GATE_AVD') { $saved[$name] = [Environment]::GetEnvironmentVariable($name,'Process') }
    $env:TAXIDO_PERSISTENT_DEMO = 'confirm-persistent-local-demo'
    $env:TAXIDO_LOCAL_DEMO_PRIVATE = $privatePath
    $env:TAXIDO_GATE_AVD = 'TAXIDO_API_37'
    $runName = 'run-' + [guid]::NewGuid().ToString('N')
    $run = Join-Path $privatePath $runName
    Write-Output "Local demo run directory: $run"
    Write-Output "Protected demo credentials: $credentials"
    # The HTTPS runner creates this run directory. STOP can signal it after startup begins.
    if (Test-Path -LiteralPath $activeRun) { Assert-DemoPrivatePath $activeRun }
    [IO.File]::WriteAllText($activeRun,$runName)
    & (Join-Path $repo 'ops/staging/Run-NextHttpsGate.ps1') -ConfirmIsolated -FullDemo `
        -Interactive:(!$VerifyFullJourney) -PersistentDirectory $privatePath -PrivateDirectory $run `
        -CommissionRate $accountConfig.commissionRate -Node $Node -Nginx $Nginx -GoogleConfig $GoogleConfig -WebOnly:$WebOnly -DriverDemoMap:$DriverDemoMap
    $demoFinished = $true
} finally {
    try {
        if ($databaseStarted) {
            & $database -Action Stop
            & $database -Action VerifyStopped
            if ($demoFinished) { [IO.File]::WriteAllText((Join-Path $run 'stop-ok'),'ok') }
        }
    } finally {
        foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name,$saved[$name],'Process') }
        if (Test-Path -LiteralPath $activeRun) { Remove-Item -LiteralPath $activeRun }
        $lock.Dispose()
    }
}
Write-Output 'PERSISTENT_LOCAL_DEMO_STOPPED (database volume preserved)'
