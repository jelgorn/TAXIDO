#requires -Version 7.0
[CmdletBinding()]
param(
    [ValidateSet('Start','Stop','Inspect')][string]$Action='Inspect',
    [string]$RunDirectory,
    [string]$NodePath,
    [string]$NginxPath,
    [string]$CloudflaredPath,
    [switch]$EnableSandboxTunnel,
    [switch]$WaitUntilExpiry
)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $repo 'backend/demo/Assert-DemoPrivatePath.ps1')
. (Join-Path $PSScriptRoot 'Import-GoPaySandboxSecrets.ps1')

function New-GoPayTunnelConfig([string]$Hostname,[switch]$ScenarioA,[switch]$AllowNewCheckout,[string]$CheckoutMarkerPath) {
    if(!($ScenarioA -and $Hostname -ceq 'sandbox.taxido.eu') -and
       ($Hostname -cnotmatch '^[a-z0-9]+(?:-[a-z0-9]+)*\.trycloudflare\.com$' -or $Hostname.Split('.')[0].Length -gt 63)){throw 'Invalid Sandbox hostname'}
    $config=@'
worker_processes 1;
error_log logs/errors.log emerg;
pid nginx.pid;
events { worker_connections 128; }
http {
    map_hash_bucket_size 128;
    log_format sanitized '$time_iso8601 $request_method $status $body_bytes_sent $request_time';
    access_log logs/access.log sanitized;
    limit_req_zone $binary_remote_addr zone=callbacks:1m rate=10r/s;
    map $http_origin $origin_allowed { default 0; "" 1; "https://PUBLIC_HOST" 1; }
    server {
        listen 127.0.0.1:8180;
        server_name gopay-tunnel.internal;
        if ($host != gopay-tunnel.internal) { return 444; }
        if ($origin_allowed = 0) { return 403; }
        client_max_body_size 1k;
        client_header_timeout 5s;
        client_body_timeout 2s;
        send_timeout 15s;
        add_header X-Content-Type-Options nosniff always;
        add_header Referrer-Policy no-referrer always;
        add_header Cache-Control no-store always;
        proxy_http_version 1.1;
        proxy_set_header Connection "";
        proxy_set_header Host PUBLIC_HOST;
        proxy_set_header Forwarded "";
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $remote_addr;
        proxy_set_header X-Forwarded-Host PUBLIC_HOST;
        proxy_set_header X-Forwarded-Proto https;
        proxy_set_header X-Forwarded-Port 443;
        proxy_set_header X-Forwarded-Prefix "";
        proxy_set_header X-Forwarded-Ssl "";
        proxy_connect_timeout 3s;
        proxy_read_timeout 5s;
        proxy_send_timeout 5s;
        proxy_next_upstream off;
        proxy_cache off;
        proxy_buffering off;
        location = /api/v1/payments/gopay/notifications {
            if ($request_method != GET) { return 405; }
            limit_req zone=callbacks burst=20 nodelay;
            limit_req_status 429;
            proxy_pass http://127.0.0.1:8081;
        }
        # Callback-only phase: no customer, ADMIN, Driver, auth, quote or control API.
        location /api/ { return 404; }
        location = /platba/navrat { proxy_pass http://127.0.0.1:3001; }
        location = /jazda/potvrdenie { proxy_pass http://127.0.0.1:3001; }
        location /_next/static/ { proxy_pass http://127.0.0.1:3001; }
        location / { return 404; }
    }
}
'@.Replace('PUBLIC_HOST',$Hostname)
    $config=$config.Replace("`r`n","`n")
    if($AllowNewCheckout -and !$ScenarioA){throw 'Financial ingress requires Scenario A mode'}
    if($ScenarioA){
        if($CheckoutMarkerPath -cnotmatch '^C:/Temp/[A-Za-z0-9_/-]+/checkout\.closed$'){throw 'Explicit safe checkout marker path required'}
        $customer=@'
        # Registration/provisioning stays private; only existing test identities can log in.
        location = /api/v1/payment-intents {
            if ($request_method != POST) { return 405; }
            if (-f CHECKOUT_MARKER) { return 503; }
            CHECKOUT_GATE
            proxy_pass http://127.0.0.1:3001;
        }
        location ~ "^/api/v1/(?:web/auth/(?:csrf|login|me|refresh|logout)|customers/me|quotes|payments/methods|public/ride-options|payment-intents/[0-9a-fA-F-]{36}(?:/reconcile)?|bookings(?:/[0-9a-fA-F-]{36}(?:/(?:payment|cancel))?)?)$" {
            proxy_pass http://127.0.0.1:3001;
        }
        location /api/ { return 404; }
'@.Replace('CHECKOUT_MARKER',$CheckoutMarkerPath).Replace('CHECKOUT_GATE',$(if($AllowNewCheckout){'# Explicitly approved creation window'}else{'return 503;'}))
        $config=$config.Replace('client_max_body_size 1k;','client_max_body_size 64k;')
        $config=$config.Replace('limit_req zone=callbacks burst=20 nodelay;','client_max_body_size 1k;'+"`n"+'            limit_req zone=callbacks burst=20 nodelay;')
        $config=$config.Replace('        # Callback-only phase: no customer, ADMIN, Driver, auth, quote or control API.'+"`n"+'        location /api/ { return 404; }',$customer)
        $config=$config.Replace('        location / { return 404; }',@'
        location ~ "^/(?:|prihlasenie|ucet|jazda|jazda/vyber|moje-jazdy(?:/[0-9a-fA-F-]{36})?|aktivna-jazda|pomoc|pravne(?:/(?:cookies|sukromie))?)$" {
            if ($request_method !~ ^(?:GET|HEAD)$) { return 405; }
            proxy_pass http://127.0.0.1:3001;
        }
        location / { return 404; }
'@)
        if(!$config.Contains('if (-f '+$CheckoutMarkerPath+')')){throw 'Scenario A ingress replacement failed'}
    }
    $config
}
function Start-GoPayTunnelChild([string]$Executable,[string[]]$Arguments,[string]$Directory,[string]$Log) {
    # Child output goes only to the protected run folder, never the tool transcript.
    foreach($argument in $Arguments){if($argument.Contains('"') -or $argument.EndsWith('\')){throw 'Unsupported child argument'}}
    $quoted=$Arguments|ForEach-Object {'"'+$_+'"'}
    $saved=@{}
    try{
        $hidden=@('TAXIDO_DB_MIGRATION_PASSWORD','TAXIDO_GOPAY_GATE_CUSTOMER_ACCESS','TAXIDO_GOPAY_GATE_ADMIN_ACCESS')
        if($Log -cne 'backend'){
            $hidden+=@('TAXIDO_GOPAY_SANDBOX_GOID','TAXIDO_GOPAY_SANDBOX_CLIENT_ID','TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET','TAXIDO_DB_APP_PASSWORD','TAXIDO_VERIFICATION_HMAC_SECRET')
        }
        foreach($name in $hidden){
            $saved[$name]=[Environment]::GetEnvironmentVariable($name);Remove-Item -LiteralPath ('Env:'+$name) -ErrorAction SilentlyContinue
        }
        $process=Start-Process -FilePath $Executable -ArgumentList $quoted -WorkingDirectory $Directory -WindowStyle Hidden -PassThru `
            -RedirectStandardOutput (Join-Path $RunDirectory ($Log+'.log')) -RedirectStandardError (Join-Path $RunDirectory ($Log+'-errors.log'))
    }finally{foreach($name in $saved.Keys){if($null -eq $saved[$name]){Remove-Item -LiteralPath ('Env:'+$name) -ErrorAction SilentlyContinue}else{[Environment]::SetEnvironmentVariable($name,$saved[$name],'Process')}}}
    $script:children+=@{id=$process.Id;startUtc=$process.StartTime.ToUniversalTime().ToString('o');executable=$Executable}
    $process
}
function Save-GoPayTunnelState {
    $script:state.children=$script:children
    $script:state|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $RunDirectory 'runtime.json') -Encoding utf8NoBOM
}
function Read-GoPayScenarioAState($State) {
    Assert-DemoPrivatePath $RunDirectory
    if($State.runId -cnotmatch '^[a-f0-9]{32}$' -or $State.container -cne ('taxido-gopay-sandbox-'+$State.runId)){throw 'Unknown financial run identity'}
    $label=& docker inspect $State.container --format '{{index .Config.Labels "taxido.gopay.sandbox.run"}}' 2>$null
    if($LASTEXITCODE -or $label -cne $State.runId){throw 'Cannot verify financial database identity'}
    $database='taxido_gopay_'+$State.runId.Substring(0,8)+'_local'
    $sql=@'
BEGIN READ ONLY;
SET LOCAL ROLE taxido_app;
SELECT json_build_object(
 'payments',count(*),
 'openPayments',count(*) FILTER(WHERE provider_payment_id IS NULL OR provider_state IS NULL OR provider_state NOT IN ('CANCELED','TIMEOUTED')),
 'heldAuthorizations',count(*) FILTER(WHERE authorized_at IS NOT NULL AND voided_at IS NULL),
 'review',count(*) FILTER(WHERE disposition<>'OPEN'),
 'pendingOperations',(SELECT count(*) FROM taxido.gopay_operation WHERE state<>'FINISHED'),
 'unexpectedMutations',(SELECT count(*) FROM taxido.gopay_operation WHERE kind IN ('CAPTURE','REFUND')),
 'activeAppTransactions',(SELECT count(*) FROM pg_stat_activity WHERE usename='taxido_app' AND state IS DISTINCT FROM 'idle')
) FROM taxido.gopay_payment;
COMMIT;
'@
    $raw=$sql|& docker exec -i $State.container psql -X -qAt -v ON_ERROR_STOP=1 -U bootstrap -d $database 2>$null
    if($LASTEXITCODE){throw 'Financial read-only state unavailable; keep recovery running'}
    try{$raw|ConvertFrom-Json -ErrorAction Stop}catch{throw 'Invalid financial state; keep recovery running'}
}
function Assert-GoPayScenarioAQuiescent($Snapshot) {
    foreach($name in 'openPayments','heldAuthorizations','review','pendingOperations','unexpectedMutations','activeAppTransactions'){
        $count=0L
        if(!$Snapshot -or ![long]::TryParse([string]$Snapshot.$name,[ref]$count) -or $count -ne 0){throw 'Scenario A unresolved or unexpected state; checkout closed, recovery retained'}
    }
}
function Stop-GoPayTunnelRun($State) {
    if($State.financialSession){
        # Keep backend checkout enabled for already accepted intents; close only new ingress.
        'CLOSED'|Set-Content -LiteralPath (Join-Path $RunDirectory 'checkout.closed')
        Assert-GoPayScenarioAQuiescent (Read-GoPayScenarioAState $State)
    }
    # Close the public connector first. Stop only processes still owned by this run.
    $owned=@($State.children)
    if($State.privateIntentSubmission -eq $true){
        if(!$State.financialSession){throw 'Missing financial shutdown guard'}
        $owned=@($owned|Where-Object {(Split-Path $_.executable -Leaf) -match '^(?:nginx|cloudflared(?:-[0-9.]+)?)\.exe$'})
    }
    foreach($child in $owned|Sort-Object @{Expression={if($_.executable -like '*cloudflared*'){0}elseif($_.executable -like '*nginx*'){1}else{2}}}){
        $process=Get-Process -Id $child.id -ErrorAction SilentlyContinue
        if($process -and $process.StartTime.ToUniversalTime().Ticks -eq ([DateTimeOffset]$child.startUtc).UtcTicks){
            if($child.executable -like '*nginx*'){
                $ingressDirectory=$RunDirectory
                if($State.ingressRunDirectory){
                    if($State.ingressRunDirectory -cnotmatch '^C:/Temp/taxido-gopay04c-quick-[a-f0-9]{32}$'){throw 'Unrecognized original ingress directory'}
                    Assert-DemoPrivatePath $State.ingressRunDirectory
                    $ingressDirectory=$State.ingressRunDirectory
                }
                # A rejected ingress config must not prevent shutdown of the previous master.
                'pid nginx.pid; error_log logs/errors.log emerg; events {}'|Set-Content -LiteralPath (Join-Path $ingressDirectory 'stop.conf')
                & $child.executable -p ($ingressDirectory.Replace('\','/')+'/') -c stop.conf -s quit *> $null
                if($LASTEXITCODE){throw 'Owned ingress shutdown failed'}
            }else{Stop-Process -Id $process.Id -ErrorAction SilentlyContinue}
        }
    }
    if($State.container -and $State.privateIntentSubmission -ne $true){
        $label=& docker inspect $State.container --format '{{index .Config.Labels "taxido.gopay.sandbox.run"}}' 2>$null
        if($LASTEXITCODE -eq 0 -and $label -ceq $State.runId){& docker stop --time 10 $State.container *> $null}
    }
    'STOPPED; isolated database retained'|Set-Content -LiteralPath (Join-Path $RunDirectory 'stopped.txt')
}
if($MyInvocation.InvocationName -eq '.'){return}
if($Action -ne 'Start'){
    if(!$RunDirectory){throw 'Provide the exact protected run directory'}
    Assert-DemoPrivatePath $RunDirectory
    $stateFile=Join-Path $RunDirectory 'runtime.json';Assert-DemoPrivatePath $stateFile
    $state=Get-Content -LiteralPath $stateFile -Raw|ConvertFrom-Json
    if($state.runId -cnotmatch '^[a-f0-9]{32}$' -or $state.container -cne ('taxido-gopay-sandbox-'+$state.runId)){throw 'Unknown run identity'}
    if($Action -eq 'Inspect'){$state|Select-Object publicOrigin,expiresUtc,checkoutEnabled,routingEnabled,container;return}
    if($WaitUntilExpiry){while([DateTimeOffset]::UtcNow -lt [DateTimeOffset]$state.expiresUtc){Start-Sleep -Seconds 15}}
    if($WaitUntilExpiry -and $state.financialSession){
        'CLOSED'|Set-Content -LiteralPath (Join-Path $RunDirectory 'checkout.closed')
        Write-Output 'Financial checkout window closed; recovery retained until an operator verifies drained clients and resolved operations'
        return
    }
    Stop-GoPayTunnelRun $state
    Write-Output 'Sandbox callback tunnel stopped; database retained'
    return
}
if(!$EnableSandboxTunnel){throw 'Explicit Sandbox tunnel authorization required'}
if(Test-Path -LiteralPath (Join-Path $repo 'backend/src/main/resources/db/migration/V47__staging_sandbox_quote_approval.sql')){
    throw 'The historical staging tunnel is incompatible with V47. Use the separately authorized staging Sandbox preflight and runbook.'
}
foreach($path in $NodePath,$NginxPath,$CloudflaredPath){if(!$path -or !(Test-Path -LiteralPath $path)){throw 'Verified Node, nginx and Cloudflare executables required'}}
if((Get-ChildItem Env: | Where-Object {$_.Name -match '^(TAXIDO_|SPRING_|NEXT_PUBLIC_|TUNNEL_|CLOUDFLARE_)'}).Count){throw 'Start from a clean process environment'}
foreach($port in 8081,3001,8180,18543){if(Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue){throw 'Required isolated loopback port is occupied'}}
foreach($name in 'config.yml','config.yaml'){if(Test-Path -LiteralPath (Join-Path $HOME ".cloudflared/$name")){throw 'An existing Cloudflare configuration must not be reused'}}
$verification=Get-Content -LiteralPath (Join-Path $repo 'backend/target/gopay-03-verification.json') -Raw|ConvertFrom-Json
$jar=Join-Path $repo $verification.jar.path
if((Get-FileHash -LiteralPath $jar).Hash -ine $verification.jar.sha256){throw 'The verified backend artifact changed'}
$runId=[guid]::NewGuid().ToString('N');$RunDirectory='C:/Temp/taxido-gopay-sandbox-'+$runId
$null=New-Item -ItemType Directory -Path $RunDirectory
$taskUser=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value
& icacls $RunDirectory /inheritance:r /grant:r "*${taskUser}:(OI)(CI)F" '*S-1-5-18:(OI)(CI)F' *> $null
if($LASTEXITCODE){throw 'Protected run ACL failed'}
Assert-DemoPrivatePath $RunDirectory
$script:children=@()
$script:state=@{runId=$runId;container=('taxido-gopay-sandbox-'+$runId);publicOrigin=$null;expiresUtc=[DateTimeOffset]::UtcNow.AddMinutes(30).ToString('o');checkoutEnabled=$false;routingEnabled=$false;children=@()}
Save-GoPayTunnelState
try{
    $null=New-Item -ItemType Directory -Path 'C:/Temp/taxido-gopay-java' -Force
    $env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-gopay-java'
    $env:TAXIDO_DB_NAME='taxido_gopay_'+$runId.Substring(0,8)+'_local';$env:TAXIDO_DB_PORT='18543'
    $env:TAXIDO_DB_APP_PASSWORD=[guid]::NewGuid().ToString('N');$env:TAXIDO_DB_MIGRATION_PASSWORD=[guid]::NewGuid().ToString('N')
    $databaseEnv=Join-Path $RunDirectory 'database.env'
    [IO.File]::WriteAllLines($databaseEnv,@(('POSTGRES_DB='+$env:TAXIDO_DB_NAME),'POSTGRES_USER=bootstrap',('POSTGRES_PASSWORD='+[guid]::NewGuid().ToString('N')),('TAXIDO_DB_APP_PASSWORD='+$env:TAXIDO_DB_APP_PASSWORD),('TAXIDO_DB_MIGRATION_PASSWORD='+$env:TAXIDO_DB_MIGRATION_PASSWORD)))
    & 'C:/Program Files/Git/mingw64/bin/openssl.exe' req -x509 -newkey rsa:2048 -nodes -days 1 -subj '/CN=localhost' -addext 'subjectAltName=DNS:localhost,IP:127.0.0.1' -keyout (Join-Path $RunDirectory 'key.pem') -out (Join-Path $RunDirectory 'cert.pem') *> (Join-Path $RunDirectory 'certificate.log')
    if($LASTEXITCODE){throw 'Local database certificate failed'}
    $bootstrap=Join-Path $repo 'backend/docker/postgres'
    & docker run -d --name $script:state.container --label "taxido.gopay.sandbox.run=$runId" --env-file $databaseEnv -p '127.0.0.1:18543:5432' `
        --mount "type=volume,source=taxido-gopay-sandbox-$runId,target=/var/lib/postgresql/data" `
        --mount "type=bind,source=$RunDirectory,target=/tls,readonly" --mount "type=bind,source=$bootstrap,target=/opt/taxido,readonly" `
        --mount "type=bind,source=$bootstrap/00-bootstrap.sh,target=/docker-entrypoint-initdb.d/00-bootstrap.sh,readonly" `
        --mount "type=bind,source=$bootstrap/10-taxido-postgis.sh,target=/docker-entrypoint-initdb.d/10_postgis.sh,readonly" `
        --entrypoint bash 'postgis/postgis:17-3.6@sha256:1ac10b2551ba84ae05db8e7da477afcd0a3fede99bcb7705da2ee157390cb095' -c 'cp /tls/key.pem /tmp/server.key; cp /tls/cert.pem /tmp/server.crt; chown postgres:postgres /tmp/server.key /tmp/server.crt; chmod 600 /tmp/server.key; exec docker-entrypoint.sh postgres -c ssl=on -c ssl_cert_file=/tmp/server.crt -c ssl_key_file=/tmp/server.key' *> (Join-Path $RunDirectory 'database-start.log')
    if($LASTEXITCODE){throw 'Isolated database startup failed'}
    $ready=$false
    for($i=0;$i -lt 60;$i++){
        $status=& docker inspect $script:state.container --format '{{.State.Status}}'
        if($LASTEXITCODE -or $status -ne 'running'){throw 'Isolated database exited during initialization'}
        & docker exec $script:state.container pg_isready -h 127.0.0.1 -U bootstrap -d $env:TAXIDO_DB_NAME *> $null
        if(!$LASTEXITCODE){$ready=$true;break};Start-Sleep -Seconds 1
    }
    if(!$ready){throw 'Isolated database readiness failed'}
    $env:TAXIDO_DB_URL="jdbc:postgresql://localhost:18543/$($env:TAXIDO_DB_NAME)?sslmode=verify-full&sslrootcert=$RunDirectory/cert.pem"
    Push-Location (Join-Path $repo 'backend')
    # The existing POSIX wrapper preserves the JDBC ampersand as one argument on Windows.
    try{& 'C:/Program Files/Git/bin/sh.exe' mvnw -B -ntp -Pmigration "-Dflyway.url=$env:TAXIDO_DB_URL" flyway:migrate *> (Join-Path $RunDirectory 'migration.log');if($LASTEXITCODE){throw 'Sandbox migration failed'}}finally{Pop-Location}
    [Environment]::SetEnvironmentVariable('TAXIDO_DB_MIGRATION_PASSWORD',$null,'Process')
    foreach($directory in 'logs','temp'){$null=New-Item -ItemType Directory -Path (Join-Path $RunDirectory $directory)}
    'worker_processes 1; error_log logs/errors.log emerg; pid nginx.pid; events {} http {access_log off; server {listen 127.0.0.1:8180; return 503;}}'|Set-Content -LiteralPath (Join-Path $RunDirectory 'nginx.conf')
    $null=Start-GoPayTunnelChild $NginxPath @('-p',($RunDirectory+'/'),'-c','nginx.conf') $RunDirectory 'nginx'
    Save-GoPayTunnelState
    $connector=Start-GoPayTunnelChild $CloudflaredPath @('tunnel','--no-autoupdate','--url','http://127.0.0.1:8180','--http-host-header','gopay-tunnel.internal') $RunDirectory 'cloudflare'
    Save-GoPayTunnelState
    $origin=$null
    for($i=0;$i -lt 60;$i++){
        $log=Get-Content -LiteralPath (Join-Path $RunDirectory 'cloudflare-errors.log') -Raw
        if($log -match 'https://[a-z0-9]+(?:-[a-z0-9]+)*\.trycloudflare\.com'){$origin=$Matches[0];break}
        if($connector.HasExited){throw 'Cloudflare connector stopped'};Start-Sleep -Seconds 1
    }
    if(!$origin){throw 'No temporary HTTPS hostname was assigned'}
    $script:state.publicOrigin=$origin;Save-GoPayTunnelState
    Import-GoPaySandboxSecrets (Join-Path $env:LOCALAPPDATA 'TAXIDO/GoPaySandbox/credentials.clixml')
    $env:SPRING_PROFILES_ACTIVE='staging';$env:SERVER_FORWARD_HEADERS_STRATEGY='framework'
    $env:TAXIDO_GOPAY_ENVIRONMENT='SANDBOX';$env:TAXIDO_GOPAY_ENABLED='true';$env:TAXIDO_GOPAY_WORKER_ENABLED='false';$env:TAXIDO_GOPAY_CHECKOUT_ENABLED='false'
    $env:TAXIDO_GOPAY_PRODUCTION_APPROVED='false';$env:TAXIDO_GOPAY_V3_PREAUTHORIZATION_CONFIRMED='true'
    $env:TAXIDO_GOPAY_RETURN_URL=$origin+'/platba/navrat';$env:TAXIDO_GOPAY_NOTIFICATION_URL=$origin+'/api/v1/payments/gopay/notifications'
    $env:TAXIDO_ROUTING_PROVIDER='DISABLED';$env:TAXIDO_VERIFICATION_HMAC_SECRET=[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).TrimEnd('=').Replace('+','-').Replace('/','_')
    $null=Start-GoPayTunnelChild (Get-Command java).Source @('-Xmx512m','-jar',$jar) $repo 'backend';Save-GoPayTunnelState
    # Remove merchant/DB secrets before starting the frontend or any other child.
    foreach($name in 'TAXIDO_GOPAY_SANDBOX_GOID','TAXIDO_GOPAY_SANDBOX_CLIENT_ID','TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET','TAXIDO_DB_APP_PASSWORD','TAXIDO_DB_MIGRATION_PASSWORD','TAXIDO_VERIFICATION_HMAC_SECRET'){[Environment]::SetEnvironmentVariable($name,$null,'Process')}
    $env:NEXT_PUBLIC_BACKEND_ENABLED='true';$env:TAXIDO_BACKEND_ORIGIN='http://127.0.0.1:8081';$env:TAXIDO_WEB_PREVIEW='false'
    $null=Start-GoPayTunnelChild $NodePath @((Join-Path $repo 'web/node_modules/next/dist/bin/next'),'start','--hostname','127.0.0.1','--port','3001') (Join-Path $repo 'web') 'web';Save-GoPayTunnelState
    foreach($url in 'http://127.0.0.1:8081/actuator/health','http://127.0.0.1:3001/platba/navrat'){
        $ready=$false
        for($i=0;$i -lt 60;$i++){try{$r=Invoke-WebRequest -Uri $url -TimeoutSec 2 -SkipHttpErrorCheck;if($r.StatusCode -eq 200){$ready=$true;break}}catch{};Start-Sleep -Seconds 1}
        if(!$ready){throw 'Isolated application readiness failed'}
    }
    New-GoPayTunnelConfig ([uri]$origin).Host|Set-Content -LiteralPath (Join-Path $RunDirectory 'nginx.conf')
    & $NginxPath -p ($RunDirectory+'/') -c nginx.conf -t *> (Join-Path $RunDirectory 'nginx-check.log');if($LASTEXITCODE){throw 'Ingress config validation failed'}
    & $NginxPath -p ($RunDirectory+'/') -c nginx.conf -s reload *> $null;if($LASTEXITCODE){throw 'Ingress reload failed'}
    Save-GoPayTunnelState
    $stop=Join-Path $PSScriptRoot 'Run-GoPaySandboxTunnel.ps1'
    $start=[Diagnostics.ProcessStartInfo]::new((Get-Command pwsh).Source);$start.UseShellExecute=$false;$start.CreateNoWindow=$true
    foreach($arg in @('-NoProfile','-File',$stop,'-Action','Stop','-RunDirectory',$RunDirectory,'-WaitUntilExpiry')){$start.ArgumentList.Add($arg)}
    $null=[Diagnostics.Process]::Start($start)
    Write-Output (@{publicOrigin=$origin;expiresUtc=$script:state.expiresUtc;runDirectory=$RunDirectory;checkoutEnabled=$false;routingEnabled=$false}|ConvertTo-Json -Compress)
}catch{
    @{exceptionType=$_.Exception.GetType().FullName;line=$_.InvocationInfo.ScriptLineNumber;code=$_.FullyQualifiedErrorId}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $RunDirectory 'setup-failure.json')
    Save-GoPayTunnelState;Stop-GoPayTunnelRun $script:state
    # Private logs remain available; exception text may contain protected runtime details.
    Write-Output "Sandbox callback setup failed; diagnostics retained in $RunDirectory"
    exit 1
}
