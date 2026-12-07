# Invoked by Run-LocalDbGate in its randomly owned disposable environment.
$ErrorActionPreference = 'Stop'
$dbName = 'taxido_d2_staging'
$appHash = (Get-FileHash -Algorithm SHA256 -LiteralPath $Jar).Hash.ToLowerInvariant()
$revision = (& git rev-parse HEAD).Trim()
$tree = (& git rev-parse 'HEAD^{tree}').Trim()
$dirty = [bool](& git status --porcelain)
$fixtureClasspath = @((Join-Path $repo 'backend/target/test-classes'),
    (Join-Path $repo 'backend/target/classes'), $classpath) -join [IO.Path]::PathSeparator

function Invoke-Database($name, [string[]]$command) {
    $result = & docker exec $name @command 2>> (Join-Path $output 'restore-private.log')
    if ($LASTEXITCODE) { throw "Disposable database command failed ($($command[0]))" }
    return $result
}

function Copy-Backup($name, $database, $path) {
    Invoke-Database $name @('pg_dump','-Fc','-U','test_bootstrap','-d',$database,'-f','/tmp/taxido-db66.dump')
    Invoke-Database $name @('pg_restore','--list','--file=/dev/null','/tmp/taxido-db66.dump')
    & docker cp "${name}:/tmp/taxido-db66.dump" $path *> $null
    if ($LASTEXITCODE -or (Get-Item -LiteralPath $path).Length -le 0) { throw 'Backup transfer failed' }
}

function Read-Fixture($action, $version, $name) {
    $log = Join-Path $output "$name.log"
    & java --class-path $fixtureClasspath eu.taxido.backend.StagingDbRestoreFixture $action $version *> $log
    if ($LASTEXITCODE) { throw "Fixture $action V$version failed, see private diagnostics" }
    $report = @{}
    foreach ($line in (Get-Content -LiteralPath $log)) {
        if ($line -match '^(DATA [a-z0-9_]+|HISTORY|MIGRATIONS|POSTGRES|POSTGIS|DATA_DIGEST|ROLES|TRACKING_DIRECT_DELETE|CHECKSUM_REJECTION)=(\S+)$') {
            $report[$Matches[1]] = $Matches[2]
        }
    }
    if (!$report.DATA_DIGEST -or !$report.HISTORY -or !$report.MIGRATIONS -or !$report.ROLES) {
        throw 'Missing fixture verification'
    }
    return $report
}

function Get-SchemaDigest($name) {
    $ddl = (Invoke-Database $name @('pg_dump','--schema-only','--create','-U','test_bootstrap','-d',$dbName) |
        Where-Object { $_ -notmatch '^\\(un)?restrict ' }) -join "`n"
    # PG17 can deparse the same varchar[] cast as casts on each literal after restore.
    $ddl = $ddl -creplace '\(\(ARRAY\[((?:''[A-Z_a-z0-9 .]+''::character varying(?:, )?)+)\]\)::text\[\]\)', {
        '(ARRAY[' + ($_.Groups[1].Value -creplace '(''[A-Z_a-z0-9 .]+''::character varying)', '($1)::text') + '])'
    }
    # The V44 CHECK's nested AND is flattened when its dumped SQL is parsed again.
    $ddl = $ddl.Replace('((char_length((note)::text) >= 1) AND (char_length((note)::text) <= 500))',
        '(char_length((note)::text) >= 1) AND (char_length((note)::text) <= 500)')
    # PG17 also flattens nested OR between simple OLD/NEW trigger field comparisons.
    $comparison = '(?:\(\(old\.\w+\)::text IS DISTINCT FROM \(new\.\w+\)::text\)|\(old\.\w+ IS DISTINCT FROM new\.\w+\))'
    $nestedOr = "\(($comparison(?: OR $comparison)+)\) OR (?=$comparison)"
    while ($ddl -cmatch $nestedOr) { $ddl = $ddl -creplace $nestedOr, '$1 OR ' }
    return [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($ddl)))
}

function Assert-Archive($path, $digest) {
    if (!(Test-Path -LiteralPath $path -PathType Leaf) -or
        (Get-FileHash -Algorithm SHA256 -LiteralPath $path).Hash -ne $digest) { throw 'Backup digest mismatch' }
}

