param(
    [string]$FixtureFile,
    [ValidatePattern('^emulator-[0-9]+$')][string]$Serial = 'emulator-5554'
)
$ErrorActionPreference = 'Stop'
$arguments = @((Join-Path $PSScriptRoot 'run_integration_gate.py'), '--gate', 'md01', '--serial', $Serial)
if ($FixtureFile) { $arguments += @('--fixture-file', $FixtureFile) }
& python @arguments
if ($LASTEXITCODE -ne 0) { throw 'MD01 gate failed; inspect the ignored local gate log' }
