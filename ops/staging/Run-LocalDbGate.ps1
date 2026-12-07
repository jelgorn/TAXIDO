param([Parameter(Mandatory)][string]$OpenSsl, [string]$Jar, [string]$OutputDirectory, [switch]$RestoreDrill)
$ErrorActionPreference = 'Stop'
$repo = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
if ($Jar) { $Jar = (Resolve-Path -LiteralPath $Jar -ErrorAction Stop).Path }
if ($RestoreDrill -and !$Jar) { throw 'Restore drill requires the candidate JAR' }
$output = if ($OutputDirectory) { [IO.Path]::GetFullPath($OutputDirectory) } else {
    Join-Path $repo ('.cache/d2/local-db-' + [guid]::NewGuid().ToString('N'))
}
New-Item -ItemType Directory -Path $output | Out-Null
if (!$OutputDirectory) { Set-Content -LiteralPath (Join-Path $repo '.cache/d2/local-db-latest.txt') -Value $output }
$runId = [guid]::NewGuid().ToString('N')
$ownedContainers = [System.Collections.Generic.List[string]]::new()
$variables = @('D2_TEST_JDBC','D2_TEST_APP_PASSWORD','D2_TEST_MIGRATION_PASSWORD','D2_TEST_BOOTSTRAP_PASSWORD')
$previous = @{}
foreach ($name in $variables) { $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }

