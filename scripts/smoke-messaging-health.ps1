#requires -Version 7.0
$ErrorActionPreference='Stop'
. "$PSScriptRoot/messaging-functions.ps1"
foreach ($port in @(19081,19080,19088)) {
    $url = "http://localhost:$port/actuator/health"
    $response = Invoke-RestMethod -Uri $url
    # demo-rest включает RabbitMQ health, поэтому этот шаг выполняется при включённом брокере.
    if ($response.status -ne 'UP') { throw "$url : $($response.status)" }
    [pscustomobject]@{Url=$url;Status=$response.status}
}
$null = Invoke-FootballSql footballscore "select count(*) from outbox_events"
$null = Invoke-FootballSql footballscore_audit "select count(*) from processed_messages"
$null = Invoke-FootballSql footballscore_audit "select count(*) from audit_entries"
$queue = Invoke-RestMethod -Headers (Get-FootballRabbitHeaders) 'http://localhost:15672/api/queues/%2F/q.audit.events'
if ($queue.consumers -lt 1) { throw 'Нет потребителя очереди аудита.' }
[pscustomobject]@{Status='OK';AuditQueue=$queue.name;Consumers=$queue.consumers}
