#requires -Version 7.5
[CmdletBinding()]
param([string]$RunDirectory,[switch]$EnableLocationUpdates,[ValidateRange(0,720)][int]$MaxUpdates=0)
$ErrorActionPreference='Stop'

function Assert-GoPayBDriverHeartbeat($State) {
    Assert-DemoPrivatePath $State.driverHeartbeatFile
    $beat=Get-Content -Raw -LiteralPath $State.driverHeartbeatFile|ConvertFrom-Json
    $now=[DateTimeOffset]::UtcNow
    if($beat.state -cne 'ACTIVE' -or $beat.driverId -ne $State.driverId -or $beat.accountId -ne $State.driverAccountId -or
       $beat.vehicleId -ne $State.vehicleId -or ($now-[DateTimeOffset]$beat.lastSuccessUtc).TotalSeconds -gt 10 -or
       ([DateTimeOffset]$beat.lastSuccessUtc-$now).TotalSeconds -gt 2 -or [DateTimeOffset]$beat.expiresAt -le $now.AddSeconds(5)){
        throw 'Driver location helper is stale or mismatched; no new intent or Driver command permitted'
    }
    $process=Get-Process -Id $beat.processId
    if($process.StartTime.ToUniversalTime().Ticks -ne [long]$beat.processStartTicks){throw 'Driver location helper process identity changed'}
}

function Invoke-GoPayBDriverApi([string]$Origin,[string]$Method,[string]$Path,$Headers,$Body) {
    $uri=[uri]$Origin
    if($uri.Scheme -cne 'http' -or $uri.Host -cne '127.0.0.1' -or $uri.Port -lt 1024 -or $uri.UserInfo -or $uri.Query -or $uri.Fragment -or $uri.AbsolutePath -cne '/'){
        throw 'Private loopback operator origin required'
    }
    if(!((($Method -ceq 'GET') -and $Path -cin @('/auth/me','/drivers/me','/drivers/me/active-vehicle')) -or
         ($Method -ceq 'POST' -and $Path -ceq '/auth/login') -or ($Method -ceq 'PUT' -and $Path -ceq '/drivers/me/location'))){throw 'Location helper cannot invoke business or financial commands'}
    $request=@{Uri=$Origin.TrimEnd('/')+'/api/v1'+$Path;Method=$Method;Headers=$Headers;NoProxy=$true;MaximumRedirection=0;TimeoutSec=8}
    if($null -ne $Body){$request.ContentType='application/json';$request.Body=$Body|ConvertTo-Json -Compress}
    Invoke-RestMethod @request
}

function Send-GoPayBDriverLocation($State,$Headers) {
    if($State.scenario -cne 'B' -or !$State.driverLocationApprovalReference -or $State.locationMode -cne 'APPROVED_SANDBOX_TEST_POSITION' -or $State.locationOwner -cne 'GOPAY_05B_STATIONARY_HELPER' -or
       $State.testPosition.latitude -ne 48.1486 -or $State.testPosition.longitude -ne 17.1112 -or $State.testPosition.accuracyMeters -ne 10){throw 'B-specific stationary test-position approval required'}
    $sample=@{latitude=$State.testPosition.latitude;longitude=$State.testPosition.longitude;accuracyMeters=10;observedAt=[DateTimeOffset]::UtcNow.ToString('o')}
    $receipt=Invoke-GoPayBDriverApi $State.operatorOrigin PUT '/drivers/me/location' $Headers $sample
    if($receipt.driverId -ne $State.driverId -or [DateTimeOffset]$receipt.expiresAt -le [DateTimeOffset]::UtcNow.AddSeconds(10)){throw 'Driver API did not acknowledge a fresh owned sample'}
    $receipt
}

