#requires -Version 7.0
param(
    [Parameter(Mandatory)] [Microsoft.PowerShell.Commands.WebRequestSession]$Session,
    [string]$GatewayUrl = 'http://localhost:8088'
)
$ErrorActionPreference = 'Stop'
$results = @(foreach ($i in 1..8) {
    & "$PSScriptRoot/invoke-audit.ps1" -Session $Session -GatewayUrl $GatewayUrl
})
$limited = @($results | Where-Object { $_.StatusCode -eq 429 -and $_.Reason -eq 'RATE_LIMIT' }).Count
$passed = @($results | Where-Object StatusCode -eq 200).Count
if ($limited -eq 0 -or $passed + $limited -ne $results.Count) {
    throw 'Ожидались успешные чтения или 429/RATE_LIMIT. Проверьте профиль limiter-demo и режим NORMAL.'
}
Start-Sleep -Seconds 31
$next = & "$PSScriptRoot/invoke-audit.ps1" -Session $Session -GatewayUrl $GatewayUrl
if ($next.StatusCode -ne 200 -or $null -eq $next.Body.entries) { throw 'После обновления квоты журнал недоступен.' }
[pscustomobject]@{Status='OK'; RateLimited=$limited; Recovered=$next.StatusCode}
