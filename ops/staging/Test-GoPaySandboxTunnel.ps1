$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'Run-GoPaySandboxTunnel.ps1')
$script:children=@()
$RunDirectory='C:/Temp/taxido-gopay-tunnel-selftest-'+[guid]::NewGuid().ToString('N')
$null=New-Item -ItemType Directory -Path $RunDirectory
$taskTestUser=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value
& icacls $RunDirectory /inheritance:r /grant:r "*${taskTestUser}:(OI)(CI)F" '*S-1-5-18:(OI)(CI)F' *> $null
if($LASTEXITCODE){throw 'Controlled private directory ACL failed'}
$saved=[Environment]::GetEnvironmentVariable('TAXIDO_DB_APP_PASSWORD')
$savedMigration=[Environment]::GetEnvironmentVariable('TAXIDO_DB_MIGRATION_PASSWORD')
$savedOperator=[Environment]::GetEnvironmentVariable('TAXIDO_GOPAY_GATE_ADMIN_ACCESS')
try{
    $config=New-GoPayTunnelConfig 'controlled-test.trycloudflare.com'
    foreach($required in @('listen 127.0.0.1:8180','location /api/ { return 404; }','if ($request_method != GET)','proxy_next_upstream off','proxy_set_header X-Forwarded-Host controlled-test.trycloudflare.com')){
        if(!$config.Contains($required)){throw 'Missing ingress isolation guard'}
    }
    foreach($hostile in @('taxido.eu','https://test.trycloudflare.com','test.trycloudflare.com;return 200;','test.trycloudflare.com/',(('a'*64)+'.trycloudflare.com'))){
        $rejected=$false;try{$null=New-GoPayTunnelConfig $hostile}catch{$rejected=$true};if(!$rejected){throw 'Unsafe hostname accepted'}
    }
    $marker=$RunDirectory+'/checkout.closed'
    $scenario=New-GoPayTunnelConfig 'controlled-test.trycloudflare.com' -ScenarioA -CheckoutMarkerPath $marker
    foreach($required in @('location = /api/v1/payment-intents','if (-f '+$marker+')','return 503;','web/auth/(?:csrf|login|me|refresh|logout)','location /api/ { return 404; }')){
        if(!$scenario.Contains($required)){throw 'Missing Scenario A ingress guard'}
    }
    $zero=@{openPayments=0;heldAuthorizations=0;review=0;pendingOperations=0;unexpectedMutations=0;activeAppTransactions=0}
    Assert-GoPayScenarioAQuiescent $zero
    foreach($name in @($zero.Keys)){
        foreach($bad in @(1,-1,'invalid',$null)){
            $probe=@{}+$zero;$probe[$name]=$bad;$rejected=$false
            try{Assert-GoPayScenarioAQuiescent $probe}catch{$rejected=$true}
            if(!$rejected){throw 'Unsafe shutdown snapshot accepted'}
        }
    }
    $rejected=$false;try{Assert-GoPayScenarioAQuiescent @{}}catch{$rejected=$true};if(!$rejected){throw 'Missing snapshot accepted'}
    $env:TAXIDO_DB_APP_PASSWORD='controlled-test-only'
    $env:TAXIDO_DB_MIGRATION_PASSWORD='controlled-migration-test-only'
    $env:TAXIDO_GOPAY_GATE_ADMIN_ACCESS='controlled-operator-only'
    $probe="if([Environment]::GetEnvironmentVariable('TAXIDO_DB_MIGRATION_PASSWORD')){exit 8};if([Environment]::GetEnvironmentVariable('TAXIDO_GOPAY_GATE_ADMIN_ACCESS')){exit 9};if([Environment]::GetEnvironmentVariable('TAXIDO_DB_APP_PASSWORD')){exit 7}else{exit 0}"
    $child=Start-GoPayTunnelChild (Get-Command pwsh).Source @('-NoProfile','-Command',$probe) $RunDirectory 'frontend-test'
    if(!$child.WaitForExit(10000) -or $child.ExitCode -ne 0){throw 'Secret reached non-backend child'}
    $child.WaitForExit();$child.Dispose()
    if($env:TAXIDO_DB_APP_PASSWORD -cne 'controlled-test-only'){throw 'Parent environment not restored'}
    $child=Start-GoPayTunnelChild (Get-Command pwsh).Source @('-NoProfile','-Command',$probe) $RunDirectory 'backend'
    if(!$child.WaitForExit(10000) -or $child.ExitCode -ne 7){throw 'Backend environment was lost'}
    $child.WaitForExit();$child.Dispose()
    $json=@{startUtc=[DateTimeOffset]::UtcNow.ToString('o')}|ConvertTo-Json|ConvertFrom-Json
    if([Math]::Abs(([DateTimeOffset]$json.startUtc-[DateTimeOffset]::UtcNow).TotalSeconds) -gt 5){throw 'UTC JSON roundtrip failed'}
    Stop-GoPayTunnelRun @{children=@(@{id=$PID;startUtc='2000-01-01T00:00:00Z';executable='not-owned.exe'});container=$null}
    $null=New-Item -ItemType Directory -Path (Join-Path $RunDirectory 'logs'),(Join-Path $RunDirectory 'temp')
    $config|Set-Content -LiteralPath (Join-Path $RunDirectory 'nginx.conf')
    $nginx='C:/Temp/taxido-next-https/nginx-1.28.3/nginx.exe'
    & $nginx -p ($RunDirectory+'/') -c nginx.conf -t *> (Join-Path $RunDirectory 'config-test.log')
    if($LASTEXITCODE){throw 'Native Windows ingress validation failed'}
    $template=Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'nginx-gopay-sandbox.conf.example')
    $http=$template.Substring(0,$template.IndexOf('server {'))
    ('error_log logs/errors.log emerg; events {} http {'+$http+'}')|Set-Content -LiteralPath (Join-Path $RunDirectory 'sandbox-map.conf')
    & $nginx -p ($RunDirectory+'/') -c sandbox-map.conf -t *> (Join-Path $RunDirectory 'sandbox-map-test.log')
    if($LASTEXITCODE){throw 'Native Sandbox template map validation failed'}
    foreach($allow in @($false,$true)){
        New-GoPayTunnelConfig 'controlled-test.trycloudflare.com' -ScenarioA -AllowNewCheckout:$allow -CheckoutMarkerPath $marker|Set-Content -LiteralPath (Join-Path $RunDirectory 'nginx.conf')
        & $nginx -p ($RunDirectory+'/') -c nginx.conf -t *> (Join-Path $RunDirectory 'scenario-config-test.log')
        if($LASTEXITCODE){throw 'Native Scenario A ingress validation failed'}
    }
    'pid nginx.pid; error_log logs/errors.log emerg; events {} http {access_log off;server {listen 127.0.0.1:8189;return 503;}}'|Set-Content -LiteralPath (Join-Path $RunDirectory 'nginx.conf')
    $child=Start-GoPayTunnelChild $nginx @('-p',($RunDirectory+'/'),'-c','nginx.conf') $RunDirectory 'nginx'
    Start-Sleep -Milliseconds 250
    $timerId=[guid]::NewGuid().ToString('N')
    @{runId=$timerId;container=('taxido-gopay-sandbox-'+$timerId);financialSession=$true;expiresUtc='2000-01-01T00:00:00Z';children=$script:children}|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $RunDirectory 'runtime.json')
    $timerResult=& pwsh -NoProfile -File (Join-Path $PSScriptRoot 'Run-GoPaySandboxTunnel.ps1') -Action Stop -RunDirectory $RunDirectory -WaitUntilExpiry
    if($LASTEXITCODE -ne 0 -or $timerResult -notlike 'Financial checkout window closed; recovery retained*' -or $child.HasExited -or !(Test-Path -LiteralPath $marker)){throw 'Financial timer stopped recovery instead of closing new checkout'}
    $script:financialProbe=@{}+$zero;$script:financialProbe.pendingOperations=1
    function Read-GoPayScenarioAState($State){$script:financialProbe}
    $blocked=$false
    try{Stop-GoPayTunnelRun @{financialSession=$true;children=$script:children;container=$null}}catch{$blocked=$true}
    if(!$blocked -or !(Test-Path -LiteralPath $marker) -or $child.HasExited){throw 'Unresolved operation stopped recovery or failed to close new checkout'}
    $script:financialProbe=$null;$blocked=$false
    try{Stop-GoPayTunnelRun @{financialSession=$true;children=$script:children;container=$null}}catch{$blocked=$true}
    if(!$blocked -or $child.HasExited){throw 'Unavailable financial state stopped recovery'}
    $script:financialProbe=$zero
    'deliberately invalid config;'|Set-Content -LiteralPath (Join-Path $RunDirectory 'nginx.conf')
    $recovery=Start-GoPayTunnelChild (Get-Command pwsh).Source @('-NoProfile','-Command','Start-Sleep -Seconds 30') $RunDirectory 'recovery'
    Stop-GoPayTunnelRun @{financialSession=$true;privateIntentSubmission=$true;children=$script:children;container=$null}
    if(!$child.WaitForExit(5000)){throw 'Invalid ingress configuration blocked shutdown'}
    if($recovery.HasExited){throw 'Private Scenario A shutdown stopped the local recovery process'}
    $child.WaitForExit();$child.Dispose()
    Write-Output 'PASS: callback-only and closed/approved Scenario A configs, financial shutdown rejects unresolved/missing/invalid state and preserves recovery, secret/host/UTC/PID/invalid-config guards'
}finally{
    if($script:children){Stop-GoPayTunnelRun @{children=$script:children;container=$null}}
    [Environment]::SetEnvironmentVariable('TAXIDO_DB_APP_PASSWORD',$saved,'Process')
    [Environment]::SetEnvironmentVariable('TAXIDO_DB_MIGRATION_PASSWORD',$savedMigration,'Process')
    [Environment]::SetEnvironmentVariable('TAXIDO_GOPAY_GATE_ADMIN_ACCESS',$savedOperator,'Process')
    $resolved=[IO.Path]::GetFullPath($RunDirectory)
    if($resolved -notmatch '^C:\\Temp\\taxido-gopay-tunnel-selftest-[a-f0-9]{32}$'){throw 'Unsafe test cleanup path'}
    Remove-Item -LiteralPath $resolved -Recurse -Force
}
