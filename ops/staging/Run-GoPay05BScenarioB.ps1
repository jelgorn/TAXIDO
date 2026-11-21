#requires -Version 7.5
[CmdletBinding()]
param([string]$RunDirectory,[switch]$PrepareOnly,[switch]$Interactive,[switch]$EnableSandboxScenarioB,[switch]$StopIngress)
$ErrorActionPreference='Stop'

function Assert-GoPayScenarioBQuiescent($Snapshot,[switch]$BeforeCreate,[switch]$ResolvedVoidCleanup) {
    foreach($name in 'openPayments','heldAuthorizations','review','pendingOperations','refunds','inconsistentPaid') {
        $count=0L
        if(!$Snapshot -or ![long]::TryParse([string]$Snapshot.$name,[ref]$count) -or $count -ne 0){throw 'B unresolved; keep checkout closed, backend, worker and recovery access running'}
    }
    if($Snapshot.originalResolved -ne 2){throw 'Original A payments are not both resolved'}
    if($BeforeCreate){
        if($Snapshot.payments -ne 2){throw 'B requires exactly the two preserved terminal A payments'}
    } elseif($ResolvedVoidCleanup) {
        if($Snapshot.payments -ne 3 -or $Snapshot.providerState -cne 'CANCELED' -or $Snapshot.creates -ne 1 -or $Snapshot.captures -ne 0 -or
           $Snapshot.voids -ne 1 -or $Snapshot.voidedReceipts -ne 1 -or $Snapshot.cancelledBookings -ne 1 -or $Snapshot.completedBookings -ne 0 -or $Snapshot.capturedReceipts -ne 0){throw 'B cleanup requires independently verified cancellation and exactly one VOID without capture'}
    } else {
        foreach($name in 'creates','captures','capturedReceipts','completedBookings','automaticAcceptedOffers') {
            if($Snapshot.$name -ne 1){throw 'B requires exactly one original CREATE, automatic acceptance, completion and captured receipt'}
        }
        if($Snapshot.payments -ne 3 -or $Snapshot.voids -ne 0 -or $Snapshot.providerState -cne 'PAID'){throw 'Unexpected B financial history'}
    }
}

function Read-GoPayScenarioBState($State,[guid]$IntentId=[guid]::Empty) {
    if($State.runId -cne 'f6b9cea152014bf6b0eb63ec8a131b11' -or $State.container -cne ('taxido-gopay-sandbox-'+$State.runId)){throw 'B requires the preserved V40 database identity'}
    $info=(& docker inspect $State.container | ConvertFrom-Json)[0]
    if($LASTEXITCODE -or $info.Id -cne 'eb63c8531db39d1c7859de08a9decc37e7e30899ac3399c0df4979ece48b3f6b' -or
       @($info.Mounts|Where-Object {$_.Type -eq 'volume' -and $_.Name -ceq $State.container -and $_.Destination -ceq '/var/lib/postgresql/data'}).Count -ne 1){throw 'Original container or volume identity changed'}
    $sql=Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'scenario-b-state.sql')
    $sql=$sql.Replace(':intent_uuid',"'$($IntentId.ToString())'::uuid")
    $raw=$sql|& docker exec -i $State.container psql -X -qAt -v ON_ERROR_STOP=1 -U bootstrap -d taxido_gopay_f6b9cea1_local 2>$null
    if($LASTEXITCODE){throw 'B read-only audit unavailable; retain recovery'}
    $raw|ConvertFrom-Json
}

function Assert-GoPayScenarioBBaseline($State,$Snapshot) {
    if($Snapshot.originalFinancialSha256 -cne $State.originalFinancialSha256){throw 'Original A financial history changed'}
    $expected=@(
        @('C:/Temp/taxido-gopay04c-quick-b6f88c802d054204b67283fc6e230772/scenario-a-intent.json','12ce60986b01de50b9af0d0cb3fe0b3ff5732462e0192c4c0de527cd25a7caeb'),
        @('C:/Temp/taxido-gopay04c-quick-e9f185bc7871416480fbbaeea009ae6e/scenario-a-intent.json','82c6c0971b94c2b6bbcb3da11db4cb37e3b44b8a3d3110819e682e8ef5e466cd'))
    foreach($entry in $expected) {
        Assert-DemoPrivatePath $entry[0]
        if((Get-FileHash -LiteralPath $entry[0] -Algorithm SHA256).Hash.ToLowerInvariant() -cne $entry[1]){throw 'Original A journal changed'}
    }
}

