function Get-DemoListeningPort([int[]]$Ports) {
    # Enumerate first so an empty filtered result is distinct from a provider error.
    $connections = @(Get-NetTCPConnection -ErrorAction Stop)
    $connections | Where-Object { $_.State -eq 'Listen' -and $_.LocalPort -in $Ports }
}

function Get-DemoDockerArguments([string]$PrivatePath,[switch]$Pin) {
    $file = Join-Path $PrivatePath 'docker-context.json'
    $saved = $null
    if (Test-Path -LiteralPath $file) {
        Assert-DemoPrivatePath $file
        $saved = Get-Content -LiteralPath $file -Raw | ConvertFrom-Json
        $context = $saved.context
    } elseif ($Pin) {
        $context = & docker context show
        if ($LASTEXITCODE) { throw 'Docker context unavailable.' }
    } else { throw 'No pinned Docker context. Start the persistent demo first.' }
    if ($context -cnotmatch '^[a-zA-Z0-9][a-zA-Z0-9_.-]*$') { throw 'Invalid Docker context name.' }
    $endpoint = & docker context inspect $context --format '{{.Endpoints.docker.Host}}'
    if ($LASTEXITCODE -or $endpoint -notmatch '^(npipe:/{2,4}\./pipe/[^/]+|unix:///[^?#]+)$') {
        throw 'The persistent demo requires a local Docker endpoint.'
    }
    if ($saved -and $saved.endpoint -cne $endpoint) { throw 'Pinned Docker endpoint changed.' }
    $engine = & docker --context $context info --format '{{.ID}}'
    if ($LASTEXITCODE -or !$engine -or $engine -eq '<no value>') { throw 'Docker engine identity unavailable.' }
    if ($saved) {
        if ($saved.engine -cne $engine) { throw 'Pinned Docker engine changed.' }
    } else {
        @{context=$context; endpoint=$endpoint; engine=$engine} | ConvertTo-Json | Set-Content -LiteralPath $file -Encoding utf8NoBOM
        Assert-DemoPrivatePath $file
    }
    return '--context',$context
}
