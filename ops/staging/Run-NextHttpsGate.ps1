param(
    [switch]$ConfirmIsolated,
    [switch]$PublicRideOptions,
    [switch]$RideHandoff,
    [switch]$BookingCreation,
    [switch]$BookingLifecycle,
    [switch]$DemoPayments,
    [switch]$AutomaticRide,
    [Parameter(Mandatory)][string]$PrivateDirectory,
    [Parameter(Mandatory)][string]$Node,
    [Parameter(Mandatory)][string]$Nginx,
    [string]$OpenSsl = 'C:\Program Files\Git\usr\bin\openssl.exe'
)
$ErrorActionPreference = 'Stop'
if ($AutomaticRide) { $DemoPayments = $true }
if ($DemoPayments) { $BookingLifecycle = $true }
if ($BookingLifecycle) { $BookingCreation = $true; $PublicRideOptions = $true }
if (!$ConfirmIsolated) { throw 'Explicit -ConfirmIsolated required; no staging deployment is performed.' }
if ($RideHandoff -and !$PublicRideOptions) { throw '-RideHandoff requires the isolated -PublicRideOptions fixture.' }
if ($BookingCreation -and !$PublicRideOptions) { throw '-BookingCreation requires the isolated -PublicRideOptions fixture.' }
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$privatePath = [IO.Path]::GetFullPath($PrivateDirectory)
if ($privatePath.StartsWith($repo, [StringComparison]::OrdinalIgnoreCase) -or $privatePath.Replace('\','/') -notmatch '^[A-Za-z]:/[A-Za-z0-9_/.-]+$' -or (Test-Path $privatePath)) {
    throw 'Use a NEW ASCII private directory outside the repository.'
}
foreach ($binary in @($Node, $Nginx, $OpenSsl)) { if (!(Test-Path -LiteralPath $binary)) { throw 'Required local binary missing.' } }
if ((& $Node --version) -notmatch '^v24\.(1[5-9]|[2-9][0-9])\.') { throw 'Use Node 24.15+ (<25).' }
foreach ($port in @(3001,3002,8088,8443,18160,18161)) {
    if (Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue) { throw "Stop existing process on port $port first; never share a dev/build tree." }
}
New-Item -ItemType Directory -Path $privatePath | Out-Null
$taskUser = $env:USERDOMAIN + '\' + $env:USERNAME
& icacls $privatePath /inheritance:r /grant:r "${taskUser}:(OI)(CI)F" 'SYSTEM:(OI)(CI)F' | Out-Null
if ($LASTEXITCODE) { throw 'Private directory ACL failed.' }
New-Item -ItemType Directory -Path (Join-Path $privatePath 'logs') | Out-Null
New-Item -ItemType Directory -Path (Join-Path $privatePath 'temp') | Out-Null
$prefix = $privatePath.Replace('\','/') + '/'
$ready = Join-Path $privatePath 'ready.json'
$web = Join-Path $repo 'web'
$backend = Join-Path $repo 'backend'
$saved = @{}
$keys = @('TAXIDO_NEXT_AUTH_FIXTURE','TAXIDO_NEXT_AUTH_HTTPS','TAXIDO_NEXT_AUTH_READY','TAXIDO_NEXT_AUTH_PRIVATE','NEXT_PUBLIC_BACKEND_ENABLED','TAXIDO_BACKEND_ORIGIN','TAXIDO_NEXT_PUBLIC_RIDES','TAXIDO_NEXT_BOOKING_LIFECYCLE','TAXIDO_NEXT_DEMO_PAYMENTS','TAXIDO_WEB_PREVIEW')
$keys += 'TAXIDO_NEXT_AUTOMATIC_RIDE'
foreach ($key in $keys) { $saved[$key] = [Environment]::GetEnvironmentVariable($key, 'Process') }
$spring = $null; $next = $null; $nginxStarted = $false
function Wait-Ready([scriptblock]$Check, [Diagnostics.Process]$Process) {
    for ($attempt=0; $attempt -lt 180; $attempt++) {
        if (& $Check) { return }
        if ($Process.HasExited) { throw 'Fixture process exited; inspect protected logs.' }
        Start-Sleep -Seconds 1
    }
    throw 'Timed out waiting for isolated fixture.'
}
try {
    $env:TAXIDO_WEB_PREVIEW = 'false'
    $env:TAXIDO_NEXT_AUTOMATIC_RIDE = if ($AutomaticRide) { 'yes' } else { $null }
    $env:TAXIDO_NEXT_DEMO_PAYMENTS = if ($DemoPayments) { 'yes' } else { $null }
    $env:TAXIDO_NEXT_BOOKING_LIFECYCLE = if ($BookingLifecycle) { 'yes' } else { $null }
    $env:TAXIDO_NEXT_AUTH_FIXTURE = 'yes'; $env:TAXIDO_NEXT_AUTH_HTTPS = 'yes'
    $env:TAXIDO_NEXT_PUBLIC_RIDES = if ($PublicRideOptions) { 'yes' } else { $null }
    $env:TAXIDO_NEXT_AUTH_READY = $ready; $env:TAXIDO_NEXT_AUTH_PRIVATE = $privatePath
    & $OpenSsl req -x509 -newkey rsa:2048 -nodes -keyout (Join-Path $privatePath 'key.pem') -out (Join-Path $privatePath 'cert.pem') -days 2 -subj '/CN=127.0.0.1' -addext 'subjectAltName=IP:127.0.0.1' 2> (Join-Path $privatePath 'openssl.log')
    if ($LASTEXITCODE) { throw 'Test-only certificate creation failed.' }
    Push-Location $backend
    try {
        & .\mvnw.cmd -q -DskipTests test-compile dependency:build-classpath '-Dmdep.outputFile=target/next-auth-classpath.txt' *> (Join-Path $privatePath 'compile.log')
        if ($LASTEXITCODE) { throw 'Test fixture compilation failed.' }
        $classpath = 'target/test-classes;target/classes;' + (Get-Content target/next-auth-classpath.txt -Raw).Trim()
        $spring = Start-Process java -ArgumentList @("-Djdk.net.unixdomain.tmpdir=$privatePath", '-cp', "`"$classpath`"", 'eu.taxido.backend.NextAuthBrowserFixture') -WorkingDirectory $backend -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $privatePath 'spring.log') -RedirectStandardError (Join-Path $privatePath 'spring-error.log')
    } finally { Pop-Location }
    Wait-Ready { Test-Path $ready } $spring
    $env:NEXT_PUBLIC_BACKEND_ENABLED='true'; $env:TAXIDO_BACKEND_ORIGIN='http://127.0.0.1:18160'
    Push-Location $web
    try {
        & $Node node_modules/next/dist/bin/next build *> (Join-Path $privatePath 'build.log')
        if ($LASTEXITCODE) { throw 'Next production build failed.' }
        $next = Start-Process $Node -ArgumentList @('node_modules/next/dist/bin/next','start','--hostname','127.0.0.1','--port','3002') -WorkingDirectory $web -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $privatePath 'next.log') -RedirectStandardError (Join-Path $privatePath 'next-error.log')
    } finally { Pop-Location }
    Wait-Ready { Get-NetTCPConnection -LocalPort 3002 -State Listen -ErrorAction SilentlyContinue } $next
    $edge = Get-Content (Join-Path $PSScriptRoot 'nginx-next.conf.example') -Raw
    $edge = $edge.Replace('staging.invalid','127.0.0.1').Replace('https://127.0.0.1','https://127.0.0.1:8443')
    $edge = $edge.Replace('listen 80 default_server','listen 127.0.0.1:8088 default_server').Replace('listen 443 ssl default_server','listen 127.0.0.1:8443 ssl default_server')
    $edge = $edge.Replace('http://127.0.0.1:3001','http://127.0.0.1:3002').Replace('/etc/taxido-staging/tls/fullchain.pem', $prefix+'cert.pem').Replace('/etc/taxido-staging/tls/privkey.pem', $prefix+'key.pem')
    $edge = $edge.Replace('/var/log/nginx/taxido-next-access.log',$prefix+'access.log').Replace('/dev/null',$prefix+'errors.log')
    [IO.File]::WriteAllText((Join-Path $privatePath 'nginx.conf'), "pid nginx.pid;`nerror_log logs/startup.log emerg;`nevents {}`nhttp {`n$edge`n}")
    & $Nginx -p $prefix -c nginx.conf -t
    if ($LASTEXITCODE) { throw 'nginx syntax validation failed.' }
    Start-Process $Nginx -ArgumentList @('-p',$prefix,'-c','nginx.conf') -WorkingDirectory $privatePath -WindowStyle Hidden | Out-Null
    $nginxStarted=$true
    for ($attempt=0; $attempt -lt 20; $attempt++) {
        if (Get-NetTCPConnection -LocalPort 8443 -State Listen -ErrorAction SilentlyContinue) { break }
        Start-Sleep -Seconds 1
    }
    Push-Location $web
    try {
        $browserConfig = if ($BookingCreation) { 'playwright.booking-create.config.ts' } elseif ($RideHandoff) { 'playwright.ride-handoff.config.ts' } elseif ($PublicRideOptions) { 'playwright.public-rides.config.ts' } else { 'playwright.https-auth.config.ts' }
        if ($AutomaticRide) { & $Node node_modules/@playwright/test/cli.js test --config $browserConfig --grep 'REAL AUTOMATIC' }
        elseif ($DemoPayments) { & $Node node_modules/@playwright/test/cli.js test --config $browserConfig --grep 'REAL DEMO' }
        elseif ($BookingCreation) { & $Node node_modules/@playwright/test/cli.js test --config $browserConfig --grep-invert 'REAL DEMO' }
        else { & $Node node_modules/@playwright/test/cli.js test --config $browserConfig }
        if ($LASTEXITCODE) { throw 'HTTPS browser gate failed.' }
    } finally { Pop-Location }
    $marker = if ($BookingCreation) { 'HTTPS_BOOKING_CREATE_SPRING_E2E_PASS' } elseif ($RideHandoff) { 'HTTPS_RIDE_HANDOFF_SPRING_E2E_PASS' } elseif ($PublicRideOptions) { 'HTTPS_PUBLIC_RIDES_SPRING_E2E_PASS' } else { 'HTTPS_NEXT_SPRING_E2E_PASS' }
    Write-Output "$marker (self-signed test cert; public PKI not verified)"
} finally {
    if ($nginxStarted) { & $Nginx -p $prefix -c nginx.conf -s quit }
    if (Test-Path $ready) {
        $fixture = Get-Content $ready -Raw | ConvertFrom-Json
        try { Invoke-RestMethod -Uri ($fixture.control+'/stop') -Method Post -Headers @{'X-Fixture-Key'=$fixture.controlKey} | Out-Null } catch { Write-Warning 'Graceful Spring stop failed; terminating only this runner process.' }
    }
    if ($spring -and !$spring.HasExited -and !$spring.WaitForExit(30000)) { Stop-Process -Id $spring.Id }
    if ($next -and !$next.HasExited) { Stop-Process -Id $next.Id }
    foreach ($key in $keys) { [Environment]::SetEnvironmentVariable($key, $saved[$key], 'Process') }
    # Certificates, logs and failure artifacts remain ACL-protected for review; never stage them.
}
