param(
    [switch]$ConfirmIsolated,
    [switch]$WebSecurity,
    [switch]$FullAppE2e,
    [switch]$PublicRideOptions,
    [switch]$RideHandoff,
    [switch]$BookingCreation,
    [switch]$BookingLifecycle,
    [switch]$DemoPayments,
    [switch]$AutomaticRide,
    [switch]$FullDemo,
    [switch]$Interactive,
    [string]$PersistentDirectory,
    [string]$GoogleConfig,
    [switch]$WebOnly,
    [switch]$DriverDemoMap,
    [string]$CommissionRate,
    [string]$Serial = 'emulator-5554',
    [Parameter(Mandatory)][string]$PrivateDirectory,
    [Parameter(Mandatory)][string]$Node,
    [Parameter(Mandatory)][string]$Nginx,
    [string]$OpenSsl = 'C:\Program Files\Git\usr\bin\openssl.exe'
)
$ErrorActionPreference = 'Stop'
if ($WebSecurity -and ($FullAppE2e -or $PublicRideOptions -or $RideHandoff -or $BookingCreation -or $BookingLifecycle -or $DemoPayments -or $AutomaticRide -or $FullDemo -or $Interactive -or $PersistentDirectory -or $GoogleConfig -or $WebOnly -or $DriverDemoMap)) {
    throw 'WebSecurity is an isolated read/pricing gate; do not combine it with other modes.'
}
if ($FullAppE2e -and ($WebSecurity -or $PublicRideOptions -or $RideHandoff -or $BookingCreation -or $BookingLifecycle -or $DemoPayments -or $AutomaticRide -or $FullDemo -or $Interactive -or $PersistentDirectory -or $GoogleConfig -or $WebOnly -or $DriverDemoMap)) {
    throw 'FullAppE2e is a dedicated disposable controlled-CARD gate; other modes are forbidden.'
}
if ($DemoPayments -or $AutomaticRide -or ($FullDemo -and !$Interactive)) {
    throw 'Synthetic payment gates are retired. Real GoPay Sandbox E2E is NOT_RUN pending merchant v3 confirmation and a durable lifecycle.'
}
if ($DriverDemoMap -and (!$WebOnly -or $Serial -ne 'emulator-5554')) { throw 'Driver demo map requires the persistent web runner and emulator-5554.' }
if ($WebOnly -and (!$GoogleConfig -or !$PersistentDirectory -or !$FullDemo -or !$Interactive)) { throw 'Web-only Google requires explicit interactive persistent Local Demo.' }
if ($GoogleConfig -and (!$PersistentDirectory -or !$FullDemo -or !$Interactive)) {
    throw 'Google activation is limited to explicit interactive persistent Local Demo.'
}
if ($PersistentDirectory -and (!$FullDemo -or $env:TAXIDO_PERSISTENT_DEMO -ne 'confirm-persistent-local-demo')) {
    throw 'Start the persistent database through Run-LocalDemo.ps1.'
}
. (Join-Path $PSScriptRoot '../../backend/demo/DemoHostGuards.ps1')
if ($PersistentDirectory) {
    . (Join-Path $PSScriptRoot '../../backend/demo/Assert-DemoPrivatePath.ps1')
    $PersistentDirectory = [IO.Path]::GetFullPath($PersistentDirectory)
    if (!$env:TAXIDO_LOCAL_DEMO_PRIVATE -or $PersistentDirectory -ine [IO.Path]::GetFullPath($env:TAXIDO_LOCAL_DEMO_PRIVATE)) {
        throw 'Persistent directory does not match the Java fixture directory.'
    }
    Assert-DemoPrivatePath $PersistentDirectory
    foreach ($file in 'database.env','accounts.json') { Assert-DemoPrivatePath (Join-Path $PersistentDirectory $file) }
    $persistentDocker = Get-DemoDockerArguments $PersistentDirectory
    if ($GoogleConfig) {
        . (Join-Path $PSScriptRoot '../../backend/demo/Read-GoogleDemoConfig.ps1')
        $google = Read-GoogleDemoConfig $GoogleConfig -WebOnly:$WebOnly
        if ($DriverDemoMap -and $google.credentialMode -cne 'MAPS_DEMO') { throw 'DriverDemoMap requires a Maps Demo Key configuration.' }
    }
}
if ($Interactive -and !$FullDemo) { throw '-Interactive requires -FullDemo.' }
if ($FullDemo) {
    if ($CommissionRate -notmatch '^(0(\.[0-9]{1,8})?|1(\.0{1,8})?)$') {
        throw 'Provide an explicit synthetic -CommissionRate between 0 and 1 (up to 8 decimals).'
    }
    $BookingLifecycle = $true
}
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
    if (Get-DemoListeningPort $port) { throw "Stop existing process on port $port first; never share a dev/build tree." }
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
$keys += @('TAXIDO_NEXT_AUTOMATIC_RIDE', 'TAXIDO_GATE_AVD')
$keys += @('TAXIDO_NEXT_FULL_DEMO', 'TAXIDO_NEXT_DEMO_RATE')
$keys += @('TAXIDO_ROUTING_PROVIDER','TAXIDO_GOOGLE_ROUTES_API_KEY','TAXIDO_GOOGLE_ROUTES_COVERAGE_FILE','TAXIDO_LOCAL_GOOGLE_DEMO','NEXT_PUBLIC_LOCAL_DEMO')
$keys += 'TAXIDO_DEMO_DRIVER_MAP'
$keys += 'TAXIDO_NEXT_WEB_SECURITY'
$keys += 'TAXIDO_FULL_APP_E2E'
foreach ($key in $keys) { $saved[$key] = [Environment]::GetEnvironmentVariable($key, 'Process') }
$spring = $null; $next = $null; $nginxProcess = $null
$sharedIdentity = $null
$mapReverse = @{}
$mapBoot = $null
function Wait-Ready([scriptblock]$Check, [Diagnostics.Process]$Process) {
    for ($attempt=0; $attempt -lt 180; $attempt++) {
        if (& $Check) { return }
        if ($Process.HasExited) { throw 'Fixture process exited; inspect protected logs.' }
        Start-Sleep -Seconds 1
    }
    throw 'Timed out waiting for isolated fixture.'
}
try {
    if ($FullDemo -or $FullAppE2e) { $env:TAXIDO_GATE_AVD = 'TAXIDO_API_37' }
    $env:TAXIDO_WEB_PREVIEW = 'false'
    $env:TAXIDO_LOCAL_GOOGLE_DEMO = if ($GoogleConfig) { 'confirm-local-google-demo' } else { $null }
    $env:TAXIDO_DEMO_DRIVER_MAP = if ($DriverDemoMap) { 'true' } else { $null }
    $env:TAXIDO_ROUTING_PROVIDER = if ($GoogleConfig) { 'GOOGLE' } else { 'DISABLED' }
    $env:TAXIDO_GOOGLE_ROUTES_API_KEY = $null
    $env:TAXIDO_GOOGLE_ROUTES_COVERAGE_FILE = if ($GoogleConfig) { $google.coverageFile } else { $null }
    $env:NEXT_PUBLIC_LOCAL_DEMO = if ($FullDemo) { 'true' } else { $null }
    $env:TAXIDO_NEXT_AUTOMATIC_RIDE = if ($AutomaticRide) { 'yes' } else { $null }
    $env:TAXIDO_NEXT_FULL_DEMO = if ($FullDemo) { if ($Interactive) { 'interactive' } else { 'yes' } } else { $null }
    $env:TAXIDO_NEXT_DEMO_RATE = if ($FullDemo) { $CommissionRate } else { $null }
    $env:TAXIDO_NEXT_DEMO_PAYMENTS = $null
    $env:TAXIDO_NEXT_BOOKING_LIFECYCLE = if ($BookingLifecycle) { 'yes' } else { $null }
    $env:TAXIDO_NEXT_AUTH_FIXTURE = 'yes'; $env:TAXIDO_NEXT_AUTH_HTTPS = 'yes'
    $env:TAXIDO_NEXT_WEB_SECURITY = if ($WebSecurity) { 'yes' } else { $null }
    $env:TAXIDO_FULL_APP_E2E = if ($FullAppE2e) { 'confirm-isolated-controlled-card-only' } else { $null }
    $env:TAXIDO_NEXT_PUBLIC_RIDES = if ($PublicRideOptions) { 'yes' } else { $null }
    $env:TAXIDO_NEXT_AUTH_READY = $ready; $env:TAXIDO_NEXT_AUTH_PRIVATE = $privatePath
    & $OpenSsl req -x509 -newkey rsa:2048 -nodes -keyout (Join-Path $privatePath 'key.pem') -out (Join-Path $privatePath 'cert.pem') -days 2 -subj '/CN=127.0.0.1' -addext 'subjectAltName=IP:127.0.0.1' 2> (Join-Path $privatePath 'openssl.log')
    if ($LASTEXITCODE) { throw 'Test-only certificate creation failed.' }
    Push-Location $backend
    try {
        & .\mvnw.cmd -q -DskipTests test-compile dependency:build-classpath '-Dmdep.outputFile=target/next-auth-classpath.txt' *> (Join-Path $privatePath 'compile.log')
        if ($LASTEXITCODE) { throw 'Test fixture compilation failed.' }
        $classpath = 'target/test-classes;target/classes;' + (Get-Content target/next-auth-classpath.txt -Raw).Trim()
        $entry = if ($FullAppE2e) { 'eu.taxido.backend.FullAppE2eFixture' } elseif ($WebSecurity) { 'eu.taxido.backend.WebSecurityBrowserFixture' } elseif ($PersistentDirectory) { 'eu.taxido.backend.PersistentLocalDemo' } else { 'eu.taxido.backend.NextAuthBrowserFixture' }
        $env:TAXIDO_GOOGLE_ROUTES_API_KEY = if ($GoogleConfig) { $google.routesApiKey } else { $null }
        $spring = Start-Process java -ArgumentList @("-Djdk.net.unixdomain.tmpdir=$privatePath", '-cp', "`"$classpath`"", $entry) -WorkingDirectory $backend -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $privatePath 'spring.log') -RedirectStandardError (Join-Path $privatePath 'spring-error.log')
        $env:TAXIDO_GOOGLE_ROUTES_API_KEY = $null
    } finally { Pop-Location }
    Wait-Ready { Test-Path $ready } $spring
    if ($FullDemo -or $FullAppE2e) {
        if ($PersistentDirectory) { Assert-DemoPrivatePath $privatePath; Assert-DemoPrivatePath $ready }
        if ($FullDemo) {
            $fixture = Get-Content -LiteralPath $ready -Raw | ConvertFrom-Json
            $sharedIdentity = Invoke-RestMethod -Uri 'http://127.0.0.1:18161/demo01/identity' -Method Post -Headers @{'X-Fixture-Key'=$fixture.controlKey}
            if ($sharedIdentity.springPid -ne $spring.Id -or $sharedIdentity.migration -ne 35) { throw 'Unexpected shared Spring identity or Flyway version.' }
        }
        # Next generates next-env.d.ts and route types. Build the current source bytes away from the working tree.
        $web = Join-Path $privatePath 'web'
        foreach ($file in (& git -C $repo -c core.quotePath=false ls-files --cached --others --exclude-standard -- web)) {
            if ($file -notmatch '^web/' -or $file -match '(^|/)\.env') { continue }
            $source = Join-Path $repo $file
            if (!(Test-Path -LiteralPath $source -PathType Leaf)) { continue }
            $target = Join-Path $privatePath $file
            [IO.Directory]::CreateDirectory((Split-Path -Parent $target)) | Out-Null
            Copy-Item -LiteralPath $source -Destination $target
        }
        & robocopy (Join-Path $repo 'web/node_modules') (Join-Path $web 'node_modules') /E /XJ /NFL /NDL /NJH /NJS /NP *> (Join-Path $privatePath 'dependencies-copy.log')
        if ($LASTEXITCODE -ge 8) { throw 'Could not copy installed Next dependencies into the protected build directory.' }
        if ($GoogleConfig) {
            @{ enabled = $true; provider = 'google'; browserApiKey = $google.browserApiKey; mapId = $google.mapId; language = 'sk'; region = 'SK' } |
                ConvertTo-Json | Set-Content -LiteralPath (Join-Path $web 'public/map-config.json') -Encoding utf8NoBOM
        }
    }
    $env:NEXT_PUBLIC_BACKEND_ENABLED='true'; $env:TAXIDO_BACKEND_ORIGIN='http://127.0.0.1:18160'
    Push-Location $web
    try {
        if ($DriverDemoMap) {
            & $Node node_modules/esbuild/bin/esbuild src/features/route/DriverDemoMapPage.tsx --bundle --minify --jsx=automatic --outfile=public/driver-demo-map.js *> (Join-Path $privatePath 'driver-map-build.log')
            if ($LASTEXITCODE) { throw 'Local Driver map bundle failed.' }
        }
        & $Node node_modules/next/dist/bin/next build *> (Join-Path $privatePath 'build.log')
        if ($LASTEXITCODE) { throw 'Next production build failed.' }
        if ($FullDemo) {
            & $Node node_modules/typescript/bin/tsc --noEmit *> (Join-Path $privatePath 'typecheck.log')
            if ($LASTEXITCODE) { throw 'Next typecheck failed.' }
        }
        $next = Start-Process $Node -ArgumentList @('node_modules/next/dist/bin/next','start','--hostname','127.0.0.1','--port','3002') -WorkingDirectory $web -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $privatePath 'next.log') -RedirectStandardError (Join-Path $privatePath 'next-error.log')
    } finally { Pop-Location }
    Wait-Ready { Get-DemoListeningPort 3002 } $next
    $edge = Get-Content (Join-Path $PSScriptRoot 'nginx-next.conf.example') -Raw
    if ($GoogleConfig) {
        # Restricted browser keys need an origin Referer on cross-origin Google requests.
        $edge = $edge.Replace('Referrer-Policy same-origin','Referrer-Policy strict-origin-when-cross-origin')
    }
    $edge = $edge.Replace('staging.invalid','127.0.0.1').Replace('https://127.0.0.1','https://127.0.0.1:8443')
    $edge = $edge.Replace('listen 80 default_server','listen 127.0.0.1:8088 default_server').Replace('listen 443 ssl default_server','listen 127.0.0.1:8443 ssl default_server')
    $edge = $edge.Replace('http://127.0.0.1:3001','http://127.0.0.1:3002').Replace('/etc/taxido-staging/tls/fullchain.pem', $prefix+'cert.pem').Replace('/etc/taxido-staging/tls/privkey.pem', $prefix+'key.pem')
    $edge = $edge.Replace('/var/log/nginx/taxido-next-access.log',$prefix+'access.log').Replace('/dev/null',$prefix+'errors.log')
    [IO.File]::WriteAllText((Join-Path $privatePath 'nginx.conf'), "pid nginx.pid;`nerror_log logs/startup.log emerg;`nevents {}`nhttp {`n$edge`n}")
    & $Nginx -p $prefix -c nginx.conf -t
    if ($LASTEXITCODE) { throw 'nginx syntax validation failed.' }
    $nginxProcess = Start-Process $Nginx -ArgumentList @('-p',$prefix,'-c','nginx.conf') -WorkingDirectory $privatePath -WindowStyle Hidden -PassThru
    for ($attempt=0; $attempt -lt 20; $attempt++) {
        if (Get-DemoListeningPort 8443) { break }
        Start-Sleep -Seconds 1
    }
    if ($WebOnly) {
        if ($DriverDemoMap) {
            foreach ($name in 'ADB_SERVER_SOCKET','ANDROID_ADB_SERVER_ADDRESS','ANDROID_ADB_SERVER_PORT','ADB_SERVER_PORT') {
                if ([Environment]::GetEnvironmentVariable($name,'Process')) { throw 'Custom ADB servers are forbidden.' }
            }
            $adb = (Get-Command adb -CommandType Application).Source
            if ((& $adb -s $Serial emu avd name | Select-Object -First 1) -ne 'TAXIDO_API_37' -or
                (& $adb -s $Serial shell getprop ro.build.version.sdk) -ne '37' -or
                (& $adb -s $Serial shell getprop sys.boot_completed) -ne '1') { throw 'Start the preserved TAXIDO_API_37 emulator first.' }
            $mapBoot = (& $adb -s $Serial shell cat /proc/sys/kernel/random/boot_id)
            if ($mapBoot -notmatch '^[0-9a-f-]{36}$') { throw 'Could not identify the emulator boot.' }
            $mapResources = Join-Path $privatePath 'android-map-res'
            $null = [IO.Directory]::CreateDirectory((Join-Path $mapResources 'raw'))
            $null = [IO.Directory]::CreateDirectory((Join-Path $mapResources 'xml'))
            $null = [IO.Directory]::CreateDirectory((Join-Path $mapResources 'values'))
            [IO.File]::WriteAllText((Join-Path $mapResources 'values/driver_demo_map.xml'), '<resources><bool name="driver_demo_map">true</bool></resources>')
            Copy-Item -LiteralPath (Join-Path $privatePath 'cert.pem') -Destination (Join-Path $mapResources 'raw/driver_demo_certificate.pem')
            Copy-Item -LiteralPath (Join-Path $repo 'mobile/driver-android/demo/driver_demo_network_security_config.xml') -Destination (Join-Path $mapResources 'xml')
            foreach ($binding in @(@('tcp:8443','tcp:8443'), @('tcp:18130','tcp:18160'))) {
                $devicePort,$hostPort = $binding
                $existing = @(& $adb -s $Serial reverse --list | Where-Object { ($_ -split '\s+')[-2] -eq $devicePort })
                if ($existing) {
                    if ($existing.Count -ne 1 -or ($existing[0] -split '\s+')[-1] -ne $hostPort) { throw 'Conflicting emulator reverse mapping.' }
                    continue
                }
                & $adb -s $Serial reverse --no-rebind $devicePort $hostPort
                if ($LASTEXITCODE) { throw 'Could not establish the local demo reverse mapping.' }
                $mapReverse[$devicePort] = $hostPort
            }
            Write-Output "PERSISTENT_LOCAL_GOOGLE_DRIVER_MAP_READY resources=$mapResources"
        } else { Write-Output 'PERSISTENT_LOCAL_GOOGLE_WEB_READY (Android not started)' }
        $deadline = [DateTime]::UtcNow.AddMinutes(110)
        while (!(Test-Path -LiteralPath (Join-Path $privatePath 'stop-demo')) -and [DateTime]::UtcNow -lt $deadline) {
            if ($spring.HasExited -or $next.HasExited -or $nginxProcess.HasExited) { throw 'An owned web-only demo process exited.' }
            Start-Sleep -Seconds 1
        }
    } elseif ($FullAppE2e) {
        & python -B (Join-Path $repo 'mobile/driver-android/scripts/run_integration_gate.py') --gate fullapp --serial $Serial --fixture-file $ready --demo-node $Node --demo-web $web
        if ($LASTEXITCODE) { throw 'Shared controlled CARD browser/Driver E2E failed.' }
        Write-Output 'FULL_APP_E2E_01_PASS (controlled authorization only; no live GoPay or capture)'
    } elseif ($FullDemo) {
        $deviceArgs = @('-B', (Join-Path $repo 'mobile/driver-android/scripts/run_integration_gate.py'), '--gate', 'demo01',
                        '--serial', $Serial, '--fixture-file', $ready, '--demo-node', $Node, '--demo-web', $web)
        if ($Interactive) { $deviceArgs += '--interactive' }
        if ($GoogleConfig) { $deviceArgs += '--google-navigation' }
        if ($Interactive -and $PersistentDirectory) {
            $deviceArgs += @('--persistent-userdata',(Join-Path $PersistentDirectory 'android-TAXIDO_API_37'))
        }
        & python @deviceArgs
        if ($LASTEXITCODE) { throw 'Shared browser/Driver demo failed.' }
    } else {
      Push-Location $web
      try {
        $browserConfig = if ($WebSecurity) { 'playwright.security.config.ts' } elseif ($BookingCreation) { 'playwright.booking-create.config.ts' } elseif ($RideHandoff) { 'playwright.ride-handoff.config.ts' } elseif ($PublicRideOptions) { 'playwright.public-rides.config.ts' } else { 'playwright.https-auth.config.ts' }
        if ($AutomaticRide) { & $Node node_modules/@playwright/test/cli.js test --config $browserConfig --grep 'REAL AUTOMATIC' }
        elseif ($DemoPayments) { & $Node node_modules/@playwright/test/cli.js test --config $browserConfig --grep 'REAL DEMO' }
        elseif ($BookingCreation) { & $Node node_modules/@playwright/test/cli.js test --config $browserConfig --grep-invert 'REAL DEMO' }
        else { & $Node node_modules/@playwright/test/cli.js test --config $browserConfig }
        if ($LASTEXITCODE) { throw 'HTTPS browser gate failed.' }
      } finally { Pop-Location }
      $marker = if ($WebSecurity) { 'HTTPS_WEB_SECURITY_SPRING_READ_PRICING_PASS' } elseif ($BookingCreation) { 'HTTPS_BOOKING_CREATE_SPRING_E2E_PASS' } elseif ($RideHandoff) { 'HTTPS_RIDE_HANDOFF_SPRING_E2E_PASS' } elseif ($PublicRideOptions) { 'HTTPS_PUBLIC_RIDES_SPRING_E2E_PASS' } else { 'HTTPS_NEXT_SPRING_E2E_PASS' }
      Write-Output "$marker (self-signed test cert; public PKI not verified)"
    }
} finally {
    if ($mapReverse.Count -and (& $adb -s $Serial shell cat /proc/sys/kernel/random/boot_id 2>$null) -eq $mapBoot) {
        foreach ($devicePort in $mapReverse.Keys) {
            $hostPort = $mapReverse[$devicePort]
            if (@(& $adb -s $Serial reverse --list | Where-Object { $_ -match "\s$($devicePort)\s$($hostPort)\s*$" }).Count -eq 1) {
                & $adb -s $Serial reverse --remove $devicePort
            }
        }
    }
    if ($nginxProcess) { & $Nginx -p $prefix -c nginx.conf -s quit }
    if (Test-Path $ready) {
        try {
            if ($PersistentDirectory) { Assert-DemoPrivatePath $privatePath; Assert-DemoPrivatePath $ready }
            $fixture = Get-Content -LiteralPath $ready -Raw | ConvertFrom-Json
            $stopHeaders = if ($FullAppE2e) { @{'Authorization'=('Bearer ' + $fixture.controlKey)} } else { @{'X-Fixture-Key'=$fixture.controlKey} }
            Invoke-RestMethod -Uri ($fixture.control+'/stop') -Method Post -Headers $stopHeaders | Out-Null } catch { Write-Warning 'Graceful Spring stop failed; terminating only this runner process.' }
    }
    if ($spring -and !$spring.HasExited -and !$spring.WaitForExit(30000)) { $spring.Kill(); $spring.WaitForExit() }
    if ($next -and !$next.HasExited) { $next.Kill(); $next.WaitForExit() }
    foreach ($key in $keys) { [Environment]::SetEnvironmentVariable($key, $saved[$key], 'Process') }
    # Certificates, logs and failure artifacts remain ACL-protected for review; never stage them.
}
if ($WebSecurity -or $FullAppE2e) {
    if (!$spring -or $spring.ExitCode -ne 0 -or (Test-Path -LiteralPath $ready)) { throw 'WebSecurity fixture cleanup was not verified.' }
    if ($nginxProcess -and !$nginxProcess.WaitForExit(15000)) { throw 'Owned nginx process did not stop.' }
    foreach ($port in @(3002,8088,8443,18160,18161)) {
        if (Get-DemoListeningPort $port) { throw "WebSecurity loopback port $port is still listening." }
    }
    Write-Output 'WEB_SECURITY_SHARED_STACK_STOPPED'
}
if ($FullDemo) {
    $dbFilter = if ($PersistentDirectory) { 'name=^/taxido-persistent-demo-postgres-1$' } else { "id=$($sharedIdentity.postgresContainer)" }
    $remaining = & docker @persistentDocker ps -aq --filter $dbFilter
    $expectedDatabaseState = if ($PersistentDirectory) { [bool]$remaining } else { !$remaining }
    if ($LASTEXITCODE -ne 0 -or !$expectedDatabaseState -or $spring.ExitCode -ne 0 -or (Test-Path -LiteralPath $ready)) {
        throw 'Shared Spring/PostgreSQL fixture cleanup was not verified.'
    }
    if ($nginxProcess -and !$nginxProcess.WaitForExit(15000)) { throw 'Owned nginx process did not stop.' }
    foreach ($port in @(3002,8088,8443,18160,18161)) {
        for ($attempt=0; $attempt -lt 15 -and (Get-DemoListeningPort $port); $attempt++) {
            Start-Sleep -Seconds 1
        }
        if (Get-DemoListeningPort $port) { throw "Loopback port $port is still listening." }
    }
    if (!$PersistentDirectory) {
        Write-Output 'DEMO01_SHARED_STACK_STOPPED (Spring exit 0, PostgreSQL removed, loopback listeners stopped)'
    }
}
