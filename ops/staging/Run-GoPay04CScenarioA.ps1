#requires -Version 7.5
[CmdletBinding(DefaultParameterSetName='Prepare')]
param(
    [Parameter(Mandatory,ParameterSetName='Prepare')][switch]$PrepareOnly,
    [Parameter(Mandatory,ParameterSetName='Interactive')][switch]$Interactive,
    [Parameter(Mandatory,ParameterSetName='Execute')][guid]$ApprovedQuoteId,
    [Parameter(Mandatory,ParameterSetName='Execute')][ValidateRange(1,2147483647)][long]$ApprovedAmountCents
)
$ErrorActionPreference='Stop'
$ProgressPreference='SilentlyContinue'

. (Join-Path $PSScriptRoot 'GoPay-QuoteConsent.ps1')

if($MyInvocation.InvocationName -eq '.'){return}
if($Interactive){
    if([Console]::IsInputRedirected -or [Console]::IsOutputRedirected -or ![Environment]::UserInteractive){throw 'Run the interactive workflow in a visible PowerShell console'}
    if((Read-Host 'Type READY when you can approve the quote and immediately complete GoPay Sandbox in the browser') -cne 'READY'){
        Write-Output 'STOPPED_BEFORE_QUOTE'; return
    }
}
$root=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$RunDirectory=(Get-Content -Raw -LiteralPath (Join-Path $root 'backend/target/gopay-04c-quick-session-path.txt')).Trim()
if($RunDirectory -cnotmatch '^C:/Temp/taxido-gopay04c-quick-[a-f0-9]{32}$'){throw 'No existing isolated GOPAY-04C session'}
. (Join-Path $PSScriptRoot 'Run-GoPaySandboxTunnel.ps1') -RunDirectory $RunDirectory
$base='C:/Temp/taxido-gopay04a-prep'
$identityFile="$base/test-identities.json"
$secretFile=Join-Path $env:LOCALAPPDATA 'TAXIDO/GoPaySandbox/credentials.clixml'
foreach($path in $RunDirectory,"$RunDirectory/runtime.json","$RunDirectory/checkout.closed",$identityFile,$secretFile){Assert-DemoPrivatePath $path}
$runtimePath="$RunDirectory/runtime.json"
$runtimeHash=(Get-FileHash -LiteralPath $runtimePath).Hash
$session=Get-Content -Raw -LiteralPath $runtimePath|ConvertFrom-Json -DateKind String
$origin=[string]$session.publicOrigin
if($origin -cnotmatch '^https://[a-z0-9]+(?:-[a-z0-9]+)*\.trycloudflare\.com$' -or
   $session.notificationUrl -cne "$origin/api/v1/payments/gopay/notifications" -or
   $session.returnUrl -cne "$origin/platba/navrat" -or !$session.financialSession -or !$session.privateIntentSubmission -or
   !$session.journalAdmission -or !$session.workerEnabled -or $session.checkoutEnabled -ne $false -or
   (Get-Content -LiteralPath "$RunDirectory/checkout.closed") -cne 'CLOSED' -or
   (Test-Path -LiteralPath "$RunDirectory/scenario-a-intent.json")){throw 'Prepared closed session is unavailable or has an existing journal'}
