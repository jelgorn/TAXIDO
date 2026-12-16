#requires -Version 7.0
param([Parameter(Mandatory)][string]$NodePath,[Parameter(Mandatory)][string]$NginxPath)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$false
. (Join-Path $PSScriptRoot 'Run-GoPaySandboxTunnel.ps1') -NodePath $NodePath -NginxPath $NginxPath
$RunDirectory='C:/Temp/taxido-gopay04a-prep'
$dbRun='C:/Temp/taxido-gopay-sandbox-f6b9cea152014bf6b0eb63ec8a131b11'
$dbName='taxido_gopay_f6b9cea1_local'
$dbContainer=Split-Path $dbRun -Leaf
$mailContainer='taxido-gopay04a-private-mail'
$openssl='C:/Program Files/Git/mingw64/bin/openssl.exe'
if(Get-ChildItem Env: | Where-Object {$_.Name -match '^(TAXIDO_|SPRING_|GOOGLE_|NEXT_PUBLIC_|TUNNEL_|CLOUDFLARE_|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$|NODE_OPTIONS$)'}){throw 'Start from a clean process environment'}
if(Test-Path -LiteralPath $RunDirectory){throw 'Preparation directory exists. Inspect the existing local run.'}
Assert-DemoPrivatePath $dbRun
foreach($file in 'cert.pem','key.pem','database.env'){Assert-DemoPrivatePath (Join-Path $dbRun $file)}
foreach($port in 8081,3001,8180,18543,11035,18035){
    if(Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue){throw 'A required loopback port is occupied'}
}
$db=(& docker inspect $dbContainer | ConvertFrom-Json)[0]
if($db.State.Status -cne 'exited' -or $db.Config.Labels.'taxido.gopay.sandbox.run' -cne 'f6b9cea152014bf6b0eb63ec8a131b11' -or
   @($db.Mounts | Where-Object {$_.Name -ceq $dbContainer -and $_.Destination -ceq '/var/lib/postgresql/data'}).Count -ne 1 -or
   @($db.HostConfig.PortBindings.'5432/tcp').Count -ne 1 -or $db.HostConfig.PortBindings.'5432/tcp'[0].HostIp -cne '127.0.0.1' -or
   $db.HostConfig.PortBindings.'5432/tcp'[0].HostPort -cne '18543'){throw 'Preserved database identity or binding mismatch'}
