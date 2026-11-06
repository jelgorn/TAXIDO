param(
    [string]$FixtureFile,
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [string]$TestClass,
    [switch]$RecoverLostAccept
)
$ErrorActionPreference = 'Stop'
if ($TestClass -and $RecoverLostAccept) { throw 'Select either TestClass or RecoverLostAccept' }
$arguments = @((Join-Path $PSScriptRoot 'run_integration_gate.py'), '--gate', 'i21', '--serial', $Serial)
if ($FixtureFile) { $arguments += @('--fixture-file', $FixtureFile) }
if ($TestClass) { $arguments += @('--test-class', $TestClass) }
if ($RecoverLostAccept) { $arguments += '--recover-lost-accept' }
& python @arguments
if ($LASTEXITCODE -ne 0) { throw 'I21 gate failed; inspect the ignored local gate log' }
