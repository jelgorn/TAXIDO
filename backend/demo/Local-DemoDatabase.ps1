#requires -Version 7.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('Start','Stop','Inspect','Reset','VerifyStopped')][string]$Action,
    [string]$PrivateDirectory = 'C:/Temp/taxido-persistent-demo',
    [string]$ResetConfirmation
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Assert-DemoPrivatePath.ps1')
. (Join-Path $PSScriptRoot 'DemoHostGuards.ps1')
if ($env:DOCKER_HOST -or $env:DOCKER_CONTEXT -or (Get-ChildItem Env:TAXIDO_DEMO_*_PASSWORD -ErrorAction SilentlyContinue)) {
    throw 'Use the local Docker context and the protected demo env file.'
}
$volume = if ($env:TAXIDO_DEMO_POSTGIS_VOLUME) { $env:TAXIDO_DEMO_POSTGIS_VOLUME } else { 'taxido-persistent-demo-data' }
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$privatePath = [IO.Path]::GetFullPath($PrivateDirectory)
if ($privatePath.StartsWith($repo,[StringComparison]::OrdinalIgnoreCase) -or
    $privatePath.Replace('\','/') -notmatch '^[A-Za-z]:/[A-Za-z0-9_/.-]+$') {
    throw 'Use a private ASCII directory outside the repository.'
}
$config = Join-Path $privatePath 'database.env'
if (Test-Path -LiteralPath $privatePath) { Assert-DemoPrivatePath $privatePath }
if (!(Test-Path -LiteralPath $config)) {
    if ($Action -ne 'Start') { throw 'No existing local demo configuration.' }
    New-Item -ItemType Directory -Path $privatePath -Force | Out-Null
    $taskUser = $env:USERDOMAIN + '\' + $env:USERNAME
    & icacls $privatePath /inheritance:r /grant:r "${taskUser}:(OI)(CI)F" 'SYSTEM:(OI)(CI)F' | Out-Null
    if ($LASTEXITCODE) { throw 'Private demo ACL failed.' }
    Assert-DemoPrivatePath $privatePath
    $lines = foreach ($name in 'ADMIN','APP','MIGRATION') {
        "TAXIDO_DEMO_${name}_PASSWORD=$([guid]::NewGuid().ToString('N'))"
    }
    [IO.File]::WriteAllLines($config,$lines)
}
Assert-DemoPrivatePath $config
$docker = Get-DemoDockerArguments $privatePath -Pin:($Action -eq 'Start')
function Get-DemoVolume {
    $names = @(& docker @docker volume ls --format '{{.Name}}')
    if ($LASTEXITCODE) { throw 'Cannot list Docker volumes.' }
    if ($volume -cnotin $names) { return $false }
    $identity = & docker @docker volume inspect $volume --format '{{.Name}}|{{index .Labels "com.docker.compose.project"}}|{{index .Labels "com.docker.compose.volume"}}'
    if ($LASTEXITCODE -or $identity -cne "$volume|taxido-persistent-demo|demo-data") { throw 'Unexpected persistent demo volume identity.' }
    return $true
}
$compose = @('compose','--project-name','taxido-persistent-demo','--env-file',$config,
    '-f',(Join-Path $repo 'backend/compose.demo.yaml'))
if ($Action -ne 'Start' -and !$env:TAXIDO_DEMO_POSTGIS_VOLUME) { $env:TAXIDO_DEMO_POSTGIS_VOLUME = $volume }
switch ($Action) {
    Start {
        if (!$env:TAXIDO_DEMO_POSTGIS_VOLUME -or $volume -eq 'taxido-persistent-demo-data') {
            throw 'PostGIS requires a separately approved fresh/restored volume in TAXIDO_DEMO_POSTGIS_VOLUME. The original Alpine demo volume must remain untouched.'
        }
        $null = Get-DemoVolume; & docker @docker @compose up -d --wait
    }
    Stop { & docker @docker @compose stop }
    VerifyStopped {
        if (!(Get-DemoVolume)) { throw 'The persistent demo volume is missing.' }
        $containers = & docker @docker ps -q --filter 'label=com.docker.compose.project=taxido-persistent-demo'
        if ($LASTEXITCODE -or $containers) { throw 'Persistent demo Docker services did not stop.' }
        $listeners = @(Get-DemoListeningPort @(18160,18161,3002,8443,8088,55433,11026,18026))
        if ($listeners) { throw "Demo port $($listeners[0].LocalPort) is still listening." }
        return
    }
    Inspect { & docker @docker @compose exec -e 'PGOPTIONS=-c default_transaction_read_only=on' postgres psql -U taxido_app -d taxido_demo_local }
    Reset {
        if ($ResetConfirmation -cne "DELETE $volume") {
            throw "RESET deletes local demo history. Supply -ResetConfirmation 'DELETE $volume' explicitly."
        }
        if (Get-DemoListeningPort @(18160,18161)) {
            throw 'Stop the demo launcher before resetting its database.'
        }
        if (!(Get-DemoVolume)) { throw 'Expected owned demo volume was not found.' }
        & docker @docker @compose down
        if ($LASTEXITCODE) { throw 'Could not stop the owned demo stack.' }
        if (!(Get-DemoVolume)) { throw 'Expected owned demo volume disappeared.' }
        & docker @docker volume rm $volume
    }
}
if ($LASTEXITCODE) { throw 'Local demo database operation failed.' }