function Start-DisposableDatabase($name, $database) {
    $bootstrap = Join-Path $repo 'backend/docker/postgres'
    # Root copies the synthetic key to postgres-owned 0600 before the standard entrypoint drops privileges.
    & docker run --pull=never -d --name $name --label "taxido.db66=$runId" --env-file $envFile -e "POSTGRES_DB=$database" -p '127.0.0.1::5432' `
        --mount "type=bind,source=$output,target=/tls,readonly" `
        --mount "type=bind,source=$bootstrap,target=/opt/taxido,readonly" `
        --mount "type=bind,source=$bootstrap/00-bootstrap.sh,target=/docker-entrypoint-initdb.d/00-bootstrap.sh,readonly" `
        --mount "type=bind,source=$bootstrap/10-taxido-postgis.sh,target=/docker-entrypoint-initdb.d/10_postgis.sh,readonly" `
        --entrypoint sh 'postgis/postgis:17-3.6@sha256:1ac10b2551ba84ae05db8e7da477afcd0a3fede99bcb7705da2ee157390cb095' -c 'cp /tls/key.pem /tmp/server.key && chown postgres:postgres /tmp/server.key && chmod 600 /tmp/server.key && exec docker-entrypoint.sh postgres -c ssl=on -c ssl_cert_file=/tls/cert.pem -c ssl_key_file=/tmp/server.key' *> (Join-Path $output "$name.log")
    if ($LASTEXITCODE) { throw 'Disposable local PostgreSQL failed to start' }
    $ownedContainers.Add($name)
    $deadline = [DateTime]::UtcNow.AddSeconds(60)
    do {
        & docker exec $name pg_isready -h 127.0.0.1 -U test_bootstrap -d $database *> $null
        if ($LASTEXITCODE -eq 0) { break }
        if ([DateTime]::UtcNow -gt $deadline) { throw 'Local PostgreSQL readiness timed out' }
        Start-Sleep -Milliseconds 500
    } while ($true)
}

function Use-DisposableDatabase($name) {
    $binding = ((& docker port $name 5432) -join '').Trim()
    if ($LASTEXITCODE -or $binding -notmatch '^127\.0\.0\.1:(\d+)$') { throw 'Expected one loopback database binding' }
    $ca = [Uri]::EscapeDataString((Join-Path $output 'cert.pem').Replace('\','/'))
    $env:D2_TEST_JDBC = "jdbc:postgresql://127.0.0.1:$($Matches[1])/taxido_d2_staging?sslmode=verify-full&sslrootcert=$ca"
}

function Invoke-LocalGate($logName) {
    $gateArguments = @('--class-path', $classpath, (Join-Path $PSScriptRoot 'LocalDbGate.java'))
    if ($Jar) { $gateArguments += @($Jar, (Join-Path $output "$logName-app.log")) }
    $gateLog = Join-Path $output "$logName.log"
    & java @gateArguments *> $gateLog
    $status = $LASTEXITCODE
    Get-Content -LiteralPath $gateLog | Where-Object {
        $_ -match '^D2_(STAGE=[A-Z_]+|FAILURE=[A-Za-z0-9_]+(/[0-9A-Z]{5})?|DB_PASS|PACKAGED_FLYWAY_PASS)$'
    } | ForEach-Object { Write-Host $_ }
    if ($status) { throw 'Local DB TLS/grants gate failed; inspect private diagnostics' }
}

Push-Location $repo
try {
    $context = & docker context inspect --format '{{.Endpoints.docker.Host}}'
    if ($LASTEXITCODE -or $context -notmatch '^(npipe|unix)://' -or
        ($env:DOCKER_HOST -and $env:DOCKER_HOST -notmatch '^(npipe|unix)://')) { throw 'Local Docker engine required' }
    & $OpenSsl req -x509 -newkey rsa:2048 -nodes -keyout (Join-Path $output 'key.pem') -out (Join-Path $output 'cert.pem') -days 1 -subj '/CN=localhost' -addext 'subjectAltName=DNS:localhost,IP:127.0.0.1' *> (Join-Path $output 'cert-generation.log')
    if ($LASTEXITCODE) { throw 'Local certificate generation failed' }
    $env:D2_TEST_APP_PASSWORD = [guid]::NewGuid().ToString('N')
    $env:D2_TEST_MIGRATION_PASSWORD = [guid]::NewGuid().ToString('N')
    $env:D2_TEST_BOOTSTRAP_PASSWORD = [guid]::NewGuid().ToString('N')
    $envFile = Join-Path $output 'container.env'
    [IO.File]::WriteAllLines($envFile, @('POSTGRES_USER=test_bootstrap',
        "POSTGRES_PASSWORD=$env:D2_TEST_BOOTSTRAP_PASSWORD", "TAXIDO_DB_APP_PASSWORD=$env:D2_TEST_APP_PASSWORD",
        "TAXIDO_DB_MIGRATION_PASSWORD=$env:D2_TEST_MIGRATION_PASSWORD"))
    Push-Location (Join-Path $repo 'backend')
    try {
        $mavenArgs = @('-B','-ntp','dependency:build-classpath','-Dmdep.includeScope=test',"-Dmdep.outputFile=$output/classpath.txt")
        if ($RestoreDrill) { $mavenArgs = @('test-compile') + $mavenArgs }
        if ([Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT) {
            & .\mvnw.cmd @mavenArgs *> (Join-Path $output 'classpath.log')
        }
        else { & bash ./mvnw @mavenArgs *> (Join-Path $output 'classpath.log') }
        if ($LASTEXITCODE) { throw 'Local dependency classpath failed' }
    } finally { Pop-Location }
    $classpath = (Get-Content (Join-Path $output 'classpath.txt') -Raw).Trim()
    $source = "taxido-d2-$runId-source"
    Start-DisposableDatabase $source 'taxido_d2_staging'
    Use-DisposableDatabase $source
    if ($RestoreDrill) { & (Join-Path $PSScriptRoot 'Invoke-DbRestoreDrill.ps1') }
    else {
        Invoke-LocalGate 'gate'
        $inventoryTarget = "taxido-d2-$runId-inventory"
        Start-DisposableDatabase $inventoryTarget 'taxido_d2_staging'
        $python = if ($IsWindows) { 'python' } else { 'python3' }
        & $python -B (Join-Path $PSScriptRoot 'test_db_inventory.py') $source $inventoryTarget
        if ($LASTEXITCODE) { throw 'Disposable DB role inventory regression failed' }
    }
    Write-Output 'D2 local DB gate PASS; no cloud calls or staging deployment'
} finally {
    # Exact randomly owned container only; preserve all existing DBs/containers and evidence files.
    foreach ($name in $ownedContainers) { & docker rm -f -v $name *> $null }
    foreach ($name in @('container.env','key.pem','classpath.txt')) {
        $scratchFile = Join-Path $output $name
        if (Test-Path -LiteralPath $scratchFile -PathType Leaf) { Remove-Item -LiteralPath $scratchFile }
    }
    foreach ($name in $variables) { [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process') }
    Pop-Location
}
