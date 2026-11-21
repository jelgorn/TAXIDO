#requires -Version 7.5
[CmdletBinding()]
param([Parameter(Mandatory)][switch]$PrepareOnly,[Parameter(Mandatory)][string]$BackendJar)
$ErrorActionPreference='Stop'
$root=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
. (Join-Path $root 'backend/demo/Assert-DemoPrivatePath.ps1')
. (Join-Path $PSScriptRoot 'Run-GoPay05BScenarioB.ps1')
$original=[pscustomobject]@{runId='f6b9cea152014bf6b0eb63ec8a131b11';container='taxido-gopay-sandbox-f6b9cea152014bf6b0eb63ec8a131b11'}
$baseline=Read-GoPayScenarioBState $original
Assert-GoPayScenarioBQuiescent $baseline -BeforeCreate
$original|Add-Member NoteProperty originalFinancialSha256 $baseline.originalFinancialSha256
Assert-GoPayScenarioBBaseline $original $baseline
$tariff=Get-Content -Raw -LiteralPath (Join-Path $root 'backend/config/gopay-05b-tariff.draft.json')|ConvertFrom-Json
$version=[long]$tariff.versionNumber
$free="BEGIN READ ONLY;SELECT NOT EXISTS(SELECT 1 FROM taxido.pricing_tariff_version WHERE version_number=$version);ROLLBACK;"|& docker exec -i $original.container psql -X -qAt -v ON_ERROR_STOP=1 -U bootstrap -d taxido_gopay_f6b9cea1_local
if($LASTEXITCODE -or $free -cne 't' -or [DateTimeOffset]$tariff.validFrom -le [DateTimeOffset]::UtcNow){throw 'Proposed tariff version/window requires a new concrete proposal'}
$archiveSha=(Get-FileHash -LiteralPath $BackendJar).Hash
& python -B -c 'import sys;sys.path.insert(0,sys.argv[1]);from preflight_gopay05b import validate_archive;sys.exit(0 if validate_archive(sys.argv[2],sys.argv[3]) else 1)' $PSScriptRoot $BackendJar $archiveSha
if($LASTEXITCODE){throw 'Packaged production classes/exact V1-V40 migration inventory required'}
$directory='C:/Temp/taxido-gopay05b-'+[guid]::NewGuid().ToString('N')
New-Item -ItemType Directory -Path $directory|Out-Null
$sid=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value
& icacls $directory /inheritance:r /grant:r "*${sid}:(OI)(CI)F" '*S-1-5-18:(OI)(CI)F' *> $null
if($LASTEXITCODE){throw 'Private preparation directory ACL failed'}
Assert-DemoPrivatePath $directory
$state=Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'gopay-scenario-b.session.example.json')|ConvertFrom-Json
$state.financialSession=$false;$state.workerEnabled=$false;$state.publicOrigin=$null;$state.notificationUrl=$null;$state.returnUrl=$null
$state.backendEnvFile="$directory/backend.env.draft"
$source='C:/Temp/taxido-gopay04a-prep/backend.env';Assert-DemoPrivatePath $source
$values=@{};foreach($line in Get-Content -LiteralPath $source){if($line -match '^([A-Z][A-Z0-9_]*)=(.*)$'){$values[$Matches[1]]=$Matches[2]}}
foreach($name in 'TAXIDO_GOPAY_ENABLED','TAXIDO_GOPAY_WORKER_ENABLED','TAXIDO_GOPAY_CHECKOUT_ENABLED','TAXIDO_DISPATCH_AUTOMATIC_ENABLED',
    'TAXIDO_DISPATCH_AUTOMATIC_WORKERENABLED','TAXIDO_DISPATCH_OFFERS_ENABLED','TAXIDO_DISPATCH_WORKER_ENABLED','TAXIDO_OSRM_ENABLED'){$values[$name]='false'}