function Assert-EmptyTarget($name) {
    if ($name -eq $source -or !$ownedContainers.Contains($name)) { throw 'Expected an independent owned restore container' }
    $label = & docker inspect --format '{{ index .Config.Labels "taxido.db66" }}' $name
    if ($LASTEXITCODE -or $label -ne $runId) { throw 'Restore target ownership mismatch' }
    $exists = Invoke-Database $name @('psql','-XAt','-v','ON_ERROR_STOP=1','-U','test_bootstrap','-d','postgres',
        '-c',"SELECT 1 FROM pg_database WHERE datname='taxido_d2_staging'")
    if ($exists) { throw 'Restore target database already exists' }
}

function Assert-Data($before, $after) {
    foreach ($key in $before.Keys | Where-Object { $_.StartsWith('DATA ') }) {
        if ($before[$key] -ne $after[$key]) { throw "Restore data mismatch ($key)" }
    }
}

function Restore-Snapshot($name, $path, $digest, $version, $before, $schema, [switch]$Upgrade) {
    $recovery = [Diagnostics.Stopwatch]::StartNew()
    Start-DisposableDatabase $name 'postgres'
    Assert-EmptyTarget $name
    Assert-Archive $path $digest
    $restore = [Diagnostics.Stopwatch]::StartNew()
    & docker cp $path "${name}:/tmp/taxido-db66.dump" *> $null
    if ($LASTEXITCODE) { throw 'Restore archive transfer failed' }
    $remoteDigest = (Invoke-Database $name @('sha256sum','/tmp/taxido-db66.dump')).Split(' ')[0]
    if ($remoteDigest -ne $digest) { throw 'Restorer received different bytes' }
    Assert-EmptyTarget $name
    Invoke-Database $name @('pg_restore','--exit-on-error','--create','-U','test_bootstrap','-d','postgres','/tmp/taxido-db66.dump')
    $restore.Stop()
    Use-DisposableDatabase $name
    $validation = [Diagnostics.Stopwatch]::StartNew()
    $restored = Read-Fixture verify $version "$name-before"
    foreach ($key in @('DATA_DIGEST','HISTORY','POSTGIS','POSTGRES','ROLES','TRACKING_DIRECT_DELETE')) {
        if ($restored[$key] -ne $before[$key]) { throw "Restore verification failed ($key)" }
    }
    if ((Get-SchemaDigest $name) -ne $schema) { throw 'Restored schema or ACL differ' }
    $validation.Stop()
    $result = [ordered]@{
        target_classification='DISPOSABLE_POSTGIS'
        restored_schema=$version
        restored_data='PASS'
        restore_ms=$restore.ElapsedMilliseconds
        restore_validation_ms=$validation.ElapsedMilliseconds
    }
    if ($Upgrade) {
        if ($version -eq 58) {
            $checksum = Read-Fixture reject-checksum 58 "$name-checksum"
            if ($checksum.CHECKSUM_REJECTION -ne 'PASS' -or $checksum.HISTORY -ne $restored.HISTORY) {
                throw 'Failed checksum probe changed the recovery snapshot'
            }
            $result.checksum_mismatch_rejected = 'PASS'
        }
        Invoke-LocalGate "$name-v60"
        $gateLog = Get-Content -LiteralPath (Join-Path $output "$name-v60.log")
        if ($gateLog -notcontains 'D2_DB_PASS' -or
            !($gateLog -like 'D2_PACKAGED_PASS:*')) { throw 'Missing restored-runtime evidence' }
        $after = Read-Fixture verify 60 "$name-after"
        Assert-Data $before $after
        $result.target_schema = 60
        $result.target_history_sha256 = $after.HISTORY
        $result.target_migration_checksums = @($after.MIGRATIONS -split ',')
        $result.target_tracking_direct_delete = $after.TRACKING_DIRECT_DELETE
        $result.runtime = 'PASS'
        $result.target_flyway_validate_ms = [long](($gateLog -like 'D2_FLYWAY_VALIDATION_MS=*') -split '=')[1]
        $result.app_startup_ms = [long](($gateLog -like 'D2_STARTUP_MS=*') -split '=')[1]
    }
    $result.recovery_ms = $recovery.ElapsedMilliseconds
    return $result
}

