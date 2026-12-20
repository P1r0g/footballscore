#requires -Version 7.0
function Invoke-FootballCompose {
    if ($env:COMPOSE_FILE) {
        & docker compose @args
    } else {
        & docker compose -f compose.yml @args
    }
}
function Invoke-FootballSql {
    param([ValidateSet('footballscore','footballscore_audit')][string]$Database, [string]$Sql)
    $service = if ($Database -eq 'footballscore') { 'postgres' } else { 'audit-postgres' }
    $userName = if ($Database -eq 'footballscore') { 'football' } else { 'football_audit' }
    $output = & Invoke-FootballCompose exec -T $service psql -X -v ON_ERROR_STOP=1 -U $userName -d $Database -t -A -c $Sql
    if ($LASTEXITCODE -ne 0) { throw "Не выполнен SQL в $Database" }
    return ($output -join [Environment]::NewLine).Trim()
}
function Get-FootballEvent {
    param([long]$MatchId)
    $raw = Invoke-FootballSql footballscore "select row_to_json(e) from (select id,payload,published_at,attempt_count,next_attempt_at from outbox_events where payload::jsonb->'payload'->>'matchId'='$MatchId' and event_type='match.created' order by occurred_at desc limit 1) e;"
    if (-not $raw) { throw "Не найдена outbox-запись матча $MatchId" }
    return $raw | ConvertFrom-Json
}
function Get-FootballAuditCount {
    param([guid]$EventId)
    return [int](Invoke-FootballSql footballscore_audit "select count(*) from audit_entries where event_id='$EventId';")
}
function Get-FootballInboxCount {
    param([guid]$EventId)
    return [int](Invoke-FootballSql footballscore_audit "select count(*) from processed_messages where event_id='$EventId';")
}
function Wait-FootballDelivery {
    param([long]$MatchId)
    $deadline = [datetime]::UtcNow.AddSeconds(90)
    do {
        $event = Get-FootballEvent $MatchId
        if ($event.published_at -and (Get-FootballAuditCount $event.id) -eq 1 -and (Get-FootballInboxCount $event.id) -eq 1) {
            return $event
        }
        Start-Sleep -Milliseconds 500
    } while ([datetime]::UtcNow -lt $deadline)
    throw 'Публикация и аудит не завершились за 90 секунд.'
}
function Get-FootballRabbitHeaders {
    $userName = $env:RABBITMQ_USER ?? 'guest'
    $password = $env:RABBITMQ_PASSWORD ?? 'guest'
    $encoded = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("${userName}:$password"))
    return @{Authorization = "Basic $encoded"}
}
function Send-FootballEvent {
    param([Parameter(Mandatory)][object]$Payload)
    if ($Payload -isnot [string]) {
        $Payload = ConvertTo-Json -InputObject $Payload -Depth 20 -Compress
    }
    $body = @{properties=@{content_type='application/json';delivery_mode=2};routing_key='match.created';
        payload=$Payload;payload_encoding='string'} | ConvertTo-Json -Depth 8
    $result = Invoke-RestMethod -Method Post -Headers (Get-FootballRabbitHeaders) -ContentType 'application/json' `
        -Body ([Text.Encoding]::UTF8.GetBytes($body)) 'http://localhost:15672/api/exchanges/%2F/football.events/publish'
    if (-not $result.routed) { throw 'Сообщение не маршрутизировано.' }
}
function Get-FootballDuplicateCount {
    $metrics = (Invoke-WebRequest http://localhost:19081/actuator/prometheus).Content
    $match = [regex]::Match($metrics, '(?m)^footballscore_audit_events_total\{[^}]*result="duplicate"[^}]*\}\s+([0-9.eE+-]+)')
    if (-not $match.Success) { return 0.0 }
    return [double]::Parse($match.Groups[1].Value,[Globalization.CultureInfo]::InvariantCulture)
}
function Get-FootballDlqCount {
    $queue = Invoke-RestMethod -Headers (Get-FootballRabbitHeaders) 'http://localhost:15672/api/queues/%2F/q.audit.events.dlq'
    return [int]$queue.messages
}
