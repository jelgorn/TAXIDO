[CmdletBinding()]
param(
    [switch]$EnableSandbox,
    [string]$BaseUrl = $env:TAXIDO_GOPAY_GATE_BASE_URL,
    [string]$AdminBaseUrl = $env:TAXIDO_GOPAY_GATE_ADMIN_BASE_URL,
    [string]$SecretFile,
    [string]$RouteFile,
    [ValidateSet('A','B','A-E')][string]$Scenario = 'A',
    [guid]$ApprovedQuoteId,
    [long]$ApprovedAmountCents,
    [psobject]$VerifiedSandboxPreflight,
    [string]$RunDirectory,
    [ValidateRange(30,900)][int]$TimeoutSeconds = 300
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
. (Join-Path $PSScriptRoot 'Test-GoPaySandboxPreflight.ps1') -SecretFile $SecretFile
try { Import-GoPaySandboxSecrets $SecretFile } catch { Write-Output 'BLOCKED_PROTECTED_CONFIGURATION'; exit 3 }

# This runner uses an already isolated, explicitly provisioned backend. It never opens a tunnel.
$required = 'TAXIDO_GOPAY_SANDBOX_GOID','TAXIDO_GOPAY_SANDBOX_CLIENT_ID','TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET'
if ($required.Where({ [string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($_)) }).Count) {
    Write-Output 'BLOCKED_EXTERNAL_CREDENTIALS'
    exit 2
}
if (!$EnableSandbox -or $env:TAXIDO_GOPAY_ENVIRONMENT -cne 'SANDBOX' -or
    $env:TAXIDO_GOPAY_V3_PREAUTHORIZATION_CONFIRMED -cne 'true' -or
    $env:TAXIDO_GOPAY_PRODUCTION_APPROVED -eq 'true') {
    Write-Output 'BLOCKED_SANDBOX_AUTHORIZATION'
    exit 3
}
$requiredConfiguration = @('TAXIDO_GOPAY_RETURN_URL','TAXIDO_GOPAY_NOTIFICATION_URL','TAXIDO_GOPAY_GATE_CUSTOMER_ACCESS','TAXIDO_GOPAY_GATE_ADMIN_ACCESS')
if ($Scenario -eq 'A-E') { $requiredConfiguration += 'TAXIDO_GOPAY_SANDBOX_REFUND_APPROVAL' }
foreach ($name in $requiredConfiguration) {
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
        Write-Output 'BLOCKED_SANDBOX_CONFIGURATION'
        exit 3
    }
}
$single=$Scenario -in 'A','B'
$progressState=[pscustomobject]@{stage='PREFLIGHT';intentId=$null;bookingId=$null;status='RUNNING';httpStatus=$null}
function Save-GateResult {
    if($single -and $RunDirectory -cmatch '^C:/Temp/taxido-gopay(?:04c-quick|05b)-[a-f0-9]{32}$' -and (Test-Path -LiteralPath $RunDirectory)){
        $progressState|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $RunDirectory "scenario-$($Scenario.ToLowerInvariant())-result.json") -Encoding utf8NoBOM
    }
}
try {
    foreach ($url in $BaseUrl,$env:TAXIDO_GOPAY_RETURN_URL,$env:TAXIDO_GOPAY_NOTIFICATION_URL) {
        $uri = [uri]$url
        if (!$uri.IsAbsoluteUri -or $uri.Scheme -ne 'https' -or $uri.UserInfo -or $uri.Fragment) { throw 'Invalid HTTPS endpoint' }
    }
    if (([uri]$BaseUrl).AbsolutePath -ne '/' -or ([uri]$BaseUrl).Query) { throw 'Base origin required' }
    $private = [uri]$AdminBaseUrl
    if (!$private.IsAbsoluteUri -or $private.UserInfo -or $private.Fragment -or $private.Query -or $private.AbsolutePath -ne '/' -or
        $private.Scheme -notin 'http','https' -or ($private.Scheme -eq 'http' -and $private.Host -notin '127.0.0.1','[::1]')) { throw 'Private operator origin required' }
    if ($private.GetLeftPart([UriPartial]::Authority) -eq ([uri]$BaseUrl).GetLeftPart([UriPartial]::Authority)) { throw 'Operator origin must remain private' }
    foreach ($url in $env:TAXIDO_GOPAY_RETURN_URL,$env:TAXIDO_GOPAY_NOTIFICATION_URL) {
        if (([uri]$url).Query -or ([uri]$url).GetLeftPart([UriPartial]::Authority) -ne ([uri]$BaseUrl).GetLeftPart([UriPartial]::Authority)) { throw 'Callback origins must match without configured parameters' }
    }
    if (([uri]$env:TAXIDO_GOPAY_NOTIFICATION_URL).AbsolutePath -cne '/api/v1/payments/gopay/notifications') { throw 'Exact v3 callback required' }
    $privateIntentSubmission = $false
    $journalAdmission = $false
    if ($single) {
        . (Join-Path $PSScriptRoot '../../backend/demo/Assert-DemoPrivatePath.ps1')
        Assert-DemoPrivatePath $RunDirectory
        $session = Get-Content -Raw -LiteralPath (Join-Path $RunDirectory 'runtime.json') | ConvertFrom-Json
        if ($ApprovedQuoteId -eq [guid]::Empty -or $session.financialSession -ne $true -or $session.publicOrigin -cne $BaseUrl.TrimEnd('/')) { throw 'Approved quote and matching financial session required' }
        $privateIntentSubmission = $session.privateIntentSubmission -eq $true
        $journalAdmission = $session.journalAdmission -eq $true
        if ($journalAdmission -and (!$privateIntentSubmission -or $ApprovedAmountCents -le 0 -or
                $session.quote.amountCents -ne $ApprovedAmountCents -or
                (Get-Content -LiteralPath (Join-Path $RunDirectory 'checkout.closed')) -cne 'CLOSED')) { throw 'Explicit Scenario A quote amount and closed ingress required' }
        if ($privateIntentSubmission -and ($AdminBaseUrl.TrimEnd('/') -cne 'http://127.0.0.1:8081' -or
                $session.quote.quoteId -ne $ApprovedQuoteId -or $session.quote.currency -cne 'EUR' -or
                [DateTimeOffset]$session.quote.expiresUtc -le [DateTimeOffset]::UtcNow)) { throw 'Prepared private quote and isolated operator origin required' }
        if($Scenario -eq 'B' -and (!$journalAdmission -or !$privateIntentSubmission -or $session.scenario -cne 'B' -or !$env:TAXIDO_GOPAY_GATE_DRIVER_ACCESS -or !(Get-Command Read-GoPayScenarioBState -ErrorAction SilentlyContinue))){throw 'B requires its prepared private journal session, audit and Driver identity'}
        if($Scenario -eq 'B' -and (!$session.financialScenarioBApproved -or !$session.financialApprovalReference -or !$session.preCaptureVoidCleanupApproved -or !$session.voidCleanupApprovalReference -or $session.paidDisposition -cne 'RETAIN_NO_AUTO_REFUND')){throw 'B financial/conditional VOID approval boundary missing'}
        $identityFile = Join-Path $RunDirectory "scenario-$($Scenario.ToLowerInvariant())-intent.json"
        if (Test-Path -LiteralPath $identityFile) { Write-Output "BLOCKED_EXISTING_SCENARIO_${Scenario}_IDENTITY"; exit 3 }
    }
    $preflight = if ($VerifiedSandboxPreflight -and $journalAdmission) { $VerifiedSandboxPreflight } else { Invoke-GoPaySandboxPreflight '' }
    if ($preflight.status -cne 'PASS_NON_FINANCIAL_SANDBOX_PREFLIGHT' -or $preflight.environment -cne 'SANDBOX' -or
        $preflight.endpoint -cne 'https://gw.sandbox.gopay.com/api' -or $preflight.oauth -cne 'PASS' -or
        $preflight.tls -cne 'PASS' -or $preflight.merchant -cne 'PASS') { throw 'Non-financial preflight failed' }
    if ($Scenario -eq 'A-E') { $route = Get-Content -LiteralPath $RouteFile -Raw | ConvertFrom-Json }
    $customer = @{ Authorization = 'Bearer ' + $env:TAXIDO_GOPAY_GATE_CUSTOMER_ACCESS; Accept = 'application/json' }
    $admin = @{ Authorization = 'Bearer ' + $env:TAXIDO_GOPAY_GATE_ADMIN_ACCESS; Accept = 'application/json' }
    function Invoke-GateApi([string]$Method,[string]$Path,$Body,$Headers,[string]$Key) {
        $headersCopy = @{} + $Headers
        if ($Key) { $headersCopy['Idempotency-Key'] = $Key }
        $origin = if ($Path.StartsWith('/admin/') -or $Path.StartsWith('/drivers/') -or ($single -and $Path.StartsWith('/quotes/')) -or
            ($privateIntentSubmission -and $Path -ceq '/payment-intents')) { $AdminBaseUrl } else { $BaseUrl }
        $request = @{ Uri = $origin.TrimEnd('/') + '/api/v1' + $Path; Method = $Method; Headers = $headersCopy; TimeoutSec = 15; MaximumRedirection = 0 }
        if ($journalAdmission) { $request.NoProxy = $true }
        if ($null -ne $Body) { $request.Body = ConvertTo-Json -InputObject $Body -Depth 12 -Compress; $request.ContentType = 'application/json' }
        Invoke-RestMethod @request
    }
    function Wait-GateState([scriptblock]$Read,[scriptblock]$Satisfied) {
        $deadline = [DateTimeOffset]::UtcNow.AddSeconds($TimeoutSeconds)
        do {
            $value = & $Read
            if (& $Satisfied $value) { return $value }
            if ($value.status -in 'REJECTED','EXPIRED' -or $value.disposition -eq 'REVIEW') { throw 'Unresolved or rejected provider result' }
            Start-Sleep -Seconds 2
        } while ([DateTimeOffset]::UtcNow -lt $deadline)
        throw 'Verification deadline exceeded'
    }
    function Evidence([string]$Id) {
        $value = Invoke-GateApi GET "/admin/payments/gopay/intents/$Id" $null $admin
        if ($value.environment -cne 'SANDBOX') { throw 'Sandbox evidence required' }
        $value
    }
    function Hosted-Booking([switch]$CancelCheckout) {
        $methods = Invoke-GateApi GET '/payments/methods' $null $customer
        if ($methods.cash -ne $false -or $methods.card -ne (!$journalAdmission) -or $methods.provider -cne 'GOPAY') { throw 'Unexpected card checkout state' }
        $quote = if ($single) { Invoke-GateApi GET "/quotes/$ApprovedQuoteId" $null $customer } else { Invoke-GateApi POST '/quotes' $route $customer }
        if ($single -and ($quote.quoteId -ne $ApprovedQuoteId -or $quote.currency -cne 'EUR' -or [DateTimeOffset]$quote.expiresAt -le [DateTimeOffset]::UtcNow)) { throw 'Approved owned quote invalid or expired' }
        if ($privateIntentSubmission -and ([decimal]$quote.breakdown.grossTotal * 100 -ne $session.quote.amountCents -or
                [DateTimeOffset]$quote.expiresAt -ne [DateTimeOffset]$session.quote.expiresUtc)) { throw 'Owned quote differs from prepared amount or expiry' }
        if ($journalAdmission) {
            if (([DateTimeOffset]$quote.expiresAt - [DateTimeOffset]::UtcNow).TotalSeconds -lt 120) { throw 'Insufficient quote lifetime for manual hosted authorization' }
        } else {
            Write-Host "Accept the server quote in the next prompt. Fare: $($quote.breakdown.grossTotal) EUR; valid until $($quote.expiresAt)."
            if ((Read-Host 'Type ACCEPT to accept this quote and create one Sandbox card intent') -cne 'ACCEPT') { throw 'Quote not accepted' }
        }
        if ([DateTimeOffset]$quote.expiresAt -le [DateTimeOffset]::UtcNow) { throw 'Quote expired before consent; obtain a new quote and approval' }
        if($Scenario -eq 'B') {
            Assert-GoPayBDriverHeartbeat $session
            if(!(Get-Command Confirm-GoPay04CQuote -ErrorAction SilentlyContinue)){. (Join-Path $PSScriptRoot 'GoPay-QuoteConsent.ps1')}
            $originalControlMode=$null
            try {
                if(![Console]::IsInputRedirected){$originalControlMode=[Console]::TreatControlCAsInput;[Console]::TreatControlCAsInput=$true}
                $consent=Confirm-GoPay04CQuote ([pscustomobject]@{quoteId=$quote.quoteId;amountCents=$ApprovedAmountCents;expiresUtc=$quote.expiresAt})
            } finally {if($null -ne $originalControlMode){[Console]::TreatControlCAsInput=$originalControlMode}}
            if($consent.status -cne 'APPROVED' -or ([DateTimeOffset]$quote.expiresAt-[DateTimeOffset]::UtcNow).TotalSeconds -lt 120){throw 'No valid exact B quote approval'}
            Assert-GoPayBDriverHeartbeat $session
        }
        $id = [guid]::NewGuid().ToString(); $key = [guid]::NewGuid().ToString()
        $progressState.intentId=$id
        $progressState.stage='SUBMIT_INTENT'
        if ($single) {
            $journal = @{intentId=$id;quoteId=$quote.quoteId;idempotencyKey=$key;amountCents=[long]([decimal]$quote.breakdown.grossTotal*100);currency='EUR';expiresAt=$quote.expiresAt;status='PREPARED_BEFORE_SUBMISSION'} | ConvertTo-Json
            $bytes = [Text.Encoding]::UTF8.GetBytes($journal)
            $file = [IO.File]::Open($identityFile,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
            try { $file.Write($bytes); $file.Flush($true) } finally { $file.Dispose() }
        }
        try {
            if ($journalAdmission -and ([DateTimeOffset]$quote.expiresAt - [DateTimeOffset]::UtcNow).TotalSeconds -lt 120) {
                # The journal can be retired here because no submission has occurred.
                Move-Item -LiteralPath $identityFile -Destination (Join-Path $RunDirectory "scenario-$($Scenario.ToLowerInvariant())-before-submission-$id.json")
                throw 'Insufficient quote lifetime before submission'
            }
            $null = Invoke-GateApi POST '/payment-intents' @{ intentId = $id; quoteId = $quote.quoteId } $customer $key
        }
        finally { if ($single) { 'CLOSED' | Set-Content -LiteralPath (Join-Path $RunDirectory 'checkout.closed') } }
        $progressState.stage='WAIT_HOSTED_CHECKOUT'
        $intent = Wait-GateState { Invoke-GateApi GET "/payment-intents/$id" $null $customer } { param($v) $v.gwUrl }
        $checkout = [uri]$intent.gwUrl
        if ($intent.environment -cne 'SANDBOX' -or $checkout.Scheme -ne 'https' -or $checkout.Host -cne 'gw.sandbox.gopay.com' -or $checkout.UserInfo -or $checkout.Fragment -or !$checkout.IsDefaultPort) { throw 'Unsafe checkout URL' }
        # The browser is interactive: no hosted token is written to a transcript or result artifact.
        $browserEnvironment = @{}
        try {
            foreach ($entry in @(Get-ChildItem Env: | Where-Object {$_.Name -match '^(TAXIDO_|SPRING_|CLOUDFLARE_|TUNNEL_)'})) {
                $browserEnvironment[$entry.Name] = $entry.Value
                Remove-Item -LiteralPath ('Env:'+$entry.Name)
            }
            Start-Process -FilePath $checkout.AbsoluteUri | Out-Null
            if ($journalAdmission) { Write-Host 'GoPay Sandbox checkout opened for manual test authorization.' }
        } finally {
            foreach ($name in $browserEnvironment.Keys) { [Environment]::SetEnvironmentVariable($name,$browserEnvironment[$name],'Process') }
        }
        $progressState.stage='WAIT_AUTHORIZED_BOOKING'
        if ($CancelCheckout) {
            Write-Host 'Cancel or reject this checkout using GoPay-approved Sandbox test methods.'
            $intent = Wait-GateState { Invoke-GateApi GET "/payment-intents/$id" $null $customer } { param($v) $v.status -ceq 'REJECTED' }
            $proof = Evidence $id
            if ($intent.bookingId -or $proof.authorizedAt -or $proof.capturedAt -or $proof.providerState -notin 'CANCELED','TIMEOUTED' -or $proof.notifications -lt 1) { throw 'Rejected checkout created a ride or lacks provider proof' }
            return [pscustomobject]@{ Id=$id; Booking=$null; Cents=$proof.amountCents }
        }
        $intent = Wait-GateState { Invoke-GateApi GET "/payment-intents/$id" $null $customer } { param($v) $v.status -ceq 'BOOKING_CREATED' -and $v.bookingId }
        $proof = Evidence $id
        if (!$proof.authorizedAt -or $proof.observations -lt 2 -or $proof.amountCents -ne [long]([decimal]$intent.amount * 100)) { throw 'Authorization evidence missing' }
        $progressState.bookingId=$intent.bookingId
        [pscustomobject]@{ Id = $id; Booking = $intent.bookingId; Cents = $proof.amountCents }
    }
    function Void-Booking($Booking) {
        $progressState.stage='CUSTOMER_CANCEL'
        $cancelled = Invoke-GateApi POST "/bookings/$($Booking.Booking)/cancel" @{} $customer
        if ($cancelled.bookingId -ne $Booking.Booking -or $cancelled.status -cne 'CANCELLED') { throw 'Customer cancellation was not confirmed' }
        $progressState.stage='WAIT_PROVIDER_VOID_AND_CALLBACK'
        $proof = Wait-GateState { Evidence $Booking.Id } { param($v) $v.providerState -ceq 'CANCELED' -and $v.voidedAt -and $v.notifications -ge 1 }
        if ($proof.capturedAt -or $proof.refundedCents -ne 0 -or $proof.notifications -lt 1) { throw 'Void or notification evidence invalid' }
        $payment = Invoke-GateApi GET "/bookings/$($Booking.Booking)/payment" $null $customer
        if ($payment.environment -cne 'SANDBOX' -or $payment.status -cne 'VOIDED') { throw 'Owned void receipt missing' }
    }
    function Capture-Booking($Booking) {
        $null = Read-Host "Complete Sandbox booking $($Booking.Booking) through the existing Driver lifecycle, then press Enter"
        $proof = Wait-GateState { Evidence $Booking.Id } { param($v) $v.providerState -ceq 'PAID' -and $v.capturedAt }
        if ($proof.notifications -lt 1) { throw 'A real GoPay notification was not received' }
        $payment = Invoke-GateApi GET "/bookings/$($Booking.Booking)/payment" $null $customer
        if ($payment.environment -cne 'SANDBOX' -or $payment.status -cne 'CAPTURED' -or !$payment.settledAt) { throw 'Capture receipt missing' }
    }
    if($Scenario -eq 'B') {
        $captured=Hosted-Booking
        $driver=@{Authorization='Bearer '+$env:TAXIDO_GOPAY_GATE_DRIVER_ACCESS;Accept='application/json'}
        $progressState.stage='WAIT_AUTOMATIC_OFFER'
        $offer=Wait-GateState {
            $page=Invoke-GateApi GET '/drivers/me/offers?size=100' $null $driver
            $matches=@($page.items|Where-Object {$_.bookingId -eq $captured.Booking -and $_.actionable -eq $true})
            if($matches.Count -gt 1){throw 'Multiple actionable offers for this Driver and Booking'}
            if($matches.Count){$matches[0]}
        } {param($v) $v -and $v.offerId}
        Assert-GoPayBDriverHeartbeat $session
        if($offer.vehicleId -ne $session.vehicleId -or ([DateTimeOffset]$offer.expiresAt-[DateTimeOffset]::UtcNow).TotalSeconds -lt 1){throw 'Approved vehicle or remaining automatic offer window mismatch'}
        $dispatchProof=Read-GoPayScenarioBState $session ([guid]$captured.Id)
        if($dispatchProof.automaticOffered -ne 1 -or $dispatchProof.manualOffers -ne 0){throw 'B requires an actual automatic offer without manual takeover'}
        $proof=Evidence $captured.Id
        if($proof.providerState -cne 'AUTHORIZED' -or !$proof.authorizedAt -or $proof.capturedAt -or $proof.voidedAt){throw 'B requires the original uncaptured authorization'}
        $accepted=Invoke-GateApi POST "/drivers/me/offers/$($offer.offerId)/accept" @{} $driver
        if($accepted.bookingId -ne $captured.Booking -or $accepted.vehicleId -ne $session.vehicleId){throw 'Driver accepted a different Booking/vehicle'}
        foreach($step in @(@('arrive','ARRIVED'),@('start','IN_PROGRESS'),@('complete','COMPLETED'))) {
            $progressState.stage='DRIVER_'+$step[0].ToUpperInvariant()
            $ride=Invoke-GateApi POST "/drivers/me/bookings/$($captured.Booking)/$($step[0])" @{} $driver
            if($ride.bookingId -ne $captured.Booking -or $ride.status -cne $step[1]){throw 'Driver lifecycle receipt mismatch'}
        }
        $progressState.stage='WAIT_PROVIDER_CAPTURE_AND_CALLBACK'
        $proof=Wait-GateState {Evidence $captured.Id} {param($v) $v.providerState -ceq 'PAID' -and $v.capturedAt -and $v.notifications -ge 1}
        if($proof.voidedAt -or $proof.refundedCents -ne 0 -or $proof.amountCents -ne $captured.Cents){throw 'Unexpected B settlement'}
        $payment=Invoke-GateApi GET "/bookings/$($captured.Booking)/payment" $null $customer
        if($payment.environment -cne 'SANDBOX' -or $payment.status -cne 'CAPTURED' -or !$payment.settledAt -or [decimal]$payment.amount*100 -ne $captured.Cents){throw 'Owned captured receipt missing'}
        $progressState.stage='FINAL_B_AUDIT_REQUIRED';$progressState.status='PARTIAL_AUTH_COMPLETE_CAPTURE_VERIFIED'
        Save-GateResult
        Write-Output 'PARTIAL_SCENARIO_B_AUTH_CAPTURE_REQUIRES_FINAL_AUDIT'
        exit 0
    }
    $authorized = Hosted-Booking
    $proof = Evidence $authorized.Id
    if ($proof.providerState -cne 'AUTHORIZED' -or $proof.capturedAt) { throw 'Scenario A requires an uncaptured hold' }
    Void-Booking $authorized
    Write-Output 'PASS_SCENARIO_A_AUTHORIZATION_AND_HOLD_CLEANUP'
    if ($Scenario -eq 'A') {
        $progressState.stage='FINAL_AUDIT_REQUIRED'
        $progressState.status='PARTIAL_AUTH_CANCEL_VOID_VERIFIED'
        Save-GateResult
        # Notification counts alone cannot attest genuine delivery or a globally clear database.
        Write-Output 'PARTIAL_SCENARIO_A_AUTH_VOID_REQUIRES_FINAL_AUDIT'
        exit 0
    }
    $captured = Hosted-Booking
    Capture-Booking $captured
    Write-Output 'PASS_SCENARIO_B_SEPARATE_CAPTURE'
    $voided = Hosted-Booking
    Void-Booking $voided
    Write-Output 'PASS_SCENARIO_C_SEPARATE_VOID'
    $rejected = Hosted-Booking -CancelCheckout
    Write-Output 'PASS_SCENARIO_D_CANCELED_OR_REJECTED_CHECKOUT'
    $refundable = Hosted-Booking
    Capture-Booking $refundable
    $refundKey = [guid]::NewGuid().ToString()
    $refund = @{ approvalReference = $env:TAXIDO_GOPAY_SANDBOX_REFUND_APPROVAL }
    $first = Invoke-GateApi POST "/admin/bookings/$($refundable.Booking)/refund" $refund $admin $refundKey
    $replay = Invoke-GateApi POST "/admin/bookings/$($refundable.Booking)/refund" $refund $admin $refundKey
    if ($first.operationId -ne $replay.operationId) { throw 'Refund idempotency failed' }
    $null = Wait-GateState { Evidence $refundable.Id } { param($v) $v.providerState -ceq 'REFUNDED' -and $v.refundedCents -eq $refundable.Cents }
    $blocked = $false
    try { $null = Invoke-GateApi POST "/admin/bookings/$($refundable.Booking)/refund" $refund $admin ([guid]::NewGuid().ToString()) }
    catch { $blocked = $null -ne $_.Exception.Response -and [int]$_.Exception.Response.StatusCode -eq 409 }
    if (!$blocked) { throw 'A second full refund was not rejected' }
    if (@($authorized.Id,$captured.Id,$voided.Id,$rejected.Id,$refundable.Id | Select-Object -Unique).Count -ne 5) { throw 'Scenarios require five distinct payments' }
    Write-Output 'PASS_SCENARIO_E_SEPARATE_FULL_REFUND_AND_REPLAY_GUARD'
    Write-Output 'PASS_REAL_GOPAY_SANDBOX_AUTH_CAPTURE_VOID_REFUND_CALLBACK'
    exit 0
} catch {
    $progressState.status='FAILED'
    if($_.Exception.Response){$progressState.httpStatus=[int]$_.Exception.Response.StatusCode}
    Save-GateResult
    # Never print HTTP exceptions, headers, credentials, provider bodies or hosted checkout tokens.
    Write-Output 'FAIL_REAL_GOPAY_SANDBOX_VERIFICATION'
    exit 1
}
