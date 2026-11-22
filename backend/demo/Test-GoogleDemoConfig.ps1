# Offline contract checks. No real credentials, filesystem mutation or provider calls.
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Read-GoogleDemoConfig.ps1')
function Assert-DemoPrivatePath([string]$Path) { if (!$Path) { throw 'Missing path' } }
function Test-Path { return $true }
$config = @{ browserApiKey='synthetic-browser-key-no-access'; routesApiKey='synthetic-server-key-no-access'; mapId='1234567890abcdef'; coverageFile='C:/private/coverage.json' }
$coverage = @{ approvalReference='LOCAL_DEMO_BRATISLAVA'; cells=@(@{regionCode='DEMO_BA';municipalityCode='DEMO_CITY'}) }
$android = 'taxido.debug.navigation.apiKey=synthetic-android-key-no-access'
function Get-Content([string]$LiteralPath,[switch]$Raw) {
    if ($LiteralPath -like '*local.properties') { return $script:android }
    if ($LiteralPath -eq 'C:/private/coverage.json') { return ($script:coverage | ConvertTo-Json -Depth 5) }
    return ($script:config | ConvertTo-Json)
}
function Reject([scriptblock]$Change) {
    $beforeConfig=$script:config.Clone(); $beforeCoverage=$script:coverage.Clone(); $beforeAndroid=$script:android
    try {
        & $Change
        $rejected=$false
        try { $null=Read-GoogleDemoConfig 'C:/private/google.json' } catch { $rejected=$true }
        if (!$rejected) { throw 'Expected invalid Google configuration to be rejected.' }
    } finally { $script:config=$beforeConfig; $script:coverage=$beforeCoverage; $script:android=$beforeAndroid }
}
$null=Read-GoogleDemoConfig 'C:/private/google.json'
Reject { $script:config.routesApiKey=$script:config.browserApiKey }
Reject { $script:config.routesApiKey='' }
Reject { $script:config.coverageFile='relative.json' }
Reject { $script:config.coverageFile=Join-Path (Resolve-Path (Join-Path $PSScriptRoot '../..')) 'coverage.json' }
Reject { $script:config.mapId='DEMO_MAP_ID' }
Reject { $script:coverage.approvalReference='PRODUCTION' }
Reject { $script:coverage.cells=@(@{regionCode='SK_BA';municipalityCode='BRATISLAVA'}) }
Reject { $script:android='' }
Reject { $script:android='taxido.debug.navigation.apiKey='+$script:config.routesApiKey }
$config.credentialMode='MAPS_DEMO'
Reject { }
$android=''
$null=Read-GoogleDemoConfig 'C:/private/google.json' -WebOnly
$config.credentialMode='STANDARD'
$null=Read-GoogleDemoConfig 'C:/private/google.json' -WebOnly
Reject { $script:config.routesApiKey=$script:config.browserApiKey }
Write-Output 'GOOGLE_DEMO_CONFIG_OFFLINE_PASS (14 checks, synthetic values only)'