function Assert-GoPayScenarioBLocalReady($State,[guid]$DriverId,$Configuration) {
    $version=[long]$State.approvedTariffVersion
    $from=([DateTimeOffset]$State.approvedTariffFrom).ToUniversalTime().ToString('o')
    $until=([DateTimeOffset]$State.approvedTariffUntil).ToUniversalTime().ToString('o')
    if($version -le 0 -or !$State.tariffApprovalReference){throw 'Exact separately approved test tariff and interval required'}
    $sql=@"
BEGIN READ ONLY;
SET LOCAL ROLE taxido_app;
SELECT 'B_LOCAL_READY' WHERE
 EXISTS (SELECT 1 FROM taxido.pricing_tariff_version WHERE version_number=$version AND region_code='BRATISLAVA' AND status='ACTIVE'
 AND service_type='TAXI' AND vehicle_category='ECONOMY' AND currency='EUR' AND per_km_net=1 AND outside_per_km_net=1 AND minimum_net=2 AND vat_percent=0
 AND valid_from='$from'::timestamptz AND valid_until='$until'::timestamptz AND now()>=valid_from AND now()+interval '5 minutes'<valid_until)
 AND EXISTS (SELECT 1 FROM taxido.driver_current_location WHERE driver_id='$DriverId'::uuid AND observed_at>now()-interval '30 seconds'
 AND received_at>now()-interval '30 seconds' AND received_at<=now() AND observed_at<=now()+interval '2 seconds' AND accuracy_meters<=100
 AND latitude BETWEEN 48.145 AND 48.153 AND longitude BETWEEN 17.108 AND 17.120)
 AND NOT EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation WHERE driver_id='$DriverId'::uuid AND status='ACTIVE')
 AND NOT EXISTS (SELECT 1 FROM taxido.dispatch_offer WHERE driver_id='$DriverId'::uuid AND status='OFFERED');
COMMIT;
"@
    $reply=$sql|& docker exec -i $State.container psql -X -qAt -v ON_ERROR_STOP=1 -U bootstrap -d taxido_gopay_f6b9cea1_local 2>$null
    if($LASTEXITCODE -or $reply -cne 'B_LOCAL_READY'){throw 'Approved tariff or fresh, available Driver position is not ready'}
    if($Configuration.TAXIDO_DB_URL -cnotlike 'jdbc:postgresql://localhost:18543/taxido_gopay_f6b9cea1_local?sslmode=verify-full&sslrootcert=*'){throw 'Preserved verify-full database URL required'}
    $runtimeSql=Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'runtime-check-gopay04a.sql')
    $tls=($Configuration.TAXIDO_DB_APP_PASSWORD+"`n"+$runtimeSql)|& docker exec -i $State.container sh -c 'IFS= read -r PGPASSWORD; export PGPASSWORD; exec psql "host=localhost dbname=taxido_gopay_f6b9cea1_local user=taxido_app sslmode=verify-full sslrootcert=/tls/cert.pem" -X -qAt -v ON_ERROR_STOP=1' 2>$null
    if($LASTEXITCODE -or $tls -cne 'GOPAY04A_DB_PASS'){throw 'Runtime role or verify-full TLS validation failed'}
}