if($MyInvocation.InvocationName -eq '.'){return}
if(!$EnableLocationUpdates){throw 'No position writes by default; explicit B position/provisioning approval required'}
. (Join-Path $PSScriptRoot '../../backend/demo/Assert-DemoPrivatePath.ps1')
if($RunDirectory -cnotmatch '^C:/Temp/taxido-gopay05b-[a-f0-9]{32}$'){throw 'New protected B directory required'}
foreach($p in $RunDirectory,"$RunDirectory/runtime.json"){Assert-DemoPrivatePath $p}
$state=Get-Content -Raw -LiteralPath "$RunDirectory/runtime.json"|ConvertFrom-Json
foreach($p in $state.identitiesFile,$state.backendEnvFile){Assert-DemoPrivatePath $p}
if((Get-FileHash -LiteralPath $state.backendEnvFile).Hash -ine $state.backendEnvSha256 -or
   !(Select-String -Quiet -LiteralPath $state.backendEnvFile -Pattern '^TAXIDO_GOPAY_ENVIRONMENT=SANDBOX$') -or
   (Select-String -Quiet -LiteralPath $state.backendEnvFile -Pattern '^TAXIDO_GOPAY_PRODUCTION_APPROVED=true$') -or
   $state.driverHeartbeatFile -cne "$RunDirectory/driver-location-heartbeat.json"){throw 'Isolated B configuration identity required'}
$lock=[IO.File]::Open("$RunDirectory/driver-location.lock",[IO.FileMode]::OpenOrCreate,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None)
$beat=[ordered]@{state='STOPPED';accountId=$state.driverAccountId;driverId=$state.driverId;vehicleId=$state.vehicleId;processId=$PID;
    processStartTicks=(Get-Process -Id $PID).StartTime.ToUniversalTime().Ticks;lastSuccessUtc=$null;expiresAt=$null;updates=0}
try {
    $identities=Get-Content -Raw -LiteralPath $state.identitiesFile|ConvertFrom-Json -AsHashtable
    $password=$identities[$state.driverEmail];if(!$password){throw 'Protected Driver identity missing'}
    $login=Invoke-GoPayBDriverApi $state.operatorOrigin POST '/auth/login' @{} @{email=$state.driverEmail;password=$password}
    $headers=@{Authorization='Bearer '+$login.accessToken};$password=$null
    $me=Invoke-GoPayBDriverApi $state.operatorOrigin GET '/auth/me' $headers $null
    $driver=Invoke-GoPayBDriverApi $state.operatorOrigin GET '/drivers/me' $headers $null
    $vehicle=Invoke-GoPayBDriverApi $state.operatorOrigin GET '/drivers/me/active-vehicle' $headers $null
    if($me.accountId -ne $state.driverAccountId -or 'DRIVER' -cnotin $me.roles -or $me.email -cne $state.driverEmail -or
       $driver.driverId -ne $state.driverId -or !$driver.online -or $driver.approvalStatus -cne 'APPROVED' -or
       $vehicle.vehicleId -ne $state.vehicleId -or !$vehicle.active -or $vehicle.approvalStatus -cne 'APPROVED' -or $vehicle.category -cne 'ECONOMY'){throw 'Owned approved online Driver/vehicle required'}
    # Respect the existing two-second API minimum even when a prior operator sample was just sent.
    Start-Sleep -Seconds 5
    while(!(Test-Path -LiteralPath "$RunDirectory/driver-location.stop")) {
        if([DateTimeOffset]$login.expiresAt -le [DateTimeOffset]::UtcNow.AddSeconds(15)){throw 'Driver authentication expires; no silent session replacement'}
        $receipt=Send-GoPayBDriverLocation $state $headers
        $beat.state='ACTIVE';$beat.lastSuccessUtc=[DateTimeOffset]::UtcNow.ToString('o');$beat.expiresAt=$receipt.expiresAt;$beat.updates++
        $temporary="$RunDirectory/driver-location-heartbeat.tmp"
        $beat|ConvertTo-Json|Set-Content -LiteralPath $temporary -Encoding utf8NoBOM
        [IO.File]::Move($temporary,$state.driverHeartbeatFile,$true)
        if($MaxUpdates -and $beat.updates -ge $MaxUpdates){break}
        Start-Sleep -Seconds 5
    }
} catch {
    Write-Output 'DRIVER_LOCATION_STOPPED_KEEP_FINANCIAL_RECOVERY_NO_RETRY'
    exit 1
} finally {
    $beat.state='STOPPED';$beat|ConvertTo-Json|Set-Content -LiteralPath $state.driverHeartbeatFile -Encoding utf8NoBOM
    $headers=$null;$login=$null;$identities=$null;$lock.Dispose()
}
