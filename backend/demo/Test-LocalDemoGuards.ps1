#requires -Version 7.0
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Assert-DemoPrivatePath.ps1')
. (Join-Path $PSScriptRoot '../../mobile/driver-android/scripts/Assert-TaxidoDevice.ps1')

function Reject([scriptblock]$Check,[string]$Message) {
    try { & $Check | Out-Null } catch {
        if ($_.Exception.Message -like "*$Message*") { return }
        throw
    }
    throw "Expected rejection: $Message"
}

function adb.exe {
    $global:LASTEXITCODE = 0
    if ($args[0] -eq 'devices') {
        "emulator-5554 ${script:deviceState} product:test transport_id:$script:mockTransport"
        if ($script:secondDevice) { 'emulator-5556 offline transport_id:8' }
    } elseif ($args[0] -eq '-s' -and $args[2] -eq 'emu') {
        $script:avdName; 'OK'
    } elseif (($args -join ' ') -eq '-t 7 shell getprop ro.build.version.sdk') {
        $script:api
    } elseif (($args[2..4] -join ' ') -eq 'shell am instrument') {
        if ($script:replaceOnInstrument) {
            $script:mockTransport = '8'
            $script:avdName = 'ScandiTrack_API_37'
        }
        if ($args[0] -eq '-t' -and $args[1] -cne $script:mockTransport) { $global:LASTEXITCODE = 1 }
        else {
            $script:instrumentCalls++
            'OK (1 test)'
        }
    } else { throw 'Unexpected ADB command in mock test.' }
}
$script:deviceState = 'device'
$script:mockTransport = '7'
$script:secondDevice = $false
$script:avdName = 'ScandiTrack_API_37'
$script:api = '37'
$script:instrumentCalls = 0
Reject { Invoke-TaxidoInstrumentation emulator-5554 7 test.Selector } 'not TAXIDO_API_37'
$script:avdName = 'TAXIDO_API_37'
$script:deviceState = 'offline'
Reject { Get-TaxidoTransport emulator-5554 } 'online emulator'
$script:deviceState = 'device'
$script:secondDevice = $true
Reject { Invoke-TaxidoInstrumentation emulator-5554 7 test.Selector } 'online emulator'
$script:secondDevice = $false
$script:api = '36'
Reject { Get-TaxidoTransport emulator-5554 } 'must run API 37'
$script:api = '37'
Invoke-TaxidoInstrumentation emulator-5554 7 test.Selector
$script:replaceOnInstrument = $true
Reject { Invoke-TaxidoInstrumentation emulator-5554 7 test.Selector } 'instrumentation transport failed'
if ($script:instrumentCalls -ne 1) { throw 'Unverified instrumentation ran.' }

