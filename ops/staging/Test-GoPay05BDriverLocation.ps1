# Controlled helper/heartbeat contracts. No network or persistent database writes.
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'Run-GoPay05BDriverLocation.ps1')
. (Join-Path $PSScriptRoot '../../backend/demo/Assert-DemoPrivatePath.ps1')
$directory='C:/Temp/taxido-gopay05b-gps-test-'+[guid]::NewGuid().ToString('N')
New-Item -ItemType Directory -Path $directory|Out-Null
$sid=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value
& icacls $directory /inheritance:r /grant:r "*${sid}:(OI)(CI)F" '*S-1-5-18:(OI)(CI)F' *> $null
if($LASTEXITCODE){throw 'Controlled ACL failed'}
$script:requests=0
function Invoke-RestMethod {
    param($Uri,$Method,$Headers,$NoProxy,$MaximumRedirection,$TimeoutSec,$ContentType,$Body)
    if($Uri -cne 'http://127.0.0.1:8081/api/v1/drivers/me/location' -or $Method -cne 'PUT' -or !$NoProxy -or $MaximumRedirection -ne 0 -or
       $ContentType -cne 'application/json' -or $Headers.Authorization -cne 'Bearer controlled-driver'){throw 'Unsafe location transport'}
    $sample=$Body|ConvertFrom-Json
    if($sample.latitude -ne 48.1486 -or $sample.longitude -ne 17.1112 -or $sample.accuracyMeters -ne 10 -or
       [Math]::Abs(([DateTimeOffset]::UtcNow-[DateTimeOffset]$sample.observedAt).TotalSeconds) -gt 2){throw 'Location input was bypassed or backdated'}
    $script:requests++;return @{driverId='driver';expiresAt=[DateTimeOffset]::UtcNow.AddSeconds(30).ToString('o')}
}
try {
    $state=[pscustomobject]@{scenario='B';operatorOrigin='http://127.0.0.1:8081';driverId='driver';driverAccountId='account';vehicleId='vehicle';
        driverLocationApprovalReference='CONTROLLED_TEST_ONLY';locationMode='APPROVED_SANDBOX_TEST_POSITION';
        locationOwner='GOPAY_05B_STATIONARY_HELPER';
        testPosition=@{latitude=48.1486;longitude=17.1112;accuracyMeters=10};driverHeartbeatFile="$directory/heartbeat.json"}
    $null=Send-GoPayBDriverLocation $state @{Authorization='Bearer controlled-driver'}
    if($script:requests -ne 1){throw 'Missing controlled update'}
    foreach($field in 'driverLocationApprovalReference','locationMode','locationOwner') {
        $original=$state.$field;$state.$field='';$rejected=$false
        try{$null=Send-GoPayBDriverLocation $state @{Authorization='Bearer controlled-driver'}}catch{$rejected=$true}
        $state.$field=$original;if(!$rejected){throw 'Unapproved position update accepted'}
    }
    foreach($path in '/payment-intents','/quotes','/drivers/me/bookings/id/complete','/admin/bookings/id/refund') {
        $rejected=$false;try{Invoke-GoPayBDriverApi $state.operatorOrigin POST $path @{} @{}|Out-Null}catch{$rejected=$true}
        if(!$rejected){throw 'Location helper admitted a business or financial command'}
    }
    $beat=@{state='ACTIVE';driverId='driver';accountId='account';vehicleId='vehicle';processId=$PID;
        processStartTicks=(Get-Process -Id $PID).StartTime.ToUniversalTime().Ticks;lastSuccessUtc=[DateTimeOffset]::UtcNow.ToString('o');expiresAt=[DateTimeOffset]::UtcNow.AddSeconds(30).ToString('o')}
    $beat|ConvertTo-Json|Set-Content -LiteralPath $state.driverHeartbeatFile
    Assert-GoPayBDriverHeartbeat $state
    foreach($field in 'state','driverId','vehicleId','processStartTicks','lastSuccessUtc','expiresAt') {
        $bad=@{}+$beat
        $bad[$field]=switch($field){'lastSuccessUtc'{[DateTimeOffset]::UtcNow.AddSeconds(-11).ToString('o')};'expiresAt'{[DateTimeOffset]::UtcNow.ToString('o')};'processStartTicks'{0};default{'wrong'}}
        $bad|ConvertTo-Json|Set-Content -LiteralPath $state.driverHeartbeatFile
        $rejected=$false;try{Assert-GoPayBDriverHeartbeat $state}catch{$rejected=$true}
        if(!$rejected){throw "Unsafe heartbeat accepted: $field"}
    }
    Write-Output 'PASS: owned approved position, authentication-only/Driver-location API allowlist, fresh observedAt, and fail-closed heartbeat/process identity'
} finally {
    $target=[IO.Path]::GetFullPath($directory)
    if($target -cnotmatch '^C:\\Temp\\taxido-gopay05b-gps-test-[a-f0-9]{32}$'){throw 'Unsafe controlled GPS cleanup'}
    Remove-Item -LiteralPath $target -Recurse -Force
}