if($MyInvocation.InvocationName -eq '.'){return}
if(!$StopIngress -and !$PrepareOnly -and (!$Interactive -or !$EnableSandboxScenarioB)){throw 'Use PrepareOnly; live B requires separate explicit authorization and Interactive EnableSandboxScenarioB'}
if($Interactive -and ([Console]::IsInputRedirected -or [Console]::IsOutputRedirected -or ![Environment]::UserInteractive)){throw 'A visible interactive console is required'}
$root=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $root 'backend/demo/Assert-DemoPrivatePath.ps1')
. (Join-Path $PSScriptRoot 'GoPay-QuoteConsent.ps1')
. (Join-Path $PSScriptRoot 'Run-GoPay05BDriverLocation.ps1') -RunDirectory $RunDirectory
if($RunDirectory -cnotmatch '^C:/Temp/taxido-gopay05b-[a-f0-9]{32}$'){throw 'A new protected B directory is required; never reuse A journals'}
Assert-DemoPrivatePath $RunDirectory
$lock=[IO.File]::Open("$RunDirectory/scenario-b.lock",[IO.FileMode]::OpenOrCreate,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None)
$names=@('TAXIDO_GOPAY_ENVIRONMENT','TAXIDO_GOPAY_PRODUCTION_APPROVED','TAXIDO_GOPAY_V3_PREAUTHORIZATION_CONFIRMED','TAXIDO_GOPAY_RETURN_URL','TAXIDO_GOPAY_NOTIFICATION_URL','TAXIDO_GOPAY_GATE_CUSTOMER_ACCESS','TAXIDO_GOPAY_GATE_ADMIN_ACCESS','TAXIDO_GOPAY_GATE_DRIVER_ACCESS','TAXIDO_GOPAY_SANDBOX_GOID','TAXIDO_GOPAY_SANDBOX_CLIENT_ID','TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET')
$saved=@{};foreach($name in $names){$saved[$name]=[Environment]::GetEnvironmentVariable($name)}
try {
    $runtime="$RunDirectory/runtime.json";Assert-DemoPrivatePath $runtime
    $runtimeHash=(Get-FileHash -LiteralPath $runtime).Hash
    $session=Get-Content -Raw -LiteralPath $runtime|ConvertFrom-Json -DateKind String
    if($session.scenario -cne 'B'){throw 'A dedicated B manifest is required'}
    if($Interactive -and (!$session.financialScenarioBApproved -or !$session.financialApprovalReference -or !$session.preCaptureVoidCleanupApproved -or !$session.voidCleanupApprovalReference -or $session.paidDisposition -cne 'RETAIN_NO_AUTO_REFUND')){
        throw 'Separate one-B financial and conditional pre-capture VOID cleanup approvals required; no automatic refund'
    }
    if($StopIngress) {
        $journalPath="$RunDirectory/scenario-b-intent.json"
        if(Test-Path -LiteralPath $journalPath) {
            $journal=Get-Content -Raw -LiteralPath $journalPath|ConvertFrom-Json
            $terminal=Read-GoPayScenarioBState $session ([guid]$journal.intentId)
            if($terminal.providerState -ceq 'CANCELED' -and $session.preCaptureVoidCleanupApproved -and $session.voidCleanupApprovalReference){
                Assert-GoPayScenarioBQuiescent $terminal -ResolvedVoidCleanup
            } else {Assert-GoPayScenarioBQuiescent $terminal}
        } else {
            $terminal=Read-GoPayScenarioBState $session
            Assert-GoPayScenarioBQuiescent $terminal -BeforeCreate
        }
        Assert-GoPayScenarioBBaseline $session $terminal
        foreach($child in $session.children|Where-Object {$_.executable -match '(cloudflared|nginx)'}) {
            $process=Get-Process -Id $child.id -ErrorAction SilentlyContinue
            if($process) {
                if($process.StartTime.ToUniversalTime().Ticks -ne ([DateTimeOffset]$child.startUtc).UtcTicks){throw 'Ingress PID identity changed'}
                if($child.executable -match 'nginx') {
                    & $child.executable -p ($RunDirectory+'/') -c nginx.conf -s quit *> $null
                    if($LASTEXITCODE){throw 'Owned ingress shutdown failed'}
                } else {Stop-Process -Id $process.Id}
            }
        }
        Write-Output 'B_INGRESS_STOPPED_BACKEND_WORKER_DATABASE_RETAINED';return
    }
    if($session.scenario -cne 'B' -or !$session.financialSession -or !$session.privateIntentSubmission -or !$session.journalAdmission -or !$session.workerEnabled -or
       $session.checkoutEnabled -ne $false -or (Get-Content -LiteralPath "$RunDirectory/checkout.closed") -cne 'CLOSED' -or
       (Test-Path -LiteralPath "$RunDirectory/scenario-b-intent.json")){throw 'B session must be prepared and closed without an existing intent journal'}
    $origin=[string]$session.publicOrigin
    if($origin -cnotmatch '^https://[a-z0-9]+(?:-[a-z0-9]+)*\.trycloudflare\.com$' -or
       $session.notificationUrl -cne "$origin/api/v1/payments/gopay/notifications" -or $session.returnUrl -cne "$origin/platba/navrat"){throw 'Fresh approved Quick Tunnel origin required'}
    foreach($child in $session.children) {
        $process=Get-Process -Id $child.id
        if($process.StartTime.ToUniversalTime().Ticks -ne ([DateTimeOffset]$child.startUtc).UtcTicks){throw 'Prepared process identity changed'}
    }
    if(@($session.children|Where-Object {$_.executable -match 'java(?:\.exe)?$'}).Count -ne 1 -or
       @($session.children|Where-Object {$_.executable -match 'cloudflared'}).Count -ne 1){throw 'Backend and tunnel identities required'}
    Assert-DemoPrivatePath $session.backendEnvFile
    if((Get-FileHash -LiteralPath $session.backendEnvFile).Hash -ine $session.backendEnvSha256){throw 'Prepared backend configuration changed'}
    $configuration=@{}
    foreach($line in Get-Content -LiteralPath $session.backendEnvFile){if($line -match '^([A-Z][A-Z0-9_]*)=(.*)$'){$configuration[$Matches[1]]=$Matches[2]}}
    $required=@{TAXIDO_GOPAY_ENVIRONMENT='SANDBOX';TAXIDO_GOPAY_ENABLED='true';TAXIDO_GOPAY_WORKER_ENABLED='true';TAXIDO_GOPAY_CHECKOUT_ENABLED='true';
        TAXIDO_GOPAY_SCENARIO_B_JOURNAL="$RunDirectory/scenario-b-intent.json";TAXIDO_DISPATCH_AUTOMATIC_ENABLED='true';TAXIDO_DISPATCH_AUTOMATIC_PROVIDER='OSRM';
        TAXIDO_DISPATCH_AUTOMATIC_WORKERENABLED='true';TAXIDO_DISPATCH_WORKER_ENABLED='true';TAXIDO_BOOKING_EXPIRATION_WORKER_ENABLED='true';
        TAXIDO_DISPATCH_OFFERS_ENABLED='true';TAXIDO_BOOKING_SEARCH_ENABLED='true';TAXIDO_ROUTING_PROVIDER='OSRM';TAXIDO_OSRM_ENABLED='true';TAXIDO_GOOGLE_ENABLED='false';
        TAXIDO_GOPAY_PRODUCTION_APPROVED='false';TAXIDO_QUOTE_TTL='PT5M'}
    $required.TAXIDO_DRIVER_LOCATION_FRESHNESS='PT30S';$required.TAXIDO_DRIVER_LOCATION_MIN_INTERVAL='PT2S'
    $required.TAXIDO_DRIVER_LOCATION_FUTURE_SKEW='PT2S';$required.TAXIDO_DRIVER_LOCATION_MAX_ACCURACY_METERS='100'
    foreach($name in $required.Keys){if($configuration[$name] -cne $required[$name]){throw "B prerequisite configuration missing: $name"}}
    if($configuration['TAXIDO_GOOGLE_ROUTES_API_KEY'] -or $configuration['TAXIDO_DISPATCH_AUTOMATIC_APIKEY']){throw 'Google credentials must stay absent in B OSRM session'}
    if($configuration['TAXIDO_GOPAY_SCENARIO_A_JOURNAL']){throw 'A admission must not be reused for B'}
    Assert-DemoPrivatePath $configuration.TAXIDO_OSRM_COVERAGE_FILE
    $coverage=Get-Content -Raw -LiteralPath $configuration.TAXIDO_OSRM_COVERAGE_FILE|ConvertFrom-Json
    if(!$session.coverageApprovalReference -or $coverage.approvalReference -cne $session.coverageApprovalReference){throw 'A-only coverage approval cannot authorize B'}
    $before=Read-GoPayScenarioBState $session
    Assert-GoPayScenarioBQuiescent $before -BeforeCreate;Assert-GoPayScenarioBBaseline $session $before
    $request=@{NoProxy=$true;MaximumRedirection=0;TimeoutSec=10}
    Assert-DemoPrivatePath $session.identitiesFile
    $identities=Get-Content -Raw -LiteralPath $session.identitiesFile|ConvertFrom-Json -AsHashtable
    if(@($session.customerEmail,$session.adminEmail,$session.driverEmail|Select-Object -Unique).Count -ne 3){throw 'Separate Customer, Admin and Driver identities required'}
    $access=@{}
    foreach($pair in @(@('CUSTOMER',$session.customerEmail),@('ADMIN',$session.adminEmail),@('DRIVER',$session.driverEmail))) {
        $password=$identities[$pair[1]];if(!$password){throw 'Protected identity missing'}
        $body=@{email=$pair[1];password=$password}|ConvertTo-Json -Compress
        $token=(Invoke-RestMethod @request -Uri 'http://127.0.0.1:8081/api/v1/auth/login' -Method Post -ContentType 'application/json' -Body $body).accessToken
        $headers=@{Authorization="Bearer $token"}
        $me=Invoke-RestMethod @request -Uri 'http://127.0.0.1:8081/api/v1/auth/me' -Headers $headers
        if(!$token -or !$me.accountId -or $pair[0] -cnotin $me.roles -or $me.email -cne $pair[1]){throw 'Authenticated role mismatch'}
        $access[$pair[0]]=@{headers=$headers;token=$token;id=$me.accountId}
    }
    $driver=Invoke-RestMethod @request -Uri 'http://127.0.0.1:8081/api/v1/drivers/me' -Headers $access.DRIVER.headers
    $vehicle=Invoke-RestMethod @request -Uri 'http://127.0.0.1:8081/api/v1/drivers/me/active-vehicle' -Headers $access.DRIVER.headers
    if($driver.approvalStatus -cne 'APPROVED' -or !$driver.online -or $vehicle.category -cne 'ECONOMY' -or !$vehicle.active -or $vehicle.approvalStatus -cne 'APPROVED'){throw 'Driver/vehicle eligibility missing'}
    if($driver.driverId -ne $session.driverId -or $access.DRIVER.id -ne $session.driverAccountId -or $vehicle.vehicleId -ne $session.vehicleId){throw 'Driver/vehicle session identity changed'}
    Assert-GoPayBDriverHeartbeat $session
    Assert-GoPayScenarioBLocalReady $session ([guid]$driver.driverId) $configuration
    $null=Invoke-RestMethod @request -Uri 'http://127.0.0.1:8081/api/v1/admin/payments/gopay/backlog' -Headers $access.ADMIN.headers
    # Keep the full HTTPS/CSRF/ownership gate separate and tied to this exact prepared runtime.
    Assert-DemoPrivatePath $session.publicPreflightFile
    if((Get-FileHash -LiteralPath $session.publicPreflightFile).Hash -ine $session.publicPreflightSha256){throw 'Public preflight evidence changed'}
    $public=Get-Content -Raw -LiteralPath $session.publicPreflightFile|ConvertFrom-Json
    if($public.status -cne 'PASS_B_CLOSED_INGRESS' -or $public.origin -cne $origin -or
       ([DateTimeOffset]::UtcNow-[DateTimeOffset]$public.checkedUtc).TotalSeconds -lt 0 -or
       ([DateTimeOffset]::UtcNow-[DateTimeOffset]$public.checkedUtc).TotalSeconds -gt 300 -or $public.quote -or
       $public.quoteCreated -ne $false -or $public.intentCreated -ne $false -or $public.financialPostSent -ne $false){throw 'Current full HTTPS/CSRF/ownership preflight required'}
    foreach($name in 'missing CSRF denied','Customer login','owned Customer identity','private route /api/v1/drivers/me','private route /api/v1/admin/payments/gopay/backlog','checkout hard closed','return URL strips query','authenticated mutation CSRF enforced','cross-owner quote denied','active public HTTPS') {
        if(@($public.checks|Where-Object {$_.check -ceq $name}).Count -ne 1){throw 'Incomplete public preflight evidence'}
    }
    $methods=Invoke-RestMethod @request -Uri "$origin/api/v1/payments/methods" -Headers $access.CUSTOMER.headers
    if($methods.card -ne $false -or $methods.cash -ne $false -or $methods.provider -cne 'GOPAY'){throw 'Checkout must remain closed'}
    $return=Invoke-WebRequest @request -Uri "$origin/platba/navrat" -SkipHttpErrorCheck
    if($return.StatusCode -ne 307 -or $return.Headers.Location -cne '/jazda/potvrdenie'){throw 'Unexpected return endpoint'}
    . (Join-Path $PSScriptRoot 'Test-GoPaySandboxPreflight.ps1') -SecretFile $session.secretFile
    $provider=Invoke-GoPaySandboxPreflight $session.secretFile
    if($provider.status -cne 'PASS_NON_FINANCIAL_SANDBOX_PREFLIGHT'){throw 'GoPay Sandbox OAuth/merchant readiness failed'}
    $preparedAt=[DateTimeOffset]::UtcNow
    if($PrepareOnly){Write-Output 'PASS_B_NON_FINANCIAL_PREPARATION_NO_QUOTE';return}
    if((Read-Host 'Type READY for one B quote and immediate manual Sandbox authorization') -cne 'READY'){Write-Output 'STOPPED_BEFORE_B_QUOTE';return}
    if(([DateTimeOffset]::UtcNow-$preparedAt).TotalSeconds -gt 60){throw 'Preparation expired before READY; no quote created'}
    if((Get-FileHash -LiteralPath $runtime).Hash -cne $runtimeHash){throw 'B runtime changed'}
    Assert-GoPayBDriverHeartbeat $session
    $ready=Read-GoPayScenarioBState $session
    Assert-GoPayScenarioBQuiescent $ready -BeforeCreate;Assert-GoPayScenarioBBaseline $session $ready
    $methods=Invoke-RestMethod @request -Uri "$origin/api/v1/payments/methods" -Headers $access.CUSTOMER.headers
    if($methods.card -ne $false -or $methods.cash -ne $false){throw 'Public checkout changed before quote'}
    Assert-GoPayScenarioBLocalReady $session ([guid]$driver.driverId) $configuration
    $route=Get-Content -Raw -LiteralPath (Join-Path $root 'backend/config/gopay-04a-route.draft.json')
    $quote=Invoke-RestMethod @request -Uri 'http://127.0.0.1:8081/api/v1/quotes' -Method Post -Headers $access.CUSTOMER.headers -ContentType 'application/json' -Body $route
    $cents=[decimal]$quote.breakdown.grossTotal*100
    if($quote.ownerAccountId -cne $access.CUSTOMER.id -or $quote.currency -cne 'EUR' -or $quote.tariff.vehicleCategory -cne 'ECONOMY' -or
       $quote.tariff.versionNumber -ne $session.approvedTariffVersion -or $quote.route.provider -cnotlike 'osrm_*' -or
       $quote.route.distanceMeters -ne 1376.2 -or $quote.route.durationSeconds -ne 217.7 -or $cents -le 0 -or $cents -ne [decimal]::Truncate($cents) -or
       ([DateTimeOffset]$quote.expiresAt-[DateTimeOffset]$quote.createdAt).TotalSeconds -ne 300){throw 'Unexpected owned server quote; no financial operation'}
    $session|Add-Member -Force NoteProperty quote ([pscustomobject]@{quoteId=$quote.quoteId;amountCents=[long]$cents;currency='EUR';expiresUtc=$quote.expiresAt})
    $session|ConvertTo-Json -Depth 12|Set-Content -LiteralPath $runtime -Encoding utf8NoBOM
    $env:TAXIDO_GOPAY_ENVIRONMENT='SANDBOX';$env:TAXIDO_GOPAY_PRODUCTION_APPROVED='false';$env:TAXIDO_GOPAY_V3_PREAUTHORIZATION_CONFIRMED='true'
    $env:TAXIDO_GOPAY_RETURN_URL=$session.returnUrl;$env:TAXIDO_GOPAY_NOTIFICATION_URL=$session.notificationUrl
    foreach($role in 'CUSTOMER','ADMIN','DRIVER'){[Environment]::SetEnvironmentVariable("TAXIDO_GOPAY_GATE_$($role)_ACCESS",$access[$role].token,'Process')}
    & (Join-Path $PSScriptRoot 'Run-GoPaySandboxGate.ps1') -EnableSandbox -Scenario B -RunDirectory $RunDirectory -BaseUrl $origin -AdminBaseUrl 'http://127.0.0.1:8081' -SecretFile $session.secretFile -VerifiedSandboxPreflight $provider -ApprovedQuoteId $quote.quoteId -ApprovedAmountCents ([long]$cents)
    if($LASTEXITCODE){throw 'B stopped; use only original-journal read-only recovery; never rerun or repeat a financial POST'}
    $journal=Get-Content -Raw -LiteralPath "$RunDirectory/scenario-b-intent.json"|ConvertFrom-Json
    $after=Read-GoPayScenarioBState $session ([guid]$journal.intentId)
    Assert-GoPayScenarioBQuiescent $after;Assert-GoPayScenarioBBaseline $session $after
    $after|ConvertTo-Json -Depth 6|Set-Content -LiteralPath "$RunDirectory/scenario-b-audit.json" -Encoding utf8NoBOM
    Write-Output 'AUTH_COMPLETE_CAPTURE_VERIFIED; CALLBACK_PROVENANCE_NOT_VERIFIED; RECOVERY_RETAINED'
} catch {
    # Exception text can contain HTTP bodies. Retain diagnostics without publishing secrets.
    Write-Output 'BLOCKED_OR_STOPPED_B_KEEP_RECOVERY_NO_RETRY'
    exit 1
} finally {
    'CLOSED'|Set-Content -LiteralPath "$RunDirectory/checkout.closed"
    foreach($name in $names){[Environment]::SetEnvironmentVariable($name,$saved[$name],'Process')}
    $lock.Dispose()
}
