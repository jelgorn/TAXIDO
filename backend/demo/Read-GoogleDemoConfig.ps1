function Read-GoogleDemoConfig([string]$Path,[switch]$WebOnly) {
    $repository = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..')) + [IO.Path]::DirectorySeparatorChar
    if (![IO.Path]::IsPathFullyQualified($Path) -or [IO.Path]::GetFullPath($Path).StartsWith($repository,[StringComparison]::OrdinalIgnoreCase)) {
        throw 'Store the private Google configuration outside the repository at an absolute path.'
    }
    Assert-DemoPrivatePath $Path
    try { $config = Get-Content -LiteralPath $Path -Raw | ConvertFrom-Json } catch { throw 'Invalid private Google demo JSON.' }
    if ($config.credentialMode -ceq 'MAPS_DEMO') {
        if (!$WebOnly) { throw 'Maps Demo Key requires local web mode or DriverDemoMap. Native Navigation SDK is unsupported.' }
        # Google explicitly supports this public prototype credential across its supported web APIs.
        $config.routesApiKey = $config.browserApiKey
    }
    if ($config.browserApiKey -isnot [string] -or $config.routesApiKey -isnot [string] -or $config.mapId -isnot [string] -or $config.coverageFile -isnot [string] -or
        $config.browserApiKey -cnotmatch '^[A-Za-z0-9_-]{20,200}$' -or
        $config.routesApiKey -cnotmatch '^[A-Za-z0-9_-]{20,200}$' -or
        ($config.browserApiKey -ceq $config.routesApiKey -and $config.credentialMode -cne 'MAPS_DEMO') -or $config.mapId -notmatch '^[a-f0-9]{16,32}$' -or
        !$config.coverageFile -or ![IO.Path]::IsPathFullyQualified($config.coverageFile)) {
        throw 'Google mode requires separate restricted browser/Routes keys, a map ID and an absolute local coverage path.'
    }
    if ([IO.Path]::GetFullPath($config.coverageFile).StartsWith($repository,[StringComparison]::OrdinalIgnoreCase)) {
        throw 'Store private demo coverage outside the repository.'
    }
    Assert-DemoPrivatePath $config.coverageFile
    try { $coverage = Get-Content -LiteralPath $config.coverageFile -Raw | ConvertFrom-Json } catch { throw 'Invalid private demo coverage JSON.' }
    if ($coverage.approvalReference -cnotmatch '^LOCAL_DEMO_[A-Z0-9_]+$' -or !$coverage.cells -or
        @($coverage.cells | Where-Object { $_.regionCode -cnotmatch '^DEMO_[A-Z0-9_]+$' -or $_.municipalityCode -cnotmatch '^DEMO_[A-Z0-9_]+$' }).Count) {
        throw 'Google demo coverage must explicitly use LOCAL_DEMO_ approval and DEMO_ region/municipality codes; production coverage is forbidden.'
    }
    if ($WebOnly) { return $config }
    $properties = Join-Path $PSScriptRoot '../../mobile/driver-android/local.properties'
    if (!(Test-Path -LiteralPath $properties)) { throw 'Missing ignored Driver local.properties.' }
    $android = @(Get-Content -LiteralPath $properties | Where-Object { $_ -cmatch '^taxido\.debug\.navigation\.apiKey=([A-Za-z0-9_-]{20,200})$' })
    if ($android.Count -ne 1) { throw 'Configure taxido.debug.navigation.apiKey with a restricted Android debug key in ignored local.properties.' }
    $androidKey = $android[0].Split('=',2)[1]
    if ($androidKey -ceq $config.routesApiKey -or $androidKey -ceq $config.browserApiKey) { throw 'Use three distinct Google API keys.' }
    return $config
}
