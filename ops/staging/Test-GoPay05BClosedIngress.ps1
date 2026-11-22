#requires -Version 7.5
[CmdletBinding()]
param([Parameter(Mandatory)][string]$RunDirectory)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot '../../backend/demo/Assert-DemoPrivatePath.ps1')
. (Join-Path $PSScriptRoot 'Run-GoPay05BScenarioB.ps1') -RunDirectory $RunDirectory
if($RunDirectory -cnotmatch '^C:/Temp/taxido-gopay05b-[a-f0-9]{32}$'){throw 'Protected B session directory required'}
foreach($p in $RunDirectory,"$RunDirectory/runtime.json","$RunDirectory/checkout.closed"){Assert-DemoPrivatePath $p}
$runtime="$RunDirectory/runtime.json"
$state=Get-Content -Raw -LiteralPath $runtime|ConvertFrom-Json
Assert-DemoPrivatePath $state.identitiesFile
$lock=[IO.File]::Open("$RunDirectory/scenario-b.lock",[IO.FileMode]::OpenOrCreate,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None)
try {
$path="$RunDirectory/b-public-preflight.json"
if(Test-Path -LiteralPath $path){Move-Item -LiteralPath $path -Destination "$RunDirectory/b-public-preflight-before-$([guid]::NewGuid().ToString('N')).json"}
if((Get-Content -Raw -LiteralPath "$RunDirectory/checkout.closed").Trim() -cne 'CLOSED'){throw 'Public checkout must remain closed'}
$before=Read-GoPayScenarioBState $state
Assert-GoPayScenarioBQuiescent $before -BeforeCreate;Assert-GoPayScenarioBBaseline $state $before
$raw=& python (Join-Path $PSScriptRoot 'gopay05b_closed_ingress.py') --run-directory $RunDirectory 2> "$RunDirectory/b-public-preflight-error.log"
if($LASTEXITCODE){throw 'B closed ingress preflight failed; no quote or financial operation submitted'}
$report=$raw|ConvertFrom-Json
$after=Read-GoPayScenarioBState $state
Assert-GoPayScenarioBQuiescent $after -BeforeCreate;Assert-GoPayScenarioBBaseline $state $after
if($before.originalFinancialSha256 -cne $after.originalFinancialSha256){throw 'Financial history changed during preflight'}
$report|ConvertTo-Json -Depth 8|Set-Content -LiteralPath $path -Encoding utf8NoBOM
Assert-DemoPrivatePath $path
$state.publicPreflightFile=$path;$state.publicPreflightSha256=(Get-FileHash -LiteralPath $path).Hash
$state|ConvertTo-Json -Depth 12|Set-Content -LiteralPath $runtime -Encoding utf8NoBOM
Write-Output 'PASS_B_CLOSED_INGRESS_NO_QUOTE_INTENT_OR_FINANCIAL_POST'
} finally {$lock.Dispose()}