$global:taxidoDemoGuardMock = @{}
function docker {
    $global:LASTEXITCODE = 0
    switch -Regex ($args -join ' ') {
        '^context show$' { $global:taxidoDemoGuardMock.defaultContext; break }
        '^context inspect fixture ' { $global:taxidoDemoGuardMock.endpoint; break }
        '^--context fixture volume ls ' { $global:taxidoDemoGuardMock.volumeName; break }
        '^--context fixture volume inspect ' { $global:taxidoDemoGuardMock.volumeIdentity; break }
        '^--context fixture info ' { $global:taxidoDemoGuardMock.engine; break }
        '^--context fixture compose .* up ' { break }
        '^--context fixture compose .* stop$' { $global:taxidoDemoGuardMock.stopCalls++; break }
        '^--context fixture ps ' { if ($global:taxidoDemoGuardMock.containerRunning) { 'fixture-running-container' }; break }
        default { throw 'Unexpected Docker operation in mock test.' }
    }
}
function Get-NetTCPConnection {
    [CmdletBinding()]param()
    if ($global:taxidoDemoGuardMock.portError) { Write-Error 'Port inspection failed' }
    if ($global:taxidoDemoGuardMock.portListening) { [pscustomobject]@{State='Listen';LocalPort=18160} }
}
$root = Join-Path (Split-Path $env:SystemRoot -Qualifier) "/Temp/taxido-fix-test-$([guid]::NewGuid().ToString('N'))"
New-Item -ItemType Directory -Path $root | Out-Null
$file = Join-Path $root 'database.env'
$pin = Join-Path $root 'docker-context.json'
$global:taxidoDemoGuardMock.defaultContext = 'fixture'
$global:taxidoDemoGuardMock.engine = 'fixture-engine'
$global:taxidoDemoGuardMock.volumeName = 'taxido-guard-test-postgis'
$originalPostgisVolume = $env:TAXIDO_DEMO_POSTGIS_VOLUME
$db = Join-Path $PSScriptRoot 'Local-DemoDatabase.ps1'
try {
    $user = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    & icacls $root /inheritance:r /grant:r "*${user}:(OI)(CI)F" '*S-1-5-18:(OI)(CI)F' '*S-1-1-0:(OI)(CI)RX' | Out-Null
    if ($LASTEXITCODE) { throw 'Could not prepare test ACL.' }
    Reject { Assert-DemoPrivatePath $root } 'Insecure demo path ACL'
    & icacls $root /remove:g '*S-1-1-0' | Out-Null
    if ($LASTEXITCODE) { throw 'Could not protect test ACL.' }
    Assert-DemoPrivatePath $root
    Set-Content -LiteralPath $file 'disposable-mock'
    & icacls $file /grant '*S-1-1-0:R' | Out-Null
    if ($LASTEXITCODE) { throw 'Could not prepare unsafe file ACL.' }
    Reject { Assert-DemoPrivatePath $file } 'Insecure demo path ACL'
    $env:TAXIDO_PERSISTENT_DEMO = 'confirm-persistent-local-demo'
    $env:TAXIDO_LOCAL_DEMO_PRIVATE = $root
    try {
        Reject { & (Join-Path $PSScriptRoot '../../ops/staging/Run-NextHttpsGate.ps1') -FullDemo -Interactive -PersistentDirectory $root -PrivateDirectory "$root/run" -Node 'unused' -Nginx 'unused' } 'Insecure demo path ACL'
    } finally {
        Remove-Item Env:TAXIDO_PERSISTENT_DEMO,Env:TAXIDO_LOCAL_DEMO_PRIVATE
    }
    & icacls $file /remove:g '*S-1-1-0' | Out-Null
    if ($LASTEXITCODE) { throw 'Could not protect test file ACL.' }
    $global:taxidoDemoGuardMock.endpoint = 'tcp://fixture.invalid:2375'
    Reject { & $db -Action Start -PrivateDirectory $root } 'local Docker endpoint'
    $global:taxidoDemoGuardMock.endpoint = 'npipe:////remote/pipe/docker_engine'
    Reject { & $db -Action Start -PrivateDirectory $root } 'local Docker endpoint'
    $global:taxidoDemoGuardMock.endpoint = 'npipe:////./pipe/fixture'

    $env:TAXIDO_DEMO_POSTGIS_VOLUME = 'taxido-persistent-demo-data'
    Reject { & $db -Action Start -PrivateDirectory $root } 'original Alpine demo volume must remain untouched'
    $env:TAXIDO_DEMO_POSTGIS_VOLUME = $global:taxidoDemoGuardMock.volumeName
    foreach ($invalid in "$env:TAXIDO_DEMO_POSTGIS_VOLUME|other-project|demo-data","$env:TAXIDO_DEMO_POSTGIS_VOLUME|taxido-persistent-demo|wrong-volume") {
        $global:taxidoDemoGuardMock.volumeIdentity = $invalid
        Reject { & $db -Action Start -PrivateDirectory $root } 'Unexpected persistent demo volume identity'
        Reject { & $db -Action Reset -PrivateDirectory $root -ResetConfirmation "DELETE $env:TAXIDO_DEMO_POSTGIS_VOLUME" } 'Unexpected persistent demo volume identity'
    }
    $global:taxidoDemoGuardMock.volumeIdentity = "$env:TAXIDO_DEMO_POSTGIS_VOLUME|taxido-persistent-demo|demo-data"
    & $db -Action Start -PrivateDirectory $root
    $global:taxidoDemoGuardMock.defaultContext = 'different-engine'
    & $db -Action Stop -PrivateDirectory $root
    if ($global:taxidoDemoGuardMock.stopCalls -ne 1) { throw 'STOP did not use the pinned Docker context.' }
    & $db -Action VerifyStopped -PrivateDirectory $root
    $global:taxidoDemoGuardMock.engine = 'replaced-engine'
    Reject { & $db -Action VerifyStopped -PrivateDirectory $root } 'Pinned Docker engine changed'
    $global:taxidoDemoGuardMock.engine = 'fixture-engine'
    Reject { & $db -Action Reset -PrivateDirectory $root } 'explicitly'
    $global:taxidoDemoGuardMock.containerRunning = $true
    Reject { & $db -Action VerifyStopped -PrivateDirectory $root } 'Docker services did not stop'
    $global:taxidoDemoGuardMock.containerRunning = $false
    $global:taxidoDemoGuardMock.portListening = $true
    Reject { & $db -Action VerifyStopped -PrivateDirectory $root } 'still listening'
    $global:taxidoDemoGuardMock.portListening = $false
    $global:taxidoDemoGuardMock.portError = $true
    Reject { & $db -Action VerifyStopped -PrivateDirectory $root } 'Port inspection failed'
} finally {
    $env:TAXIDO_DEMO_POSTGIS_VOLUME = $originalPostgisVolume
    if (Test-Path -LiteralPath $pin) { Remove-Item -LiteralPath $pin }
    if (Test-Path -LiteralPath $file) { Remove-Item -LiteralPath $file }
    [IO.Directory]::Delete($root)
    Remove-Variable taxidoDemoGuardMock -Scope Global
}
Write-Output 'LOCAL_ENV_GUARDS_PASS'