Use-DisposableDatabase $source
$before = Read-Fixture seed 52 'source-v52'
$inventory = Join-Path $PSScriptRoot 'db-inventory.sql'
& docker cp $inventory "${source}:/tmp/taxido-db-inventory.sql" *> $null
if ($LASTEXITCODE) { throw 'Disposable inventory script transfer failed' }
Invoke-Database $source @('sh','-c','PGSSLMODE=verify-full PGSSLROOTCERT=/tls/cert.pem PGPASSWORD="$TAXIDO_DB_MIGRATION_PASSWORD" psql -X -v ON_ERROR_STOP=1 -h localhost -U taxido_migration -d taxido_d2_staging -f /tmp/taxido-db-inventory.sql') |
    Set-Content -LiteralPath (Join-Path $output 'disposable-inventory.log') -Encoding utf8
$failedArchive = Join-Path $output 'failed-backup-probe.dump'
try { Copy-Backup $source 'db66_probe_database_missing' $failedArchive; throw 'Missing backup source accepted' }
catch { if ($_.Exception.Message -ne 'Disposable database command failed (pg_dump)') { throw } }
if (Test-Path -LiteralPath $failedArchive) { throw 'Failed backup produced an archive' }
foreach ($version in @(52,58)) {
    Use-DisposableDatabase $source
    if ($version -eq 58) { $before = Read-Fixture v58 58 'source-v58' }
    $schema = Get-SchemaDigest $source
    $archive = Join-Path $output "backup-v$version.dump"
    $snapshot = [DateTime]::UtcNow.ToString('o')
    $backup = [Diagnostics.Stopwatch]::StartNew()
    Copy-Backup $source $dbName $archive
    $digest = (Get-FileHash -Algorithm SHA256 -LiteralPath $archive).Hash.ToLowerInvariant()
    $backup.Stop()
    $corrupt = Join-Path $output 'corrupt-probe.dump'
    try {
        Copy-Item -LiteralPath $archive -Destination $corrupt
        [IO.File]::AppendAllText($corrupt,'invalid')
        try { Assert-Archive $corrupt $digest; throw 'Corrupt backup accepted' }
        catch { if ($_.Exception.Message -ne 'Backup digest mismatch') { throw } }
    } finally { Remove-Item -LiteralPath $corrupt }
    try { Assert-EmptyTarget $source; throw 'Source accepted as a restore target' }
    catch { if ($_.Exception.Message -ne 'Expected an independent owned restore container') { throw } }
    $report = [ordered]@{
        backup_id="$runId-v$version"
        snapshot_at_utc=$snapshot
        classification='DISPOSABLE_SYNTHETIC'
        postgresql_version_num=$before.POSTGRES
        postgis_version=$before.POSTGIS
        source_schema=$version
        source_history_sha256=$before.HISTORY
        source_migration_checksums=@($before.MIGRATIONS -split ',')
        source_tracking_direct_delete=$before.TRACKING_DIRECT_DELETE
        source_data_sha256=$before.DATA_DIGEST
        source_role_sha256=$before.ROLES
        source_revision=$revision
        source_tree=$tree
        dirty_checkout=$dirty
        candidate_jar_sha256=$appHash
        format='pg_dump custom'
        bytes=(Get-Item -LiteralPath $archive).Length
        sha256=$digest
        restore_tool=(Invoke-Database $source @('pg_restore','--version'))
        negative_checks=@('missing_source_rejected','digest_mismatch_rejected','source_as_target_rejected')
        backup_ms=$backup.ElapsedMilliseconds
        upgrade=(Restore-Snapshot "taxido-d2-$runId-v$version" $archive $digest $version $before $schema -Upgrade)
        verification='PASS'
    }
    if ($version -eq 58) {
        $report.rollback = Restore-Snapshot "taxido-d2-$runId-rollback" $archive $digest $version $before $schema
    }
    $manifest = Join-Path $output "backup-v$version.json"
    $report | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath "$manifest.tmp" -Encoding utf8
    Move-Item -LiteralPath "$manifest.tmp" -Destination $manifest
    Write-Output "DB66 restore, integrity and upgrade PASS at V$version"
}
