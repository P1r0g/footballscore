#requires -Version 7.0
param(
    [Parameter(Mandatory)][Microsoft.PowerShell.Commands.WebRequestSession]$Session,
    [string]$GatewayUrl='http://localhost:8088',
    [string]$TempoUrl='http://localhost:3200'
)
$ErrorActionPreference = 'Stop'
$warm = & "$PSScriptRoot/invoke-audit.ps1" -GatewayUrl $GatewayUrl -Session $Session
if ($warm.StatusCode -ne 200) { throw "Подготовительный запрос аудита: $($warm.StatusCode)" }
$result = & "$PSScriptRoot/invoke-audit.ps1" -GatewayUrl $GatewayUrl -Session $Session
if ($result.StatusCode -ne 200) { throw "Цепочка аудита: $($result.StatusCode)" }

function Convert-HexId([string]$value) {
    if ($value -match '^(?:[0-9a-fA-F]{16}|[0-9a-fA-F]{32})$') { return $value.ToLowerInvariant() }
    return [Convert]::ToHexString([Convert]::FromBase64String($value)).ToLowerInvariant()
}
$expectedServices = @('gateway-service','demo-rest','audit-service')
$spans = @()
for ($attempt=0; $attempt -lt 20; $attempt++) {
    $response = Invoke-WebRequest -Uri "$TempoUrl/api/traces/$($result.TraceId)" `
        -Headers @{Accept='application/json'} -SkipHttpErrorCheck
    if ($response.StatusCode -eq 200) {
        $trace = $response.Content | ConvertFrom-Json
        $batches = @($trace.batches) + @($trace.resourceSpans)
        $spans = @(foreach ($batch in $batches) {
            $service = ($batch.resource.attributes | Where-Object key -eq 'service.name').value.stringValue
            if ($service -notin $expectedServices) { continue }
            foreach ($scope in (@($batch.scopeSpans) + @($batch.instrumentationLibrarySpans))) {
                foreach ($span in $scope.spans) {
                    if ($span.name -notmatch '(?i)^http ') { continue }
                    if ((Convert-HexId $span.traceId) -ne $result.TraceId) { throw 'Trace ID различается.' }
                    [pscustomobject]@{Service=$service;Kind=$span.kind;Id=(Convert-HexId $span.spanId);Parent=(Convert-HexId $span.parentSpanId)}
                }
            }
        })
        if ($spans.Count -ge 5 -and @($expectedServices | Where-Object { $_ -notin $spans.Service }).Count -eq 0) { break }
    }
    Start-Sleep -Seconds 2
}
$gatewayServer = $spans | Where-Object { $_.Service -eq 'gateway-service' -and $_.Kind -eq 'SPAN_KIND_SERVER' -and $_.Parent -eq '00f067aa0ba902b7' } | Select-Object -First 1
$gatewayClient = $spans | Where-Object { $_.Service -eq 'gateway-service' -and $_.Kind -eq 'SPAN_KIND_CLIENT' -and $_.Parent -eq $gatewayServer.Id } | Select-Object -First 1
$demoServer = $spans | Where-Object { $_.Service -eq 'demo-rest' -and $_.Kind -eq 'SPAN_KIND_SERVER' -and $_.Parent -eq $gatewayClient.Id } | Select-Object -First 1
$demoClient = $spans | Where-Object { $_.Service -eq 'demo-rest' -and $_.Kind -eq 'SPAN_KIND_CLIENT' -and $_.Parent -eq $demoServer.Id }
$auditServer = $spans | Where-Object { $_.Service -eq 'audit-service' -and $_.Kind -eq 'SPAN_KIND_SERVER' -and $_.Parent -in $demoClient.Id } | Select-Object -First 1
if (-not $gatewayServer -or -not $gatewayClient -or -not $demoServer -or -not $auditServer) {
    throw 'Tempo не подтвердил цепочку из пяти связанных HTTP spans.'
}
[pscustomobject]@{Status='OK';RequestId=$result.RequestId;TraceId=$result.TraceId;HttpSpans=$spans.Count;Services=($expectedServices -join ', ')}
