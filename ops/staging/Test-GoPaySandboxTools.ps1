$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Test-GoPaySandboxPreflight.ps1')
$names = @('TAXIDO_GOPAY_SANDBOX_GOID','TAXIDO_GOPAY_SANDBOX_CLIENT_ID','TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET','TAXIDO_GOPAY_ENVIRONMENT')
$saved = @{}; foreach ($name in $names) { $saved[$name]=[Environment]::GetEnvironmentVariable($name) }
$testRoot = Join-Path ([IO.Path]::GetTempPath()) ('taxido-gopay-secret-test-' + [guid]::NewGuid())
$script:requests=0; $script:oauthStatus=200; $script:merchantStatus=200; $script:scope='payment-all'
$script:expires=300; $script:merchantBody='{}'
function Invoke-WebRequest {
    param($Uri,$Method,$Headers,$ContentType,$Body,$TimeoutSec,$MaximumRedirection,[switch]$SkipHttpErrorCheck)
    $script:requests++
    if (!$Uri.StartsWith('https://gw.sandbox.gopay.com/api/',[StringComparison]::Ordinal) -or $MaximumRedirection -ne 0 -or $TimeoutSec -ne 15) { throw 'Unsafe preflight transport' }
    if ($Method -eq 'POST') {
        if ($Uri -cne 'https://gw.sandbox.gopay.com/api/oauth2/token' -or $Body -cne 'grant_type=client_credentials&scope=payment-all' -or !$Headers.Authorization.StartsWith('Basic ')) { throw 'Invalid OAuth request' }
        return @{StatusCode=$script:oauthStatus;Content=(@{access_token='controlled-test-token';token_type='bearer';expires_in=$script:expires;scope=$script:scope}|ConvertTo-Json -Compress)}
    }
    if ($Method -ne 'GET' -or $Uri -cne 'https://gw.sandbox.gopay.com/api/eshops/eshop/1234567890/payment-instruments?currency=EUR&lang=en' -or !$Headers.Authorization.StartsWith('Bearer ')) { throw 'Unexpected provider mutation or merchant query' }
    @{StatusCode=$script:merchantStatus;Content=$script:merchantBody}
}
try {
    $env:TAXIDO_GOPAY_SANDBOX_GOID='1234567890';$env:TAXIDO_GOPAY_SANDBOX_CLIENT_ID='controlled-test-client';$env:TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET='controlled-test-secret';$env:TAXIDO_GOPAY_ENVIRONMENT='SANDBOX'
    $result=Invoke-GoPaySandboxPreflight ''
    if ($result.status -ne 'PASS_NON_FINANCIAL_SANDBOX_PREFLIGHT' -or $result.preauthorization -ne 'NOT_PROVIDER_VERIFIED' -or $script:requests -ne 2) { throw 'Valid non-financial preflight failed' }
    $script:expires='300'
    if ((Invoke-GoPaySandboxPreflight '').status -ne 'INVALID_OAUTH_RESPONSE') { throw 'Malformed token expiry accepted' }
    $script:expires=300;$script:merchantBody='null'
    if ((Invoke-GoPaySandboxPreflight '').status -ne 'INVALID_MERCHANT_RESPONSE') { throw 'Null merchant response accepted' }
    $script:merchantBody='{}'
    foreach ($case in @(@(401,'OAUTH_CREDENTIALS_REJECTED_OR_ENVIRONMENT_MISMATCH'),@(403,'OAUTH_PERMISSION_DENIED'),@(503,'OAUTH_SERVICE_UNAVAILABLE'))) {
        $script:oauthStatus=$case[0];$script:requests=0
        if ((Invoke-GoPaySandboxPreflight '').status -ne $case[1] -or $script:requests -ne 1) { throw 'OAuth rejection classification failed' }
    }
    $script:oauthStatus=200;$script:scope='payment-create';$script:requests=0
    if ((Invoke-GoPaySandboxPreflight '').status -ne 'OAUTH_SCOPE_DENIED' -or $script:requests -ne 1) { throw 'Scope rejection failed' }
    $script:scope='payment-all';$script:merchantStatus=403
    if ((Invoke-GoPaySandboxPreflight '').status -ne 'MERCHANT_SCOPE_OR_GOID_REJECTED') { throw 'Merchant access rejection failed' }
    $env:TAXIDO_GOPAY_ENVIRONMENT='PRODUCTION';$script:requests=0
    if ((Invoke-GoPaySandboxPreflight '').status -ne 'BLOCKED_WRONG_ENVIRONMENT' -or $script:requests) { throw 'Production isolation failed' }
    $env:TAXIDO_GOPAY_ENVIRONMENT='SANDBOX';$env:TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET=''
    if ((Invoke-GoPaySandboxPreflight '').status -ne 'BLOCKED_EXTERNAL_CREDENTIALS' -or $script:requests) { throw 'Missing-credentials guard failed' }
    $null=New-Item -ItemType Directory -Path $testRoot
    $protected=[ordered]@{}
    foreach ($name in $names[0..2]) { $protected[$name]=ConvertTo-SecureString ('controlled-test-' + $name) -AsPlainText -Force }
    $path=Join-Path $testRoot 'credentials.clixml';Export-Clixml -LiteralPath $path -InputObject $protected
    Import-GoPaySandboxSecrets $path
    if ($env:TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET -cne 'controlled-test-TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET' -or (Get-Content -LiteralPath $path -Raw).Contains('controlled-test-')) { throw 'DPAPI roundtrip or encrypted persistence failed' }
    $rejected=$false
    try { Import-GoPaySandboxSecrets (Join-Path $PSScriptRoot 'not-a-secret.clixml') } catch { $rejected=$true }
    if (!$rejected) { throw 'Repository credential-file rejection failed' }
    Write-Output 'PASS: 12 Sandbox credential/preflight checks; controlled HTTP only'
} finally {
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name,$saved[$name],'Process') }
    if (Test-Path -LiteralPath $testRoot) {
        $resolved=[IO.Path]::GetFullPath($testRoot)
        if (!$resolved.StartsWith([IO.Path]::GetFullPath([IO.Path]::GetTempPath()),[StringComparison]::OrdinalIgnoreCase) -or [IO.Path]::GetFileName($resolved) -notlike 'taxido-gopay-secret-test-*') { throw 'Unsafe temporary cleanup target' }
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