$values.TAXIDO_ROUTING_PROVIDER='DISABLED';$values.TAXIDO_DISPATCH_AUTOMATIC_PROVIDER='DISABLED'
$values.TAXIDO_GOPAY_SCENARIO_A_JOURNAL='';$values.TAXIDO_GOPAY_SCENARIO_B_JOURNAL='';$values.SPRING_CONFIG_ADDITIONAL_LOCATION=''
$values.Keys|Sort-Object|ForEach-Object {"$_=$($values[$_])"}|Set-Content -LiteralPath $state.backendEnvFile -Encoding utf8NoBOM
$state.backendEnvSha256=(Get-FileHash -LiteralPath $state.backendEnvFile).Hash
$originalIdentities='C:/Temp/taxido-gopay04a-prep/test-identities.json';Assert-DemoPrivatePath $originalIdentities
$state.identitiesFile="$directory/test-identities.json"
Copy-Item -LiteralPath $originalIdentities -Destination $state.identitiesFile
$state.customerEmail='customer04a@example.test';$state.adminEmail='admin04a@example.test';$state.driverEmail='driver05b@example.test'
$state.driverHeartbeatFile="$directory/driver-location-heartbeat.json"
$state.publicPreflightFile="$directory/b-public-preflight.json";$state.publicPreflightSha256=$null
$state.secretFile=Join-Path $env:LOCALAPPDATA 'TAXIDO/GoPaySandbox/credentials.clixml'
$state.originalFinancialSha256=$baseline.originalFinancialSha256
$state.approvedTariffVersion=$version;$state.approvedTariffFrom=$tariff.validFrom;$state.approvedTariffUntil=$tariff.validUntil
$desired=[ordered]@{
    'spring.profiles.active'='staging';'server.address'='127.0.0.1';'server.port'=8081;'spring.datasource.username'='taxido_app';
    'spring.datasource.url'=$values.TAXIDO_DB_URL;'spring.flyway.enabled'=$false;'spring.jpa.hibernate.ddl-auto'='validate';
    'taxido.payments.gopay.environment'='SANDBOX';'taxido.payments.gopay.enabled'=$true;'taxido.payments.gopay.worker-enabled'=$true;
    'taxido.payments.gopay.checkout-enabled'=$true;'taxido.payments.gopay.production-approved'=$false;'taxido.payments.gopay.scenario-a-journal'='';
    'taxido.payments.gopay.scenario-b-journal'="$directory/scenario-b-intent.json";'taxido.payments.gopay.approved-quote-id'='';
    'taxido.payments.gopay.v3-preauthorization-confirmed'=$true;'taxido.payments.gopay.verification-reference'='TAXIDO-GOPAY-05B/PENDING';
    'taxido.identity.web.development-http'=$false;'taxido.identity.google.enabled'=$false;'taxido.pricing.quote-ttl'='PT5M';
    'taxido.pricing.routing.provider'='OSRM';'taxido.pricing.osrm.enabled'=$true;'taxido.pricing.osrm.base-url'='http://127.0.0.1:15000';
    'taxido.pricing.osrm.allowed-addresses'='127.0.0.1';'taxido.pricing.osrm.allow-loopback'=$true;'taxido.pricing.osrm.coverage-file'="$directory/coverage.draft.json";
    'taxido.pricing.google-routes.api-key'='';'taxido.pricing.google-routes.isolated-test'=$false;
    'taxido.dispatch.automatic.enabled'=$true;'taxido.dispatch.automatic.provider'='OSRM';'taxido.dispatch.automatic.worker-enabled'=$true;
    'taxido.dispatch.automatic.api-key'='';'taxido.dispatch.automatic.isolated-test'=$false;'taxido.dispatch.automatic.poll-delay'='PT1S';
    'taxido.dispatch.automatic.response-window'='PT15S';'taxido.dispatch.automatic.lease-duration'='PT8S';
    'taxido.dispatch.automatic.osrm.base-url'='http://127.0.0.1:15000';'taxido.dispatch.automatic.osrm.allowed-addresses'='127.0.0.1';'taxido.dispatch.automatic.osrm.allow-loopback'=$true;
    'taxido.dispatch.offers.enabled'=$true;'taxido.dispatch.offers.worker-enabled'=$true;'taxido.dispatch.offers.poll-delay'='PT1S';
    'taxido.bookings.search.enabled'=$true;'taxido.bookings.search.timeout'='PT3M';'taxido.bookings.search.worker-enabled'=$true;'taxido.bookings.search.poll-delay'='PT1S';
    'taxido.drivers.location.freshness'='PT30S';'taxido.drivers.location.min-interval'='PT2S';'taxido.drivers.location.future-skew'='PT2S';'taxido.drivers.location.max-accuracy-meters'=100;
    'taxido.payments.demo.enabled'=$false;'taxido.earnings.demo.enabled'=$false
}
$state|Add-Member NoteProperty proposedProperties $desired
$state|Add-Member NoteProperty backendJar ([IO.Path]::GetFullPath($BackendJar))
$state|Add-Member NoteProperty backendJarSha256 (Get-FileHash -LiteralPath $BackendJar).Hash
$state|Add-Member NoteProperty preparationStatus 'PENDING_OWNER_APPROVAL_NOT_LAUNCHABLE'
$state|Add-Member NoteProperty proposedTariff $tariff
$state|Add-Member NoteProperty proposedTariffVersionCurrentlyFree $true
$state|Add-Member NoteProperty pendingApprovals @('B coverage/route','Exact tariff and UTC interval','Persistent Driver/vehicle/position writes','Local B runtime/private mailbox','Public tunnel/nonfinancial preflight','One financial B plus exact quote APPROVE','Conditional pre-capture VOID cleanup; no automatic refund')
Copy-Item -LiteralPath (Join-Path $root 'backend/config/gopay-05b-coverage.draft.json') -Destination "$directory/coverage.draft.json"
'CLOSED'|Set-Content -LiteralPath "$directory/checkout.closed"
$state|ConvertTo-Json -Depth 14|Set-Content -LiteralPath "$directory/runtime.json" -Encoding utf8NoBOM
Assert-DemoPrivatePath "$directory/runtime.json"
$directory|Set-Content -LiteralPath (Join-Path $root 'backend/target/gopay-05b-prep-session-path.txt') -Encoding utf8NoBOM
Write-Output 'PREPARED_B_PROPOSAL_ONLY_NO_IDENTITIES_TARIFF_QUOTE_BACKEND_TUNNEL_OR_FINANCIAL_OPERATION'
