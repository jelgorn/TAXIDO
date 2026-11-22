param([string]$Serial = 'emulator-5554', [switch]$Headed)
$ErrorActionPreference = 'Stop'
if ($Serial -notmatch '^emulator-[0-9]+$') { throw 'D1-TECH accepts only an isolated emulator serial' }
if ((& adb -s $Serial emu avd name | Select-Object -First 1) -cne 'TAXIDO_API_37') { throw 'Boot the dedicated TAXIDO_API_37 emulator first.' }
$repo = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$output = Join-Path $repo '.cache/d1'
New-Item -ItemType Directory -Force $output | Out-Null
# Refuse inherited provider/DB configuration before starting any application.
if (Get-ChildItem Env: | Where-Object { $_.Name -match '^(TAXIDO_|SPRING_|GOOGLE_APPLICATION_CREDENTIALS$)' -and $_.Value }) { throw 'Use a clean process without inherited application/provider configuration' }
$properties = Get-Content (Join-Path $repo 'mobile/driver-android/local.properties')
if (!($properties -contains 'taxido.debug.baseUrl=http://127.0.0.1:18130')) { throw 'Exact D1 loopback debug origin required' }
if ($properties | Where-Object { $_ -match '^\s*taxido\.(debug|release)\.(navigation\.apiKey|firebase\.(appId|apiKey|projectId|senderId))\s*=\s*\S' }) { throw 'D1-TECH requires empty live Android provider configuration' }
if ((& node --version) -notmatch '^v24\.') { throw 'Use the locked Node 24 runtime on PATH' }
& docker info --format '{{.ServerVersion}}' *> (Join-Path $output 'docker-version.txt')
if ($LASTEXITCODE) { throw 'Docker Linux engine required' }
if (((& adb -s $Serial shell getprop ro.build.version.sdk) -join '').Trim() -ne '37') { throw 'Boot an isolated API37 emulator first' }
foreach ($port in @(18130,18131,4192)) {
    if (Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue) { throw 'A D1 port is already occupied; leave the existing process untouched' }
}
$previousEnvironment=@{}
foreach ($name in @('JAVA_TOOL_OPTIONS','ANDROID_HOME','GRADLE_USER_HOME')) { $previousEnvironment[$name]=[Environment]::GetEnvironmentVariable($name,'Process') }
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Android'
$env:ANDROID_HOME='C:\Android\Sdk'
$env:GRADLE_USER_HOME='C:\Android\Gradle\user-home'
$env:TAXIDO_D1_TECH='yes'
$fixtureProcess=$null; $browserProcess=$null; $fixture=$null
try {
    Push-Location (Join-Path $repo 'web')
    try {
        & npm.cmd run build *> (Join-Path $output 'web-build.log')
        if ($LASTEXITCODE) { throw 'D1 web build failed' }
    } finally { Pop-Location }
    Push-Location (Join-Path $repo 'backend')
    try {
        & 'C:\Program Files\Git\bin\sh.exe' mvnw -B -ntp test-compile dependency:build-classpath '-Dmdep.includeScope=test' '-Dmdep.outputFile=target/d1-classpath.txt' *> (Join-Path $output 'fixture-compile.log')
        if ($LASTEXITCODE) { throw 'D1 fixture compilation failed' }
    } finally { Pop-Location }
    # Build before publishing readiness, so the two UI clients have the full offer window.
    & (Join-Path $repo 'mobile/driver-android/gradlew.bat') -p (Join-Path $repo 'mobile/driver-android') :app:assembleDebug :app:assembleDebugAndroidTest *> (Join-Path $output 'prebuild.log')
    if ($LASTEXITCODE) { throw 'D1 Android assembly failed' }
    foreach ($name in @('device-fixture.json','server-results.json','customer-results.json','device-results.json','browser-results.json')) {
        $ownedFile=Join-Path $output $name
        if (Test-Path -LiteralPath $ownedFile) { Remove-Item -LiteralPath $ownedFile }
    }
    $started=[DateTime]::UtcNow
    $started.ToString('O') | Set-Content (Join-Path $output 'started-at.txt')
    $classpath=(Join-Path $repo 'backend/target/test-classes')+';'+(Join-Path $repo 'backend/target/classes')+';'+(Get-Content (Join-Path $repo 'backend/target/d1-classpath.txt') -Raw).Trim()
    $fixtureProcess=Start-Process java -ArgumentList @('-Xmx512m','-cp',('"'+$classpath+'"'),'eu.taxido.backend.D1IntegratedDeviceFixture') -WorkingDirectory (Join-Path $repo 'backend') -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $output 'fixture.log') -RedirectStandardError (Join-Path $output 'fixture-error.log')
    $manifest=Join-Path $output 'device-fixture.json'
    $deadline=[DateTime]::UtcNow.AddMinutes(3)
    while (!(Test-Path $manifest)) {
        if ($fixtureProcess.HasExited -or [DateTime]::UtcNow -gt $deadline) { throw 'D1 fixture did not become ready; inspect private logs' }
        Start-Sleep -Milliseconds 500
    }
    $fixture=Get-Content $manifest -Raw | ConvertFrom-Json
    $browserArguments=@('node_modules/@playwright/test/cli.js','test','--config=playwright.d1.config.ts')
    if ($Headed) { $browserArguments+='--headed' }
    $browserProcess=Start-Process node -ArgumentList $browserArguments -WorkingDirectory (Join-Path $repo 'web') -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $output 'browser.log') -RedirectStandardError (Join-Path $output 'browser-error.log')
    & (Join-Path $repo 'mobile/driver-android/scripts/Run-D1DeviceGate.ps1') -FixtureFile $manifest -Serial $Serial
    if (!$browserProcess.WaitForExit(60000)) { throw 'D1 customer history verification timed out' }
    if ($browserProcess.ExitCode -ne 0) { throw 'D1 customer UI failed; inspect private logs' }
    foreach ($name in @('customer-results.json','device-results.json')) {
        if ((Get-Content (Join-Path $output $name) -Raw | ConvertFrom-Json).status -ne 'PASS') { throw 'D1 client evidence incomplete' }
    }
    Write-Output 'D1 cross-client PASS: real React + Android + Spring + PostgreSQL; local providers only'
} finally {
    if ($fixture) { Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:18131/shutdown' -Headers @{Authorization="Bearer $($fixture.controlKey)"} | Out-Null }
    foreach ($process in @($browserProcess,$fixtureProcess)) {
        if ($process) {
            if (!$process.HasExited -and !$process.WaitForExit(30000)) {
                # Include only descendants of our own process (Playwright's static server/browser).
                & taskkill.exe /PID $process.Id /T /F *> $null
            }
            $process.Dispose()
        }
    }
    Remove-Item Env:TAXIDO_D1_TECH -ErrorAction SilentlyContinue
    foreach ($name in $previousEnvironment.Keys) { [Environment]::SetEnvironmentVariable($name,$previousEnvironment[$name],'Process') }
}
