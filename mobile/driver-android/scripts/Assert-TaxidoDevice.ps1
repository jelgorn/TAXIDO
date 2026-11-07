function Get-TaxidoTransport([string]$Serial) {
    if ($Serial -cnotmatch '^emulator-[0-9]+$' -or $env:ADB_SERVER_SOCKET -or
        $env:ANDROID_ADB_SERVER_ADDRESS -or $env:ANDROID_ADB_SERVER_PORT -or $env:ADB_SERVER_PORT) {
        throw 'TAXIDO requires an exact emulator serial on the default local ADB server.'
    }
    $rows = @(& adb.exe devices -l | Where-Object { $_.Trim() -and $_.Trim() -cne 'List of devices attached' })
    if ($LASTEXITCODE -ne 0 -or $rows.Count -ne 1 -or
        $rows[0] -cnotmatch ('^' + [regex]::Escape($Serial) + '\s+device\s+.*\btransport_id:([0-9]+)\s*$')) {
        throw 'TAXIDO requires exactly one attached and online emulator.'
    }
    $transport = $Matches[1]
    $name = (& adb.exe -s $Serial emu avd name) -join ' '
    if ($LASTEXITCODE -ne 0 -or (($name -split '\s+' | Where-Object { $_ }) -join ' ') -cne 'TAXIDO_API_37 OK') {
        throw 'ADB target is not TAXIDO_API_37.'
    }
    $api = (& adb.exe -t $transport shell getprop ro.build.version.sdk) -join ''
    if ($LASTEXITCODE -ne 0 -or $api.Trim() -cne '37') { throw 'ADB target must run API 37.' }
    return $transport
}
function Assert-TaxidoTransport([string]$Serial,[string]$Transport) {
    if ((Get-TaxidoTransport $Serial) -cne $Transport) { throw 'ADB transport changed during the gate.' }
}
function Invoke-TaxidoInstrumentation([string]$Serial,[string]$Transport,[string]$Selector,[int]$ExpectedCount = 0,[string[]]$Extras = @()) {
    Assert-TaxidoTransport $Serial $Transport
    # Resolve the original transport at execution time, even if its serial was reused.
    $result = & adb.exe -t $Transport shell am instrument -w -r -e class $Selector @Extras 'eu.taxido.mobile.debug.test/androidx.test.runner.AndroidJUnitRunner'
    if ($LASTEXITCODE -ne 0) { throw 'TAXIDO instrumentation transport failed.' }
    Assert-TaxidoTransport $Serial $Transport
    $result
    $report = $result -join [Environment]::NewLine
    $match = [regex]::Match($report,'(?m)^OK \(([1-9][0-9]*) tests?\)\s*$')
    if (!$match.Success -or ($ExpectedCount -and [int]$match.Groups[1].Value -ne $ExpectedCount) -or
        $report -match '(?m)^INSTRUMENTATION_STATUS_CODE: -(?:1|2|3|4)\s*$') { throw 'TAXIDO instrumentation did not pass.' }
}
