[CmdletBinding()]
param([string]$SecretFile)
. (Join-Path $PSScriptRoot 'Import-GoPaySandboxSecrets.ps1')

function Invoke-GoPaySandboxPreflight([string]$Path) {
    $result = [ordered]@{ environment='SANDBOX'; endpoint='https://gw.sandbox.gopay.com/api'; status='BLOCKED_EXTERNAL_CREDENTIALS'; tls='NOT_RUN'; oauth='NOT_RUN'; scope='payment-all'; merchant='NOT_RUN'; preauthorization='NOT_PROVIDER_VERIFIED' }
    $basic = $null; $token = $null; $authorization = $null
    try {
        Import-GoPaySandboxSecrets $Path
        foreach ($name in 'TAXIDO_GOPAY_SANDBOX_GOID','TAXIDO_GOPAY_SANDBOX_CLIENT_ID','TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET') {
            if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) { return [pscustomobject]$result }
        }
        if ($env:TAXIDO_GOPAY_ENVIRONMENT -and $env:TAXIDO_GOPAY_ENVIRONMENT -cne 'SANDBOX') { $result.status='BLOCKED_WRONG_ENVIRONMENT'; return [pscustomobject]$result }
        if ($env:TAXIDO_GOPAY_SANDBOX_GOID -cnotmatch '^[1-9][0-9]{0,17}$' -or $env:TAXIDO_GOPAY_SANDBOX_CLIENT_ID.Contains(':')) { $result.status='INVALID_SANDBOX_CONFIGURATION'; return [pscustomobject]$result }
        $basic = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($env:TAXIDO_GOPAY_SANDBOX_CLIENT_ID + ':' + $env:TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET))
        $oauth = Invoke-WebRequest -Uri 'https://gw.sandbox.gopay.com/api/oauth2/token' -Method POST -Headers @{Authorization="Basic $basic";Accept='application/json'} -ContentType 'application/x-www-form-urlencoded' -Body 'grant_type=client_credentials&scope=payment-all' -TimeoutSec 15 -MaximumRedirection 0 -SkipHttpErrorCheck
        $result.tls='PASS'
        if ($oauth.StatusCode -in 400,401) { $result.status='OAUTH_CREDENTIALS_REJECTED_OR_ENVIRONMENT_MISMATCH'; return [pscustomobject]$result }
        if ($oauth.StatusCode -eq 403) { $result.status='OAUTH_PERMISSION_DENIED'; return [pscustomobject]$result }
        if ($oauth.StatusCode -ne 200) { $result.status='OAUTH_SERVICE_UNAVAILABLE'; return [pscustomobject]$result }
        if ($oauth.Content.Length -gt 65536) { $result.status='INVALID_OAUTH_RESPONSE'; return [pscustomobject]$result }
        $token = $oauth.Content | ConvertFrom-Json -ErrorAction Stop
        if ($token -isnot [pscustomobject] -or $token.token_type -isnot [string] -or $token.token_type -ine 'bearer' -or
            ($token.expires_in -isnot [int] -and $token.expires_in -isnot [long]) -or $token.expires_in -le 0 -or
            $token.access_token -isnot [string] -or $token.access_token -cnotmatch '^[A-Za-z0-9._~+/-]+=*$') { $result.status='INVALID_OAUTH_RESPONSE'; return [pscustomobject]$result }
        # RFC 6749 allows omitting scope when it is identical to the requested scope.
        if ($token.scope -and 'payment-all' -cnotin ($token.scope -split ' ')) { $result.status='OAUTH_SCOPE_DENIED'; return [pscustomobject]$result }
        $result.oauth='PASS'
        $authorization = 'Bearer ' + $token.access_token
        $uri = 'https://gw.sandbox.gopay.com/api/eshops/eshop/' + $env:TAXIDO_GOPAY_SANDBOX_GOID + '/payment-instruments?currency=EUR&lang=en'
        $merchant = Invoke-WebRequest -Uri $uri -Method GET -Headers @{Authorization=$authorization;Accept='application/json'} -TimeoutSec 15 -MaximumRedirection 0 -SkipHttpErrorCheck
        if ($merchant.StatusCode -in 401,403) { $result.status='MERCHANT_SCOPE_OR_GOID_REJECTED'; return [pscustomobject]$result }
        if ($merchant.StatusCode -eq 404) { $result.status='MERCHANT_NOT_AVAILABLE_FOR_CONFIGURED_GOID'; return [pscustomobject]$result }
        if ($merchant.StatusCode -ne 200) { $result.status='MERCHANT_SERVICE_UNAVAILABLE'; return [pscustomobject]$result }
        if ($merchant.Content.Length -gt 65536) { $result.status='INVALID_MERCHANT_RESPONSE'; return [pscustomobject]$result }
        $instruments = $merchant.Content | ConvertFrom-Json -ErrorAction Stop -NoEnumerate
        if ($instruments -isnot [pscustomobject] -and $instruments -isnot [array]) { $result.status='INVALID_MERCHANT_RESPONSE'; return [pscustomobject]$result }
        $result.merchant='PASS'; $result.status='PASS_NON_FINANCIAL_SANDBOX_PREFLIGHT'
    } catch {
        $result.status = if ($result.tls -eq 'NOT_RUN') { 'NETWORK_TLS_OR_PROTECTED_CONFIGURATION_FAILURE' } else { 'INVALID_OR_UNAVAILABLE_SANDBOX_RESPONSE' }
    } finally {
        $basic=$null; $token=$null; $authorization=$null; $oauth=$null; $merchant=$null
    }
    [pscustomobject]$result
}

if ($MyInvocation.InvocationName -ne '.') {
    $result = Invoke-GoPaySandboxPreflight $SecretFile
    $result | ConvertTo-Json -Compress
    if ($result.status -eq 'PASS_NON_FINANCIAL_SANDBOX_PREFLIGHT') { exit 0 }
    if ($result.status -eq 'BLOCKED_EXTERNAL_CREDENTIALS') { exit 2 }
    exit 1
}
