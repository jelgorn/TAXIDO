#requires -Version 7.0
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$demoBackend = Split-Path $PSScriptRoot -Parent
$demoJavaOptions = $env:JAVA_TOOL_OPTIONS
$demoExit = 1
Push-Location -LiteralPath $demoBackend
try {
    # This launcher has no target/environment selector and never reads the persistent .env.
    if ($env:TAXIDO_DB_URL -or $env:SPRING_APPLICATION_JSON -or
        ($env:SPRING_PROFILES_ACTIVE -and $env:SPRING_PROFILES_ACTIVE -ne 'test')) {
        throw 'Use a clean local shell without DB URL, Spring JSON or non-test profiles.'
    }
    foreach ($demoKey in @('TAXIDO_DB_ADMIN_PASSWORD','TAXIDO_DB_MIGRATION_PASSWORD','TAXIDO_DB_APP_PASSWORD',
            'TAXIDO_ADMIN_PROVISIONING_PASSWORD','SPRING_DATASOURCE_PASSWORD')) {
        if ([Environment]::GetEnvironmentVariable($demoKey)) {
            throw "Use a separate demo shell without $demoKey. The harness generates its own temporary credentials."
        }
    }
    & docker info --format '{{.ServerVersion}}'
    if ($LASTEXITCODE -ne 0) { throw 'Docker Linux engine is unavailable. Start Docker Desktop and retry.' }
    New-Item -ItemType Directory -Path target/nio -Force | Out-Null
    if ($IsWindows -and $demoJavaOptions -notmatch 'jdk.net.unixdomain.tmpdir') {
        $demoFs = New-Object -ComObject Scripting.FileSystemObject
        $demoShortPath = $demoFs.GetFolder($demoBackend).ShortPath
        $env:JAVA_TOOL_OPTIONS = "$demoJavaOptions -Djdk.net.unixdomain.tmpdir=$demoShortPath\target\nio".Trim()
    }
    Write-Host 'SYNTHETIC LOCAL DEMO ONLY. Temporary DB/Mailpit, real HTTP, internal online/offer/delivery actions.'
    & .\mvnw.cmd -B -ntp '-Dtest=BackendDemoIntegrationTest' test 2>&1 |
        Tee-Object -FilePath target/demo-run.log
    $demoExit = $LASTEXITCODE
    if ($demoExit -ne 0) { throw 'Demo failed. Inspect target/demo-run.log and Surefire reports; do not claim GO.' }
} finally {
    $env:JAVA_TOOL_OPTIONS = $demoJavaOptions
    Pop-Location
}
exit $demoExit
