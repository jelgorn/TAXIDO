param([string]$Serial = 'emulator-5554')
$ErrorActionPreference = 'Stop'
if ($Serial -notmatch '^emulator-[0-9]+$') { throw 'I24 requires an isolated emulator' }
$android = Split-Path $PSScriptRoot -Parent
$repo = Split-Path (Split-Path $android -Parent) -Parent
$output = Join-Path $repo '.cache/i24/route'
New-Item -ItemType Directory -Force $output | Out-Null
if (Get-ChildItem Env: | Where-Object { $_.Name -match '^(TAXIDO_|SPRING_|GOOGLE_APPLICATION_CREDENTIALS$)' -and $_.Value }) { throw 'Use a clean process without application/provider configuration' }
$properties = Get-Content (Join-Path $android 'local.properties')
if (!($properties -contains 'taxido.debug.baseUrl=http://127.0.0.1:18140')) { throw 'Exact isolated Customer URL required' }
if ($properties | Where-Object { $_ -match '^\s*taxido\.(debug|release)\.google\.(key\s*=\s*\S|enabled\s*=\s*true)' }) { throw 'I24 technical gate requires disabled Google configuration' }
function Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments)
    $result = & adb.exe -s $Serial @Arguments 2>&1
    if ($LASTEXITCODE) { throw 'I24 ADB command failed (private diagnostics)' }
    return $result
}
function Instrument([string]$Method, [string]$Name) {
    $result = Adb @('shell','am','instrument','-w','-e','i24Live','yes','-e','class',"eu.taxido.customer.RouteE2eDeviceTest#$Method",'eu.taxido.customer.debug.test/androidx.test.runner.AndroidJUnitRunner')
    $result | Set-Content (Join-Path $output $Name)
    if (!(($result -join "`n").Contains('OK (1 test)'))) { throw 'I24 instrumentation failed; inspect private stage output' }
}
foreach ($port in @(18140,18141)) { if (Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue) { throw 'I24 port occupied; leave existing process untouched' } }
$process = $null; $fixture = $null
$saved = @{}
foreach ($name in @('JAVA_TOOL_OPTIONS','GRADLE_USER_HOME','TAXIDO_D1_TECH','TAXIDO_I24_CUSTOMER_FIXTURE')) { $saved[$name] = [Environment]::GetEnvironmentVariable($name,'Process') }
try {
    if (((Adb @('shell','getprop','ro.build.version.sdk')) -join '').Trim() -ne '37') { throw 'API37 required' }
    $env:JAVA_TOOL_OPTIONS = '-Djdk.net.unixdomain.tmpdir=C:\Android'
    $env:GRADLE_USER_HOME = 'C:\Android\Gradle\user-home'
    & (Join-Path $android 'gradlew.bat') -p $android :app:assembleDebug :app:assembleDebugAndroidTest *> (Join-Path $output 'assemble.log')
    if ($LASTEXITCODE) { throw 'I24 APK build failed' }
    Push-Location (Join-Path $repo 'backend')
    try {
        & 'C:\Program Files\Git\bin\sh.exe' mvnw -B -ntp test-compile dependency:build-classpath '-Dmdep.includeScope=test' '-Dmdep.outputFile=target/i24-classpath.txt' *> (Join-Path $output 'compile.log')
        if ($LASTEXITCODE) { throw 'I24 fixture compilation failed' }
    } finally { Pop-Location }
    $env:TAXIDO_D1_TECH = 'yes'; $env:TAXIDO_I24_CUSTOMER_FIXTURE = 'yes'
    $classpath = (Join-Path $repo 'backend/target/test-classes')+';'+(Join-Path $repo 'backend/target/classes')+';'+(Get-Content (Join-Path $repo 'backend/target/i24-classpath.txt') -Raw).Trim()
    $process = Start-Process java -ArgumentList @('-Xmx512m','-cp',('"'+$classpath+'"'),'eu.taxido.backend.AndroidCustomerRouteFixture') -WorkingDirectory (Join-Path $repo 'backend') -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $output 'server.log') -RedirectStandardError (Join-Path $output 'server-error.log')
    $manifest = Join-Path $output 'device-fixture.json'; $deadline = [DateTime]::UtcNow.AddMinutes(4)
    while (!(Test-Path $manifest)) {
        if ($process.HasExited -or [DateTime]::UtcNow -gt $deadline) { throw 'I24 fixture did not become ready' }
        Start-Sleep -Milliseconds 500
    }
    $fixture = Get-Content $manifest -Raw | ConvertFrom-Json
    Adb @('install','-r',(Join-Path $android 'app/build/outputs/apk/debug/app-debug.apk')) | Out-Null
    Adb @('install','-r',(Join-Path $android 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')) | Out-Null
    Adb @('shell','pm','clear','eu.taxido.customer.debug') | Out-Null
    Adb @('shell','run-as','eu.taxido.customer.debug','mkdir','-p','no_backup') | Out-Null
    # Credentials only through private stdin; never adb arguments / instrumentation extras / logs.
    $start = [Diagnostics.ProcessStartInfo]::new(); $start.FileName = (Get-Command adb.exe).Source
    $start.UseShellExecute = $false; $start.CreateNoWindow = $true; $start.RedirectStandardInput = $true; $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
    foreach ($arg in @('-s',$Serial,'shell','-T','run-as','eu.taxido.customer.debug','sh','-c',"'cat > no_backup/i24-test-fixture.json'")) { $start.ArgumentList.Add($arg) }
    $transfer = [Diagnostics.Process]::Start($start); $transfer.StandardInput.Write(($fixture | ConvertTo-Json -Compress)); $transfer.StandardInput.Close(); $transfer.WaitForExit()
    if ($transfer.ExitCode) { throw 'I24 private transfer failed' }; $transfer.Dispose()
    Adb @('reverse','tcp:18140','tcp:18140') | Out-Null; Adb @('reverse','tcp:18141','tcp:18141') | Out-Null
    Adb @('logcat','-c') | Out-Null
    Instrument 'realQuoteInvalidationErrorsLossAndAccountIsolation' 'flow.log'
    # AndroidJUnitRunner may already terminate the first process. Use its recorded PID as evidence.
    $stageOne = ((Adb @('shell','run-as','eu.taxido.customer.debug','cat','no_backup/i24-stage-one.json')) -join '') | ConvertFrom-Json
    Adb @('shell','am','force-stop','eu.taxido.customer.debug') | Out-Null
    Instrument 'afterRealProcessDeathSessionRestoresButSensitiveDraftDoesNot' 'process-death.log'
    $result = ((Adb @('shell','run-as','eu.taxido.customer.debug','cat','no_backup/i24-device-results.json')) -join '') | ConvertFrom-Json
    if (!$result.processIdAfter -or $stageOne.processIdBefore -eq $result.processIdAfter) { throw 'I24 real process death not observed' }
    if ($result.status -ne 'PASS' -or $result.bookingPosts -ne 0) { throw 'Incomplete I24 result' }
    $logs = (Adb @('logcat','-d')) -join "`n"
    foreach ($value in @($fixture.email,$fixture.otherEmail,$fixture.password,$fixture.controlKey)) { if ($logs.Contains($value)) { throw 'I24 credential/PII log scan failed' } }
    if ($logs -match '"(accessToken|refreshToken)"\s*:|Bearer\s+[A-Za-z0-9_-]{43}\b') { throw 'I24 token log scan failed' }
    $result | ConvertTo-Json | Set-Content (Join-Path $output 'device-results.json')
    Write-Output 'I24 real Android/Spring/PostgreSQL quote gate PASS; zero booking POSTs; zero live Google calls.'
} finally {
    if ($fixture) { Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:18141/shutdown' -Headers @{Authorization="Bearer $($fixture.controlKey)"} | Out-Null }
    if ($process -and !$process.HasExited -and !$process.WaitForExit(30000)) { Stop-Process -Id $process.Id }
    & adb.exe -s $Serial shell run-as eu.taxido.customer.debug rm -f no_backup/i24-test-fixture.json *> $null
    & adb.exe -s $Serial reverse --remove tcp:18140 *> $null; & adb.exe -s $Serial reverse --remove tcp:18141 *> $null
    foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name,$saved[$name],'Process') }
}
