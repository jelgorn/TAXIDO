# Controlled runner contract only: no browser, network, provider or financial operation.
$ErrorActionPreference='Stop'
$names=@('TAXIDO_GOPAY_SANDBOX_GOID','TAXIDO_GOPAY_SANDBOX_CLIENT_ID','TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET','TAXIDO_GOPAY_ENVIRONMENT','TAXIDO_GOPAY_V3_PREAUTHORIZATION_CONFIRMED','TAXIDO_GOPAY_PRODUCTION_APPROVED','TAXIDO_GOPAY_RETURN_URL','TAXIDO_GOPAY_NOTIFICATION_URL','TAXIDO_GOPAY_GATE_CUSTOMER_ACCESS','TAXIDO_GOPAY_GATE_ADMIN_ACCESS','TAXIDO_GOPAY_SANDBOX_REFUND_APPROVAL','TAXIDO_GOPAY_GATE_DRIVER_ACCESS')
$saved=@{};foreach($name in $names){$saved[$name]=[Environment]::GetEnvironmentVariable($name)}
$route=Join-Path ([IO.Path]::GetTempPath()) ('taxido-gopay-route-test-'+[guid]::NewGuid()+'.json')
$protectedFile=$route+'.clixml'
$aDirectory='C:/Temp/taxido-gopay04a-runner-test-'+[guid]::NewGuid().ToString('N')
$null=New-Item -ItemType Directory -Path $aDirectory
$taskUser=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value
& icacls $aDirectory /inheritance:r /grant:r "*${taskUser}:(OI)(CI)F" '*S-1-5-18:(OI)(CI)F' *> $null
if($LASTEXITCODE){throw 'Controlled private runner directory failed'}
$global:taxidoGateTest=[pscustomobject]@{intents=@{};bookings=@{};opened=0;count=0;refunds=0}
function Invoke-WebRequest {
    param($Uri,$Method,$Headers,$ContentType,$Body,$TimeoutSec,$MaximumRedirection,[switch]$SkipHttpErrorCheck)
    if($global:taxidoGateTest.journalAdmission){throw 'Prepared Scenario A repeated the provider preflight after quote approval'}
    if(!$Uri.StartsWith('https://gw.sandbox.gopay.com/api/')){throw 'Unexpected preflight host'}
    @{StatusCode=200;Content=$(if($Method -eq 'POST'){'{"access_token":"controlled-token","token_type":"bearer","expires_in":300}'}else{'{}'})}
}
function Start-Process {
    param($FilePath)
    if(@(Get-ChildItem Env:|Where-Object {$_.Name -match '^(TAXIDO_|SPRING_|CLOUDFLARE_|TUNNEL_)'}).Count){throw 'Application configuration or secrets reached browser launch'}
    $global:taxidoGateTest.opened++
}
function Read-Host {
    param($Prompt)
    if($global:taxidoGateTest.journalAdmission){throw 'Prepared Scenario A required a redundant interactive confirmation'}
    if($Prompt -like 'Type ACCEPT*'){return 'ACCEPT'}
    if($Prompt -like 'Complete Sandbox booking*'){
        foreach($p in $global:taxidoGateTest.intents.Values){if($p.state -eq 'AUTHORIZED'){$p.state='PAID';$p.captured=$true}}
        return ''
    }
    throw 'Unexpected prompt'
}
function Invoke-RestMethod {
    param($Uri,$Method,$Headers,$TimeoutSec,$MaximumRedirection,$Body,$ContentType,[switch]$NoProxy)
    $path=([uri]$Uri).AbsolutePath -replace '^/api/v1',''
    $private=$path.StartsWith('/admin/') -or $path.StartsWith('/drivers/') -or $path.StartsWith('/quotes/') -or ($path -eq '/payment-intents' -and $global:taxidoGateTest.expectJournal)
    $expectedHost=if($private){'127.0.0.1'}else{'sandbox.example.test'}
    if(([uri]$Uri).Host -ne $expectedHost){throw 'Wrong private or public request origin'}
    if($MaximumRedirection -ne 0){throw 'Redirect enabled'}
    if($path -eq '/payments/methods'){return @{cash=$false;card=!$global:taxidoGateTest.journalAdmission;provider='GOPAY'}}
    if($path -eq '/quotes'){return @{quoteId=[guid]::NewGuid();breakdown=@{grossTotal=7.38};expiresAt=[DateTimeOffset]::UtcNow.AddMinutes(5)}}
    if($path -match '^/quotes/([^/]+)$'){return @{quoteId=$Matches[1];currency='EUR';breakdown=@{grossTotal=7.38};expiresAt=$global:taxidoGateTest.quoteExpiry}}
    if($path -eq '/payment-intents'){
        if($global:taxidoGateTest.expectJournal){
            $journal=Get-Content -Raw -LiteralPath (Join-Path $aDirectory $(if($global:taxidoGateTest.bOnly){'scenario-b-intent.json'}else{'scenario-a-intent.json'}))|ConvertFrom-Json
            $request=$Body|ConvertFrom-Json
            if($journal.intentId -ne $request.intentId -or $journal.quoteId -ne $request.quoteId -or $journal.idempotencyKey -ne $Headers['Idempotency-Key'] -or $journal.amountCents -ne 738){throw 'Durable approved identity missing before financial submission'}
        }
        $global:taxidoGateTest.count++;$id=($Body|ConvertFrom-Json).intentId;$booking=if($global:taxidoGateTest.count -eq 4){$null}else{[guid]::NewGuid().ToString()}
        $global:taxidoGateTest.intents[$id]=@{id=$id;booking=$booking;state=$(if($booking){'AUTHORIZED'}else{'CANCELED'});captured=$false;voided=$false;refundKey=$null;operation=[guid]::NewGuid()}
        if($booking){$global:taxidoGateTest.bookings[$booking]=$id};return @{}
    }
    if($path -match '^/payment-intents/([^/]+)$'){
        $p=$global:taxidoGateTest.intents[$Matches[1]]
        return @{environment='SANDBOX';amount=7.38;gwUrl='https://gw.sandbox.gopay.com/gw/v3/controlled-fixture';bookingId=$p.booking;status=$(if($p.booking){'BOOKING_CREATED'}else{'REJECTED'})}
    }
    if($path -match '^/admin/payments/gopay/intents/([^/]+)$'){
        $p=$global:taxidoGateTest.intents[$Matches[1]]
        $notifications=1
        if($p.voided -and $global:taxidoGateTest.delayedNotifications){
            $global:taxidoGateTest.notificationPolls++
            if($global:taxidoGateTest.notificationPolls -lt 3){$notifications=0}
        }
        return @{environment='SANDBOX';providerState=$p.state;authorizedAt=$(if($p.booking){'controlled-time'});capturedAt=$(if($p.captured){'controlled-time'});voidedAt=$(if($p.voided){'controlled-time'});refundedCents=$(if($p.state -eq 'REFUNDED'){738}else{0});notifications=$notifications;observations=2;amountCents=738}
    }
    if($path -eq '/drivers/me/offers') {
        $p=@($global:taxidoGateTest.intents.Values)[0]
        return @{items=@(@{offerId='controlled-offer';bookingId=$p.booking;vehicleId='controlled-vehicle';actionable=$true;expiresAt=[DateTimeOffset]::UtcNow.AddSeconds(15)})}
    }
    if($path -eq '/drivers/me/offers/controlled-offer/accept') {
        if($Headers.Authorization -cne 'Bearer controlled-driver' -or $ContentType -cne 'application/json' -or $Body -cne '{}'){throw 'B Driver accept lost its private authenticated JSON contract'}
        return @{bookingId=@($global:taxidoGateTest.intents.Values)[0].booking;vehicleId='controlled-vehicle'}
    }
    if($path -match '^/drivers/me/bookings/([^/]+)/(arrive|start|complete)$') {
        $booking=$Matches[1];$action=$Matches[2]
        if($Headers.Authorization -cne 'Bearer controlled-driver' -or $ContentType -cne 'application/json' -or $Body -cne '{}'){throw 'B Driver lifecycle contract lost'}
        if($action -eq 'complete') {
            $p=$global:taxidoGateTest.intents[$global:taxidoGateTest.bookings[$booking]];$p.state='PAID';$p.captured=$true
            if($global:taxidoGateTest.loseComplete){throw 'Controlled lost completion response'}
        }
        return @{bookingId=$booking;status=@{arrive='ARRIVED';start='IN_PROGRESS';complete='COMPLETED'}[$action]}
    }
    if($path -match '^/bookings/([^/]+)/cancel$'){
        if($Method -cne 'POST' -or $ContentType -cne 'application/json' -or $Body -cne '{}'){throw 'Customer cancellation must send an empty JSON object'}
        $bookingId=$Matches[1]
        if($global:taxidoGateTest.badCancellation){return @{bookingId=$bookingId;status='EXPIRED'}}
        $p=$global:taxidoGateTest.intents[$global:taxidoGateTest.bookings[$bookingId]];$p.state='CANCELED';$p.voided=$true
        return @{bookingId=$bookingId;status='CANCELLED'}
    }
    if($path -match '^/bookings/([^/]+)/payment$'){$p=$global:taxidoGateTest.intents[$global:taxidoGateTest.bookings[$Matches[1]]];return @{environment='SANDBOX';status=$(if($p.voided){'VOIDED'}else{'CAPTURED'});settledAt='controlled-time';amount=7.38}}
    if($path -match '^/admin/bookings/([^/]+)/refund$'){
        $p=$global:taxidoGateTest.intents[$global:taxidoGateTest.bookings[$Matches[1]]]
        if($p.refundKey -and $p.refundKey -ne $Headers['Idempotency-Key']){
            $error=[Exception]::new('Controlled conflict');$error|Add-Member Response @{StatusCode=409};throw $error
        }
        if(!$p.refundKey){$global:taxidoGateTest.refunds++;$p.refundKey=$Headers['Idempotency-Key'];$p.state='REFUNDED'}
        return @{operationId=$p.operation}
    }
    throw 'Unexpected runner request'
}
try {
    foreach($name in $names){[Environment]::SetEnvironmentVariable($name,'controlled-test','Process')}
    $env:TAXIDO_GOPAY_SANDBOX_GOID='1234567890';$env:TAXIDO_GOPAY_ENVIRONMENT='SANDBOX';$env:TAXIDO_GOPAY_V3_PREAUTHORIZATION_CONFIRMED='true';$env:TAXIDO_GOPAY_PRODUCTION_APPROVED='false'
    $env:TAXIDO_GOPAY_RETURN_URL='https://sandbox.example.test/platba/navrat';$env:TAXIDO_GOPAY_NOTIFICATION_URL='https://sandbox.example.test/api/v1/payments/gopay/notifications'
    '{}'|Set-Content -LiteralPath $route
    $protected=[ordered]@{}
    foreach($name in $names[0..2]){
        $protected[$name]=ConvertTo-SecureString ([Environment]::GetEnvironmentVariable($name)) -AsPlainText -Force
        [Environment]::SetEnvironmentVariable($name,$null,'Process')
    }
    Export-Clixml -InputObject $protected -LiteralPath $protectedFile
    foreach($value in $protected.Values){$value.Dispose()}
    $result=& (Join-Path $PSScriptRoot 'Run-GoPaySandboxGate.ps1') -EnableSandbox -Scenario A-E -BaseUrl 'https://sandbox.example.test' -AdminBaseUrl 'http://127.0.0.1:8081' -RouteFile $route -SecretFile $protectedFile
    if($LASTEXITCODE -ne 0 -or $result -cnotcontains 'PASS_REAL_GOPAY_SANDBOX_AUTH_CAPTURE_VOID_REFUND_CALLBACK' -or $global:taxidoGateTest.count -ne 5 -or $global:taxidoGateTest.opened -ne 5 -or $global:taxidoGateTest.refunds -ne 1){throw ('Five-scenario runner contract failed: '+($result -join ',')+'; cause='+$Error[0].Exception.Message+'; intents='+$global:taxidoGateTest.count+'; browsers='+$global:taxidoGateTest.opened+'; refunds='+$global:taxidoGateTest.refunds)}
    $result=& (Join-Path $PSScriptRoot 'Run-GoPaySandboxGate.ps1') -EnableSandbox -BaseUrl 'https://sandbox.example.test' -AdminBaseUrl 'https://sandbox.example.test' -RouteFile $route
    if($LASTEXITCODE -ne 1 -or $global:taxidoGateTest.count -ne 5){throw 'Public operator endpoint was accepted'}
    $global:taxidoGateTest=[pscustomobject]@{intents=@{};bookings=@{};opened=0;count=0;refunds=0;expectJournal=$true;journalAdmission=$true;quoteExpiry=[DateTimeOffset]::UtcNow.AddMinutes(5);delayedNotifications=$true;notificationPolls=0}
    $env:TAXIDO_GOPAY_SANDBOX_REFUND_APPROVAL=$null
    $approved=[guid]::NewGuid()
    'CLOSED'|Set-Content -LiteralPath (Join-Path $aDirectory 'checkout.closed')
    $session=@{financialSession=$true;publicOrigin='https://sandbox.example.test';privateIntentSubmission=$true;journalAdmission=$true;quote=@{quoteId=$approved;currency='EUR';amountCents=739;expiresUtc=$global:taxidoGateTest.quoteExpiry}}
    $argsForApproval=@{EnableSandbox=$true;BaseUrl='https://sandbox.example.test';AdminBaseUrl='http://127.0.0.1:8081';ApprovedQuoteId=$approved;RunDirectory=$aDirectory;SecretFile=$protectedFile}
    $argsForApproval.VerifiedSandboxPreflight=[pscustomobject]@{status='PASS_NON_FINANCIAL_SANDBOX_PREFLIGHT';environment='SANDBOX';endpoint='https://gw.sandbox.gopay.com/api';oauth='PASS';tls='PASS';merchant='PASS'}
    $session|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $aDirectory 'runtime.json')
    $null=& (Join-Path $PSScriptRoot 'Run-GoPaySandboxGate.ps1') @argsForApproval -ApprovedAmountCents 739
    if($LASTEXITCODE -ne 1 -or $global:taxidoGateTest.count -ne 0){throw 'Private runner admitted a mismatched quote amount'}
    $session.quote.amountCents=738
    $validExpiry=$global:taxidoGateTest.quoteExpiry
    $global:taxidoGateTest.quoteExpiry=[DateTimeOffset]::UtcNow.AddSeconds(80)
    $session.quote.expiresUtc=$global:taxidoGateTest.quoteExpiry
    $session|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $aDirectory 'runtime.json')
    $null=& (Join-Path $PSScriptRoot 'Run-GoPaySandboxGate.ps1') @argsForApproval -ApprovedAmountCents 738
    if($LASTEXITCODE -ne 1 -or $global:taxidoGateTest.count -ne 0 -or (Test-Path -LiteralPath (Join-Path $aDirectory 'scenario-a-intent.json'))){throw 'Prepared runner admitted a quote with insufficient time'}
    $global:taxidoGateTest.quoteExpiry=$validExpiry
    $session.quote.expiresUtc=$validExpiry
    $session|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $aDirectory 'runtime.json')
    $result=& (Join-Path $PSScriptRoot 'Run-GoPaySandboxGate.ps1') @argsForApproval -ApprovedAmountCents 738
    if($LASTEXITCODE -ne 0 -or $result -cnotcontains 'PARTIAL_SCENARIO_A_AUTH_VOID_REQUIRES_FINAL_AUDIT' -or $global:taxidoGateTest.count -ne 1 -or $global:taxidoGateTest.opened -ne 1 -or $global:taxidoGateTest.refunds -ne 0 -or !(Test-Path -LiteralPath (Join-Path $aDirectory 'checkout.closed')) -or @($global:taxidoGateTest.intents.Values|Where-Object {$_.state -ne 'CANCELED' -or !$_.voided -or $_.captured}).Count){throw 'Default A-only runner exceeded scope or left its hold open'}
    if($global:taxidoGateTest.notificationPolls -ne 3){throw 'Runner failed to wait for a delayed callback after completed VOID'}
    $result=& (Join-Path $PSScriptRoot 'Run-GoPaySandboxGate.ps1') @argsForApproval -ApprovedAmountCents 738
    if($LASTEXITCODE -ne 3 -or $result -cnotcontains 'BLOCKED_EXISTING_SCENARIO_A_IDENTITY' -or $global:taxidoGateTest.count -ne 1){throw 'A-only rerun created a replacement identity'}
    Move-Item -LiteralPath (Join-Path $aDirectory 'scenario-a-intent.json') -Destination (Join-Path $aDirectory 'scenario-a-success-fixture.json')
    $global:taxidoGateTest=[pscustomobject]@{intents=@{};bookings=@{};opened=0;count=0;refunds=0;expectJournal=$true;journalAdmission=$true;quoteExpiry=$validExpiry;badCancellation=$true}
    $result=& (Join-Path $PSScriptRoot 'Run-GoPaySandboxGate.ps1') @argsForApproval -ApprovedAmountCents 738
    if($LASTEXITCODE -ne 1 -or $global:taxidoGateTest.count -ne 1 -or $global:taxidoGateTest.opened -ne 1 -or
       !(Test-Path -LiteralPath (Join-Path $aDirectory 'scenario-a-intent.json')) -or
       (Get-Content -LiteralPath (Join-Path $aDirectory 'checkout.closed')) -cne 'CLOSED' -or
       @($global:taxidoGateTest.intents.Values|Where-Object {$_.state -ne 'AUTHORIZED' -or $_.voided -or $_.captured}).Count){throw 'Invalid cancellation receipt lost the original identity or reported success'}
    $result=& (Join-Path $PSScriptRoot 'Run-GoPaySandboxGate.ps1') @argsForApproval -ApprovedAmountCents 738
    if($LASTEXITCODE -ne 3 -or $global:taxidoGateTest.count -ne 1){throw 'Failed cancellation allowed a replacement attempt'}
    # B reuses the exact timed consent parser; only key input and HTTP are controlled.
    . (Join-Path $PSScriptRoot 'Run-GoPay04CScenarioA.ps1') -PrepareOnly
    $global:taxidoBKeys=[Collections.Generic.Queue[ConsoleKeyInfo]]::new()
    function Read-GoPay04CKey([DateTimeOffset]$Deadline) {
        if($global:taxidoBKeys.Count){return $global:taxidoBKeys.Dequeue()}
        return $null
    }
    $env:TAXIDO_GOPAY_GATE_DRIVER_ACCESS='controlled-driver'
    function Read-GoPayScenarioBState($State,[guid]$IntentId){return @{automaticOffered=1;manualOffers=0}}
    function Assert-GoPayBDriverHeartbeat($State){if($global:taxidoGateTest.staleGps){throw 'Controlled stale Driver GPS helper'}}
    $argsForApproval.Scenario='B'
    $session.scenario='B'
    $session.financialScenarioBApproved=$true;$session.financialApprovalReference='CONTROLLED_TEST_ONLY'
    $session.preCaptureVoidCleanupApproved=$true;$session.voidCleanupApprovalReference='CONTROLLED_TEST_ONLY'
    $session.paidDisposition='RETAIN_NO_AUTO_REFUND';$session.vehicleId='controlled-vehicle'
    $session|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $aDirectory 'runtime.json')
    $global:taxidoGateTest=[pscustomobject]@{intents=@{};bookings=@{};opened=0;count=0;refunds=0;expectJournal=$true;journalAdmission=$true;quoteExpiry=$validExpiry;bOnly=$true;staleGps=$true}
    $null=& (Join-Path $PSScriptRoot 'Run-GoPaySandboxGate.ps1') @argsForApproval -ApprovedAmountCents 738
    if($LASTEXITCODE -ne 1 -or $global:taxidoGateTest.count -ne 0 -or (Test-Path -LiteralPath (Join-Path $aDirectory 'scenario-b-intent.json'))){throw 'Stale Driver heartbeat admitted a financial intent'}
    foreach($lost in @($false,$true)) {
        $global:taxidoGateTest=[pscustomobject]@{intents=@{};bookings=@{};opened=0;count=0;refunds=0;expectJournal=$true;journalAdmission=$true;quoteExpiry=$validExpiry;bOnly=$true;loseComplete=$lost}
        $command="APPROVE $approved 738 EUR"
        foreach($char in $command.ToCharArray()){$global:taxidoBKeys.Enqueue([ConsoleKeyInfo]::new($char,[ConsoleKey]::A,$false,$false,$false))}
        $global:taxidoBKeys.Enqueue([ConsoleKeyInfo]::new([char]13,[ConsoleKey]::Enter,$false,$false,$false))
        $result=& (Join-Path $PSScriptRoot 'Run-GoPaySandboxGate.ps1') @argsForApproval -ApprovedAmountCents 738
        if($LASTEXITCODE -ne $(if($lost){1}else{0}) -or $global:taxidoGateTest.count -ne 1 -or $global:taxidoGateTest.refunds -ne 0 -or $global:taxidoGateTest.opened -ne 1 -or
           @($global:taxidoGateTest.intents.Values|Where-Object {$_.voided -or !$_.captured -or $_.state -cne 'PAID'}).Count){throw ('B-only controlled flow failed: '+$Error[0].Exception.Message)}
        if(!$lost -and $result -cnotcontains 'PARTIAL_SCENARIO_B_AUTH_CAPTURE_REQUIRES_FINAL_AUDIT'){throw 'B-only did not require a final financial audit'}
        $null=& (Join-Path $PSScriptRoot 'Run-GoPaySandboxGate.ps1') @argsForApproval -ApprovedAmountCents 738
        if($LASTEXITCODE -ne 3 -or $global:taxidoGateTest.count -ne 1){throw 'B rerun duplicated a financial identity after success or lost completion'}
        Move-Item -LiteralPath (Join-Path $aDirectory 'scenario-b-intent.json') -Destination (Join-Path $aDirectory "scenario-b-$lost-fixture.json")
    }
    Write-Output 'PASS: B-only exact quote approval, private Driver lifecycle, capture receipt, no void/refund and no replacement after lost completion'
    Write-Output 'PASS: controlled A-only default and explicit A-E, separate identities, void receipts, refund replay/conflict and private admin guard; no real provider'
} finally {
    foreach($name in $names){[Environment]::SetEnvironmentVariable($name,$saved[$name],'Process')}
    Remove-Item -LiteralPath $route -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $protectedFile -ErrorAction SilentlyContinue
    $resolved=[IO.Path]::GetFullPath($aDirectory)
    if($resolved -notmatch '^C:\\Temp\\taxido-gopay04a-runner-test-[a-f0-9]{32}$'){throw 'Unsafe controlled runner cleanup'}
    Remove-Item -LiteralPath $resolved -Recurse -Force
}