if(& docker ps -aq --filter "name=^${mailContainer}$"){throw 'Isolated mailbox already exists'}
$null=New-Item -ItemType Directory -Path $RunDirectory
$taskUser=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value
& icacls $RunDirectory /inheritance:r /grant:r "*${taskUser}:(OI)(CI)F" '*S-1-5-18:(OI)(CI)F' *> $null
if($LASTEXITCODE){throw 'Private preparation directory ACL failed'}
Assert-DemoPrivatePath $RunDirectory
$script:children=@()
$script:state=@{runId='f6b9cea152014bf6b0eb63ec8a131b11';container=$dbContainer;publicOrigin=$null;financialSession=$true;checkoutEnabled=$false;routingEnabled=$true;children=@();expiresUtc=[DateTimeOffset]::UtcNow.ToString('o')}
$dbStarted=$false
$mailStarted=$false
try {
    'CLOSED' | Set-Content -LiteralPath "$RunDirectory/checkout.closed"
    Save-GoPayTunnelState
    New-Item -ItemType Directory -Path "$RunDirectory/logs","$RunDirectory/temp" | Out-Null
    Copy-Item -LiteralPath "$PSScriptRoot/application-staging.properties" -Destination $RunDirectory
    $coverage=Get-Content -Raw (Join-Path $repo 'backend/config/gopay-04a-coverage.draft.json') | ConvertFrom-Json
    $coverage.approvalReference='TAXIDO-GOPAY-04A/owner-sandbox-a-2026-11-15'
    $coverage | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath "$RunDirectory/coverage.json"
    $configLines=& python -c 'import sys;sys.path.insert(0,sys.argv[1]);from preflight_gopay04a import closed_config;print("\n".join(k+"="+v for k,v in sorted(closed_config().items())))' $PSScriptRoot
    if($LASTEXITCODE){throw 'Cannot load closed configuration contract'}
    $config=@{}
    foreach($line in $configLines){$name,$value=$line.Split('=',2);$config[$name]=$value}
    $config.SPRING_CONFIG_ADDITIONAL_LOCATION="file:$RunDirectory/application-staging.properties"
    $config.TAXIDO_DB_URL="jdbc:postgresql://localhost:18543/${dbName}?sslmode=verify-full&sslrootcert=$dbRun/cert.pem"
    $config.TAXIDO_DB_APP_PASSWORD=((Get-Content -LiteralPath "$dbRun/database.env" | Where-Object {$_ -clike 'TAXIDO_DB_APP_PASSWORD=*'}).Split('=',2))[1]
    $config.TAXIDO_VERIFICATION_HMAC_SECRET=[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).TrimEnd('=').Replace('+','-').Replace('/','_')
    $config.TAXIDO_GOOGLE_ROUTES_COVERAGE_FILE="$RunDirectory/coverage.json"
    $config.GetEnumerator() | Sort-Object Name | ForEach-Object {"$($_.Key)=$($_.Value)"} | Set-Content -LiteralPath "$RunDirectory/backend.env"
    foreach($file in 'backend.env','coverage.json','application-staging.properties','runtime.json','checkout.closed'){Assert-DemoPrivatePath "$RunDirectory/$file"}
    & python (Join-Path $PSScriptRoot 'preflight_gopay04a.py') --env-file "$RunDirectory/backend.env"
    if($LASTEXITCODE){throw 'Closed local preflight blocked'}

    & docker start $dbContainer *> "$RunDirectory/database-start.log"
    if($LASTEXITCODE){throw 'Preserved database startup failed'}
    $dbStarted=$true
    for($i=0;$i -lt 50;$i++){
        & docker exec $dbContainer pg_isready -h 127.0.0.1 -U bootstrap -d $dbName *> $null
        if(!$LASTEXITCODE){break}
        Start-Sleep -Milliseconds 300
    }
    $runtimeSql=Get-Content -Raw -LiteralPath "$PSScriptRoot/runtime-check-gopay04a.sql"
    $runtimeCheck=($config.TAXIDO_DB_APP_PASSWORD+"`n"+$runtimeSql)|& docker exec -i $dbContainer sh -c 'IFS= read -r PGPASSWORD; export PGPASSWORD; exec psql "host=localhost port=5432 dbname=$1 user=taxido_app sslmode=verify-full sslrootcert=/tls/cert.pem" -X -qAt -v ON_ERROR_STOP=1' sh $dbName
    if($LASTEXITCODE -or $runtimeCheck -cne 'GOPAY04A_DB_PASS'){throw 'Live runtime role or database TLS check failed'}
    # Audit the physical database and schema before any account writes.
    $sql='SELECT json_build_object(''systemId'',(SELECT system_identifier::text FROM pg_control_system()),''versions'',(SELECT array_agg(version::integer ORDER BY installed_rank) FROM taxido.flyway_schema_history WHERE success),''failed'',(SELECT count(*) FROM taxido.flyway_schema_history WHERE NOT success))'
    $inventory=(& docker exec $dbContainer psql -X -qAt -v ON_ERROR_STOP=1 -U bootstrap -d $dbName -c $sql | ConvertFrom-Json)
    if($LASTEXITCODE -or $inventory.failed -ne 0 -or ($inventory.versions -join ',') -cne ((1..40) -join ',')){throw 'Preserved Flyway inventory mismatch'}
    $oldControl=Get-Content -Raw (Join-Path $repo 'backend/target/gopay-04a-db-final-control.log')
    if($oldControl -notmatch '(?m)^Database system identifier:\s*(\d+)' -or $inventory.systemId -cne $Matches[1]){throw 'Preserved PostgreSQL system identifier mismatch'}
    Assert-GoPayScenarioAQuiescent (Read-GoPayScenarioAState $script:state)
    $inventory | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath "$RunDirectory/db-inventory.json"
    Push-Location (Join-Path $repo 'backend')
    try {
        $env:TAXIDO_DB_MIGRATION_PASSWORD=((Get-Content -LiteralPath "$dbRun/database.env" | Where-Object {$_ -clike 'TAXIDO_DB_MIGRATION_PASSWORD=*'}).Split('=',2))[1]
        & 'C:/Program Files/Git/bin/sh.exe' mvnw -B -ntp -Pmigration "-Dflyway.url=$($config.TAXIDO_DB_URL)" flyway:validate *> "$RunDirectory/flyway-validate.log"
        if($LASTEXITCODE -or !(Select-String -Quiet -LiteralPath "$RunDirectory/flyway-validate.log" -Pattern 'Successfully validated 40 migrations')){throw 'Preserved Flyway checksum validation failed'}
    } finally {
        Remove-Item Env:TAXIDO_DB_MIGRATION_PASSWORD -ErrorAction SilentlyContinue
        Pop-Location
    }

    & docker run -d --rm --name $mailContainer --label taxido.gopay04a.local=mail --memory 128m --cpus 0.25 --pids-limit 64 --cap-drop ALL --security-opt no-new-privileges -p 127.0.0.1:11035:1025 -p 127.0.0.1:18035:8025 axllent/mailpit@sha256:0790692be935ea4420d085694f7985b1f692ca6a8771ab0e0bd8ba75ac180498 *> "$RunDirectory/mail-start.log"
    if($LASTEXITCODE){throw 'Isolated Mailpit startup failed'}
    $mailStarted=$true

    $env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:/Temp/taxido-gopay-java'
    try {
        foreach($entry in $config.GetEnumerator()){[Environment]::SetEnvironmentVariable($entry.Key,$entry.Value)}
        $jar=Join-Path $repo 'backend/target/taxido-backend-0.1.0-SNAPSHOT.jar'
        $null=Start-GoPayTunnelChild (Get-Command java).Source @('-Xmx512m','-jar',$jar) $repo 'backend'
    } finally {
        foreach($name in $config.Keys){Remove-Item -LiteralPath ('Env:'+$name) -ErrorAction SilentlyContinue}
        Remove-Item Env:JAVA_TOOL_OPTIONS -ErrorAction SilentlyContinue
    }
    Save-GoPayTunnelState
    try {
        $env:NEXT_PUBLIC_BACKEND_ENABLED='true'
        $env:TAXIDO_BACKEND_ORIGIN='http://127.0.0.1:8081'
        $env:TAXIDO_WEB_PREVIEW='false'
        $null=Start-GoPayTunnelChild $NodePath @((Join-Path $repo 'web/node_modules/next/dist/bin/next'),'start','--hostname','127.0.0.1','--port','3001') (Join-Path $repo 'web') 'web'
    } finally {
        Remove-Item Env:NEXT_PUBLIC_BACKEND_ENABLED,Env:TAXIDO_BACKEND_ORIGIN,Env:TAXIDO_WEB_PREVIEW -ErrorAction SilentlyContinue
    }
    Save-GoPayTunnelState
    & $openssl req -x509 -newkey rsa:2048 -sha256 -nodes -days 7 -subj '/CN=sandbox.taxido.eu' -addext 'subjectAltName=DNS:sandbox.taxido.eu' -keyout "$RunDirectory/edge-local.key" -out "$RunDirectory/edge-local.pem" *> "$RunDirectory/edge-tls.log"
    if($LASTEXITCODE){throw 'Local rehearsal TLS generation failed'}
    Assert-DemoPrivatePath "$RunDirectory/edge-local.key"
    $edge=New-GoPayTunnelConfig 'sandbox.taxido.eu' -ScenarioA -CheckoutMarkerPath "$RunDirectory/checkout.closed"
    $edge | Set-Content -LiteralPath "$RunDirectory/scenario-a-edge.conf"
    $edge.Replace('listen 127.0.0.1:8180;', "listen 127.0.0.1:8180 ssl;`n        ssl_certificate edge-local.pem;`n        ssl_certificate_key edge-local.key;`n        ssl_protocols TLSv1.2 TLSv1.3;") |
        Set-Content -LiteralPath "$RunDirectory/nginx.conf"
    foreach($conf in 'nginx.conf','scenario-a-edge.conf'){
        & $NginxPath -p ($RunDirectory+'/') -c $conf -t *> "$RunDirectory/$conf-check.log"
        if($LASTEXITCODE){throw 'Local or staged ingress configuration invalid'}
    }
    $null=Start-GoPayTunnelChild $NginxPath @('-p',($RunDirectory+'/'),'-c','nginx.conf') $RunDirectory 'nginx'
    Save-GoPayTunnelState
    foreach($url in 'http://127.0.0.1:8081/actuator/health','http://127.0.0.1:3001/prihlasenie','http://127.0.0.1:18035/api/v1/messages'){
        $healthy=$false
        for($i=0;$i -lt 50;$i++){
            try {if((Invoke-WebRequest -Uri $url -TimeoutSec 2 -MaximumRedirection 0).StatusCode -eq 200){$healthy=$true;break}} catch {}
            Start-Sleep -Milliseconds 400
        }
        if(!$healthy){throw 'Local service readiness failed'}
    }
    Write-Output 'PASS closed local services and PostgreSQL runtime verify-full. Public connector absent.'
} catch {
    if($dbStarted){Stop-GoPayTunnelRun $script:state}
    if($mailStarted){& docker stop $mailContainer *> $null}
    throw
}
