# Guard contracts only; no network, database, process shutdown or financial operation.
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'Run-GoPay05BScenarioB.ps1')
$Interactive=$true;$PrepareOnly=$false
. (Join-Path $PSScriptRoot 'GoPay-QuoteConsent.ps1')
if(!$Interactive -or $PrepareOnly){throw 'Loading shared consent changed the B runner mode'}
$terminal=[pscustomobject]@{payments=3;originalResolved=2;openPayments=0;heldAuthorizations=0;review=0;pendingOperations=0;refunds=0;inconsistentPaid=0;
    creates=1;captures=1;capturedReceipts=1;completedBookings=1;automaticAcceptedOffers=1;voids=0;providerState='PAID'}
Assert-GoPayScenarioBQuiescent $terminal
foreach($name in 'openPayments','heldAuthorizations','review','pendingOperations','refunds','inconsistentPaid') {
    foreach($value in @('', ' ', $false, 0.4, 'invalid', $null, -1, 1)) {
        $bad=$terminal.PSObject.Copy();$bad.$name=$value;$blocked=$false
        try{Assert-GoPayScenarioBQuiescent $bad}catch{$blocked=$true}
        if(!$blocked){throw "Malformed B shutdown count accepted: $name"}
    }
}
foreach($name in 'originalResolved','openPayments','heldAuthorizations','review','pendingOperations','refunds','inconsistentPaid','creates','captures','capturedReceipts','completedBookings','automaticAcceptedOffers','voids','payments','providerState') {
    $copy=$terminal.PSObject.Copy();$copy.$name=if($name -eq 'providerState'){'AUTHORIZED'}else{99}
    $rejected=$false
    try {Assert-GoPayScenarioBQuiescent $copy} catch {$rejected=$true}
    if(!$rejected){throw "Unsafe B terminal gate accepted: $name"}
}
$before=$terminal.PSObject.Copy();$before.payments=2
Assert-GoPayScenarioBQuiescent $before -BeforeCreate
$before.pendingOperations=1
try {Assert-GoPayScenarioBQuiescent $before -BeforeCreate;throw 'Pending pre-CREATE work was accepted'} catch {if($_.Exception.Message -eq 'Pending pre-CREATE work was accepted'){throw}}
$cleanup=$terminal.PSObject.Copy();$cleanup.providerState='CANCELED';$cleanup.captures=0;$cleanup.voids=1;$cleanup.capturedReceipts=0;$cleanup.completedBookings=0
$cleanup|Add-Member NoteProperty voidedReceipts 1;$cleanup|Add-Member NoteProperty cancelledBookings 1
Assert-GoPayScenarioBQuiescent $cleanup -ResolvedVoidCleanup
foreach($field in 'captures','voids','voidedReceipts','cancelledBookings','pendingOperations') {
    $bad=$cleanup.PSObject.Copy();$bad.$field=99;$blocked=$false
    try{Assert-GoPayScenarioBQuiescent $bad -ResolvedVoidCleanup}catch{$blocked=$true}
    if(!$blocked){throw 'Unsafe B cleanup was accepted'}
}
Write-Output 'PASS: B recognizes settled PAID/CAPTURED and refuses open holds, UNKNOWN/pending work, duplicate capture, refunds and changed history'
