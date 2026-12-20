#requires -Version 7.0
param(
    [Parameter(Mandatory)][Microsoft.PowerShell.Commands.WebRequestSession]$Session,
    [string]$GatewayUrl='http://localhost:8088',
    [string]$ExpectedProjectName='footballscore'
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/messaging-functions.ps1"

$container = (Invoke-FootballCompose ps -q rabbitmq | Select-Object -First 1)
if ($LASTEXITCODE -ne 0 -or -not $container) { throw 'Не найден контейнер RabbitMQ текущего Compose-проекта.' }
$project = docker inspect --format '{{index .Config.Labels "com.docker.compose.project"}}' $container
if ($LASTEXITCODE -ne 0 -or $project -ne $ExpectedProjectName) {
    throw "Ожидался Compose-проект $ExpectedProjectName; фактический: $project"
}
$normal = & "$PSScriptRoot/new-demo-match.ps1" -GatewayUrl $GatewayUrl -Session $Session
$first = Wait-FootballDelivery $normal.id

try {
    Invoke-FootballCompose stop rabbitmq | Out-Host
    if ($LASTEXITCODE -ne 0) { throw 'Не удалось остановить RabbitMQ.' }
    $offline = & "$PSScriptRoot/new-demo-match.ps1" -GatewayUrl $GatewayUrl -Session $Session
    $pending = Get-FootballEvent $offline.id
    if ($pending.published_at -or (Get-FootballAuditCount $pending.id) -ne 0) {
        throw 'Ожидалось ожидающее событие без записи аудита.'
    }
} finally {
    Invoke-FootballCompose start rabbitmq | Out-Host
    if ($LASTEXITCODE -ne 0) { throw 'Не удалось восстановить RabbitMQ.' }
}
$recovered = Wait-FootballDelivery $offline.id
if ($recovered.id -ne $pending.id) { throw 'eventId изменился при повторе.' }

$before = Get-FootballDuplicateCount
Send-FootballEvent $recovered.payload
Send-FootballEvent $recovered.payload
$deadline = [datetime]::UtcNow.AddSeconds(25)
do {
    $duplicates = (Get-FootballDuplicateCount) - $before
    if ($duplicates -ge 2) { break }
    Start-Sleep -Milliseconds 500
} while ([datetime]::UtcNow -lt $deadline)
if ($duplicates -lt 2 -or (Get-FootballAuditCount $recovered.id) -ne 1 -or
    (Get-FootballInboxCount $recovered.id) -ne 1) { throw 'Дедупликация не подтверждена.' }

$beforeDlq = Get-FootballDlqCount
Send-FootballEvent '{"invalid":true}'
$deadline = [datetime]::UtcNow.AddSeconds(25)
do {
    $dlqIncrease = (Get-FootballDlqCount) - $beforeDlq
    if ($dlqIncrease -gt 0) { break }
    Start-Sleep -Seconds 1
} while ([datetime]::UtcNow -lt $deadline)
if ($dlqIncrease -le 0) { throw 'Некорректное сообщение не обнаружено в DLQ.' }

[pscustomobject]@{
    Status='OK'; NormalEvent=$first.id; RecoveredEvent=$recovered.id
    OutageMatch=$offline.id; AuditRows=(Get-FootballAuditCount $recovered.id)
    InboxRows=(Get-FootballInboxCount $recovered.id); DuplicatesObserved=$duplicates; DlqIncrease=$dlqIncrease
}
