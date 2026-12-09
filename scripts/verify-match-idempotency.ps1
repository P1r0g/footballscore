#requires -Version 7.0
param(
    [Parameter(Mandatory)][Microsoft.PowerShell.Commands.WebRequestSession]$Session,
    [string]$GatewayUrl='http://localhost:8088'
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/messaging-functions.ps1"
$key = [guid]::NewGuid()
$first = & "$PSScriptRoot/new-demo-match.ps1" -GatewayUrl $GatewayUrl -Session $Session -IdempotencyKey $key
$second = & "$PSScriptRoot/new-demo-match.ps1" -GatewayUrl $GatewayUrl -Session $Session -IdempotencyKey $key
if ($first.id -ne $second.id) { throw 'Повтор HTTP-команды создал другой матч.' }
$event = Wait-FootballDelivery $first.id
$effects = [int](Invoke-FootballSql footballscore "select count(*) from outbox_events where event_type='match.created' and payload::jsonb->'payload'->>'matchId'='$([long]$first.id)';")
if ($effects -ne 1 -or (Get-FootballAuditCount $event.id) -ne 1) { throw 'Ожидался один эффект.' }
[pscustomobject]@{
    Status='OK'; MatchId=$first.id; Replayed=($first.id -eq $second.id)
    EventId=$event.id; OutboxRows=$effects; AuditRows=(Get-FootballAuditCount $event.id)
}