if($PSCmdlet.ParameterSetName -eq 'Execute' -and ($session.quote.quoteId -ne $ApprovedQuoteId -or $session.quote.amountCents -ne $ApprovedAmountCents -or
        $session.quote.currency -cne 'EUR' -or ([DateTimeOffset]$session.quote.expiresUtc-[DateTimeOffset]::UtcNow).TotalSeconds -lt 120)){
    throw 'Approved quote, amount or remaining lifetime does not qualify'
}
foreach($child in $session.children){
    $process=Get-Process -Id $child.id
    if($process.StartTime.ToUniversalTime().Ticks -ne ([DateTimeOffset]$child.startUtc).UtcTicks){throw 'Owned process identity changed'}
}
$audit=Read-GoPayScenarioAState $session
Assert-GoPayScenarioAQuiescent $audit
$baseline=0
if($session.priorResolvedIntentId){
    if($session.priorResolvedIntentId -cne 'd95738e7-6613-45d8-b0a0-f5ad63b8852c'){throw 'Unrecognized prior financial history'}
    $baselineSql=@'
BEGIN READ ONLY;
SELECT count(*) FROM taxido.gopay_payment p JOIN taxido.payment_intent i ON i.id=p.intent_id
WHERE i.id='d95738e7-6613-45d8-b0a0-f5ad63b8852c' AND i.quote_id='bd95a175-87a1-4af5-9ab3-ed242a83ec63'
  AND p.provider_payment_id=3311227842 AND p.environment='SANDBOX' AND p.provider_state='CANCELED'
  AND p.amount_cents=200 AND p.currency='EUR' AND p.voided_at IS NOT NULL AND p.captured_at IS NULL AND p.refunded_cents=0;
ROLLBACK;
'@
    $database='taxido_gopay_'+$session.runId.Substring(0,8)+'_local'
    $prior=$baselineSql|& docker exec -i $session.container psql -X -qAt -v ON_ERROR_STOP=1 -U bootstrap -d $database
    if($LASTEXITCODE -ne 0 -or $prior -cne '1'){throw 'Prior payment is not independently resolved'}
    $baseline=1
}
if($audit.payments -ne $baseline){throw 'Unexpected financial history requires recovery'}

