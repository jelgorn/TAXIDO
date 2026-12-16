#requires -Version 7.5
[CmdletBinding(DefaultParameterSetName='Prepare')]
param(
    [Parameter(Mandatory,ParameterSetName='Prepare')][switch]$PrepareOnly,
    [Parameter(Mandatory,ParameterSetName='Interactive')][switch]$Interactive,
    [Parameter(Mandatory,ParameterSetName='Execute')][guid]$ApprovedQuoteId,
    [Parameter(Mandatory,ParameterSetName='Execute')][ValidateRange(1,2147483647)][long]$ApprovedAmountCents
)
$ErrorActionPreference='Stop'
$ProgressPreference='SilentlyContinue'

. (Join-Path $PSScriptRoot 'GoPay-QuoteConsent.ps1')

if($MyInvocation.InvocationName -eq '.'){return}
throw 'New Scenario A quotes blocked pending #69. Use the separate recovery tools for existing intents.'
