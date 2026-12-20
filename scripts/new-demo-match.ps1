#requires -Version 7.0
param(
    [string]$GatewayUrl = 'http://localhost:8088',
    [Parameter(Mandatory)][Microsoft.PowerShell.Commands.WebRequestSession]$Session,
    [guid]$IdempotencyKey = [guid]::Empty
)
$ErrorActionPreference = 'Stop'
$csrf = Invoke-RestMethod -WebSession $Session "$GatewayUrl/bff/csrf"
$headers = @{$csrf.headerName=$csrf.token}
$teams = Invoke-RestMethod -WebSession $Session "$GatewayUrl/api/teams?page=0&size=20"
$ids = @($teams._embedded.teams | ForEach-Object { $_.id } | Where-Object { $null -ne $_ } | Select-Object -Unique)
while ($ids.Count -lt 2) {
    $team = Invoke-RestMethod -WebSession $Session -Method Post -Uri "$GatewayUrl/api/teams" `
        -Headers $headers -ContentType 'application/json' -Body (@{
            name="Outbox Team $([guid]::NewGuid().ToString('N'))"
            country='Test'; coach='Test Coach'; stadium='Test Stadium'
        } | ConvertTo-Json)
    $ids += $team.id
}
$body = @{homeTeamId=[long]$ids[0];awayTeamId=[long]$ids[1]} | ConvertTo-Json
$uri = "$GatewayUrl/api/matches"
if ($IdempotencyKey -ne [guid]::Empty) {
    $headers['Idempotency-Key'] = $IdempotencyKey.ToString()
    $uri += '/idempotent'
}
$response = Invoke-WebRequest -WebSession $Session -Method Post -Uri $uri -Headers $headers `
    -ContentType 'application/json' -Body $body
if ($response.StatusCode -ne 201) { throw "Ожидался 201, получен $($response.StatusCode)" }
$response.Content | ConvertFrom-Json
