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
if(!$StopIngress){throw 'New Scenario B quotes blocked pending #69. Recovery is separate.'}
$root=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $root 'backend/demo/Assert-DemoPrivatePath.ps1')
. (Join-Path $PSScriptRoot 'GoPay-QuoteConsent.ps1')
. (Join-Path $PSScriptRoot 'Run-GoPay05BDriverLocation.ps1') -RunDirectory $RunDirectory
if($RunDirectory -cnotmatch '^C:/Temp/taxido-gopay05b-[a-f0-9]{32}$'){throw 'A new protected B directory is required; never reuse A journals'}
Assert-DemoPrivatePath $RunDirectory
$lock=[IO.File]::Open("$RunDirectory/scenario-b.lock",[IO.FileMode]::OpenOrCreate,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None)
try {
    $runtime="$RunDirectory/runtime.json";Assert-DemoPrivatePath $runtime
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
} catch {
    # Exception text can contain HTTP bodies. Retain diagnostics without publishing secrets.
    Write-Output 'BLOCKED_OR_STOPPED_B_KEEP_RECOVERY_NO_RETRY'
    exit 1
} finally {
    'CLOSED'|Set-Content -LiteralPath "$RunDirectory/checkout.closed"
    $lock.Dispose()
}
