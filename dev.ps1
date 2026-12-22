#requires -Version 7.0
[CmdletBinding()]
param([string]$DeviceSerial)

$ErrorActionPreference = 'Stop'
$backend = Join-Path $PSScriptRoot 'backend'
$web = Join-Path $PSScriptRoot 'web'
$original = @{}
$spring = $null
$next = $null

function Set-DevEnvironment([string]$Name, [string]$Value) {
    if (!$original.ContainsKey($Name)) {
        $original[$Name] = [Environment]::GetEnvironmentVariable($Name, 'Process')
    }
    [Environment]::SetEnvironmentVariable($Name, $Value, 'Process')
}

function Restore-DevEnvironment {
    foreach ($name in $original.Keys) {
        [Environment]::SetEnvironmentVariable($name, $original[$name], 'Process')
    }
    $original.Clear()
}

function Invoke-Checked([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE) { throw "$Program exited with code $LASTEXITCODE." }
}

try {
    Push-Location $backend
    try {
        foreach ($name in 'TAXIDO_GOPAY_PRODUCTION_GOID','TAXIDO_GOPAY_PRODUCTION_CLIENT_ID','TAXIDO_GOPAY_PRODUCTION_CLIENT_SECRET') {
            Set-DevEnvironment $name $null
        }
        foreach ($file in '.env', '.env.local') {
            if (Test-Path -LiteralPath $file) {
                try { $config = ConvertFrom-StringData (Get-Content -LiteralPath $file -Raw) }
                catch { throw "Invalid local configuration in $file." }
                foreach ($entry in $config.GetEnumerator()) {
                    if ($entry.Key -cmatch '^TAXIDO_[A-Z0-9_]+$' -and $entry.Key -cnotlike 'TAXIDO_GOPAY_PRODUCTION_*' -and $entry.Value) {
                        Set-DevEnvironment $entry.Key $entry.Value
                    }
                }
            }
        }
        if (Test-Path -LiteralPath '.env.routes-dev.local') {
            try { $routesConfig = ConvertFrom-StringData (Get-Content -LiteralPath '.env.routes-dev.local' -Raw) }
            catch { throw 'Invalid local configuration in .env.routes-dev.local.' }
            if (!$env:TAXIDO_POSTGIS_DB_VOLUME) {
                foreach ($name in 'TAXIDO_POSTGIS_DB_VOLUME','TAXIDO_DB_NAME','TAXIDO_DB_PORT','TAXIDO_HTTP_PORT') {
                    if ($routesConfig[$name]) { Set-DevEnvironment $name $routesConfig[$name] }
                }
            }
        }
        if (!$env:TAXIDO_DB_NAME) { Set-DevEnvironment TAXIDO_DB_NAME 'taxido_local' }
        if (!$env:TAXIDO_DB_PORT) { Set-DevEnvironment TAXIDO_DB_PORT '55432' }
        $port = if ($env:TAXIDO_HTTP_PORT) { [int]$env:TAXIDO_HTTP_PORT } else { 8081 }
        if ($env:TAXIDO_GOOGLE_ROUTES_API_KEY -cnotmatch '^[A-Za-z0-9_-]{20,200}$') {
            throw 'Set the restricted server Routes key in the ignored backend/.env.local.'
        }
        $webMap = Join-Path $web '.env.google-demo.json'
        if (!(Test-Path -LiteralPath $webMap -PathType Leaf)) {
            throw 'The existing browser Maps configuration is required in web/.env.google-demo.json.'
        }
        try { $browserKey = (Get-Content -LiteralPath $webMap -Raw | ConvertFrom-Json).browserApiKey }
        catch { throw 'Invalid browser Maps configuration in web/.env.google-demo.json.' }
        $serverKeys = @($env:TAXIDO_GOOGLE_ROUTES_API_KEY)
        if ($env:TAXIDO_DISPATCH_AUTOMATIC_APIKEY) { $serverKeys += $env:TAXIDO_DISPATCH_AUTOMATIC_APIKEY }
        if (!$browserKey -or $browserKey -cin $serverKeys) {
            throw 'The browser Maps key must be configured separately from the server Routes and Matrix keys.'
        }
        foreach ($app in 'customer-android','driver-android') {
            $properties = Join-Path $PSScriptRoot "mobile/$app/local.properties"
            if (!(Test-Path -LiteralPath $properties -PathType Leaf)) { continue }
            foreach ($line in Get-Content -LiteralPath $properties) {
                if ($line -match '^\s*taxido\.debug\.(google\.key|navigation\.apiKey)\s*[:=]\s*(\S+)\s*$' -and
                    ($Matches[2] -cin $serverKeys -or $Matches[2] -ceq $browserKey)) {
                    throw "Configure a separate restricted Android key for $app."
                }
            }
        }
        # Report which live Google services the Android debug builds will have (values are never printed).
        $customerProps = Join-Path $PSScriptRoot 'mobile/customer-android/local.properties'
        $driverProps = Join-Path $PSScriptRoot 'mobile/driver-android/local.properties'
        $customerReady = (Test-Path -LiteralPath $customerProps) -and
            (Get-Content -LiteralPath $customerProps) -match '^\s*taxido\.debug\.google\.enabled\s*[:=]\s*true\s*$' -and
            (Get-Content -LiteralPath $customerProps) -match '^\s*taxido\.debug\.google\.key\s*[:=]\s*\S+'
        $driverReady = (Test-Path -LiteralPath $driverProps) -and
            (Get-Content -LiteralPath $driverProps) -match '^\s*taxido\.debug\.navigation\.apiKey\s*[:=]\s*\S+'
        Write-Output ('Google: backend Routes/Matrix ON, web Maps ON, Customer Maps/Places ' + $(if ($customerReady) { 'ON' } else { 'OFF (set taxido.debug.google.enabled=true and taxido.debug.google.key in mobile/customer-android/local.properties)' }) +
            ', Driver Navigation ' + $(if ($driverReady) { 'ON' } else { 'OFF (set taxido.debug.navigation.apiKey in mobile/driver-android/local.properties)' }) + '.')
        if (!(Test-Path -LiteralPath (Join-Path $web 'node_modules/next/dist/bin/next') -PathType Leaf)) {
            throw 'Install the locked web dependencies with npm ci in web/.'
        }

        $context = & docker context show
        if ($LASTEXITCODE -or !$context) { throw 'Docker context is unavailable.' }
        $dockerEndpoint = & docker context inspect $context --format '{{.Endpoints.docker.Host}}'
        if ($LASTEXITCODE -or $dockerEndpoint -notmatch '^npipe:/{2,4}\./pipe/[^/]+$') {
            throw 'Run dev.ps1 with the local Docker Desktop context.'
        }
        Invoke-Checked docker @('--context',$context,'compose','--env-file','.env','up','-d','--wait')
        Invoke-Checked .\mvnw.cmd @('-B','-ntp','-Pmigration','flyway:migrate','flyway:validate')
        # Live ride tracking needs the database switch as well as TAXIDO_REALTIME_DELIVERY_ENABLED; local database only.
        Invoke-Checked docker @('--context',$context,'compose','--env-file','.env','exec','-T','postgres','sh','-c',
            'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -qc "UPDATE taxido.realtime_policy SET enabled=true"')
        Set-DevEnvironment TAXIDO_DB_ADMIN_PASSWORD $null
        Set-DevEnvironment TAXIDO_DB_MIGRATION_PASSWORD $null
        Invoke-Checked .\mvnw.cmd @('-B','-ntp','-DskipTests','package')

        if (!$env:TAXIDO_DISPATCH_AUTOMATIC_APIKEY) {
            Set-DevEnvironment TAXIDO_DISPATCH_AUTOMATIC_APIKEY $env:TAXIDO_GOOGLE_ROUTES_API_KEY
        }
        if (!$env:TAXIDO_VERIFICATION_HMAC_SECRET) {
            Set-DevEnvironment TAXIDO_VERIFICATION_HMAC_SECRET ([Convert]::ToBase64String(
                [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).TrimEnd('=').Replace('+','-').Replace('/','_'))
        }
        foreach ($name in 'TAXIDO_GOPAY_APPROVED_QUOTE_ID','TAXIDO_GOPAY_NATIVE_ADMISSION_FILE','TAXIDO_GOPAY_SCENARIO_A_JOURNAL','TAXIDO_GOPAY_SCENARIO_B_JOURNAL') {
            Set-DevEnvironment $name $null
        }
        $sandbox = [bool]($env:TAXIDO_GOPAY_RETURN_URL -and $env:TAXIDO_GOPAY_NOTIFICATION_URL)
        if ($sandbox -and !$env:TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET) {
            $credentials = Join-Path $env:LOCALAPPDATA 'TAXIDO/GoPaySandbox/credentials.clixml'
            if (Test-Path -LiteralPath $credentials) {
                . (Join-Path $PSScriptRoot 'ops/staging/Import-GoPaySandboxSecrets.ps1')
                foreach ($name in 'TAXIDO_GOPAY_SANDBOX_GOID','TAXIDO_GOPAY_SANDBOX_CLIENT_ID','TAXIDO_GOPAY_SANDBOX_CLIENT_SECRET') {
                    Set-DevEnvironment $name ([Environment]::GetEnvironmentVariable($name, 'Process'))
                }
                Import-GoPaySandboxSecrets $credentials
            }
        }
        Set-DevEnvironment TAXIDO_GOPAY_ENABLED ($sandbox.ToString().ToLowerInvariant())
        # The Android builds below use SSE, and ride tracking travels over it.
        if (!$env:TAXIDO_REALTIME_CURSOR_KEY) {
            $bytes = [byte[]]::new(32); [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
            Set-DevEnvironment TAXIDO_REALTIME_CURSOR_KEY ([Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+','-').Replace('/','_'))
        }
        Set-DevEnvironment TAXIDO_REALTIME_DELIVERY_ENABLED 'true'
        $spring = Start-Process java -ArgumentList @('-Djdk.httpclient.disableRetryConnect=true',
            '-Djdk.httpclient.enableAllMethodRetry=false','-jar','target/taxido-backend-0.1.0-SNAPSHOT.jar',
            '--spring.profiles.active=local','--server.address=127.0.0.1',"--server.port=$port",
            '--taxido.pricing.routing.provider=GOOGLE','--taxido.pricing.google-routes.isolated-test=false',
            '--taxido.dispatch.automatic.isolated-test=false','--taxido.dispatch.automatic.enabled=true',
            '--taxido.dispatch.automatic.worker-enabled=true','--taxido.dispatch.offers.enabled=true',
            '--taxido.dispatch.offers.worker-enabled=true','--taxido.bookings.search.enabled=true',
            '--taxido.bookings.search.worker-enabled=true','--taxido.bookings.search.timeout=PT10M',
            '--taxido.tracking.grant.enabled=true','--spring.datasource.hikari.maximum-pool-size=16','--taxido.pricing.public.enabled=true',
            '--taxido.pricing.public.verified-instance-count=1',
            '--taxido.payments.gopay.environment=SANDBOX',"--taxido.payments.gopay.checkout-enabled=$sandbox",
            "--taxido.payments.gopay.worker-enabled=$sandbox") -NoNewWindow -PassThru
    } finally { Pop-Location }

    $ready = $false
    for ($i = 0; $i -lt 60 -and !$spring.HasExited; $i++) {
        try {
            $ready = (Invoke-RestMethod "http://127.0.0.1:$port/actuator/health" -TimeoutSec 2).status -eq 'UP'
        } catch { }
        if ($ready) { break }
        Start-Sleep -Seconds 1
    }
    if (!$ready) { throw 'Local Spring did not become ready.' }

    # Give Next only its client configuration, even if this shell inherited dev credentials.
    Restore-DevEnvironment
    foreach ($item in Get-ChildItem Env:) {
        if ($item.Name -match '^(TAXIDO_|SPRING_|NEXT_PUBLIC_)') { Set-DevEnvironment $item.Name $null }
    }
    Set-DevEnvironment NEXT_PUBLIC_BACKEND_ENABLED 'true'
    Set-DevEnvironment TAXIDO_WEB_PREVIEW 'false'
    Set-DevEnvironment TAXIDO_BACKEND_ORIGIN "http://127.0.0.1:$port"
    Set-DevEnvironment TAXIDO_LOCAL_GOOGLE_MAPS 'true'
    if ($DeviceSerial) { Invoke-Checked adb @('-s',$DeviceSerial,'reverse',"tcp:${port}","tcp:${port}") }
    if ($DeviceSerial) {
        # Same live Google setup for both apps as for web: keys come from each app's ignored local.properties.
        $androidRoot = $PSScriptRoot
        $alias = 'C:/Android/Temp/taxido-ime-repo'
        if ($androidRoot -match '[^\x00-\x7F]' -and (Test-Path -LiteralPath $alias -PathType Container)) { $androidRoot = $alias }
        $env:ANDROID_SERIAL = $DeviceSerial
        if (!$env:GRADLE_USER_HOME -and (Test-Path -LiteralPath 'C:/Android/Gradle/user-home' -PathType Container)) {
            Set-DevEnvironment GRADLE_USER_HOME 'C:/Android/Gradle/user-home'
        }
        $gradleFlags = @{
            'customer-android' = @('-Ptaxido.uat.customerSse=true','-Ptaxido.uat.rideTracking=true')
            'driver-android' = @('-Ptaxido.uat.driverSse=true','-Ptaxido.uat.trackingGrant=true','-Ptaxido.uat.rideTracking=true')
        }
        foreach ($app in 'customer-android','driver-android') {
            Push-Location (Join-Path $androidRoot "mobile/$app")
            try { Invoke-Checked .\gradlew.bat (@('--console=plain') + $gradleFlags[$app] + @(':app:installDebug')) }
            finally { Pop-Location }
        }
        Set-DevEnvironment ANDROID_SERIAL $null
    }
    $next = Start-Process node -WorkingDirectory $web -ArgumentList @('node_modules/next/dist/bin/next','dev',
        '--hostname','127.0.0.1','--port','3001') -NoNewWindow -PassThru
    Write-Output 'TAXIDO web http://127.0.0.1:3001'
    if (!$sandbox) { Write-Output 'GoPay Sandbox is off until the existing HTTPS return and callback URLs are configured.' }
    while (!$spring.HasExited -and !$next.HasExited) { Start-Sleep -Seconds 1 }
    throw 'A local service exited. Check its output above.'
} finally {
    foreach ($process in $next, $spring) {
        if ($process -and !$process.HasExited) { Stop-Process -Id $process.Id }
    }
    Restore-DevEnvironment
}
