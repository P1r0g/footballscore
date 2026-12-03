#requires -Version 7.0
param(
    [Parameter(Mandatory)] [Microsoft.PowerShell.Commands.WebRequestSession]$Session,
    [string]$GatewayUrl = 'http://localhost:8088'
)
$ErrorActionPreference = 'Stop'
$requestId = [guid]::NewGuid().ToString()
$traceId = [guid]::NewGuid().ToString('N')
$headers = @{'X-Request-ID'=$requestId; traceparent="00-$traceId-00f067aa0ba902b7-01"}
$response = Invoke-WebRequest -WebSession $Session -Uri "$GatewayUrl/api/audit" -Headers $headers -SkipHttpErrorCheck -TimeoutSec 10
$body = $response.Content | ConvertFrom-Json
[pscustomobject]@{
    StatusCode = [int]$response.StatusCode
    Reason = $body.reason
    RequestId = $requestId
    TraceId = $traceId
    Body = $body
}