$operatorOrigin='http://127.0.0.1:8081'
$identities=Get-Content -Raw -LiteralPath $identityFile | ConvertFrom-Json -AsHashtable
function Open-LocalIdentity([string]$Email,[string]$Role) {
    $password=$identities[$Email]
    if(!$password){throw 'Missing protected test identity'}
    $request=@{NoProxy=$true;MaximumRedirection=0;TimeoutSec=5}
    $body=@{email=$Email;password=$password}|ConvertTo-Json -Compress
    try {
        $token=(Invoke-RestMethod @request -Uri "$operatorOrigin/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body $body).accessToken
        if(!$token){throw 'Missing access token'}
        $headers=@{Authorization="Bearer $token"}
        $me=Invoke-RestMethod @request -Uri "$operatorOrigin/api/v1/auth/me" -Headers $headers
        if(!$me.accountId -or $Role -cnotin $me.roles -or $me.email -cne $Email){throw 'Identity mismatch'}
        return [pscustomobject]@{token=$token;accountId=$me.accountId}
    } catch {throw "Private $Role authentication failed"}
}
$customer=Open-LocalIdentity 'customer04a@example.test' CUSTOMER
$admin=Open-LocalIdentity 'admin04a@example.test' ADMIN
$request=@{NoProxy=$true;MaximumRedirection=0;TimeoutSec=5}
$customerHeaders=@{Authorization="Bearer $($customer.token)"}
$null=Invoke-RestMethod @request -Uri "$operatorOrigin/api/v1/admin/payments/gopay/backlog" -Headers @{Authorization="Bearer $($admin.token)"}
$methods=Invoke-RestMethod @request -Uri "$origin/api/v1/payments/methods" -Headers $customerHeaders
if($methods.card -ne $false -or $methods.cash -ne $false -or $methods.provider -cne 'GOPAY'){throw 'Customer checkout is not closed'}
$null=Invoke-WebRequest @request -Uri "$origin/api/v1/web/auth/csrf"
$null=Invoke-WebRequest @request -Uri ($session.notificationUrl+'?id=9223372036854775807')
$browser=(Get-ItemProperty -LiteralPath 'HKCU:\Software\Microsoft\Windows\Shell\Associations\UrlAssociations\https\UserChoice').ProgId
if(!$browser -or !(Test-Path -LiteralPath "Registry::HKEY_CLASSES_ROOT\$browser\shell\open\command") -or ![Environment]::UserInteractive){throw 'No interactive HTTPS browser handler'}
$provider=$null
if($PrepareOnly -or $Interactive){
    Assert-DemoPrivatePath $session.waveBackendLog
    if(!(Select-String -Quiet -LiteralPath $session.waveBackendLog -Pattern 'GoPayWorker matched:') -or
       (Select-String -Quiet -LiteralPath $session.waveBackendLog -Pattern 'GoPay worker failed')){throw 'Worker health could not be verified'}
    $routeCheck=& python (Join-Path $PSScriptRoot 'preflight_gopay04a.py') --env-file "$base/backend.env"
    if($LASTEXITCODE -ne 0 -or ($routeCheck|ConvertFrom-Json).checks.REAL_LOOPBACK_OSRM_ROUTE -cne 'PASS'){throw 'Approved OSRM route unavailable'}
    $database='taxido_gopay_'+$session.runId.Substring(0,8)+'_local'
    $tariffSql=@'
BEGIN READ ONLY;
SELECT count(*) FROM taxido.pricing_tariff_version
WHERE version_number=2026111501 AND status='ACTIVE'
  AND now()>=valid_from AND now()+interval '5 minutes'<valid_until;
ROLLBACK;
'@
    $validTariff=$tariffSql|& docker exec -i $session.container psql -X -qAt -v ON_ERROR_STOP=1 -U bootstrap -d $database
    if($LASTEXITCODE -ne 0 -or $validTariff -cne '1'){throw 'Approved tariff requires a new approval window'}
    . (Join-Path $PSScriptRoot 'Test-GoPaySandboxPreflight.ps1') -SecretFile $secretFile
    $provider=Invoke-GoPaySandboxPreflight $secretFile
    if($provider.status -cne 'PASS_NON_FINANCIAL_SANDBOX_PREFLIGHT'){throw 'GoPay Sandbox preflight failed'}
}
if($PrepareOnly){
    [ordered]@{status='PASS_IMMEDIATE_SCENARIO_A_PREPARATION';origin=$origin;checkout='CLOSED';
        worker='ACTIVE';operator='PASS';customer='PASS';interactiveBrowser='PASS';osrm='PASS';tariff='PASS';provider=$provider;financial=$audit} | ConvertTo-Json -Depth 6
    return
}
if($Interactive){
    $lockPath=Join-Path $RunDirectory 'scenario-a-interactive.lock'
    $lock=[IO.File]::Open($lockPath,[IO.FileMode]::OpenOrCreate,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None)
    try {
        Assert-DemoPrivatePath $lockPath
        if((Get-FileHash -LiteralPath $runtimePath).Hash -cne $runtimeHash -or
           (Test-Path -LiteralPath "$RunDirectory/scenario-a-intent.json")){throw 'Scenario A runtime changed during preflight'}
        if($session.quote -and [DateTimeOffset]$session.quote.expiresUtc -gt [DateTimeOffset]::UtcNow){throw 'A prepared quote is still valid'}
        $route=Get-Content -Raw -LiteralPath (Join-Path $root 'backend/config/gopay-04a-route.draft.json')
        $reply=Invoke-WebRequest @request -Uri "$operatorOrigin/api/v1/quotes" -Method Post -Headers $customerHeaders -ContentType 'application/json' -Body $route
        if($reply.StatusCode -ne 201){throw 'Quote creation failed'}
        $priced=$reply.Content|ConvertFrom-Json -DateKind String
        $cents=[decimal]$priced.breakdown.grossTotal*100
        if($priced.ownerAccountId -cne $customer.accountId -or $priced.currency -cne 'EUR' -or
           $priced.tariff.versionNumber -ne 2026111501 -or $priced.tariff.vehicleCategory -cne 'ECONOMY' -or
           $priced.route.provider -cnotlike 'osrm_*' -or $priced.route.distanceMeters -ne 1376.2 -or $priced.route.durationSeconds -ne 217.7 -or
           $cents -le 0 -or $cents -ne [decimal]::Truncate($cents) -or
           ([DateTimeOffset]$priced.expiresAt-[DateTimeOffset]$priced.createdAt).TotalSeconds -ne 300){throw 'Unexpected owned server quote'}
        $quote=[ordered]@{quoteId=([guid]$priced.quoteId).ToString();amountCents=[long]$cents;currency=$priced.currency;expiresUtc=$priced.expiresAt}
        if([guid]$quote.quoteId -eq [guid]::Empty){throw 'Invalid quote ID'}
        $result=[pscustomobject]@{status='INPUT_ERROR';emptyLines=0;rejectedLines=0}
        $original=[Console]::TreatControlCAsInput
        try {
            [Console]::TreatControlCAsInput=$true
            $result=Confirm-GoPay04CQuote $quote
        } finally {
            [Console]::TreatControlCAsInput=$original
            [Console]::WriteLine()
            [ordered]@{quoteId=$quote.quoteId;status=$result.status;emptyLines=$result.emptyLines;rejectedLines=$result.rejectedLines;
                cutoffUtc=([DateTimeOffset]$quote.expiresUtc).AddSeconds(-120).UtcDateTime.ToString('o');checkedUtc=[DateTimeOffset]::UtcNow.ToString('o')}|
                ConvertTo-Json|Set-Content -LiteralPath "$RunDirectory/scenario-a-consent-result.json" -Encoding utf8NoBOM
        }
        if($result.status -cne 'APPROVED'){
            Write-Output "STOPPED_QUOTE_APPROVAL_$($result.status)"; return
        }
        if((Get-FileHash -LiteralPath $runtimePath).Hash -cne $runtimeHash -or
           (Test-Path -LiteralPath "$RunDirectory/scenario-a-intent.json") -or
           (Get-Content -LiteralPath "$RunDirectory/checkout.closed") -cne 'CLOSED'){throw 'Scenario A runtime changed before binding approval'}
        $session.quote=$quote
        $session.expiresUtc=$quote.expiresUtc
        $suffix=[guid]::NewGuid().ToString('N')
        $temp="$RunDirectory/runtime-interactive-$suffix.tmp"
        $backup="$RunDirectory/runtime-before-interactive-$suffix.json"
        $session|ConvertTo-Json -Depth 10|Set-Content -LiteralPath $temp -Encoding utf8NoBOM
        Assert-DemoPrivatePath $temp
        [IO.File]::Replace($temp,$runtimePath,$backup)
        Assert-DemoPrivatePath $runtimePath
        $ApprovedQuoteId=[guid]$quote.quoteId
        $ApprovedAmountCents=$quote.amountCents
    } finally {$lock.Dispose()}
}
$env:TAXIDO_GOPAY_ENVIRONMENT='SANDBOX'
$env:TAXIDO_GOPAY_PRODUCTION_APPROVED='false'
$env:TAXIDO_GOPAY_V3_PREAUTHORIZATION_CONFIRMED='true'
$env:TAXIDO_GOPAY_RETURN_URL=$session.returnUrl
$env:TAXIDO_GOPAY_NOTIFICATION_URL=$session.notificationUrl
$env:TAXIDO_GOPAY_GATE_CUSTOMER_ACCESS=$customer.token
$env:TAXIDO_GOPAY_GATE_ADMIN_ACCESS=$admin.token
& (Join-Path $PSScriptRoot 'Run-GoPaySandboxGate.ps1') -EnableSandbox -Scenario A -BaseUrl $origin -AdminBaseUrl $operatorOrigin `
    -SecretFile $secretFile -RunDirectory $RunDirectory -ApprovedQuoteId $ApprovedQuoteId -ApprovedAmountCents $ApprovedAmountCents -VerifiedSandboxPreflight $provider
exit $LASTEXITCODE
