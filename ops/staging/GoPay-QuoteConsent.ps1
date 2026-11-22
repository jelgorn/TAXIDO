# Shared exact-quote consent for the separate A and B entry points. No environment or API setup.
function Read-GoPay04CKey([DateTimeOffset]$Deadline) {
    while([DateTimeOffset]::UtcNow -lt $Deadline){
        if([Console]::KeyAvailable){return [Console]::ReadKey($true)}
        Start-Sleep -Milliseconds 80
    }
}

function Read-GoPay04CConsent([DateTimeOffset]$Deadline,[string]$Expected) {
    $line=[Text.StringBuilder]::new()
    $result=[ordered]@{status='TIMED_OUT';emptyLines=0;rejectedLines=0}
    while([DateTimeOffset]::UtcNow -lt $Deadline){
        $key=Read-GoPay04CKey $Deadline
        if($null -eq $key -or [DateTimeOffset]::UtcNow -ge $Deadline){break}
        if($key.Key -eq 'Escape'){$result.status='CANCELLED'; break}
        if($key.Key -eq 'C' -and ($key.Modifiers -band [ConsoleModifiers]::Control)){
            $null=$line.Clear()
            [Console]::WriteLine()
            continue
        }
        if($key.Key -eq 'Enter'){
            $reply=$line.ToString()
            $null=$line.Clear()
            [Console]::WriteLine()
            if($reply -ceq $Expected){$result.status='APPROVED'; break}
            if($reply.Length -eq 0){$result.emptyLines++; continue}
            $result.rejectedLines++
            Write-Host 'Approval did not match. Enter the exact line shown above, or Esc to cancel.'
            continue
        }
        if($key.Key -eq 'Backspace'){
            if($line.Length){$line.Length--; [Console]::Write("`b `b")}
            continue
        }
        if($key.KeyChar -ne [char]0 -and $line.Length -lt 100){
            $null=$line.Append($key.KeyChar)
            [Console]::Write($(if([char]::IsControl($key.KeyChar)){'?'}else{$key.KeyChar}))
        }
    }
    return [pscustomobject]$result
}

function Confirm-GoPay04CQuote($Quote) {
    $expires=[DateTimeOffset]$Quote.expiresUtc
    $deadline=$expires.AddSeconds(-120)
    if([DateTimeOffset]::UtcNow -ge $deadline){return [pscustomobject]@{status='TIMED_OUT';emptyLines=0;rejectedLines=0}}
    $amount=([decimal]$Quote.amountCents / 100).ToString('0.00',[Globalization.CultureInfo]::InvariantCulture)
    $command="APPROVE $($Quote.quoteId) $($Quote.amountCents) EUR"
    Write-Host "Quote $($Quote.quoteId) | $amount EUR ($($Quote.amountCents) cents) | expires $($expires.UtcDateTime.ToString('o'))"
    Write-Host "To approve only this Sandbox quote, type $command and press Enter. Esc cancels. Ctrl+C clears the line."
    Write-Host "Approval deadline $($deadline.UtcDateTime.ToString('o'))"
    $result=Read-GoPay04CConsent $deadline $command
    if($result.status -eq 'APPROVED' -and [DateTimeOffset]::UtcNow -ge $deadline){$result.status='TIMED_OUT'}
    return $result
}
