[CmdletBinding()]
param([Parameter(Mandatory)][string]$Origin,[Parameter(Mandatory)][string]$OutputFile)
$ErrorActionPreference='Stop'
$uri=[uri]$Origin
if($uri.Scheme -cne 'https' -or $uri.Host -cnotmatch '^[a-z0-9]+(?:-[a-z0-9]+)*\.trycloudflare\.com$' -or $uri.UserInfo -or $uri.Query -or $uri.Fragment -or $uri.AbsolutePath -ne '/' -or !$uri.IsDefaultPort){throw 'Exact temporary HTTPS origin required'}
$handler=[Net.Http.HttpClientHandler]::new();$handler.AllowAutoRedirect=$false
$client=[Net.Http.HttpClient]::new($handler);$client.Timeout=[TimeSpan]::FromSeconds(15)
$results=[Collections.Generic.List[object]]::new()
function Check-Ingress([string]$Path,[string]$Method,[int]$Expected,[string]$Body,[string]$ForeignOrigin){
    $request=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($Method),$Origin.TrimEnd('/')+$Path)
    if($Body){$request.Content=[Net.Http.StringContent]::new($Body)}
    if($ForeignOrigin){$null=$request.Headers.TryAddWithoutValidation('Origin',$ForeignOrigin)}
    try{
        $response=$client.SendAsync($request).GetAwaiter().GetResult()
        try{
            $actual=[int]$response.StatusCode
            $results.Add(@{path=$Path;method=$Method;expected=$Expected;actual=$actual})
            if($actual -ne $Expected){throw 'Unexpected public ingress status'}
            if($Expected -eq 307){
                $location=[uri]::new($uri,$response.Headers.Location)
                if($location.Host -cne $uri.Host -or $location.AbsolutePath -cne '/jazda/potvrdenie' -or $location.Query){throw 'Untrusted return parameters survived redirect'}
            }
            if($Expected -eq 200 -and $Path.StartsWith('/api/') -and !$response.Headers.CacheControl.NoStore){throw 'Callback caching is not disabled'}
        }finally{$response.Dispose()}
    }finally{$request.Dispose()}
}
try{
    # The isolated DB has no payments. This unknown ID never schedules provider work.
    Check-Ingress '/api/v1/payments/gopay/notifications?id=9223372036854775807' GET 200
    foreach($query in @('id=0','id=not-numeric','id=1&id=2','id=1&state=PAID','id=1&parent_id=')){
        Check-Ingress ('/api/v1/payments/gopay/notifications?'+$query) GET 400
    }
    Check-Ingress '/api/v1/payments/gopay/notifications' GET 400
    Check-Ingress '/api/v1/payments/gopay/notifications?id=1' POST 405
    Check-Ingress '/api/v1/payments/gopay/notifications?id=1' HEAD 405
    Check-Ingress '/api/v1/payments/gopay/notifications?id=1' GET 400 'controlled-body'
    foreach($path in @('/api/v1/admin/payments/gopay/backlog','/api/v1/drivers/me','/api/v1/payment-intents','/api/v1/quotes','/api/v1/bookings','/api/v1/web/auth/csrf','/api/v1/control','/actuator/health','/swagger-ui','/v3/api-docs')){
        Check-Ingress $path GET 404
    }
    Check-Ingress '/api/v1/payments/gopay/notifications?id=1' GET 403 '' 'https://foreign.example.test'
    Check-Ingress '/platba/navrat?id=1&parent_id=2&state=PAID' GET 307
    Check-Ingress '/jazda/potvrdenie' GET 200
    @{status='PASS_PUBLIC_HTTPS_CALLBACK_INGRESS';origin=$Origin;tls='PLATFORM_CERTIFICATE_VALIDATION';scope='Public ingress/return only; not GoPay notification delivery or a financial scenario';checks=$results}|ConvertTo-Json -Depth 6|Set-Content -LiteralPath $OutputFile -Encoding utf8NoBOM
    Write-Output "PASS: $($results.Count) public HTTPS callback, return and API isolation checks; no payment created"
}finally{$client.Dispose();$handler.Dispose()}
