#requires -Version 7.5
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'Run-GoPay04CScenarioA.ps1') -PrepareOnly

$script:keys=[Collections.Generic.Queue[ConsoleKeyInfo]]::new()
$script:reads=0
$script:pauseAt=-1
function Read-GoPay04CKey([DateTimeOffset]$Deadline) {
    $script:reads++
    if($script:reads -eq $script:pauseAt){Start-Sleep -Milliseconds 250}
    if($script:keys.Count){return $script:keys.Dequeue()}
    while([DateTimeOffset]::UtcNow -lt $Deadline){Start-Sleep -Milliseconds 20}
}
function Add-InputLine([string]$Line) {
    foreach($char in $Line.ToCharArray()){$script:keys.Enqueue([ConsoleKeyInfo]::new($char,[ConsoleKey]::A,$false,$false,$false))}
    $script:keys.Enqueue([ConsoleKeyInfo]::new([char]13,[ConsoleKey]::Enter,$false,$false,$false))
}

$quote=@{quoteId='83078a84-f095-4b34-9b5a-94524e1c1a70';amountCents=200;expiresUtc=[DateTimeOffset]::UtcNow.AddMinutes(5).ToString('o')}
$expected="APPROVE $($quote.quoteId) 200 EUR"
Add-InputLine $expected
$result=Confirm-GoPay04CQuote $quote
if($result.status -cne 'APPROVED' -or $result.emptyLines -ne 0 -or $result.rejectedLines -ne 0){throw 'Immediate exact approval was rejected'}

Add-InputLine ''
$script:keys.Enqueue([ConsoleKeyInfo]::new([char]3,[ConsoleKey]::C,$false,$false,$true))
foreach($line in 'READY','APPROVE 520deb25-673a-4778-8cc6-b203f5914ca8 200 EUR',"APPROVE $($quote.quoteId) 201 EUR","APPROVE $($quote.quoteId) 200 USD",($expected+[char]9+[char]233)){
    Add-InputLine $line
}
$script:pauseAt=$script:reads+$script:keys.Count+1
Add-InputLine $expected
$elapsed=[Diagnostics.Stopwatch]::StartNew()
$result=Confirm-GoPay04CQuote $quote
if($result.status -cne 'APPROVED' -or $elapsed.ElapsedMilliseconds -lt 250 -or $result.emptyLines -ne 1 -or $result.rejectedLines -ne 5){
    throw 'Delayed approval after an empty or invalid line was not accepted as expected'
}

Add-InputLine ''
Add-InputLine 'APPROVE'
$deadline=[DateTimeOffset]::UtcNow.AddSeconds(1)
$result=Read-GoPay04CConsent $deadline $expected
if($result.status -cne 'TIMED_OUT' -or [DateTimeOffset]::UtcNow -lt $deadline -or $result.emptyLines -ne 1 -or $result.rejectedLines -ne 1){
    throw 'The prompt did not wait until the deadline or returned approval without consent'
}

$script:keys.Enqueue([ConsoleKeyInfo]::new([char]27,[ConsoleKey]::Escape,$false,$false,$false))
$result=Confirm-GoPay04CQuote $quote
if($result.status -cne 'CANCELLED'){throw 'Explicit cancellation was not distinguished from timeout'}

$readsBefore=$script:reads
foreach($seconds in 119,-1){
    $quote.expiresUtc=[DateTimeOffset]::UtcNow.AddSeconds($seconds).ToString('o')
    if((Confirm-GoPay04CQuote $quote).status -cne 'TIMED_OUT'){throw 'Expired quote or insufficient reserve was accepted'}
}
if($script:reads -ne $readsBefore){throw 'Consent was requested for a quote that could not be submitted in time'}
Write-Output 'PASS: immediate and delayed exact approval, empty/nonmatching input, Ctrl+C, explicit cancellation, and timed refusal below the 120-second reserve'
